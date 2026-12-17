#!/usr/bin/env python3
"""Rebuild the karaoke catalog index from the `catalog` release's assets.

The `catalog` release is the storage: songs are its assets, uploaded either
through GitHub's web UI (drag & drop while logged in) or with `gh release
upload`. This script turns those assets into the `index.json` the app reads:

    { id, title, artist, category, file, ext, size, uploadedAt }

Metadata comes from the asset itself — `file` is GitHub's own download URL
(public, anonymous, HTTPS), the title/artist are parsed from the asset name
using the `Artist - Title.ext` convention, and the category is the first
label on the asset if one is set.

Runs anywhere python3 exists; in CI it uses GITHUB_TOKEN, locally it falls
back to unauthenticated reads (fine for a public repo).
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request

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


META_ASSETS = {"index.json", "catalog-layout.json"}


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

    if layout and layout.get("mode") == "bundled":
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
                    "category": info.get("category"),
                    "file": bundle_url,  # download the bundle, take .member
                    "member": song_id,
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
                    "file": asset["browser_download_url"],  # public, anonymous, forever
                    "ext": ext,
                    "size": asset["size"],
                    "uploadedAt": asset["created_at"],
                }
            )

    entries.sort(key=lambda entry: entry["title"].lower())
    # Compact: at 47k+ entries pretty-printing doubles the file for no benefit.
    with open("index.json", "w", encoding="utf-8") as out:
        json.dump(entries, out, ensure_ascii=False, separators=(",", ":"))
    print(f"indexed {len(entries)} file(s) -> index.json")
    return 0


if __name__ == "__main__":
    sys.exit(main())
