"""Probe catalog MIDI members for lyric events, and dump the lyrics.kdb schema.

Used by workflow mode=lyricprobe. Everything is emitted as compact ::notice::
annotations (the only channel readable from the dev sandbox).

The SMF walker here mirrors the app's MidiSequence parser: big-endian header,
delta-time varint, running status, meta events. Lyric-bearing metas are
0x05 (Lyric) and 0x01 (Text - used by some .kar writers for lyric syllables;
sequence names arrive as 0x01 at tick 0, so those are skipped).
"""

from __future__ import annotations

import io
import json
import sys
import zipfile


def _u16(b: bytes, p: int) -> tuple[int, int]:
    return (b[p] << 8) | b[p + 1], p + 2


def _u32(b: bytes, p: int) -> tuple[int, int]:
    return (b[p] << 24) | (b[p + 1] << 16) | (b[p + 2] << 8) | b[p + 3], p + 4


def _varint(b: bytes, p: int) -> tuple[int, int]:
    v = 0
    while True:
        c = b[p]
        p += 1
        v = (v << 7) | (c & 0x7F)
        if not (c & 0x80):
            return v, p


def extract_lyrics(data: bytes) -> list[tuple[int, str]]:
    """Return [(tick, text)] for every lyric-ish meta event in an SMF."""
    if data[:4] != b"MThd":
        raise ValueError("not an SMF")
    # header layout: MThd(4) size(4) format(2) ntrks(2) division(2)
    hlen = int.from_bytes(data[4:8], "big")
    ntrks = (data[10] << 8) | data[11]
    p = 8 + hlen
    events: list[tuple[int, str]] = []
    for _ in range(ntrks):
        if data[p : p + 4] != b"MTrk":
            raise ValueError("expected MTrk")
        clen = int.from_bytes(data[p + 4 : p + 8], "big")
        end = p + 8 + clen
        q = p + 8
        tick = 0
        running = 0
        while q < end:
            delta, q = _varint(data, q)
            tick += delta
            status = data[q]
            if status < 0x80:
                status = running
            else:
                q += 1
                if 0x80 <= status <= 0xEF:
                    running = status
                elif status in (0xF0, 0xF7):
                    running = 0
            if status == 0xFF:
                mtype = data[q]
                q += 1
                mlen, q = _varint(data, q)
                payload = data[q : q + mlen]
                q += mlen
                if mtype in (0x05, 0x01) and not (mtype == 0x01 and tick == 0):
                    text = payload.decode("utf-8", "replace").strip("\x00")
                    if text:
                        events.append((tick, text))
            elif status in (0xF0, 0xF7):
                mlen, q = _varint(data, q)
                q += mlen
            else:
                kind = status & 0xF0
                q += {0xC0: 1, 0xD0: 1}.get(kind, 2)
        p = end
    events.sort(key=lambda e: e[0])
    return events


def probe_members(bundle: bytes, limit: int = 8) -> dict:
    out = {"members": [], "files_scanned": 0}
    with zipfile.ZipFile(io.BytesIO(bundle)) as z:
        mids = [n for n in z.namelist() if n.lower().endswith((".mid", ".midi", ".kar"))]
        out["files_scanned"] = len(mids)
        for name in mids[:limit]:
            try:
                ev = extract_lyrics(z.read(name))
            except Exception as e:  # noqa: BLE001 - report, don't abort the probe
                out["members"].append({"name": name, "error": str(e)})
                continue
            sample = [{"tick": t, "text": s[:40]} for t, s in ev[:12]]
            out["members"].append(
                {
                    "name": name,
                    "lyric_events": len(ev),
                    "first_tick": ev[0][0] if ev else None,
                    "last_tick": ev[-1][0] if ev else None,
                    "sample": sample,
                }
            )
    return out


def probe_kdb(raw: bytes) -> dict:
    import sqlite3
    import tempfile

    with tempfile.NamedTemporaryFile(suffix=".kdb", delete=False) as f:
        f.write(raw)
        path = f.name
    con = sqlite3.connect(path)
    try:
        tables = [
            r[0]
            for r in con.execute(
                "SELECT name FROM sqlite_master WHERE type='table' ORDER BY name"
            )
        ]
        out = {"tables": {}}
        for t in tables:
            cols = [r[1] for r in con.execute(f'PRAGMA table_info("{t}")')]
            try:
                n = con.execute(f'SELECT COUNT(*) FROM "{t}"').fetchone()[0]
            except sqlite3.Error:
                n = None
            out["tables"][t] = {"columns": cols, "rows": n}
        # one sample row from the most plausible lyric table
        for t in tables:
            if "lyric" in t.lower() or "word" in t.lower() or "line" in t.lower():
                row = con.execute(f'SELECT * FROM "{t}" LIMIT 2').fetchall()
                out["sample_table"] = t
                out["sample_rows"] = [list(map(str, r))[:8] for r in row]
                break
        return out
    finally:
        con.close()


def notice(msg: str) -> None:
    print(f"::notice title=lyric-probe::{msg}")


def main(argv: list[str]) -> int:
    bundle_path, kdb_path = argv[1], argv[2]
    with open(bundle_path, "rb") as f:
        bundle = f.read()
    with open(kdb_path, "rb") as f:
        kdb = f.read()

    mb = probe_members(bundle)
    notice(
        f"midi members scanned={mb['files_scanned']}; "
        + json.dumps(
            [
                {k: m.get(k) for k in ("name", "lyric_events", "error")}
                for m in mb["members"]
            ]
        )[:450]
    )
    with_lyrics = [m for m in mb["members"] if m.get("lyric_events")]
    if with_lyrics:
        notice("samples: " + json.dumps(with_lyrics[0]["sample"])[:700])
        if len(with_lyrics) > 1:
            notice("samples2: " + json.dumps(with_lyrics[1]["sample"])[:700])
    else:
        print("::error title=lyric-probe::no lyric events in scanned members")
        return 1

    notice("kdb header: " + repr(kdb[:16]))
    try:
        kb = probe_kdb(kdb)
        notice("kdb: " + json.dumps(kb)[:700])
    except Exception as e:  # noqa: BLE001 - diagnostics must not mask lyric results
        print(f"::warning title=lyric-probe::kdb probe failed: {type(e).__name__}: {e}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
