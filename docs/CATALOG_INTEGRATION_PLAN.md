# Catalog integration plan — index, search, caching, UI, synth

Status: approved direction (2026-12-17). Phase 1 = index format + repository +
search; Phase 2 = FluidSynth playback. This document is the design contract.

## 1. Index format v1 (Tier 1 — "slim")

Measured on a realistic 47,907-song replica corpus:

| Format | Raw | Downloaded (gzip) |
|---|---:|---:|
| fat `index.json` (pre-v1) | 15.2 MB | ~1,325 KB |
| **slim v1 + gzip (chosen)** | **2,399,020 B** | **818,213 B (measured, real catalog)** |
| irreducible title+artist text | 1.4 MB | ~400 KB |

Binary formats (MessagePack/protobuf) were rejected: gzip already eats nearly
all of JSON's syntax overhead (measured ~5% gain) at the cost of a custom
parser. Below ~400 KB needs a stronger entropy coder (zstd/lzma) which stock
Android API 28 cannot decode without shipping a native lib — not worth ~150 KB.

### Spec

`index.json` (plain, ~2.1 MB — also the human-readable form):

```json
{"v":1,"m":"bundled","importedAt":"2026-12-16T05:40:00Z",
 "b":["https://…/01_OPM.zip","…"],
 "s":[["Title","Artist",0,45123,"mid"], …]}
```

- `v` — format version (1). `m` — `"bundled"` | `"flat"` (flat: `b[i]` is the
  song file itself, member == file).
- `b` — download units (88 bundles; flat mode: one URL per asset).
- `s` — rows sorted by `title.lower()`: `[title, artist, bIdx, size, ext]`.
  `artist` is `""` when unknown (was `null` in v0).
- No `id`/`member`/`file`/`category`/`uploadedAt` per row:
  - member name reconstructs exactly: `artist + " - " + title + "." + ext`,
    or `title + "." + ext` when artist is empty (inverse of `parse_name`,
    consistent with `kpak_flat` — proven by verify's set-equality check);
  - URL reconstructs: `b[bIdx]`;
  - category derives from the bundle name (`02_International-part03.zip` →
    "International");
  - `importedAt` lives in the header; per-row copies were pure duplication.

`index.json.gz` — gzip level 9 of the exact `index.json` bytes, mtime pinned
to 0 so the sha256 is content-stable. The app downloads **this** file:
`https://github.com/ZyrusOfficial/OPENKaraoke/releases/download/catalog/index.json.gz`
(~550 KB, one `GZIPInputStream`, zero deps).

`index.meta.json` — cache-invalidation hook, fetched every launch (2 KB):

```json
{"v":1,"songs":47907,"bundles":88,"importedAt":"…","generatedAt":"…",
 "indexGz":{"bytes":553216,"sha256":"…"}}
```

App rule: fetch meta → sha256 equals cached → reuse cached index; else fetch
gz → gunzip → parse once → persist compactly (see §4).

Producers: `build_catalog_index.py` emits all three; `catalog-import.yml`
publishes them; mode `reindex` in `catalog-pack-probe.yml` rebuilds them from
the release's `catalog-layout.json` alone (no 700 MB source re-download).

## 2. Search engine (local catalog)

Research summary (Typesense, Algolia, Meilisearch, Elasticsearch internals,
fuzzy-ranking guides) — the load-bearing findings:

1. **Separate candidate retrieval from ranking**; exact > prefix > token >
   substring > fuzzy, always layered. Fuzzy must never displace an exact
   match (protects precision@1 — "the result that leads to the song").
2. **Length-scaled typo budget** (Meilisearch policy): ≤4 chars → 0 typos,
   5–8 → 1, 9+ → 2; a first-character typo costs 2. Damerau-Levenshtein
   (transposition = 1 edit) — mobile keyboards produce transpositions.
3. **Short queries are the danger zone** — strict exact/prefix under 4 chars.
4. **Field weight: title > artist.** Word-start matches beat mid-word.
5. **Bounded early-exit edit distance**; a deduplicated vocabulary makes
   brute force interactive at this corpus size (see budget below).
6. The existing `SearchRanker` (YouTube) already implements the right
   normalization (`fold`: NFD diacritic strip + lowercase + punctuation
   policy) — the local ranker **reuses `SearchRanker.fold`** so both
   corpora normalize identically.

### Candidate retrieval (corpus: 47,907 rows)

- Normalized once per row at index load (fold title, artist, bundle label).
- Pass 1 — exact/prefix: all rows whose folded title or artist starts with
  the folded query, or contains it at a word boundary. O(n) scan with
  `startsWith`/`indexOf` — measured budget: 48k × ~30-char scans ≈ 5–15 ms
  on API-28-class hardware, fine per keystroke with a 150 ms debounce.
- Pass 2 — fuzzy: **only if pass 1 yields < 5 results** (research rule:
  "expand only when exact search produces weak results"), and only for query
  tokens of length ≥ 5. Bounded DL-distance (budget from §2.2), early exit
  once the running distance exceeds the budget, per-token against a
  deduped token vocabulary (`HashMap<Token, IntArray(rowIds)>`, ~30–50k
  distinct tokens) so cost is |query tokens| × vocab, not rows × rows.

### Scoring (integer, higher = better; stable tie-break = index order)

| signal | points |
|---|---|
| title equals query (folded) | +1000 |
| artist equals query | +600 |
| title starts with query | +400 |
| any word of title starts with query | +300 |
| title contains query at word boundary | +200 |
| artist word-start / contains | +150 / +75 |
| all query tokens present (any field) | +100 |
| per extra matched token | +40 |
| fuzzy: query-token within DL distance d of a title token | +120 − 40·d (d ≥ 1) |
| title shorter than 12 chars (ties favor the canonical short title) | +5 |
| both title AND artist hit | ×1.5 multiplier (applied last) |

Ordering guarantees:
- any exact/prefix tier > any fuzzy tier (fuzzy rows sort below pass-1 rows
  regardless of points — implemented as tier = pass number, score within tier);
- stable original-order tie-break (mirrors `SearchRanker.rank`).

### Tests (the "actually leads to the song" gate)

Golden set in `LocalCatalogRankerTest`: exact title hit first; typo'd query
(`"takipsilm"` → *Takipsilim*) ranks the true song #1; short query ("ik")
prefix-matches without fuzzy noise; artist query finds the artist's song;
known false-positive traps (query that is a substring of a longer unrelated
title) asserted to rank the intended song first. Same discipline as the
existing 15 `SearchRanker.fold` tests.

## 3. Caching

### 3.1 Song/bundle cache (never re-download)

```
cacheDir/catalog/
  index/            index.json.gz + index.meta.json + parsed snapshot
  bundles/<name>.zip           (LRU by bytes, cap default 768 MB, setting)
  songs/<sha1(member)>.<ext>   (extracted once, permanent until evicted)
```

- **Bundle fetch**: if `bundles/<name>.zip` exists → reuse (its bytes were
  CRC-verified at extract time). Else download once (stream to temp → rename),
  verify size against the index row's bundle… (size is per-song; validate the
  zip opens + `testzip()` on first extract).
- **Member extraction**: extract member to `songs/<id>` on first play; all
  later plays read the extracted file — the bundle itself may then be
  evicted by the LRU (extracted songs are small: ~45 KB MIDI).
- **Invalidation**: only re-imports change content. `index.meta.json`
  sha256 gates index refresh; a changed index implies new bundle set →
  cache entries keyed by member name remain valid (re-imports are
  append/replace-by-name; stale bundles are dropped when their name
  disappears from the new index).
- Disk pressure: warn at 90 % of cap, evict least-recently-played bundles
  first (extracted songs are never evicted while referenced by history).

### 3.2 YouTube search-result cache

- Room table `search_cache(query_folded TEXT PK, payload TEXT, fetchedAt LONG,
  source TEXT /* host keys | guest keys */)`.
- Flow: query → read cache → **serve immediately if fresh (< 15 min)**;
  else serve stale and refresh in background (stale-while-revalidate) →
  update row on success. Zero-result responses are cached too (with shorter
  TTL, 5 min) so back-navigation doesn't hammer the API key pool.
- `query_folded = SearchRanker.fold(query)` so "  Takípsilim " and
  "takipsilim" share one entry.
- Manual pull-to-refresh always bypasses. Cache survives process death
  (Room), so the party's repeated queries are instant and key-quota-safe.

## 4. UI plan (host console + guest phone)

Single search bar — one entry point, two sections:

```
┌──────────────────────────────────────┐
│ 🔍 Takipsilim                  ✕    │  ← one bar (existing OutlinedTextField)
├──────────────────────────────────────┤
│ IN YOUR CATALOG (47,907 songs)       │  ← SectionLabel, local results
│ ▸ Takipsilim — Artist          [↓]   │    [↓] = cached / downloads on tap
│ ▸ Takipsilim (Live) — Artist    [↓]  │    badge states: ● cached │ ↓ queuing
│                                      │
│ FROM YOUTUBE                         │  ← ALWAYS present, bottom section
│ ▸ Takipsilim karaoke — Channel  [+]  │    (existing SongRow/Add → queue)
└──────────────────────────────────────┘
```

Rules:
1. **Local section on top**, ranked by §2. Rows are compact: title, artist,
   category chip, cache badge, tap = play (host) / request (guest). Local rows
   do **not** use the Add-to-queue button — they play directly from storage;
   YouTube rows keep the existing Add button (queue semantics unchanged).
2. **YouTube section always renders below** local results — even when local
   hits exist (per requirement: "there will always be search on youtube on
   the bottom"), loading skeleton while the (possibly cached) fetch runs.
3. **When local yields nothing**: local section shows a one-line
   "No local match — try YouTube below" (not a full empty-state dead end);
   the YouTube section becomes the primary list (existing `EmptyState` copy
   moves under it as guidance).
4. Existing states carry over: skeleton rows, error + retry, queue-full
   warning, key-less sample tracks (samples only appear when the query is
   blank, as today).
5. Browse (post-MVP): category chips derived from bundle names → filtered
   list from the same index (no new endpoint).
6. Download UX: first tap on an uncached song shows row-level progress
   (bytes), then auto-plays; failures inline-retry without losing the list.

Integration points (real files): `SongSearchPanel.kt` gains a second results
section + `LocalCatalogRanker` results; `MainActivity`/`HostPhoneScreen` own
the new `CatalogRepository` (index + cache, §3); `YouTubeApi.search` result
list becomes the bottom section's source, now read through the §3.2 cache.

## 5. Phase 2 — FluidSynth playback (decision A: in-app synth)

**Gate — soundfont format: PASSED (2026-12-17, probe mode `usb-info`)** —
the USB manifest declares `kind: "soundfont"` and both `sounds/classic.ksf`
(98.6 MB) and `sounds/basic.ksf` (32.3 MB) begin with **RIFF** (not
KARAUSB1/KPAK — they are *loose zip members*, so publishing them needs no
decryption). RIFF + the "soundfont" kind + KARA-OKAY shipping FluidSynth ⇒
SF2 (`RIFF….sfbk`); final confirmation is `fluid_synth_sfload` succeeding
in P2.1. Also found: `lyrics/lyrics.kdb` is a **SQLite** database
(magic `SQLi`) — P3 lyrics RE starts there. Videos are raw MP4 as expected.
These files are currently **not** in the `catalog` release — next step is a
runner-side publish of `sounds/*.ksf` (+ `lyrics.kdb`).

**Synth dependency (researched)**:
1. `net.volcanomobile:fluidsynth-android` — Maven Central Prefab AAR,
   links `libfluidsynth.so` at build time; used successfully by other
   projects. No NDK toolchain maintenance for us (CI needs NDK installed —
   ubuntu runners ship it). *Preferred if ABI coverage fits* (verify it
   ships arm64-v8a + armeabi-v7a; minSdk must be ≤ 28).
2. Prebuilt devkit (`jamesbiederbeck/fluidsynth-vendored-android`) —
   headers + `libfluidsynth.so` (arm64 only, API 24+, GLib-free, PCM via
   `fluid_synth_write_float` into our own AudioTrack). Fallback; arm64-only
   APK split if chosen.
3. Build from source via Cerbero — rejected (build time, dependency web).

**Pipeline**: `bundle → extract .mid (§3 cache) → fluid_player → synth →
float PCM → AudioTrack` (own audio path = no driver dependency; `oboe`
driver in the AAR also works). Controls: play/pause/seek via
`fluid_player_seek`/`get_current_tick`, tempo later. MP3/MP4/KAR keep their
existing media3 paths — synth is an additional renderer selected by `ext`.

**Licensing**: FluidSynth is LGPL-2.1 — ship as dynamic `.so` with
notice + source offer (satisfied by linking the upstream project), keep the
AAR replaceable.

## 6. Milestones

- **P1.0** index v1 + gz + meta published, reindex mode, verify updated —
  **DONE 2026-12-17**: verify PASS 15/15 on the real catalog (run 49991620149),
  `index.json.gz` = 818,213 B live on the release.
- **P1.1** `CatalogRepository` (fetch meta → gz → parse → Room snapshot) +
  `LocalCatalogRanker` + golden tests.
- **P1.2** `SongSearchPanel` two-section UI + bundle/song cache + YouTube
  search cache (§3.2).
- **P2.0** `usb-info` verdict on KSF; soundfont published to release;
  dependency choice locked (AAR vs devkit).
- **P2.1** synth MVP: native lib + AudioTrack + play/pause/seek wired into
  the existing player for `ext == mid`.
- **P3** browse-by-category, per-song instrument banks, lyrics (kdb RE).

## 7. Risks

- Reconstruction rule (member = `artist - title.ext`) is proven by verify's
  set-equality against real bundle contents — any edge case fails verify,
  never the app.
- AAR ABI/minSdk mismatch → fall back to the arm64 devkit (API 24 ≥ our 28).
- 15-min YouTube cache TTL vs quota: key pool rotation unchanged; cache
  multiplies effective quota by the repeat-query factor.
- Index parse memory (47.9k rows): parse once → persist row arrays
  (flatbuffers-free: `DataOutputStream` binary snapshot) → no repeated JSON
  heap spikes on low-end devices.
