# KARA-OKAY study — what its README reveals, and what OPENKaraoke should take from it

Requested: clone `PrinceSanguan/KARA-OKAY`, study it line by line with priority on its
**song files**, strip what we need, and check whether anything in our app is done wrong.

## 0. What the repository actually contains

Stated plainly, because it changes what "study each line" can mean:

* The clone contains **only `README.md` and `docs/` images** — no source, no build files,
  no song data. Every tag (`v1.0.0`…`v1.9.0`, `pc-*`, `usb-*`) has the same tree.
* The repo's own `.gitignore` says it: *"This repository is the public page for Kara-okay:
  the README and its images, nothing else. The app's source stays on this PC and is never
  pushed."*
* The Credits section repeats it: *"Its source code is not public."*
* The sibling repos `KINIG-OKAY` and `MOBI-OKAY` are the same pattern (README + images).
* Release assets are binaries only (APK / EXE / USB-ZIP); the asset hosts are outside this
  sandbox's egress allowlist, so unpacking a binary is not available either — and would not
  be the right move regardless.

**So there are no lines to inspect.** What follows is the next best thing, and honestly
quite good: their README is an unusually precise behavioural spec. Everything below is
extracted from it, then mapped feature-by-feature against our actual code, with the
recommendations separated into "take", "don't take", and "wrong in our app".

## 1. Priority: how KARA-OKAY handles its main song files

Everything in their product design flows from one decision: **the songs are a downloadable
catalog, not APK contents and not YouTube.**

| # | Behaviour (from their README) | Why it matters |
| --- | --- | --- |
| S1 | Songs download **inside the app** on first run: ~1.2 GB full, ~570 MB **Light** (basic sound, no long videos). No folders to create, nothing to copy. | Install → one tap → sing. The failure mode "find song files, find a soundfont, make the right folders" is what they market against. |
| S2 | **Sing before it finishes.** The first songs are playable while the rest downloads in the background; pause/resume survives; waits for the connection to come back. | Parties start before the download does. |
| S3 | **47,000+ songs, each checked**, in categories (OPM, International, Christmas, Worship, Bisaya at Ilocano, Medley, Reggae · Bossa · Bachata, Pambata at Tradisyonal…). | A curated, bounded catalog beats an infinite search box for a party. |
| S4 | **Every song has a five-digit number.** The app opens on *Select a Song*: type the number, sing. Numbers work in search, keypad, phone remote and TV; a song shows from the first digit; the keypad reads each digit back. | This is the videoke muscle memory of every Filipino party. Their entire UX is built on it. |
| S5 | **Printable songbook (PDF)** generated in the app, by category and by artist, with every number — your own songs included. | The physical artifact on the party table. |
| S6 | **Lyrics live in the song file** (MIDI/KAR). If wrong: *Controls → Fix lyrics* — edit words, shift earlier/later, or tap along per line. | No central lyrics DB to maintain; users repair their own data. |
| S7 | **Own files**: a `Kara-okay` folder (`Songs`, `Videos`, `Sounds`, `Backgrounds`) plus USB/SD — MIDI, KAR, MP3 (+`.lrc`), MP4/MKV/WebM, `.sf2`. Files **play from where they are** (no copy, no limit). | Zero marginal cost for user content. |
| S8 | **Updates never re-download the catalog**: from 1.8 only new sound/long videos/lyrics index (~650 MB) download once; removed songs remove themselves; *your* files are never touched; new songs arrive with a **New** tag on Wi-Fi. | A catalog is a living thing; deltas are the only sustainable model. |
| S9 | **Search**: number, title, artist, **a line of the lyrics**, voice; accent/apostrophe-insensitive (`nino` finds *Niño*, `dont` finds *Don't*); sort by title/singer/number/newest; A–Z bar; NEW SONGS. | Search over *their* catalog, tuned for it. |
| S10 | **Storage safety**: checks space before downloading; Light mode; downloads can move to SD/USB; updates don't keep two copies. | The Android-9-class phone problem, solved deliberately. |
| S11 | **MP3 → karaoke**: voice removed (on/off while singing), lyrics found online (LRCLIB), timed, pick from a list. | Their answer to "I want to sing this MP3". |
| S12 | **Sound banks**: FluidSynth + GeneralUser GS base + Major/Dreamsam/Classic banks; **each song loads only the instruments it plays**; loudness normalized (Major = every song same volume); user `.sf2` supported. | Memory and loudness discipline on weak devices. |
| S13 | **Music between songs** (MUSIC: own MP3/MP4s, pauses when someone sings), score, recording, key/tempo/melody-guide, 11 lyric fonts, camera backgrounds… | The stage features around the files. |

### How this differs from OPENKaraoke's model

OPENKaraoke today (verified in code):

* **Songs = YouTube videos.** `Song` wraps a videoId/title/thumbnail; search goes through
  `YouTubeApi.search` (URL/ID paste supported, API-key pool, channel preferences,
  relevance re-ranking with `title.lowercase()` scoring); playback is the host's
  `YouTubePlayerView` with layered fallbacks (API → plain iframe → noCookie → YouTube page).
* **No local files anywhere**: `grep MediaPlayer|MediaStore|File(` → nothing; `assets/` is
  empty; AudioPlayer is the mic-mix sink, not a media player.
* **No catalog, no numbers, no songbook, no lyrics data.**
* **Guests never receive media bytes** — they receive *state* (room, queue, timecodes,
  votes) over TCP and render UI; audio comes from the host's speakers. Guests only push
  mic audio up (`MicStreamer`).

That last point is the strategic insight of this study: **because our guests are remotes
and not players, hosting local files costs us almost nothing.** KARA-OKAY must ship and
synchronize *files* to every device; we would only ship a *timecode*. A local song on the
host phone could play on the host while every guest follows the same state messages they
already follow for YouTube — no new media pipeline required.

## 2. The rest of their system (secondary features worth noting)

* **Remote/guests**: QR scan joins from a browser or app; 4-digit PIN + stage code
  (`23-4821` style); **guest vs admin roles** (guests reserve and control only their own
  song); messages to the screen; *send a song from your phone* — plays once, then deleted;
  Bluetooth remote fallback (up to 4 phones); phone-as-stage; mirror-to-TV fallback.
  Their FAQ even tells users **guest Wi-Fi isolation → use a hotspot** — we already detect
  that case in `LinkDiagnostics` and say it in-app, which is better.
* **Install guidance**: step 1 of their phone install is literally *"Open this page in
  Chrome (not inside Facebook or Messenger)"*, plus Play Protect "Install anyway", plus
  SHA-256 on the release page. They built their install docs around the exact failure we
  just hit ("Check the APK").
* **No account, no ads, no trackers**; permission-by-feature (mic only for Mic score,
  camera only if enabled, files only if you turn on the folder).
* **In-app self-update** from 1.1; PC installer handles Windows SmartScreen the same way.

## 3. Feature map: take / don't take / not yet

| KARA-OKAY capability | OPENKaraoke today | Verdict |
| --- | --- | --- |
| Local song files played on the host (MIDI/KAR/MP3/video) | None — YouTube only | **TAKE (phase 1).** Host-local playback + existing state broadcast. Guests need no bytes. Biggest strategic gap: parties without internet, or when YouTube blocks a video. |
| Five-digit numbers + keypad entry | Search box only | **DROPPED — product decision (2026-12-13): song numbers are not wanted.** Search-only indexing instead; see §5 for the catalog plan. |
| Reserve list always visible across the top | Queue exists (screen/panel) | **TAKE (cheap UX).** Pin a one-line RESERVED strip on the stage view so the next singer is always in sight. |
| Accent-insensitive search (`nino` → *Niño*) | Query passed to YouTube as-is; local rank scoring lowercases/punct-strips only | **TAKE (cheap).** Fold diacritics + case in `YouTubeApi.search` and any local filtering. YouTube forgives some of it; a local catalog would not. |
| Music between songs (host MP3) | None | **TAKE with local files (phase 1b).** Same mechanism as local songs; pauses when a song starts. |
| Guest *send-a-song-once* (file upload) | Guests only pick from search results | **TAKE (phase 3).** Our TCP transport already moves mic bytes guest→host; a file push fits the same pipe. Plays once, then dropped. |
| Printable songbook PDF | None | **NOT YET** — needs a real catalog (arrives with local files). |
| Lyrics-line search, fix-lyrics, MP3→karaoke (LRCLIB) | No lyrics data at all | **NOT YET** — needs lyrics sources; revisit once local MIDI/KAR or `.lrc` files exist (their fix-lyrics model is the right one: user-repairable data, no central DB). |
| Key/tempo/melody guide | Fixed YouTube video | **NOT with YouTube playback** (video carries its own pitch/speed). Becomes possible with local audio playback (phase 2+, needs DSP — FluidSynth-class work; do not start this lightly). |
| In-app catalog download (1.2 GB, Light, resume, SD move) | N/A — no catalog | **NOT YET** — only once we have files worth shipping. Our "catalog" would be assembled by the host (their own files). |
| FluidSynth + sound banks + per-song instrument loading | N/A | **NOT YET** — only for MIDI playback; heavy native dependency (their own credits show they swap synths between versions). |
| Bluetooth remote fallback | Wi-Fi LAN + diagnostics + hotspot advice | **DON'T.** Complexity high, parties have Wi-Fi; our in-app AP-isolation diagnosis is already more proactive than their FAQ. |
| In-app self-update | Rolling `debug-latest` release + sideload | **DON'T (for now).** Self-update of a sideloaded debug build fights Play Protect; revisit if we ship a proper release channel. |
| MP3 voice-cut DSP | — | **DON'T.** Heavy DSP, mediocre results (their own README hedges it). |
| TV app / car stereos / Windows PC | Phone + TV-as-screen (mirror) | **NOT YET** — out of scope; our stage already runs on the host phone. |

## 4. "Is anything in our app done wrong?" — honest findings from this comparison

Only what this study surfaced (rounds 1–11 already fixed 29 code-level issues; see
`FUNCTION_AUDIT.md`):

1. **No end-user README.** The repo has `BUILD.md` (for builders) but nothing telling a
   singer how to install the APK — which is precisely how the user hit "Check the APK"
   with no self-service path. KARA-OKAY's install section exists because of that exact
   failure class (transfers through Facebook/Messenger corrupt APKs; their step 1 says so
   in as many words). → **Fixed this round: a root `README.md` with sideload instructions,
   corruption checks (SHA-256 against the release notes), and the uninstall-first rule
   for signature/version conflicts.**
2. **YouTube is a single point of failure with no offline escape.** Our layered fallbacks,
   key rotation and diagnostics (rounds 4–11) make it *resilient*, but a party with no
   internet, a blocked network, or a removed video still has nothing to sing. Their whole
   product answers this. → Recorded as the phase-1 recommendation above; this is the one
   structural difference that matters.
3. **Search is not accent-insensitive.** `nino` will not reliably match *Niño* in our
   query path (verified: no folding in `YouTubeApi.search`). Small, cheap, worth doing —
   it also improves every future local-catalog search. → Candidate fix, below.
4. **No song numbers.** For a Filipino videoke audience the five-digit punch-in *is* the
   product; we ship a search box. Not a bug — a product gap, and the highest-value UX
   borrow after local files.

### Small fix worth doing now: accent-folding in search

`YouTubeApi.search` should normalize the query (NFD, strip combining marks, lowercase,
collapse whitespace) before hitting the API — and the local relevance scorer already
lowercases, so folding there keeps ranking consistent. ~10 lines, testable on the JVM.

## 5. Catalog plan — indexed, on-demand hosting (user decision)

Direction chosen: **do not ship a 1.2 GB download, and do not use song numbers.**
Instead the catalog is *indexed* and fetched **one song at a time**:

```
https://<host>/catalog/index.json      ← search index: id, title, artist, category, file URL, duration
https://<host>/catalog/files/<id>.mp3  ← the media, fetched only when the host plays it
```

* **Search reads `index.json`** (a few hundred KB, cacheable) — no full catalog download,
  no numbers; title/artist/diacritic-insensitive matching (the `SearchRanker.fold` path).
* **The host fetches the file on play**, caches it, and plays it locally. Guests never
  download media — they receive state/timecodes exactly as they do for YouTube today, so
  guest data use stays ~0.
* **Where the files come from** (in order of preference):
  1. **The host's own files** (phase 1 — no server at all): local MP3/karaoke-video in
     the host app's library, same play-and-broadcast mechanism. This is the KARA-OKAY
     "Your own songs" behaviour and needs no hosting.
  2. **A server the operator controls** (phase 2): the indexed layout above.
     **Decided 2026-12-13, revised same day: GitHub itself hosts the catalog** —
     songs are assets of the [`catalog` release](https://github.com/ZyrusOfficial/OPENKaraoke/releases/tag/catalog),
     `index.json` is rebuilt by `.github/scripts/build_catalog_index.py` (Actions
     workflow `catalog-index.yml` for the one-click rebuild, `catalog-inbox.yml`
     for agent uploads via an inbox branch), and the app fetches both from
     GitHub's public, anonymous download URLs. No new accounts, no cards, no
     servers: the operator drags files onto the release page while logged into
     GitHub. Limits: 2 GB per file and GitHub's "don't use us as unlimited file
     storage" guideline — if the catalog outgrows that, the Cloudflare R2 +
     Worker implementation in [`server/`](../server/) (10 GB free, egress $0
     always, deploy guide in its README) is the drop-in upgrade: same index
     shape, same entry fields. Only content the operator has the right to host
     belongs in either — KARA-OKAY's catalog is *their* curated asset and most
     karaoke arrangements are copyrighted works; re-hosting publicly is a
     takedown/legal risk, not a technical one. The infrastructure is
     content-neutral: it serves whatever the operator legitimately has (their
     own recordings, licensed/free karaoke files, converted MIDIs they may
     redistribute).
* **Format note:** MP3/karaoke-video play with `MediaPlayer` on API 28 today. MIDI/KAR
  needs a synth (FluidSynth class of dependency) — phase 2 at the earliest; converting
  MIDIs to MP3 offline sidesteps it.
* **Extracting a reference copy of KARA-OKAY's catalog** (for study or personal use, not
  re-hosting): with the app installed, its download lives in
  `Internal storage/Kara-okay/Songs` (plus `Videos`, `Sounds`) — copy with any file
  manager; the `Kara-okay-USB-1.0.0.zip` release asset is the same idea for a USB stick.

## 6. Sources

* `PrinceSanguan/KARA-OKAY` — README (352 lines), `.gitignore`, tag trees, release list —
  cloned 2026-12-13 at `e60e370`.
* Our side: `app/src/main/kotlin/...` greps cited above (search path, absence of local
  playback, guest state-only architecture).
