#!/usr/bin/env python3
"""Prepare a song zip for the catalog-import workflow (runner-side).

Reads an arbitrary zip (e.g. KARA-OKAY's USB bundle), flattens the song
files, and produces everything `.github/workflows/catalog-import.yml`
needs inside STAGEDIR:

    files/<flat-name>            flattened song files (flat mode)
    bundles/<name>.zip           packed bundles (bundled mode)
    manifests/<name>.json|csv    root-level manifests found in the source
    catalog-layout.json          mode + categories / bundle-member map
    report.json                  counts, extension histogram, samples

Mode is decided by --max-flat N (the per-file-asset cap): staged <= N ->
flat, one release asset per song (true per-song download URLs). More than
N -> bundled: greedy packs of ~25 MB / 5000 files, one release asset per
pack, and catalog-layout.json maps every song id to its bundle + member
name. This exists because GitHub's Actions token allows only ~1000 API
requests per repository per hour: uploading tens of thousands of individual
release assets is impossible, while a few dozen bundles is trivial.

Stdlib only. Guards against zip-slip, ignores junk (__MACOSX, dotfiles),
strips shared roots and structural dirs (Kara-okay/Songs/...), and
collision-renames duplicates so ids stay unique.
"""
import argparse
import json
import re
import sys
import zipfile
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

# Song-ish formats the OPENKaraoke catalog can index. Soundfonts, images,
# lyrics sidecars and docs are intentionally not songs.
SONG_EXT = {
    ".mid", ".midi", ".kar", ".mp3", ".m4a", ".ogg", ".oga",
    ".wav", ".flac", ".aac", ".mp4", ".mkv", ".webm",
}
# Leading dirs that are packaging structure, not category names.
STRUCTURAL = {"kara-okay", "karaoke", "songs"}
JUNK_DIRS = {"__macosx"}
MANIFEST_EXT = {".json", ".csv"}
MAX_BUNDLE_BYTES = 25 * 1024 * 1024
MAX_BUNDLE_FILES = 5000
REPO = "ZyrusOfficial/OPENKaraoke"
TAG = "catalog"
DOWNLOAD = f"https://github.com/{REPO}/releases/download/{TAG}/"


def sanitize(name: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", name).strip("._-")
    return cleaned or "misc"


def unique_name(base: str, taken: set) -> str:
    """`a.mid` -> `a (2).mid` when a case-insensitive clash exists."""
    p = PurePosixPath(base)
    key = base.lower()
    n = 1
    while key in taken:
        n += 1
        base = f"{p.stem} ({n}){p.suffix}"
        key = base.lower()
    taken.add(key)
    return base


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("zip_path")
    ap.add_argument("out_dir")
    ap.add_argument("--max-flat", type=int, default=900)
    ap.add_argument("--source", default="")
    args = ap.parse_args()

    out = Path(args.out_dir)
    files_dir = out / "files"
    bundles_dir = out / "bundles"
    manifests_dir = out / "manifests"
    for d in (files_dir, bundles_dir, manifests_dir):
        d.mkdir(parents=True, exist_ok=True)

    skipped = Counter()
    members = []  # (ZipInfo, path after root/structural strip)
    try:
        zf = zipfile.ZipFile(args.zip_path)
    except (zipfile.BadZipFile, OSError) as exc:
        print(f"::error::cannot read source zip: {exc}", file=sys.stderr)
        return 1

    with zf:
        # Pass 1: filter junk / unsafe names, keep alignment with paths.
        raw = []
        for info in zf.infolist():
            if info.is_dir():
                continue
            p = PurePosixPath(info.filename)
            if p.is_absolute() or ".." in p.parts:
                skipped["unsafe-path"] += 1
                continue
            if any(part.startswith(".") for part in p.parts) or any(
                part.lower() in JUNK_DIRS for part in p.parts
            ):
                skipped["junk"] += 1
                continue
            raw.append((info, p))

        # Strip a shared root only while it is packaging structure
        # (Kara-okay/, Songs/) - never eat a real category dir like OPM/.
        paths = [p for _, p in raw]
        stripping = True
        while paths and stripping:
            stripping = False
            roots = {p.parts[0] for p in paths}
            if len(roots) == 1 and all(len(p.parts) > 1 for p in paths):
                root = next(iter(roots))
                if root.lower() in STRUCTURAL:
                    paths = [PurePosixPath(*p.parts[1:]) for p in paths]
                    raw = [(info, np) for (info, _), np in zip(raw, paths)]
                    stripping = True

        # Strip leading structural dirs per file (Songs/OPM/x.mid -> OPM/x.mid).
        stripped = []
        for info, p in raw:
            parts = list(p.parts)
            while len(parts) > 1 and parts[0].lower() in STRUCTURAL:
                parts = parts[1:]
            stripped.append((info, PurePosixPath(*parts)))
        raw = stripped

        # Pass 2: manifests, allowlist, flatten with collision renaming.
        staged = {}  # flat name -> {size, category}
        taken = set()  # lowercase flat names, for O(1) clash checks
        manifests = []
        for info, rel in raw:
            ext = rel.suffix.lower()
            if len(rel.parts) == 1 and ext in MANIFEST_EXT and info.file_size <= 5 * 1024 * 1024:
                manifests.append(rel.name)
                (manifests_dir / rel.name).write_bytes(zf.read(info))
                continue
            if ext not in SONG_EXT:
                skipped[ext or "(no-ext)"] += 1
                continue
            category = rel.parts[-2] if len(rel.parts) > 1 else None
            name = unique_name(rel.name, taken)
            data = zf.read(info)
            (files_dir / name).write_bytes(data)
            staged[name] = {"size": len(data), "category": category}

    if not staged:
        print("::error::no song files matched the allowlist", file=sys.stderr)
        print(json.dumps({"skipped": dict(skipped)}), file=sys.stderr)
        return 1

    order = sorted(staged, key=str.lower)
    mode = "flat" if len(staged) <= args.max_flat else "bundled"
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    layout = {
        "mode": mode,
        "generatedAt": now,
        "importedAt": now,
        "source": args.source,
        "manifests": sorted(manifests),
    }
    bundles = []
    members_map = {}

    if mode == "flat":
        cats = {n: v["category"] for n, v in staged.items() if v["category"]}
        if cats:
            layout["categories"] = cats
    else:
        # Category-grouped greedy packing: stable order -> deterministic names.
        pack_order = sorted(order, key=lambda n: (staged[n]["category"] or "", n.lower()))
        current = None
        part_no = 0
        cat_parts = Counter()

        def close(current_):
            if current_ is None:
                return None
            path = bundles_dir / current_["name"]
            with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as bundle:
                for fname in current_["files"]:
                    bundle.write(files_dir / fname, arcname=fname)
            record = {
                "name": current_["name"],
                "url": DOWNLOAD + current_["name"],
                "files": len(current_["files"]),
                "bytes": path.stat().st_size,
                "category": current_["category"],
            }
            bundles.append(record)
            for fname in current_["files"]:
                entry = {"bundle": current_["name"], "size": staged[fname]["size"]}
                if staged[fname]["category"]:
                    entry["category"] = staged[fname]["category"]
                members_map[fname] = entry
            return None

        for name in pack_order:
            cat = staged[name]["category"]
            key = sanitize(cat) if cat else None
            full_size = (files_dir / name).stat().st_size
            must_split = (
                current is not None
                and (
                    current["key"] != key
                    or current["bytes"] + full_size > MAX_BUNDLE_BYTES
                    or len(current["files"]) >= MAX_BUNDLE_FILES
                )
            )
            if current is None or must_split:
                current = close(current)
                if key is None:
                    part_no += 1
                    bname = f"catalog-part{part_no:02d}.zip"
                else:
                    cat_parts[key] += 1
                    bname = f"{key}.zip" if cat_parts[key] == 1 else f"{key}-part{cat_parts[key]}.zip"
                current = {"name": bname, "key": key, "files": [], "bytes": 0, "category": cat}
            current["files"].append(name)
            current["bytes"] += full_size
        close(current)

        layout["bundles"] = bundles
        layout["members"] = members_map

    (out / "catalog-layout.json").write_text(
        json.dumps(layout, ensure_ascii=False, indent=1), encoding="utf-8"
    )
    report = {
        "mode": mode,
        "stagedCount": len(staged),
        "stagedBytes": sum(v["size"] for v in staged.values()),
        "manifests": sorted(manifests),
        "skipped": dict(sorted(skipped.items())),
        "samples": order[:10],
        "staged": order,
        "bundles": [{"name": b["name"], "files": b["files"]} for b in bundles],
        "maxFlat": args.max_flat,
    }
    (out / "report.json").write_text(json.dumps(report, indent=1), encoding="utf-8")
    print(
        f"prepared {len(staged)} song(s) in {mode} mode "
        f"({len(bundles)} bundle(s), skipped {sum(skipped.values())})"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
