"""Structural validation of an SF2 SoundFont, mirroring the app's SoundFont.parse.

Used by workflow mode=font. Emits ::notice:: annotations (the only channel the
dev sandbox can read): SHA-256, RIFF chunk walk, pdta table counts, sample
bounds. Exits non-zero when the file would not survive the app's parser or is
obviously not a General MIDI bank.

Checks (stricter than the app parser on purpose - this is the gate):
  * RIFF/sfbk magic, every LIST chunk sized exactly, walk lands on EOF
  * required pdta subchunks in spec order: phdr pbag pgen inst ibag igen shdr
    (pmod/imod are reported but not required - the app skips them)
  * phdr records 38 B each with an EOP terminal; >= 129 records (GM's 128
    melodic presets + terminal) and at least one bank-128 drum kit
  * shdr records 46 B each with an EOS terminal; every sample's [start,end)
    inside smpl, loop points inside the sample, sane sample rates
"""

from __future__ import annotations

import hashlib
import struct
import sys

PDR_ORDER = ["phdr", "pbag", "pmod", "pgen", "inst", "ibag", "imod", "igen", "shdr"]
REQUIRED_PDTA = ["phdr", "pbag", "pgen", "inst", "ibag", "igen", "shdr"]


def fail(msg: str) -> None:
    print(f"::error title=sf2-probe::{msg}")
    sys.exit(1)


def notice(msg: str) -> None:
    print(f"::notice title=sf2-probe::{msg}")


def walk(data: bytes) -> dict:
    if len(data) < 12 or data[0:4] != b"RIFF" or data[8:12] != b"sfbk":
        fail(f"not a RIFF/sfbk soundfont (head={data[:12]!r})")
    riff_size = struct.unpack_from("<I", data, 4)[0]
    if riff_size + 8 != len(data):
        fail(f"RIFF size {riff_size} + 8 != file size {len(data)}")

    pos = 12
    lists: dict[str, bytes] = {}
    while pos < len(data):
        cid = data[pos : pos + 4]
        size = struct.unpack_from("<I", data, pos + 4)[0]
        body_start = pos + 8
        body_end = body_start + size
        if body_end > len(data):
            fail(f"chunk {cid!r} overruns file at {pos}")
        if cid == b"LIST":
            form = data[body_start : body_start + 4]
            lists[form.decode("ascii", "replace")] = data[body_start + 4 : body_end]
        pos = body_end + (size & 1)  # chunks pad to even
        if pos > len(data):
            fail("chunk padding overruns file")
    if pos != len(data):
        fail(f"walk landed at {pos}, file is {len(data)}")
    for need in ("INFO", "sdta", "pdta"):
        if need not in lists:
            fail(f"missing LIST {need}")
    return lists


def subchunks(body: bytes) -> dict[str, bytes]:
    out: dict[str, bytes] = {}
    pos = 0
    while pos + 8 <= len(body):
        cid = body[pos : pos + 4].decode("ascii", "replace")
        size = struct.unpack_from("<I", body, pos + 4)[0]
        out[cid] = body[pos + 8 : pos + 8 + size]
        pos += 8 + size + (size & 1)
    return out


def check_pdta(pdta: dict[str, bytes]) -> dict:
    order = [k for k in PDR_ORDER if k in pdta]
    idx = [PDR_ORDER.index(k) for k in order]
    if idx != sorted(idx):
        fail(f"pdta subchunks out of spec order: {order}")
    for need in REQUIRED_PDTA:
        if need not in pdta:
            fail(f"missing pdta subchunk {need}")

    phdr = pdta["phdr"]
    if len(phdr) % 38:
        fail(f"phdr size {len(phdr)} not a multiple of 38")
    n_preset = len(phdr) // 38
    if n_preset < 129:
        fail(f"only {n_preset} phdr records (need >= 129: GM presets + EOP)")
    presets = []
    for i in range(n_preset):
        rec = phdr[i * 38 : (i + 1) * 38]
        name = rec[:20].split(b"\x00")[0].decode("ascii", "replace")
        program, bank = struct.unpack_from("<HH", rec, 20)
        presets.append((bank, program, name))
    if presets[-1][2] not in ("EOP", ""):
        fail(f"last phdr record is {presets[-1][2]!r}, expected EOP")
    melodic = sum(1 for b, _, _ in presets[:-1] if b == 0)
    kits = sum(1 for b, _, _ in presets[:-1] if b == 128)
    if melodic < 128:
        fail(f"only {melodic} bank-0 presets (GM needs 128)")
    if kits < 1:
        fail("no bank-128 drum kit presets")

    shdr = pdta["shdr"]
    if len(shdr) % 46:
        fail(f"shdr size {len(shdr)} not a multiple of 46")
    n_sample = len(shdr) // 46
    if n_sample < 2:
        fail("fewer than 2 shdr records (samples + EOS)")
    samples = []
    for i in range(n_sample):
        rec = shdr[i * 46 : (i + 1) * 46]
        name = rec[:20].split(b"\x00")[0].decode("ascii", "replace")
        start, end, loop_start, loop_end, rate = struct.unpack_from("<IIII I", rec, 20)[:5]
        samples.append((name, start, end, loop_start, loop_end, rate))
    if samples[-1][0] not in ("EOS", ""):
        fail(f"last shdr record is {samples[-1][0]!r}, expected EOS")
    return {"presets": presets, "samples": samples, "melodic": melodic, "kits": kits}


def check_samples(samples: list, smpl_words: int, brief: bool = False) -> None:
    for name, start, end, ls, le, rate in samples[:-1]:  # terminal EOS has zeros
        if end <= start:
            fail(f"sample {name!r} has end<=start ({start}..{end})")
        if end > smpl_words:
            fail(f"sample {name!r} ends at {end} > smpl words {smpl_words}")
        if not (4000 <= rate <= 192000):
            fail(f"sample {name!r} has implausible rate {rate}")
        # Real-world conventions the engine already handles: inclusive-end
        # loops (GeneralUser GS: loopEnd = end + 1 -> clamped) and empty
        # loops on one-shot drums (loopStart == loopEnd -> engine plays the
        # sample as a one-shot).
        if le == end + 1:
            if not brief:
                notice(f"sample {name!r} loopEnd=end+1 (inclusive-end convention; engine clamps)")
            le = end
        if ls == le and not brief:
            notice(f"sample {name!r} empty loop at {ls} (engine plays one-shot)")
        if not (start <= ls <= le <= end):
            fail(f"sample {name!r} loop {ls}..{le} outside {start}..{end}")


def main(argv: list[str]) -> int:
    args = [a for a in argv[1:] if a != "--brief"]
    brief = "--brief" in argv[1:]
    path = args[0]
    expect_sha = args[1] if len(args) > 1 else None
    data = open(path, "rb").read()
    sha = hashlib.sha256(data).hexdigest()
    notice(f"{path.split('/')[-1]} size={len(data)} sha256={sha}")
    if expect_sha and sha != expect_sha:
        fail(f"sha256 {sha} != expected {expect_sha}")

    lists = walk(data)
    info = subchunks(lists["INFO"])
    if "ifil" not in info:
        fail("INFO list has no ifil (SoundFont version)")
    version = struct.unpack_from("<HH", info["ifil"], 0)
    sdta = subchunks(lists["sdta"])
    if "smpl" not in sdta:
        fail("sdta has no smpl")
    smpl_words = len(sdta["smpl"]) // 2

    pdta = subchunks(lists["pdta"])
    seen_order = [k for k in PDR_ORDER if k in pdta]
    res = check_pdta(pdta)
    check_samples(res["samples"], smpl_words, brief=brief)

    notice(
        f"OK sf2 v{version[0]}.{version[1]:02d} presets={len(res['presets']) - 1} "
        f"(bank0={res['melodic']}, bank128 kits={res['kits']}) "
        f"samples={len(res['samples']) - 1} smpl={smpl_words} words "
        f"pdta={','.join(seen_order)}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
