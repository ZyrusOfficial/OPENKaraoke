"""KARA-OKAY USB format helpers: KARAUSB1 decryption + KPAK extraction.

Format (fully reverse-engineered from libkaraoke.so, verified against the
official usb-v1.0.0 bundle):

  KARAUSB1 file  = b"KARAUSB1" + nonce u64le + plainLen u64le + ciphertext
  cipher         = ChaCha20, original DJB layout: 64-bit block counter =
                   byte_pos >> 6, 64-bit nonce (u64le). Key is static,
                   derived from the APK signing certificate (see KEY).
  KPAK payload   = after decryption: b"KPAK" + ver u32le(=1) + count u32le
                   + tableLen u32le + entries[u16 pathlen + path + u64
                   offset + u32 packed + u32 size] + contiguous data region
  entry data     = raw DEFLATE (zlib wbits=-15), decompresses to `size`
                   bytes (MIDI/audio files).

Uses `cryptography` (OpenSSL) when available - its ChaCha20 takes the
original 16-byte IV (counter64 || nonce64), exactly this format. Falls
back to a pure-python implementation (correct but ~100x slower; fine for
small zips, not for the 700 MB bundle).
"""
from __future__ import annotations

import struct
import zlib

# Static USB key: customSHA512_outer(mix32 || customSHA512(cert_DER) ||
# "kara-usb-1")[:32] as computed by nativeUsbInit; verified against the
# known plaintext of index.kdat (ks[0:12] == e039e91f88e3bbba424782c4).
KEY = bytes.fromhex(
    "cb66f8dba48a131556bc26b5c90cc589960923121195e6bc81e1ee3802178a0e"
)

MAGIC = b"KARAUSB1"
HEADER = 32
M32 = 0xFFFFFFFF

_have_openssl = False
try:  # pragma: no cover - availability depends on environment
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms

    _have_openssl = True
except ImportError:  # pragma: no cover
    Cipher = algorithms = None


def _rotl(x: int, n: int) -> int:
    return ((x << n) | (x >> (32 - n))) & M32


def _qr(s, a, b, c, d):
    s[a] = (s[a] + s[b]) & M32
    s[d] ^= s[a]
    s[d] = _rotl(s[d], 16)
    s[c] = (s[c] + s[d]) & M32
    s[b] ^= s[c]
    s[b] = _rotl(s[b], 12)
    s[a] = (s[a] + s[b]) & M32
    s[d] ^= s[a]
    s[d] = _rotl(s[d], 8)
    s[c] = (s[c] + s[d]) & M32
    s[b] ^= s[c]
    s[b] = _rotl(s[b], 7)


def _block(counter: int, nonce: int) -> bytes:
    st = [0x61707865, 0x3320646E, 0x79622D32, 0x6B206574]
    st += list(struct.unpack("<8I", KEY))
    st += [counter & M32, (counter >> 32) & M32]
    st += [nonce & M32, (nonce >> 32) & M32]
    w = st[:]
    for _ in range(10):
        _qr(w, 0, 4, 8, 12)
        _qr(w, 1, 5, 9, 13)
        _qr(w, 2, 6, 10, 14)
        _qr(w, 3, 7, 11, 15)
        _qr(w, 0, 5, 10, 15)
        _qr(w, 1, 6, 11, 12)
        _qr(w, 2, 7, 8, 13)
        _qr(w, 3, 4, 9, 14)
    return struct.pack("<16I", *[(w[i] + st[i]) & M32 for i in range(16)])


def chacha_xor(data: bytes, nonce: int, pos: int = 0) -> bytes:
    """XOR `data` with the ChaCha20 keystream starting at absolute byte
    position `pos` (counter = pos >> 6, in-block offset = pos & 63)."""
    if _have_openssl:
        iv = struct.pack("<QQ", pos >> 6, nonce)
        enc = Cipher(algorithms.ChaCha20(KEY, iv), mode=None).encryptor()
        off = pos & 63
        if off:
            enc.update(b"\x00" * off)  # skip to the exact start position
        return enc.update(data)
    # Pure-python fallback.
    out = bytearray(len(data))
    p = pos
    end = pos + len(data)
    while p < end:
        ks = _block(p >> 6, nonce)
        o = p & 63
        n = min(64 - o, end - p)
        for i in range(n):
            out[p - pos + i] = data[p - pos + i] ^ ks[o + i]
        p += n
    return bytes(out)


def decrypt_file(data: bytes) -> bytes:
    """Decrypt a whole KARAUSB1-wrapped file to its plaintext."""
    if data[:8] != MAGIC:
        raise ValueError(f"not KARAUSB1 (magic={data[:8]!r})")
    nonce = struct.unpack_from("<Q", data, 8)[0]
    plain_len = struct.unpack_from("<Q", data, 16)[0]
    ct = data[HEADER:HEADER + plain_len]
    if len(ct) != plain_len:
        raise ValueError("truncated KARAUSB1 payload")
    return chacha_xor(ct, nonce, 0)


def kpak_entries(plain: bytes):
    """Parse decrypted KPAK bytes -> [(entry_path, inflated_bytes), ...]."""
    if plain[:4] != b"KPAK":
        raise ValueError(f"not KPAK (magic={plain[:4]!r})")
    ver, count, table_len = struct.unpack_from("<III", plain, 4)
    if ver != 1:
        raise ValueError(f"unsupported KPAK version {ver}")
    p = 16
    out = []
    for _ in range(count):
        (n,) = struct.unpack_from("<H", plain, p)
        path = plain[p + 2 : p + 2 + n].decode("utf-8", "replace")
        off = struct.unpack_from("<Q", plain, p + 2 + n)[0]
        packed, size = struct.unpack_from("<II", plain, p + 2 + n + 8)
        p += 2 + n + 16
        payload = plain[off : off + packed]
        if len(payload) != packed:
            raise ValueError(f"truncated entry data for {path}")
        data = zlib.decompress(payload, -15)  # raw deflate, Inflater(true)
        if len(data) != size:
            raise ValueError(f"size mismatch for {path}: {len(data)} != {size}")
        out.append((path, data))
    if p != 16 + table_len:
        raise ValueError(f"table size mismatch: parsed {p - 16}, hdr {table_len}")
    return out
