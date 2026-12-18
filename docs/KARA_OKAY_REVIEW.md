# KARA-OKAY study & feature evaluation

*Status: complete — evaluation done, chosen features implemented and verified (2026-12-13).*

KARA-OKAY ([PrinceSanguan/KARA-OKAY](https://github.com/PrinceSanguan/KARA-OKAY)) is the
reference Filipino videoke app: 47,000+ songs with lyrics, song numbers, a keypad,
colour-wiping lyrics, USB/import support, and a phone-to-TV remote model. This document
records what OPENKaraoke took from it, what it deliberately did not take, and why — the
decision record behind the integration work on this branch.

## 1. What the study found (library first, per the original brief)

| KARA-OKAY asset | Finding | OPENKaraoke status |
| --- | --- | --- |
| Song library (47,907 songs, 88 bundles) | Importable as-is; zips per category, `Artist - Title` members inside | **Adopted** — imported to the public `catalog` release, indexed (Task 10 PASS), fetched by the app |
| Soundfonts (`basic.ksf`, `classic.ksf`) | Real RIFF SF2 but **KARA-container wrapped** (ChaCha20, `KARA` magic + nonce/plen header). **Provenance resolved:** the decrypted `basic.ksf` is **GeneralUser GS 2.0.3** by S. Christian Collins — 32,319,396 bytes, the exact size of the canonical `GeneralUser-GS.sf2` (SHA-256 `9575028c…688cfe`, verified by workflow mode `font`) | **Adopted** — the bank ships under the *GeneralUser GS License v2.0* ("feel free to use it in your software projects"); the APK **bundles** it — CI downloads the file from our `catalog` release (which the `font` mode republishes from a hash-pinned mirror together with `GeneralUser-GS.LICENSE.txt`), verifies the SHA-256, and drops it into `app/src/main/assets/` before assembling, so first launch works offline; the in-app download remains only as a fallback for builds assembled without the asset (licence text also kept in `third_party/`). The synth already routes channel 10 to bank 128, so the GS drum kits resolve. Known gap: our engine does not implement SF2.01 modulators/lowpass, so the bank plays brighter than FluidSynth renders it — the author's "SoftSynth" build exists for exactly this case and is the A/B candidate for a device test |
| `lyrics.kdb` | SQLite; valid header, schema query needs more work (`SQL logic error` on first pass) | Published to `catalog` release; **deferred** — see §3 |
| Lyrics inside the MIDI files | Every one of 590 scanned members carries lyric metas (300–600 events), line breaks as standalone `\r`, syllables with trailing spaces, `\r` often shares its tick with the next syllable | **Adopted** — this became the colour-wiping lyrics feature (§2) |
| Song numbers + keypad + printable songbook | Core KARA-OKAY UX | **Rejected** — review §3/§5 standing decision: search-only indexing, no song numbers |
| FluidSynth + native `.so` ports | Works, but native ABI surface + API-28 risk | **Rejected** — pure-Kotlin synth shipped instead (plan §5), usb-info gate passed |
| Own files (MP3/MP4/MKV/WebM video karaoke) | Needs a video decoder + storage permissions + picker | **Deferred** — see §3 |
| Melody guide, score/cheer, video recording, playlists, A–Z bar, Light mode | Polish / large features | Not evaluated further this round — see §3 |

## 2. What was implemented this round (chosen: highest value, lowest risk, CI-verifiable)

### 2.1 Colour-wiping lyrics on the stage — *the karaoke feature*

Data already ships inside every catalog song; nothing new to download.

- `MidiSequence` now collects lyric metas: `0x05` always, `0x01` from tick 1 on
  (tick 0 is the sequence name), NUL-stripped, blanks dropped, stable tick sort.
- `synth/Lyrics.kt`: CR/LF/backslash break lines (slash and pipe stay in the text —
  they occur in real lyrics like "and/or"); a pure `LyricsTimeline` renders three
  spans per line — **white** (sung) → **yellow** (actively singing) → **grey**
  (pending) — with an 800 ms cap on the last syllable so instrumental gaps cannot
  leave it yellow.
- `LocalCatalogPlayer` exposes `lyrics` + `positionMs` StateFlows (10 Hz ticker).
- `TvScreen.LyricsStage` replaces the title card for catalog songs: big current line,
  dim previous/next lines, title and artist kept, all driven by the playback clock
  (no animation state → no drift).
- `.kar` and `.midi` members now play alongside `.mid` (same SMF parser).

**Verified:** `LyricsTest` (9 goldens, python-verified before push), `MidiSequenceTest.
extractsLyricEvents`, full CI green (run `50034617687`).

### 2.2 Guest message to the stage — *KARA-OKAY's message-to-screen*

- `ClientToHost.ShowMessage(guestId, text)` → host posts `RoomState.stageMessage`
  and schedules an 8 s clear; `stageMessageAtMs` is strictly monotonic so two sends
  in the same millisecond cannot be confused (the stale-clear rule: an old timer can
  never blank a newer message).
- Stage: Layer-5 pill banner, top-centre, fades with the state.
- Guest: Room-tab composer (140-char cap, Send).
- Protocol tests pin the wire format (length-prefixed frames, fully-qualified sealed
  serial names) and legacy-payload decoding (old messages without the new fields).

**Verified:** `RoomManagerTest` (5), `NetworkProtocolTest` (5), full CI green
(run `50037591315`).

### 2.3 Infrastructure earned along the way

- `lyricprobe` workflow mode + `.github/scripts/lyric_probe.py` — scans catalog MIDI
  members for lyric events and dumps the kdb schema (annotations are the only channel
  the sandbox can read).
- JUnit failure messages now surface as check-run annotations (`build-apk.yml`) — this
  is what unblocked every subsequent test diagnosis.

## 3. Evaluated and deferred (with reasons)

| Feature | Why deferred |
| --- | --- |
| **Lyrics search ("type a line you remember")** | Needs lyrics in `index.json` or a shipped kdb; index schema change + re-import + app search changes. kdb schema probe still fails (`SQL logic error`). Do as its own task with the probe fixed first. |
| **Own MP3/video files** | Requires a decoder (MediaCodec/MediaPlayer path), runtime storage permissions (API 28 `READ_EXTERNAL_STORAGE`, 33+ `READ_MEDIA_AUDIO`), a file picker, and integration with the failure ladder. Cannot be device-tested from the sandbox — too risky to ship blind. |
| **Soundfont selection (Basic vs Classic)** | Both fonts are published; the missing piece is a settings surface + reload path mid-song. Medium risk without device testing; lyrics/message round had higher value. |
| **Playlists / favourites** | Needs persistence (Room DB not present) + UI surface. |
| **Melody guide, score/cheer, video recording, backgrounds** | Data or surface not available in the imported library; large scope. |
| **Song numbers / keypad** | Rejected by the standing review §3/§5 decision (search-only). |

## 4. Already covered (no work needed)

- **Queue / reserve list** — `RoomManager` queue with promote-on-end already exists;
  the status strip already surfaces Up Next (`showStatus`).
- **Phone as remote, TV as stage** — `TvPresentation` + host/guest room already model
  this; lyrics and messages ride the same path.
- **One search box** — unified local + YouTube search with YouTube always at the bottom
  (Phase 1 e / Task 12 e).
- **Mic mixing, echo gate, volume** — existing host audio path.

## 5. Verification summary (every feature, via CI)

| Gate | Result |
| --- | --- |
| Unit tests (35 files, 295 tests) | green — `50216086584` |
| Android Lint (minSdk 28) | 0 errors |
| APK Android-9 compatibility audit | pass |
| APK published | `debug-latest` release, `app-debug.apk` |
| Catalog verify workflow | 15/15 PASS (88 bundles / 47,907 members) |
| Assets published | `basic.ksf` 32,319,396 B / `classic.ksf` 98,574,116 B / `lyrics.kdb` 27,594,752 B (decrypted, magic-gated) |

## 6. Follow-ups (next time the app is in front of a human)

1. Sing along to a catalog song on a device: confirm wipe timing feels right at
   10 Hz polling and the banner is legible across a room.
2. Fix the kdb schema probe (`SQL logic error`), then decide lyrics-search indexing.
3. Own-file playback and soundfont selection, in that order, each behind its own
   CI round before shipping.
