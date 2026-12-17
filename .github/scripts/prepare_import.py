#!/usr/bin/env python3
"""Prepare a song zip for the catalog-import workflow (runner-side).

Reads an arbitrary zip (e.g. KARA-OKAY's USB bundle), flattens the song
files, and produces everything `.github/workflows/catalog-import.yml`
needs inside STAGEDIR:

    files/<flat-name>            flattened song files (flat mode)
    bundles/<name>.zip           packed bundles (bundled mode)
    manifests/<name>.json|csv    root-level manifests found in the source
    catalog-layout.json          mode + categories / bundle-member map
    report.json                  counts, extension histogram, packs, samples

Volume mode is decided by --max-flat N (the per-file-asset cap): staged <= N
-> flat, one release asset per song (true per-song download URLs). More
than N -> bundled: greedy packs of ~25 MB / 5000 files, one release asset
per pack, and catalog-layout.json maps every song id to its bundle + member
name. This exists because GitHub's Actions token allows only ~1000 API
requests per repository per hour: tens of thousands of individual release
assets are impossible, a few dozen bundles are not.

KARA-OKAY's USB zip stores songs inside proprietary `.kpak` containers.
If a pack's magic bytes say zip (PK), it is unpacked recursively and its
contents are staged like any other folder; opaque packs are counted and
their magic reported so the run's annotations show what happened.

Stdlib only. Guards against zip-slip, ignores junk (__MACOSX, dotfiles,
Backgrounds/), strips shared structural roots (Kara-okay/Songs/... never a
real category dir like OPM/), collision-renames duplicates so ids stay
unique.
"""
import argparse
import io
import json
import re
import sys
import zipfile
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

import kara_usb

# Song-ish formats the OPENKaraoke catalog can index. Soundfonts, images,
# lyrics sidecars, docs and the bundled APK are intentionally not songs.
SONG_EXT = {
    ".mid", ".midi", ".kar", ".mp3", ".m4a", ".ogg", ".oga",
    ".wav", ".flac", ".aac", ".mp4", ".mkv", ".webm",
}
# Containers that may hold more songs (probed via zip magic bytes).
PACK_EXT = {".kpak", ".kdat", ".kdb", ".ksf", ".zip"}
# Leading dirs that are packaging structure, not category names.
STRUCTURAL = {"kara-okay", "karaoke", "songs"}
JUNK_DIRS = {"__macosx"}
# Never content: stage backgrounds.
SKIP_DIRS = {"backgrounds"}
MANIFEST_EXT = {".json", ".csv"}
MAX_BUNDLE_BYTES = 25 * 1024 * 1024
MAX_BUNDLE_FILES = 5000
MAX_PACK_DEPTH = 3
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


def kpak_flat(entry_path: str) -> str:
    """Rewrite a KPAK member path for the catalog.

    KARA-OKAY stores `Category/ID - Title - Artist.ext` (song numbers are
    deliberately not indexed). Emit `Category/Artist - Title.ext` so the
    catalog's `Artist - Title` parser gets the right fields.
    """
    p = PurePosixPath(entry_path)
    stem = p.stem
    m = re.match(r"^\d+\s*-\s*(.*)$", stem)
    body = m.group(1) if m else stem
    if " - " in body:
        title, artist = body.rsplit(" - ", 1)
        title, artist = title.strip(), artist.strip()
        # Some entries have a trailing empty artist ("Title - ") - keep the title alone.
        stem = f"{artist} - {title}" if artist else (title or body)
    else:
        stem = body
    return str(p.with_name(f"{stem}{p.suffix}"))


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
    staged = {}  # flat name -> {size, category}
    taken = set()  # lowercase flat names, for O(1) clash checks
    manifests: list[str] = []
    manifests_seen = set()
    packs = {"scanned": 0, "unpacked": 0, "opaqueCount": 0, "opaque": []}

    def stage_bytes(data: bytes, rel: PurePosixPath) -> None:
        ext = rel.suffix.lower()
        if ext not in SONG_EXT:
            skipped[ext or "(no-ext)"] += 1
            return
        category = rel.parts[-2] if len(rel.parts) > 1 else None
        name = unique_name(rel.name, taken)
        (files_dir / name).write_bytes(data)
        staged[name] = {"size": len(data), "category": category}

    def stage(z: zipfile.ZipFile, info: zipfile.ZipInfo, rel: PurePosixPath) -> None:
        stage_bytes(z.read(info), rel)

    def harvest(z: zipfile.ZipFile, depth: int) -> None:
        raw = []
        for info in z.infolist():
            if info.is_dir():
                continue
            p = PurePosixPath(info.filename)
            if p.is_absolute() or ".." in p.parts:
                skipped["unsafe-path"] += 1
                continue
            parts_lower = {part.lower() for part in p.parts}
            if any(part.startswith(".") for part in p.parts) or parts_lower & JUNK_DIRS:
                skipped["junk"] += 1
                continue
            if parts_lower & SKIP_DIRS:
                skipped["background-dir"] += 1
                continue
            raw.append((info, p))
        if not raw:
            return

        # Strip a shared root only while it is packaging structure
        # (Kara-okay/, Songs/) - never eat a real category dir like OPM/.
        paths = [p for _, p in raw]
        stripping = True
        while stripping:
            stripping = False
            roots = {p.parts[0] for p in paths}
            if len(roots) == 1 and all(len(p.parts) > 1 for p in paths):
                root = next(iter(roots))
                if root.lower() in STRUCTURAL:
                    paths = [PurePosixPath(*p.parts[1:]) for p in paths]
                    raw = [(info, np) for (info, _), np in zip(raw, paths)]
                    stripping = True

        # Strip leading structural dirs per file (Songs/OPM/x.mid -> OPM/x.mid).
        for info, p in raw:
            parts = list(p.parts)
            while len(parts) > 1 and parts[0].lower() in STRUCTURAL:
                parts = parts[1:]
            rel = PurePosixPath(*parts)

            ext = rel.suffix.lower()
            if len(rel.parts) == 1 and ext in MANIFEST_EXT and info.file_size <= 5 * 1024 * 1024:
                if rel.name not in manifests_seen:
                    manifests_seen.add(rel.name)
                    manifests.append(rel.name)
                    (manifests_dir / rel.name).write_bytes(z.read(info))
                continue

            if ext in PACK_EXT:
                packs["scanned"] += 1
                data = z.read(info)
                if data[:2] == b"PK":
                    if depth >= MAX_PACK_DEPTH:
                        skipped["pack-too-deep"] += 1
                        continue
                    try:
                        nested = zipfile.ZipFile(io.BytesIO(data))
                    except zipfile.BadZipFile:
                        nested = None
                    if nested is None:
                        skipped[f"{ext}-opaque"] += 1
                        packs["opaqueCount"] += 1
                        if len(packs["opaque"]) < 10:
                            packs["opaque"].append(
                                {"name": info.filename, "magic": data[:4].hex()}
                            )
                        continue
                    with nested:
                        harvest(nested, depth + 1)
                    packs["unpacked"] += 1
                else:
                    kara_handled = False
                    if data[:8] == kara_usb.MAGIC:
                        try:
                            kplain = kara_usb.decrypt_file(data)
                        except Exception:  # noqa: BLE001 - count as opaque below
                            kplain = None
                        if kplain is not None and kplain[:4] == b"KPAK":
                            try:
                                entries = kara_usb.kpak_entries(kplain)
                            except Exception:  # noqa: BLE001
                                entries = None
                            if entries is not None:
                                kara_handled = True
                                packs["unpacked"] += 1
                                base = rel.parent
                                for epath, edata in entries:
                                    stage_bytes(edata, base / kpak_flat(epath))
                        elif kplain is not None and kplain.startswith(b'{"karaUsb"'):
                            kara_handled = True
                            if "kara-index.json" not in manifests_seen:
                                manifests_seen.add("kara-index.json")
                                manifests.append("kara-index.json")
                                (manifests_dir / "kara-index.json").write_bytes(kplain)
                    if not kara_handled:
                        skipped[f"{ext}-opaque"] += 1
                        packs["opaqueCount"] += 1
                        if len(packs["opaque"]) < 10:
                            packs["opaque"].append(
                                {"name": info.filename, "magic": data[:4].hex()}
                            )
                continue

            stage(z, info, rel)

    try:
        zf = zipfile.ZipFile(args.zip_path)
    except (zipfile.BadZipFile, OSError) as exc:
        print(f"::error::cannot read source zip: {exc}", file=sys.stderr)
        return 1
    with zf:
        harvest(zf, 0)

    if not staged:
        print("::error::no song files matched the allowlist", file=sys.stderr)
        print(
            json.dumps({"skipped": dict(skipped), "packs": packs}),
            file=sys.stderr,
        )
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
            bundles.append(
                {
                    "name": current_["name"],
                    "url": DOWNLOAD + current_["name"],
                    "files": len(current_["files"]),
                    "bytes": path.stat().st_size,
                    "category": current_["category"],
                }
            )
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
        "packs": packs,
        "skipped": dict(sorted(skipped.items())),
        "samples": order[:10],
        "staged": order,
        "bundles": [{"name": b["name"], "files": b["files"]} for b in bundles],
        "maxFlat": args.max_flat,
    }
    (out / "report.json").write_text(json.dumps(report, indent=1), encoding="utf-8")
    # Complete human-readable song list, published alongside the catalog.
    with (out / "songlist.txt").open("w", encoding="utf-8") as fh:
        for name in order:
            cat = staged[name].get("category")
            fh.write(f"{cat} | {name}\n" if cat else f"{name}\n")
    print(
        f"prepared {len(staged)} song(s) in {mode} mode "
        f"({len(bundles)} bundle(s), {packs['unpacked']}/{packs['scanned']} pack(s) unpacked, "
        f"skipped {sum(skipped.values())})"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
