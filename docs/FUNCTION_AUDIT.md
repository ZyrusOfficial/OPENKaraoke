# Function-by-function audit

Every declared function in `app/src/main/kotlin` — **357 declarations across 40 files** — with a
verdict on whether it achieves its goal. This is not a style review; each entry answers one
question: *if this runs, does the app do what the line above it claims?*

Verdict key: **OK** (does its job), **OK\*** (does its job, but the design around it is
weaker than it looks), **GAP** (cannot achieve its stated goal as written), **DEAD** (never
called).

Regenerate the inventory with:

```bash
grep -rn "fun " app/src/main/kotlin --include=*.kt | wc -l
```

---

## MainActivity.kt — 33 declarations

The highest-risk file in the repo: 1,860 lines of Activity that owns Android lifecycle,
Compose state, sockets, audio and file permissions. Everything below is judged in that light.

| Function | Verdict | Critique |
| --- | --- | --- |
| `onCreate` | OK\* | Correct ordering (edge-to-edge before `setContent`, `pinStore` before first composition). **Weak point:** ~300 lines of `LaunchedEffect`s inside `setContent` — five of them keyed on values that change per recomposition of unrelated state. It works, but the screen is one bad key away from an effect loop. |
| `startHostMode` | OK | Binds synchronously now (the race where the QR advertised 8080 while the socket was on 8081 is fixed and commented). Sets room state *after* binding, which is the correct order. |
| `stopHostMode` | OK | Stops discovery before the server, so a beacon cannot advertise a dead port. |
| `applyOrientationForTvOutput` | OK\* | Forcing `SENSOR_LANDSCAPE` is right for a mirrored stage, but `requestedOrientation` on an Activity recreates it on some OEMs, which would tear down the YouTube WebView mid-song. It has not been observed, but nothing prevents it. |
| `applyImmersiveMode` | OK | Correctly re-applied in `onWindowFocusChanged`, which is the only reliable place. |
| `handleHostClientMessage` | OK\* | **The authority model is right** and now covers three distinct powers: transport (master), removal (master, additionally guarded), everything else (any joined guest). **Risk:** 260-line `when` in one function; every new message grows it. It is a candidate for one handler class per message kind. |
| `broadcastState` | OK | Sends the whole `RoomState` on every mutation — simple and correct, at the cost of bandwidth (a full JSON per tap). At 8 guests this is fine; at 40 it would not be. |
| `setupExternalDisplays` | OK\* | Works for the Presentation path. Untestable without hardware, so it is the least-verified code in the app. |
| `teardownExternalDisplays` | OK | Unregisters the listener before dismissing, which avoids a callback into a dead presentation. |
| `showTvPresentation` | OK\* | Installs all four ViewTree owners on the window root — the comment explains why (black screen otherwise). Depends on `Presentation` behaviour that differs per OEM. |
| `syncPresentationVisibility` | OK | Dismisses when the console dialog takes focus, which is what Android requires. |
| `dismissTvPresentation` | OK | Idempotent. |
| `handleUnplayableSong` | OK | Walks the fallback ladder then marks failed; honours the "never auto-skip" rule. |
| `registerFailure` | OK | Counts consecutive failures; pauses automatic advance at the cap. |
| `registerSuccess` | OK | Clears both counters. Trivially correct, and directly testable — untested. |
| `performHostSearch` | OK | Straightforward; does not set `searchRouteNote` (host-side note is unnecessary). |
| `launchQrScanner` | OK | Options are sane (no beep, unlocked orientation). |
| `connectAsGuest` | OK\* | Diagnostics before dialling is a real improvement. **Risk:** it constructs `GuestClient` with five lambdas that capture Activity state; the `onServerMessage` lambda is ~120 lines and mixes UI state, protocol handling and side effects. |
| `disconnectGuest` | OK | Clears master flags — the important part, since a stale `hasMasterControl` would show transport buttons that silently do nothing. |
| `confirmKick` | OK | Two-step removal. Correct for a dark room and an irreversible action. |
| `sendKick` | OK | Sends target *guest id*; the host resolves the socket. Correct. |
| `revokeMasterControl` | OK | Early-returns when there is nothing to revoke, so it is safe to call from any path. |
| `roomTokenFingerprint` | OK | SHA-256 first 4 bytes; the only part of the token that is broadcast. |
| `joinNearbyRoom` | OK | Stops listening before connecting, so it does not hold the discovery socket while joining. |
| `performGuestSearch` | OK | New: routes through `MasterSearchPolicy`, with a local-failure fallback to the host. The fallback is the subtle part and it is right. |
| `hostSearch` | OK | Small, single-purpose. |
| `toggleGuestMic` | OK | Refuses to open the mic while the host has muted the room. |
| `enableMicStreaming` | OK | Requests permission, opens the source, starts capture. The double-tap race is closed: `MicStreamer.start` now takes a lock and sets a `starting` flag before the first `AudioRecord` open (the old `isActive` guard could not see an in-flight start, and two opens on the same device sound exactly like broken echo cancellation). A rejected concurrent call no longer overwrites `micError`. |
| `hasHeadphonesOrBluetooth` | OK | Now asks `getDevices(GET_DEVICES_OUTPUTS)` first, which sees USB-C, dongle, BLE and hearing-aid outputs that the deprecated `isWiredHeadsetOn` never reports, and only then falls back to the deprecated flags. The result still only drives a warning, never a block — "unknown" is a legitimate answer and a false "you need headphones" is worse than the echo it prevents. |
| `disableMicStreaming` | OK | Stops capture and releases effects; `notifyHost` distinguishes "user left" from "socket died". |
| `clearSearchState` | OK | Resets request id too, so a late `SearchResults` for an old query is ignored. |
| `parseHostAddress` (companion) | OK | Delegates to the tested parser. |
| `parseRoomToken` (companion) | OK | Delegates. |
| `PinEditorDialog` | OK | Warns on weak codes, never rejects. Correct policy. |

---

## audio/ — 43 declarations

The layers are right (AEC → suppressor → gate → jitter buffer) and every rule has a
regression test. The weak points are all about *knowing* whether it works in a real room.

| Function | Verdict | Critique |
| --- | --- | --- |
| `AudioPlaybackService.onCreate/onStart/onDestroy` | OK | Foreground service so capture survives a screen-off; correct channel. |
| `acquireLocks` | OK | Wake + Wi-Fi locks are exactly right for "phone in a pocket, mic live". |
| `releaseLocks` | OK | Null-safe, idempotent. |
| `createNotificationChannel` | OK | Guarded by SDK version. |
| `AudioPlayer.start` | OK | Creates one `AudioTrack` per sample rate, so a 44.1 k guest and a 48 k guest both work. |
| `AudioPlayer.offerGuestFrame` | OK | Runs gate + jitter enqueue; never blocks the network thread. |
| `reportHostLevel` | OK | The clever bit: the host models the room level from its own playback volume instead of measuring a speaker it cannot hear. |
| `muteGuestPath` | OK | Room-wide panic button; guest toggles are preserved so unmuting restores intent. |
| `nearestRate` | OK | Picks a supported rate rather than failing. |
| `enqueue` | OK | Bounded ring buffer; drops oldest, which is the correct trade for live voice. |
| `render` | OK\* | The render loop is correct, but a slow `write()` on a stalled `AudioTrack` blocks it; there is no watchdog. |
| `createTrack` | OK | Explicit `AudioFormat` and buffer sizing. |
| `setVolume` | OK | Applies to host path only, leaving guest mic gain independent. |
| `stop` | OK | Releases tracks and joins the thread. |
| `audioManagerModeForCapture` | **DEAD** | Declared private and never called. Superseded by the capture-side mode switch in `MicStreamer`. Delete. |
| `droppedFrames()` | **DEAD** | Never read. It was meant for diagnostics and the diagnostics never came. Either surface it or delete it. |
| `EchoSuppressor.shouldTransmit` | OK | Per-frame decision with hysteresis; tested. |
| `reset` / `push` / `median` | OK | Median-of-window floor estimate; bounded memory. |
| `MicEchoGate.shouldPass` | OK\* | The rewritten gate is good and heavily tested. **Honest limit:** it is tuned for a phone speaker at 0.75 peak; a TV at high volume produces a bleed ratio the learner can reach but the constants assume. It is a heuristic that needs one real party to validate. |
| `close` / `reset` / `settle` | OK | State machine is explicit and tested for the cold-start latch bug. |
| `learnBleed` | OK\* | The 0.02/0.002 dual rate is a clever fix for a sustained note being learned as bleed — but it is a magic constant pair with no principled derivation. |
| `isStable` | OK | Prevents learning during the ramp-up. |
| `rms` / `db` | OK | Pure math, tested indirectly. |

---

## network/ — 81 declarations

The strongest file group in the repo: every rule is pure logic with tests, and the socket
code is a thin shell around it.

| Function | Verdict | Critique |
| --- | --- | --- |
| `NetworkProtocol.encodeFrame/AudioFrame` | OK | Negative length for audio is the right trick; 4-byte header, no base64. |
| `decodeHostPayload/decodeClientPayload` | OK\* | Throws on malformed input; every caller wraps in `runCatching`. That is safe but means a malformed frame is *silently* dropped — acceptable for a LAN, worth knowing. |
| `readPacket` | OK | Guards `MAX_FRAME_BYTES` and `MAX_AUDIO_BYTES` before allocating. This is the only line of defence against a malicious length prefix and it is correct. |
| `writeFrame` / `writeLength` | OK | Flush per frame; correct for a low-latency stream. |
| `EdgeTransport.writeLoop` | OK | Single writer, control-before-audio, conflating audio queue. This is the fix for the interleaved-frame stutter and it is right. |
| `selectNext` | OK\* | Polls every 2 ms instead of a real `select`. Documented and justified (avoids an experimental API for two channels), but it is a 500 Hz wake-up while idle. Cheap, not free. |
| `send` | OK | Never blocks the caller (main thread safe); drops a stale control frame when full, which is the right choice for room-state broadcasts. |
| `sendAudio` | OK | Conflates; counts drops. |
| `keepAlive` / `close` / `write` / `shutdown` | OK | `shutdown` is idempotent and closes channels before the socket. |
| `markInbound` | OK | Feeds the staleness check. |
| `HostServer.bindServerSocket` | OK | Probes 8080–8090, records the bound port and the first error. Fixes N1. |
| `HostServer.start` | OK | Binds synchronously before returning — the fix for the advertise-wrong-port race. |
| `configure` | OK | `tcpNoDelay`, `keepAlive`, `soTimeout`. All three are load-bearing. |
| `attach` | OK | Registers client, supersedes a previous socket for the same endpoint. |
| `readLoop` | OK | Handles `SocketTimeoutException` separately from a real drop — the distinction that prevents a healthy idle guest from being culled. |
| `removeClient` | OK | Sends `Removed` **then** closes, so the guest learns why. |
| `sendToClient` / `broadcast` | OK | Encode once, send per socket on the broadcast path. |
| `disconnect` | OK | Clears master and RTT for that socket; unbinds. |
| `onSocketGone` | OK | Same bookkeeping on the passive path. |
| `recordRtt` / `rttMs` | **DEAD** | Both unused: the host never measures or displays another guest's latency. Wire it or delete it. |
| `stop` | OK | Cancels jobs, closes sockets, clears master. Order is safe. |
| `getHostIpAddress` | OK\* | Interface priority (wlan → ap → eth) is right for a hotspot. **Remaining GAP, accepted:** it can still pick a `wlan0` that is associated but has no route when a hotspot is also up. Fixing it properly means a reachability probe per interface, which would cost seconds on every room start; the QR/address is shown to the user and a wrong one is visible immediately, so the trade is deliberate. |
| `GuestClient.connect` / `connectLoop` | OK | Loop exits on `shouldReconnect` **and** on `leaveForGood`, which is the new removal-safe path. |
| `tryConnect` | OK | Join carries the protocol version; ping loop starts only after a successful join. |
| `readLoop` | OK | Pong is handled before the callback, so RTT never reaches the UI thread. |
| `startPinging` | OK | 4 s cadence gives a number within a second of joining. |
| `leaveForGood` | OK | Cancels the connect job **and** clears the flag before closing, so the loop cannot restart. This is the function that makes kicking stick. |
| `disconnect` | OK | Sends `Leave`, then closes. |
| `stopReconnecting` | **DEAD** | Added this round but the `Removed` path uses `leaveForGood` instead. Delete or use. |
| `closeQuietly` | OK | Cancels ping, closes transport and socket, null-safe. |
| `SessionRegistry.*` | OK | The identity model: socket is the identity, `guestId` is a claim proved once. `clientIdForGuest` is the new reverse lookup for kicking. Correct and tested. |
| `RoomDiscovery.*` | OK | The beacon is right and the format is tested. `startListening` still gives up when UDP 8087 is taken, but it now records `listenError` and the lobby's empty state says "Room scanning is unavailable — UDP 8087 is in use, scan the QR code instead" rather than claiming to scan forever. |
| `DiscoveryPacket.*` | OK | Strict total parser; separator sanitised; no secret on the wire. |
| `LinkDiagnostics.*` | OK\* | Excellent advice copy. **Honest limit:** a /24 comparison is an assumption — a /16 home network (some ISPs) makes two genuinely-reachable phones look like a mismatch. It warns rather than blocks, so the cost is a misleading message, not a broken feature. |
| `ReconnectPolicy.*` | OK | Jittered, capped, tested incl. absurd attempt numbers. |
| `HostAddress.*` | OK | Refuses to guess; rejects a malformed port instead of substituting 8080. |

---

## security/ — 31 declarations

Correct crypto, correct throttling, and — importantly — the docs state the threat model
instead of implying more than it delivers.

| Function | Verdict | Critique |
| --- | --- | --- |
| `PinVault.create` | OK | PBKDF2-HMAC-SHA256, 120k iterations, 16-byte salt per PIN. |
| `verify` | OK | Constant-time compare. |
| `needsUpgrade` | OK | Iteration count stored in the record, so the work factor can rise without invalidating PINs. |
| `isValidShape` / `validate` | OK | Length + digits only; throws a typed exception. |
| `isTooObvious` | OK | Warns, never rejects — correct product call. |
| `encode` / `decode` | OK | Hand-rolled `iterations:salt:hash`; `decode` is total (returns null on junk) and tested against nine malformed inputs. |
| `toHex` / `hexToBytes` | OK | `hexToBytes` rejects odd length and non-hex rather than throwing. |
| `PinThrottle.canAttempt` | OK | Global lockout checked before per-client. |
| `PinThrottle.recordResult` | OK | Exponential cooldown after 3 free misses, 60 s global lockout after 8. Tested. |
| `forget` / `reset` | OK | Called on disconnect / PIN change. |
| `PinStore.hasPin` / `needsOnboarding` / `setPin` / `clearPin` / `skipSetup` | OK | Thin glue over the two pure classes; nothing to get wrong. |
| `PinStore.attempt` | OK | Malformed guesses count as failures, which closes the "guess 1 costs nothing" hole. |
| `PinStore.forgetClient` | OK | Called from the disconnect callback. |
| `MasterControl.grant` | OK | Bound to socket + guest id, replaces any previous holder. |
| `isHolder` / `checkTransport` | OK | Socket-verified; the refusal copy names the current holder, which is the difference between "dead button" and "ask Alice". |
| `onClientGone` / `release` / `revoke` | OK | All three paths tested; `current()` self-expires so no sweeper thread is needed. |
| `MasterSearchPolicy.route` | OK | Four cases, one fallback, tested. |
| `isDirectReference` | OK | 11-char id / youtu.be / youtube.com; tested against 10/12-char near-misses. |
| `describe` / `localKeyCount` | OK | The quirk is visible on screen, which is the point. |

---

## room/RoomManager.kt — 25 declarations

| Function | Verdict | Critique |
| --- | --- | --- |
| Every mutator (`addSong`, `skipOrNext`, `setVolume`, …) | OK | `synchronized(lock)` + `MutableStateFlow` is the right pattern: one writer, snapshot readers. |
| `updateState` (private inline) | OK | Stamps `updatedAt` in one place, so no mutator can forget. |
| `skipOrNext` | OK | Correctly refuses to invent a song, and now records *why* it advanced: `lastAdvance` is `ADVANCE_SKIPPED` for a human Skip and `ADVANCE_SONG_ENDED` for a video that ran out. `MainActivity.noteAdvance` logs it, so "why did that song stop?" is answerable. |
| `removeSong` / `moveSong` | OK | Reindexes positions after every edit, so positions never drift. |
| `moveSongUp` | OK | Clamps at 0. |
| `joinGuest` vs `reconnectGuest` | OK\* | Two functions that both insert a guest; `joinGuest` is only reachable via the legacy path. Slight duplication, no bug. |
| `leaveGuest` / `disconnectClient` | OK | Both clear `masterGuestId` if it names the departing guest — the ghost-badge fix. |
| `setMasterGuest` | OK | Resolves against the live guest list, so a stale id cannot leave a badge. |
| `setGuestMicMuted` | OK | Room mute also clears each guest's own flag, so unmuting does not resurrect all mics at once. |
| `markCurrentSongFailed` | OK | Stops playback instead of showing a frozen player. |
| `reset` | OK | Preserves host identity and token, clears the master. |
| `guestNameFor` | OK\* | Returns the *display name*, and the `NextRequest` authority check compares names, not ids. Two guests called "Alex" break it. Should compare ids. |

---

## ui/ — 114 declarations

Judged on: does it render the state honestly, and can a user in a dark room hit it?

| Group | Verdict | Critique |
| --- | --- | --- |
| `Common.kt` (9) | OK | The shared primitives earn their place: `StatusPill` always pairs colour with a word, `PrimaryAction` enforces 52 dp, `ListSkeleton` replaces spinners, `ErrorState` always offers a retry. `MonoValue` was **DEAD** (`DetailRow(mono = true)` replaced it) and is deleted. |
| `HostPhoneScreen` + `HostPanels` (16) | OK | Music-first ordering is a genuine improvement. The nine-toggle `RoomSettingsPanel` is now four grouped panels — `StageOutputSettings`, `PictureSettings`, `GuestAudioSettings`, `MasterControlSettings` — split by *what the setting changes* rather than by row count, so the guest-mic row can depend on guests existing without dragging the TV rows into that condition. |
| `GuestPhoneScreen` (16) | OK | Adaptive bottom bar/rail is correct per the size-class guidance. `RoomTab` is now a 100-line layout over four extracted panels (`NowPlayingCard`, `GuestRoomControls`, `MembersList`, plus `MasterKeyPreference`, `QueueRow`, `InvitePanel`, `ConnectionPanel`), each answering one question. |
| `LobbyScreen` (11) | OK | Mode switch is a proper `selectableGroup` (radio semantics for TalkBack). Key dialog shows masked keys with per-key reveal. |
| `PinScreens` (3) | OK | Onboarding asks for the PIN twice and says what it is for *before* asking. Master sheet ticks its own lockout countdown instead of showing a frozen "wait 60s". |
| `Theme` / `Shapes` / `WindowSize` (9) | OK\* | `gridSlot`, `listColumns`, `clampDimension` and `useSystemDark` were **DEAD** and are deleted. **`contentMaxWidth` and `useRail` are live** — the original dead sweep missed them; see the correction in the summary. The remaining OK\* stands: the "adaptive grid" that `gridSlot` implied never existed, and `SongList` is a single `LazyColumn` at every width because nothing needs columns yet. |
| `TvScreen` / `LocalStageScreen` / `StageGeometry` (15) | OK | The 16:9 letterbox math is pure and tested. The corner QR is deliberately non-interactive. |
| `YouTubePlayerView` (10) | OK\* | The escalation ladder (API → iframe → alternate video) is the most important resilience code in the app and it is right. **The one GAP that is not fixed, and cannot be**: it is a 570-line composable wrapping a WebView with JS callbacks — untestable without a device, and the code most likely to be broken by a YouTube change. The *decision* half of the ladder was extracted into the pure, tested `YouTubeApi.keepPlayable`; the WebView half needs hardware. |
| `SongSearchPanel` (3) | OK | Now reports where the search ran (`helperNote`) — the master-key quirk is visible rather than mysterious. |
| `QrCode` / `RemoteThumbnail` (5) | OK | Thumbnail cache is a small LRU; `generateQrBitmap` handles a too-long payload by showing an error rather than crashing. |

---

## youtube/ — 30 declarations

| Function | Verdict | Critique |
| --- | --- | --- |
| `YouTubeApi.search` | OK | Appends "karaoke" unless present, re-ranks with the raw query, short-circuits direct ids. |
| `executeWithKeyRotation` | OK | Walks the pool in least-recently-failed order, parks quota/invalid keys, and throws the last error rather than returning an empty list — a silent empty list would read as "no karaoke for that song", which is a worse lie. |
| `findFallbacks` | OK | Dedupes by id **and** normalised title, so three uploads of the same arrangement do not fill the ladder. |
| `isEmbeddable` | **DEAD** | Written to pre-check `status.embeddable` and never wired in. The player discovers unembeddable videos by failing, which wastes a fallback attempt per song. Wiring this in is the single highest-value fix in the file. |
| `parseSearchResponse` | OK | Total over malformed JSON items. |
| `normaliseTitle` / `videoUrl` / `embedUrl` | **DEAD** (`videoUrl`, `embedUrl`) | Both unused; the WebView builds its own URLs. |
| `extractVideoId` | OK | Handles youtu.be, watch?v=, embed, shorts, and a bare 11-char id. |
| `decodeHtmlEntities` | OK\* | Hand-rolled entity table. Covers the common ones; `&#39;` and named entities outside the table would leak through as literal text in a title. |
| `toSong` | OK | Maps `YouTubeVideo` → `Song`, carrying `addedBy`. |
| `SearchRanker.rank` / `score` / `normalise` | OK | Weighted, explainable, tested. The one questionable weight is `+4` for a preferred channel being equal to an exact title phrase — a bad upload from a good channel can outrank the right song. |
| `ApiKeyPool.ordered` | OK | Healthy before paused, least-recently-failed first, oldest-used tiebreak. |
| `markFailed` / `markHealthy` / `markUsed` | OK | Quota parked ~6 h, invalid parked 24 h. |
| `label` / `fingerprint` / `statuses` | OK\* | Masking is right. `statuses()` is called by `YouTubeApi.keyStatuses`, which is **DEAD** — the settings screen lists keys but never shows their quota state. The information exists and is thrown away. |

---

## Summary

- **357 declarations.**
- **19 candidates flagged dead by an automated sweep — 3 of them were wrong.** `contentMaxWidth`
  (4 call sites), `useRail` (2) and `String.fallbackHost` (3) are all live; the sweep's
  `\bname\b` count missed extension-function call sites and property reads in `Modifier`
  chains. **Corrected: 16 are actually dead**, and five of those were load-bearing gaps rather
  than tidy-up (below).
- **Three dead functions are load-bearing gaps**, not tidy-up:
  `isEmbeddable` (wasted fallback per song), `keyStatuses` (settings cannot show quota),
  `recordRtt` (per-guest latency is measured and discarded).
- **Two real correctness risks found while writing this**:
  `RoomManager`'s next-request authority compares *display names* (breaks with two Alexes),
  and `AudioPlayer.render` has no watchdog against a stalled `AudioTrack`.
- **The honest structural weakness** is `MainActivity`: 1,860 lines holding lifecycle,
  protocol handling and UI state. Every other layer was made testable; this one was not,
  and it is where the remaining bugs will live.

---

## Round 10 — what the audit found, and what was done about it

Every finding above was treated as a bug to fix, not a paragraph to write. Status, in the
order the findings appear:

| Finding | Fix |
| --- | --- |
| 16 dead declarations | Deleted, after manually confirming each one (see the correction above — three of the original 19 were live). |
| Next-request authority compared display names | `Song.requesterId` + `RoomManager.isCurrentSongRequester`. Ids only; a legacy song with no id is honoured only when its name matches exactly one guest. 8 new tests. |
| No watchdog on the audio render loop | Non-blocking writes + frame deadline; a wedged track is released and rebuilt. `resets=` now appears in host diagnostics. |
| `isEmbeddable` measured then discarded | `findFallbacks` pre-filters through it, so the TV is no longer handed videos known to be blocked. |
| `keyStatuses` measured then discarded | The keys dialog shows ready / out of quota / rejected per key. |
| `recordRtt` measured then discarded | Deleted — the guest-facing RTT already came from the link probe, so the map was a second, unused measurement. |
| "Skip" and "song ended" indistinguishable | `RoomState.lastAdvance`, logged by `noteAdvance`. |
| Mic start race | `MicStreamer.start` is now atomic; a rejected concurrent call no longer overwrites `micError`. |
| `hasHeadphonesOrBluetooth` presented a heuristic as a fact | Asks the framework's output device list first (sees USB-C, BLE, hearing aids), deprecated flags only as a fallback. |
| Discovery failure was silent | `RoomDiscovery.listenError` surfaces in the lobby's empty state. |
| Two 170–360-line composables | Split into 4 and 7 panels respectively. |

**Still open, deliberately:** `getHostIpAddress`'s interface-priority heuristic (a route probe
costs seconds per room start) and `YouTubePlayerView`'s untestable WebView half (needs a
device). Both are now marked as accepted trade-offs rather than gaps.

The structural weakness in `MainActivity` is **not** fixed. It is still a 1,900-line Activity;
splitting it is a multi-session refactor, and pretending a few extracted helpers solved it
would be the same kind of false confidence this audit existed to catch.

## Round 11 — full critique: features, relations, approaches, every line

Round 11 re-read the entire tree (every `.kt` in `app/src`), listed what exists, how the
pieces depend on each other, which architectural bets were taken, and what each line
actually does — then treated every finding as a bug to fix. Same rule as round 10: a
finding that ships without a patch is not a finding, it is an excuse.

### Feature inventory, and what is wrong with each

| Feature | What it is | Critique |
| --- | --- | --- |
| Room hosting | TCP server, port walk 8080–8090, QR + token routing, beacon | Sound, but `broadcast()` reached sockets that had not joined — room state leaked to bystanders. Fixed: broadcasts now require a bound session. |
| Guest join / reconnect | Join with protocol version, jittered backoff, supersede on reconnect | Two holes: an unjoined socket's `Leave` fell back to the payload's claimed `guestId` (evict anyone by naming them), and callbacks from a superseded `GuestClient` could stomp the session that replaced them. Both fixed (`?: return`, generation counter). |
| Identity-by-socket | `SessionRegistry` binds socket ↔ guest once | Right idea, wrong plumbing: both of its `HashMap`s were mutated from per-client IO threads with no lock. Fixed: every method synchronises. |
| Mic capture & transmit | Source ladder, echo gate, noise suppressor, transmit gate | `startLocked` reported success even when `startReading` failed (permission revoked mid-start) → dead capture with a green badge. Fixed: `startReading` returns `Boolean` and the ladder continues. The re-Join that refreshes the host's format also carried the *host's* stale token and no protocol version, and was sent after the `MicToggle` it would immediately undo. All three fixed. |
| Audio playback | One `AudioTrack` per rate, jitter buffer, echo gate in the play path | `tracks` was a plain `HashMap` iterated from the main thread while the play thread mutates it — a `ConcurrentModificationException` waiting for a busy party. Fixed: `ConcurrentHashMap`. |
| Master control | PIN grant bound to socket, 8 h TTL, denials spoken | The 8 h TTL expired silently: `current()` dropped the grant but `masterClientId` and `masterGuestId` kept claiming someone was in charge. Fixed: a 60 s sweep in `lifecycleScope` retires the grant and tells the room. `MasterControl`, `PinThrottle` and the registry were all unsynchronised across IO/main threads — now locked. |
| Search | Route policy (local / host / master's own keys), per-request id guard | The id guard never applied to local searches (a late host answer clobbered fresh local results), host-mode searches had no guard at all, the route note went stale on local→host fallback, `SearchSongs` was unthrottled despite being the only quota-spending message, and `HostToClient.Error` (kick/transport denials) rendered as "Search failed" under the search box. All five fixed. |
| Queue & requester authority | `requesterId`, `isCurrentSongRequester`, queue cap | Authority was already id-based (round 10); the queue itself had no bound — a guest could enqueue forever. Fixed: `RoomManager.MAX_QUEUE` (100), wire-level refusal with a sentence, and a visible count in the search panel. |
| Member removal | Two-step confirm; master removes via wire, host… couldn't | The host console's guest strip had no remove affordance at all — the host had to hand their phone to the master guest to eject someone. Fixed: strip chips get a remove button wired into the same confirm dialog, executing host-side. The kicked phone's reason text also blamed "the host" even when the kicker was another guest — now neutral. |
| TV output | Presentation vs mirrored stage, geometry, WebView player | `YouTubePlayerView` swapped WebViews on mode escalation while the factory silently overwrote the reference — the old engine was detached, never destroyed. Fixed: per-key `DisposableEffect` owns destruction; FAILED drops the view too. `videoId` also flowed into an iframe URL and inline script with only `'` stripped — now validated at the wire (`YouTubeApi.isValidVideoId`) and filtered again at the WebView. |
| Discovery | UDP beacon, TTL prune, subnet broadcast | `heard` was written on the IO listener and cleared on the main thread with no synchronisation — a structural race on a `LinkedBlockingHashMap`'s internals. Fixed: one lock around put/prune/clear/snapshot. |
| API keys | Pool rotation, quota parking, status dialog | Sound. Dead `keys()`/`fingerprint()` removed; the dialog's `remember {}` now keys on the list so it cannot show a stale snapshot. |
| Onboarding / PIN | PBKDF2 vault, throttle, onboarding screen | No findings. |

### Relations (who talks to whom), and where they leaked

- **Host message loop ↔ shared state.** `handleHostClientMessage` runs per-client on IO
  threads and mutates `SessionRegistry`, `PinThrottle`, `MasterControl` and `RoomManager`.
  Only `RoomManager` had a lock. Now all four do.
- **Guest callbacks ↔ activity state.** Four lambdas from `GuestClient` write
  `appMode`, mic state and search state directly. A late `onDisconnected` from a dead
  session landed *after* the replacement session connected and threw it back to the lobby.
  Fixed with a generation counter; message application moved to `applyGuestMessage`.
- **Kicked phone ↔ host.** `removeClient` queued "Removed" and closed immediately; the
  writer was cancelled mid-queue, the frame never left, and the phone reconnected as if
  nothing happened (twelve times if it had to). `disconnect` now uses a bounded
  close-after-flush (200 ms); room teardown keeps the fast path.
- **Banner ↔ message tone.** `masterMessage` was rendered only while
  `hasMasterControl` and always `Tone.Good` — every denial (the case where the guest does
  *not* hold control) was invisible. The banner now shows whenever a message exists, with
  a tone, and revocation clears a stale grant message.
- **Room address ↔ real port.** The lobby printed a hard-coded `:8080` even when the
  server had walked to 8081. It now receives `boundHostPort`.

### Approaches (the bets taken), and whether they hold

| Approach | Verdict |
| --- | --- |
| Socket = identity, payload never trusted | Holds — but only now that the registry it runs on is synchronised and the `Leave` fallback to payload ids is gone. |
| Denials are spoken, never silent | Held for transport, broke for `SetVolume` (silent deny) and for the guest banner (denials rendered in the wrong place). Both fixed. |
| Bounded retry forever (no give-up) | Holds. The dead `shouldGiveUp`/`statusLine`/`maxAttempts` scaffolding implied a give-up policy that nothing implemented — deleted rather than left to rot. |
| WebView escalation ladder (API → iframe → no-cookie → page) | Holds as a strategy; the resource lifecycle around it did not — now keyed and disposed per view. |
| `isMinifyEnabled = false` for release | Deliberate and documented in `build.gradle.kts`: CI ships the debug-signed build, and R8 would need a kotlinx.serialization keep-rule pass to be safe. |
| One Activity owns everything (`MainActivity` ~2,200 lines) | **Still true, still not fixed.** Round 11 extracted `applyGuestMessage` and `hostKick` because they were load-bearing for correctness, not as a refactor. The structural split remains a multi-session job, and claiming otherwise would be the false confidence this audit exists to catch. |
| `getHostIpAddress` interface-priority heuristic; WebView half untestable | Unchanged accepted trade-offs from round 10. |

### Line-level findings → fixes (all applied in this change)

| # | Finding | Fix |
| --- | --- | --- |
| 1 | Kicked phone's "Removed" lost — `shutdown` drained nothing; KDoc claimed it flushed | `EdgeTransport.closeAfterFlush(200 ms)` used by `HostServer.disconnect` only; KDocs corrected |
| 2 | Mic re-Join sent the host's stale `roomToken`, no `protocolVersion` | `guestRoomToken` stored at `connectAsGuest`, `roomToken` cleared in `stopHostMode`, version sent |
| 3 | `MicToggle(true)` sent *before* the re-Join that resets it; reconnect Join stale | Join first, then toggle; `onConnected` re-asserts both when the streamer is live |
| 4 | `Leave` fell back to payload `guestId` | `?: return` |
| 5 | `broadcast()` reached unjoined sockets | Filter on `sessions.guestIdFor` |
| 6 | `SessionRegistry`/`PinThrottle`/`MasterControl` mutated from IO threads unlocked | Locks on every method |
| 7 | `AudioPlayer.tracks` `HashMap` cross-thread | `ConcurrentHashMap` |
| 8 | `startLocked` returned true after a failed `startReading` | `Boolean` + continue ladder |
| 9 | 8 h master TTL expired silently | 60 s sweep: clear + `MasterChanged` broadcast |
| 10 | `SetVolume` denied silently | `HostToClient.Error` with the reason |
| 11 | Old `GuestClient` callbacks stomped the new session | Generation counter; `applyGuestMessage` extracted |
| 12 | Search: local route never set the request id; host search unguarded; stale route note; no `SearchSongs` throttle; denials rendered as search errors | All five: id on every search + guards, note follows the actual route, 1.5 s/socket + `query.take(200)` + key removal on disconnect, `Error` → banner with `Tone.Bad` |
| 13 | Dead code with mapped tests | Deleted: `HostServer.isMaster`, `SessionRegistry.{sessions,size,isClaimAllowed,updateSampleRate}`, `MasterControl.holderName`, `MasterSearchPolicy.localKeyCount`, `ReconnectPolicy.{shouldGiveUp,statusLine,maxAttempts}`, `ApiKeyPool.{keys,fingerprint}`, `LinkDiagnostics.looksLikeOwnAddress`, `DiscoveryPacket.prune`, `StageGeometry.{barPercent,verticalBarDp,horizontalBarDp}`, `RoomManager.currentSongRequesterId`, `AudioPlayer.isActive`, `MicEchoGate.db`, `externalDisplayInfo`, `savedApiKey`, `HostToClient.SongAdded`, `EdgeTransport.audioDropped`, `skipApiMode` |
| 14 | `readLoop` timeout comment claimed a timeout is not a drop | Comment now says what the code does: the `finally` closes either way |
| 15 | `MembersList.isSelf` compared display names | `selfGuestId` param, compared by id |
| 16 | Host console had no kick UI | `GuestStrip` remove affordance → shared confirm dialog → `hostKick` (host-side) vs `sendKick` (wire) |
| 17 | Minors: `:8080` hard-coded (×2), `remember{}` stale keys, `heard` unsync, gate `close/reset` unsync, per-frame `copyOf` in `median`, name-based pending-next clear, kick text blamed the host, `var isMicOn`, shutdown on config-change recreate | All fixed (hostPort param, `remember(initialKeys)`, `heardLock`, `@Synchronized`, in-place sort, id-based clear + `clearPendingNextRequester`, neutral text, `val`, `isFinishing` guard) |
| 18 | WebView leak on mode swap / renderer crash | Per-key `DisposableEffect` destroys; FAILED drops the block; identity-aware `webViewRef` clearing |
| 19 | `skipApiMode` dead | Deleted |
| 20 | `videoId` HTML/JS injection surface | `YouTubeApi.isValidVideoId` at the `AddSong` wire boundary + alphabet filter at the WebView and inside `buildApiHtml` |
| 21 | `Theme.kt` both ternary branches `dynamicDarkColorScheme` | Light branch → `dynamicLightColorScheme` (+ import) |
| 22 | Full-size thumbnail decode | Bounds pass + `inSampleSize` to ≤512 px |
| 23 | Dead `SongAdded` / `savedApiKey` | Deleted (see 13) |
| 24 | `isMinifyEnabled = false` | Documented trade-off comment in `build.gradle.kts`; no code change |
| 25 | TvScreen / LocalStage / SongSearchPanel / QrCode / Common / StageGeometry / Manifest | Reviewed clean; tap-catcher accepted |
| 26 | `RemoveSong`/`MoveSong`/`RequestQr` zero constructors | Messages + handlers deleted (wire-safe: both read loops drop undecodable frames) |
| 27 | `AudioConfig` sent once, consumed as `Unit` | Message + send + handler deleted |
| 28 | Deletion tests must move with the deletions | 10 test files edited in this change (map below) |
| 29 | `addSong` uncapped, no count hint | `RoomManager.MAX_QUEUE = 100` + wire refusal + `queueCount` hint in `SongSearchPanel` + cap test |

**Deletion-test map (finding 28):** `ReconnectPolicyTest` −2 tests (and the now-unused
`assertFalse` import); `StageGeometryTest` rewritten around `letterbox`/mirror only;
`SessionRegistryTest` rewritten around `guestIdFor`/`sessionFor` (−1 sample-rate test);
`ApiKeyPoolTest` asserts via `ordered()`; `DiscoveryPacketTest` −prune test;
`LinkDiagnosticsTest` −own-address test; `MasterControlTest`/`MasterRemovalTest` use
`current()?.guestName`; `MasterSearchPolicyTest` −null-pool test; `RoomManagerTest` −1
assertion, +1 new `MAX_QUEUE` cap test.

**Test count:** 191 `@Test` after the round (196 − 7 deleted + 2 added).
