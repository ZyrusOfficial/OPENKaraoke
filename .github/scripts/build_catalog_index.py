#!/usr/bin/env python3
"""Rebuild the karaoke catalog index from the `catalog` release's assets.

Emits three files (format v1, the "slim" index — see
docs/CATALOG_INTEGRATION_PLAN.md §1):

    index.json       {"v":1,"m":"bundled","importedAt":…,
                      "b":[downloadUnitUrl, …],
                      "s":[[title, artist, bIdx, size, ext], …]}   ~2.1 MB
    index.json.gz    gzip level 9 of the exact index.json bytes
                     (mtime pinned to 0 → content-stable sha256)     ~550 KB
    index.meta.json  {songs, bundles, indexGz:{bytes, sha256}, …}    ~200 B

Rows are sorted by title.lower(). Per-row `file`/`member`/`id`/`category`
are not stored: URL = b[bIdx], member = "artist - title.ext" (title alone
when artist is empty — the exact inverse of parse_name / kpak_flat, proven
by the verify workflow's set-equality check), category derives from the
bundle name.

Metadata comes from catalog-layout.json when present (bundled mode),
otherwise from the release assets themselves (flat mode — each asset is its
own download unit). Runs anywhere python3 exists; in CI it uses
GITHUB_TOKEN, locally it falls back to unauthenticated reads (fine for a
public repo).
"""
import gzip
import hashlib
import io
import json
import os
import re
import sys
import urllib.error
import urllib.request
from datetime import datetime, timezone

TAG = "catalog"
REPO = os.environ.get("GITHUB_REPOSITORY", "ZyrusOfficial/OPENKaraoke")
TOKEN = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or ""


def api(path: str):
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "openkaraoke-catalog-index",
    }
    if TOKEN:
        headers["Authorization"] = f"Bearer {TOKEN}"
    req = urllib.request.Request(f"https://api.github.com{path}", headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.load(resp)


def parse_name(filename: str):
    """`Artist - Title.mp3` -> (title, artist); anything else -> (name, None)."""
    base = re.sub(r"\.[A-Za-z0-9]+$", "", filename)
    if " - " in base:
        artist, title = base.split(" - ", 1)
        title, artist = title.strip(), artist.strip()
        if title:
            return title, (artist or None)
    return base.strip() or filename, None


# Never index meta assets — in either mode.
META_ASSETS = {
    "index.json", "index.json.gz", "index.meta.json",
    "catalog-layout.json", "songlist.txt", "kara-index.json",
}


def fetch_asset(asset: dict):
    """Download a release asset as bytes (octet-stream); None on failure."""
    headers = {
        "Accept": "application/octet-stream",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "openkaraoke-catalog-index",
    }
    if TOKEN:
        headers["Authorization"] = f"Bearer {TOKEN}"
    try:
        req = urllib.request.Request(asset["url"], headers=headers)
        with urllib.request.urlopen(req, timeout=60) as resp:
            return resp.read()
    except Exception as exc:  # blocked host locally, transient error in CI
        print(f"warning: could not fetch {asset['name']}: {exc}")
        return None


def load_layout(release: dict):
    """catalog-layout.json written by prepare_import.py, if published."""
    for asset in release.get("assets", []):
        if asset["name"] == "catalog-layout.json":
            raw = fetch_asset(asset)
            if raw:
                try:
                    return json.loads(raw.decode("utf-8"))
                except ValueError as exc:
                    print(f"warning: bad catalog-layout.json: {exc}")
            return None
    return None


def to_slim(entries, mode: str, imported_at):
    """Fat per-song dicts -> v1 slim structure (URL table + tuple rows).

    `entries` must already be sorted by title.lower(); rows keep that order.
    """
    urls, uidx, rows = [], {}, []
    for e in entries:
        u = e["file"]
        i = uidx.get(u)
        if i is None:
            i = uidx[u] = len(urls)
            urls.append(u)
        rows.append([e["title"], e["artist"] or "", i, int(e.get("size") or 0), e["ext"]])
    return {"v": 1, "m": mode, "importedAt": imported_at, "b": urls, "s": rows}


def write_outputs(slim: dict, entries) -> dict:
    """Write index.json / index.json.gz / index.meta.json; return the meta."""
    payload = json.dumps(slim, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with open("index.json", "wb") as out:
        out.write(payload)

    buf = io.BytesIO()
    # mtime=0 keeps the gz bytes (and therefore the meta sha256) content-stable.
    with gzip.GzipFile(fileobj=buf, mode="wb", compresslevel=9, mtime=0) as gz:
        gz.write(payload)
    gz_bytes = buf.getvalue()
    with open("index.json.gz", "wb") as out:
        out.write(gz_bytes)

    meta = {
        "v": 1,
        "mode": slim["m"],
        "songs": len(slim["s"]),
        "bundles": len(slim["b"]),
        "importedAt": slim.get("importedAt"),
        "generatedAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "index": {"bytes": len(payload)},
        "indexGz": {"bytes": len(gz_bytes), "sha256": hashlib.sha256(gz_bytes).hexdigest()},
    }
    with open("index.meta.json", "w", encoding="utf-8") as out:
        json.dump(meta, out, ensure_ascii=False, separators=(",", ":"))
    return meta


def main() -> int:
    try:
        release = api(f"/repos/{REPO}/releases/tags/{TAG}")
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            print(f"no release tagged {TAG} yet — nothing to index")
            return 0
        raise

    layout = load_layout(release)
    entries = []
    bundled = bool(layout and layout.get("mode") == "bundled")

    if bundled:
        # Songs live inside bundle zips; layout maps id -> bundle + member.
        bundle_urls = {b["name"]: b["url"] for b in layout.get("bundles", [])}
        for song_id, info in layout.get("members", {}).items():
            bundle_url = bundle_urls.get(info.get("bundle"))
            if not bundle_url:
                continue
            title, artist = parse_name(song_id)
            ext = song_id.rsplit(".", 1)[-1].lower() if "." in song_id else ""
            entries.append(
                {
                    "id": song_id,
                    "title": title,
                    "artist": artist,
                    "file": bundle_url,  # download the bundle, take .member
                    "ext": ext,
                    "size": info.get("size", 0),
                    "uploadedAt": layout.get("importedAt"),
                }
            )
    else:
        categories = (layout or {}).get("categories") or {}
        manifests = set((layout or {}).get("manifests") or [])
        for asset in release.get("assets", []):
            name = asset["name"]
            if name in META_ASSETS or name in manifests:  # never index meta
                continue
            title, artist = parse_name(name)
            labels = [label.strip() for label in (asset.get("labels") or []) if label.strip()]
            ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
            entries.append(
                {
                    "id": name,  # asset names are unique within a release
                    "title": title,
                    "artist": artist,
                    "category": categories.get(name) or (labels[0] if labels else None),
                    "file": asset["browser_download_url"],  # public, forever
                    "ext": ext,
                    "size": asset["size"],
                    "uploadedAt": asset["created_at"],
                }
            )

    entries.sort(key=lambda entry: entry["title"].lower())
    uploaded = [e.get("uploadedAt") for e in entries if e.get("uploadedAt")]
    imported_at = max(uploaded) if uploaded else None  # ISO strings sort chronologically

    slim = to_slim(entries, "bundled" if bundled else "flat", imported_at)
    meta = write_outputs(slim, entries)
    print(
        f"indexed {meta['songs']} song(s) across {meta['bundles']} download unit(s) -> "
        f"index.json ({meta['index']['bytes']} B), index.json.gz ({meta['indexGz']['bytes']} B)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
