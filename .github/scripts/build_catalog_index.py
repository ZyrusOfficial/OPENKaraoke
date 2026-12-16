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


def main() -> int:
    try:
        release = api(f"/repos/{REPO}/releases/tags/{TAG}")
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            print(f"no release tagged {TAG} yet — nothing to index")
            return 0
        raise

    entries = []
    for asset in release.get("assets", []):
        name = asset["name"]
        if name == "index.json":  # never index the index
            continue
        title, artist = parse_name(name)
        labels = [label.strip() for label in (asset.get("labels") or []) if label.strip()]
        ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
        entries.append(
            {
                "id": name,  # asset names are unique within a release
                "title": title,
                "artist": artist,
                "category": labels[0] if labels else None,
                "file": asset["browser_download_url"],  # public, anonymous, forever
                "ext": ext,
                "size": asset["size"],
                "uploadedAt": asset["created_at"],
            }
        )

    entries.sort(key=lambda entry: entry["title"].lower())
    with open("index.json", "w", encoding="utf-8") as out:
        json.dump(entries, out, ensure_ascii=False, indent=2)
    print(f"indexed {len(entries)} file(s) -> index.json")
    return 0


if __name__ == "__main__":
    sys.exit(main())
