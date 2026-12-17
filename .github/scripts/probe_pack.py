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
OFFSETS = (32, 36, 40, 44, 48, 56, 64, 8, 12, 16, 20, 24, 28, 128, 0, 4)
KNOWN_PREFIXES = (
    b"MThd", b"PK\x03\x04", b"ID3", b"OggS", b"fLaC",
    b"\xff\xfb", b"\xff\xf3", b"\xff\xf2", b"RIFF", b"\x1aE\xdf\xa3",
)


def decompressors():
    """(name, factory) pairs; decompressobj tolerates truncated input."""
    return (
        ("deflate-raw", lambda: zlib.decompressobj(-15)),
        ("zlib", lambda: zlib.decompressobj(15)),
        ("gzip", lambda: zlib.decompressobj(31)),
        ("bz2", bz2.BZ2Decompressor),
        ("lzma", lzma.LZMADecompressor),
    )


def entropy_bits(data: bytes) -> float:
    return entropy(data) if data else 0.0


def decoded_summary(out: bytes) -> dict:
    return {
        "outLen": len(out),
        "outHead": out[:24].hex(),
        "entropy": round(entropy_bits(out[:4096]), 2),
        "strings": strings(out[:8192], limit=12),
    }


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
    for codec, factory in decompressors():
        for off in OFFSETS:
            if off >= len(head):
                break
            try:
                dec = factory()
                out = dec.decompress(head[off:])[:8192]
            except Exception:
                continue
            if out and entropy_bits(out[:1024]) < 7.2:
                entry = {"codec": codec, "off": off}
                entry.update(decoded_summary(out))
                hits.append(entry)
                break
    result["decompress"] = hits

    sigs = []
    for sig_name, sig in SIGS.items():
        i = head.find(sig)
        if i >= 0:
            sigs.append({"sig": sig_name, "off": i})
    result["signatures"] = sigs

    # Obfuscation sweeps over the payload (payload starts at 32 for the
    # KARAUSB1 container): single-byte XOR/ADD, per-byte ROL/ROR, nibble
    # swap, repeating XOR with the magic and with header bytes 8..16.
    payload = data[32:32 + 4096] if len(data) > 32 else b""
    obfuscation = []
    if payload:
        def looks_plain(decoded: bytes) -> bool:
            if decoded.startswith(KNOWN_PREFIXES):
                return True
            return entropy_bits(decoded[:512]) < 5.5 and decoded[:1] not in (b"",)

        for k in range(256):
            decoded = bytes(b ^ k for b in payload)
            if decoded.startswith(KNOWN_PREFIXES):
                obfuscation.append({"scheme": f"xor-{k:#04x}", "head": decoded[:24].hex(),
                                    "strings": strings(decoded[:4096], limit=6)})
                break
            decoded = bytes((b + k) & 0xFF for b in payload)
            if decoded.startswith(KNOWN_PREFIXES):
                obfuscation.append({"scheme": f"add-{k:#04x}", "head": decoded[:24].hex(),
                                    "strings": strings(decoded[:4096], limit=6)})
                break
        for rot in range(1, 8):
            decoded = bytes(((b << rot) | (b >> (8 - rot))) & 0xFF for b in payload)
            if decoded.startswith(KNOWN_PREFIXES) or entropy_bits(decoded[:512]) < 4.5:
                obfuscation.append({"scheme": f"rol-{rot}", "head": decoded[:24].hex(),
                                    "strings": strings(decoded[:4096], limit=6)})
                break
        nib = bytes(((b << 4) | (b >> 4)) & 0xFF for b in payload)
        if nib.startswith(KNOWN_PREFIXES) or entropy_bits(nib[:512]) < 4.5:
            obfuscation.append({"scheme": "nibble-swap", "head": nib[:24].hex(),
                                "strings": strings(nib[:4096], limit=6)})
        for key in (b"KARAUSB1", data[8:16]):
            decoded = bytes(payload[i] ^ key[i % len(key)] for i in range(len(payload)))
            if decoded.startswith(KNOWN_PREFIXES) or entropy_bits(decoded[:512]) < 5.5:
                obfuscation.append({"scheme": f"xor-key:{key[:8].hex()}",
                                    "head": decoded[:24].hex(),
                                    "strings": strings(decoded[:4096], limit=6)})
    result["obfuscation"] = obfuscation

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
            elif n.endswith(".id") and info.file_size <= 4096:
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
