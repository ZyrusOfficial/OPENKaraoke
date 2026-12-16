#!/usr/bin/env python3
"""Diagnostic probe for KARA-OKAY's proprietary pack containers.

The USB bundle stores songs in `.kpak`/`.kdat`/`.kdb` files that all start
with the ASCII magic "KARA" (0x4b415241) - not zip, not a known archive.
This script extracts a handful of representative members (the song index,
the lyrics db, the smallest and largest pack) and reports everything that
could reveal the layout: size, hex/ascii header, header u32 guesses,
per-codec decompression sweeps, embedded file signatures (MThd/ID3/...),
offset-table hypotheses and printable strings (song titles in index.kdat
would show up here immediately).

Prints one line of compact JSON to stdout for the workflow to chunk into
::notice:: annotations. Stdlib only.
"""
import argparse
import bz2
import gzip
import json
import lzma
import math
import re
import struct
import sys
import zipfile
import zlib
from collections import Counter

SIGS = {
    "zip": b"PK\x03\x04",
    "midi": b"MThd",
    "id3": b"ID3",
    "ogg": b"OggS",
    "flac": b"fLaC",
    "riff": b"RIFF",
    "mkv": b"\x1aE\xdf\xa3",
    "mp4ftyp": b"ftyp",
}
DECOMP = (
    ("zlib", zlib.decompress),
    ("gzip", gzip.decompress),
    ("bz2", bz2.decompress),
    ("lzma", lzma.decompress),
)
OFFSETS = (4, 8, 12, 16, 20, 24, 28, 32, 36, 40, 48, 64, 128)


def entropy(data: bytes) -> float:
    if not data:
        return 0.0
    counts = Counter(data)
    n = len(data)
    return -sum((v / n) * math.log2(v / n) for v in counts.values())


def strings(data: bytes, limit: int = 30, min_len: int = 8) -> list:
    out = []
    for m in re.finditer(rb"[\x20-\x7e]{" + str(min_len).encode() + rb",}", data):
        out.append(m.group().decode("ascii", "replace"))
        if len(out) >= limit:
            break
    return out


def analyze(name: str, data: bytes) -> dict:
    head = data[:262144]
    result = {
        "name": name,
        "size": len(data),
        "headHex": data[:96].hex(),
        "headAscii": "".join(chr(b) if 32 <= b < 127 else "." for b in data[:96]),
        "entropy4k": round(entropy(data[:4096]), 2),
    }
    u32 = {}
    for off in range(0, 32, 4):
        if off + 4 <= len(data):
            u32[f"le@{off}"] = struct.unpack_from("<I", data, off)[0]
            u32[f"be@{off}"] = struct.unpack_from(">I", data, off)[0]
    result["u32"] = u32

    hits = []
    for codec, fn in DECOMP:
        for off in OFFSETS:
            if off >= len(head):
                break
            try:
                out = fn(head[off:])
            except Exception:
                continue
            if out:
                hits.append(
                    {"codec": codec, "off": off, "outLen": len(out), "outHead": out[:24].hex()}
                )
                break
    result["decompress"] = hits

    sigs = []
    for sig_name, sig in SIGS.items():
        i = head.find(sig)
        if i >= 0:
            sigs.append({"sig": sig_name, "off": i})
    result["signatures"] = sigs

    # Offset-table hypothesis: a run of little-endian u32s right after a
    # small header. Increasing values below the file size look like offsets.
    seq = []
    for i in range(16):
        off = 4 + i * 4
        if off + 4 <= len(data):
            seq.append(struct.unpack_from("<I", data, off)[0])
    plausible = sum(
        1 for a, b in zip(seq, seq[1:]) if a < b <= len(data)
    )
    result["u32leSeq"] = seq
    result["u32leSeqIncreasing"] = plausible
    result["strings"] = strings(head)
    return result


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("zip_path")
    args = ap.parse_args()

    targets = []
    smallest = largest = None
    try:
        zf = zipfile.ZipFile(args.zip_path)
    except (zipfile.BadZipFile, OSError) as exc:
        print(json.dumps({"error": f"cannot open zip: {exc}"}))
        return 1

    with zf:
        for info in zf.infolist():
            n = info.filename.lower()
            if n.endswith("index.kdat"):
                targets.append(info)
            elif n.endswith(".kdb") and not any(t.filename.lower().endswith(".kdb") for t in targets):
                targets.append(info)
            elif n.endswith(".kpak"):
                if smallest is None or info.file_size < smallest.file_size:
                    smallest = info
                if largest is None or info.file_size > largest.file_size:
                    largest = info
        for extra in (smallest, largest):
            if extra is not None and extra not in targets:
                targets.append(extra)

        report = {"targets": []}
        for info in targets[:5]:
            try:
                report["targets"].append(analyze(info.filename, zf.read(info)))
            except Exception as exc:
                report["targets"].append({"name": info.filename, "error": str(exc)})

    sys.stdout.write(json.dumps(report, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
