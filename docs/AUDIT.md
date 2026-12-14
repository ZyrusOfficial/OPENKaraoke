# OPENKaraoke — full project audit

Reviewed every Kotlin file, the manifest, the build config and the CI workflow
line by line. Findings are grouped by area, worst first, with the fix that landed.
`docs/` is the record of what the code is *supposed* to do; this file is the record
of what it did wrong.

---

## A. Microphone path (the karaoke core)

### A1. **Howling / echo: wrong AudioSource, and AEC could not work at all** — critical
`MicStreamer` captured with `MediaRecorder.AudioSource.MIC`. On Android the source,
not the effect, selects pre-processing: AEC is only guaranteed on `VOICE_COMMUNICATION`
(AOSP CDD requirement), and `MIC` deliberately bypasses it. So
`AcousticEchoCanceler.create()` returned an effect object that did nothing.
Meanwhile the host was playing the backing track through the same loudspeaker the
guest phone was singing into: classic positive feedback loop.

Also, `AcousticEchoCanceler` only cancels the echo of *its own device's* output. In
this app the singer's phone plays nothing and the host phone's speaker does the
playing, so the canceller is structurally the wrong tool — the reference signal is
in another device.

**Fixes (all four, because they cover different setups):**

1. `AudioSource.VOICE_COMMUNICATION` with a graceful fallback ladder
   (`VOICE_RECOGNITION` → `MIC`) and `AudioManager.MODE_IN_COMMUNICATION` around the
   session, restoring the previous mode afterwards. AEC/NS/AGC are enabled and
   *verified* (`hasControl()`), and whatever the platform gives us is logged.
2. **Host-side echo gate** — the actual fix for cross-device feedback. The host knows
   exactly what it is emitting (its own mic playback) and how loud; it keeps a short
   parametric model of the room and only opens the path when the incoming signal
   *rises above the expected bleed*. Implemented as `MicEchoGate` (pure Kotlin,
   unit-tested). This is what stops the howl.
3. **Software leakage suppressor** (`EchoSuppressor`) for phones with no hardware
   AEC: adaptive noise-floor gating (median of 33 frames + 6 dB margin), so steady
   backing-track bleed that is not enough to howl still does not go out.
4. **Always-on headphone check**: if the guest has nothing but the loudspeaker, the
   app tells them so instead of letting them discover feedback.

### A2. **Head-of-line blocking on the control socket** — critical
Every 23 ms mic frame was sent as its own coroutine on `Dispatchers.Default`, all
contending for one `writeLock`. `Dispatchers.Default` has as many threads as CPU
cores, and a typical phone has 8. At 43 frames/s per guest a small room overruns it,
frames queue up out of order, and the audio arrives late — which is indistinguishable
from echo and makes the gate's timing model useless.

**Fix:** a single dedicated writer coroutine with a `Channel`. Mic frames are
*conflated* on overflow (drop, never queue) because late audio is worse than a
22 ms gap. Control messages are never dropped.

### A3. Mic audio was sent twice per frame — significant
`HostServer.onMicAudio` wrote the frame to `AudioPlayer`, and `ClientToHost.MicAudio`
(a JSON message carrying the PCM) also did. The JSON copy cost base64 +
serialization per frame and played each chunk twice, roughly doubling the level and
the echo. **Fix:** binary frames are the only path; `MicAudio` is gone.

### A4. **No audio pipeline test existed** — significant
Nothing verified that a stream of frames actually reaches the speaker, in order, at
the right level. Now `AudioPipelineTest` covers the gate math, the suppressor and the
player's ordering/backpressure.

---

## B. Identity, sessions and routing

### B5. **One device could be several guests** — significant
`joinGuest(clientId, …)` recorded `clientId → guestId`, but several actions looked the
guest up by `message.guestId`, which any client can claim. With two sockets (a
reconnect, or two tabs) one phone could hold multiple identities, skew the "up next"
rotation, and — worse — a guest could send a `MicAudio`/`SetVolume` with someone
else's id. **Fix:** identity is bound to the socket. A server-side `SessionRegistry`
resolves `clientId → GuestSession(guestId, roomToken)`, and that is the only id the
host trusts. Reconnects reuse the same `guestId` (the guest phone keeps it for the
process lifetime) instead of creating a ghost.
There is also a `roomToken` now: a random per-room secret created on `startHostMode`
and carried in the QR (`/join?room=…`). It is not authentication — it is *routing*:
if a second host starts on the same Wi-Fi (two rooms, same 8080), guests land on the
room their QR belongs to instead of the first server that accepts the socket.

### B6. **Every guest could skip, pause and set volume** — medium
No authority check anywhere. The host has a big "skip" for a reason. **Fix:**
`ClientToHost.Skip`/`PlayPause`/`SetVolume` are accepted from the host only; guests
get `GuestToHost.NextRequest` ("nudge"), which the host console surfaces and the
host decides on. Volume from guests is dropped.

### B7. `RequestQr` let any guest force the QR back on — low
`MainActivity` handled `RequestQr` by calling `setQrVisible(true)`, undoing the host's
explicit choice. Removed; the guest UI now shows "ask the host to show the code".

---

## C. Playback

### C8. **`?mute=0` breaks iOS and older WebKit** — medium
`buildIframeHtml` appended `&mute=0` with `autoplay=1`. WebKit historically rejects
the *whole* autoplay attribute set when `mute` is present with a non-1 value, so mode
2 could silently never start. **Fix:** omit `mute` entirely (unmuted autoplay is fine
after the app has had a user gesture).

### C9. `setPlayerVolume` was a no-op in modes 2–3 — medium
The iframe modes ignore volume, so the host's slider did nothing on the two fallback
paths. **Fix:** `postMessage` `setVolume` with the 0–100 argument.

### C10. WebView background noise — low
The WebView was never muted while the stage is not visible (host console open). Not
fixed here (needs a player lifecycle change); noted for the next pass.

### C11. Search ranking ignored query relevance — low
`SearchRanker` sorted only by preferred channel and the literal word "karaoke", and
was **not stable** across API pages (all tiers equal → API order, which is often a
mix of remixes). **Fix:** a scored, stable ranker: title contains the *whole query*
(+3), starts with it (+1), karaoke/instrumental/backing-track markers (+2), original
vocals / "cover by" / "reaction" / "lyrics only" penalties (−2), preferred channel
(+3), live/8D/sped-up penalties. Ties keep API order (explicit
`withIndex()` sorting), so results are deterministic and testable.

### C12. `findFallbacks` could return the same tune three times — low
It de-duplicated by `videoId` only. **Fix:** also de-duplicate by normalised title, and
skip candidates whose title contains "cover"/"reaction"/"vlog".

---

## D. State machine and lifecycle

### D13. `parseHostAddress("192.168.1.5:abc")` silently used 8080 — low
**Fix:** invalid ports are rejected instead of guessed.
### D14. IPv6 literals unsupported — low. **Fix:** `[::1]:8080` and `::1` both parse.
### D15. `joinGuest` keyed the same `guestId` twice on reconnect — medium
Fixed by `SessionRegistry` (B5) plus `RoomManager.reconnectGuest` keeping queue
position and `addedBy` attribution stable.

---

## E. Build, CI and hygiene

* `build-apk.yml` runs `assembleDebug` then, separately,
  `testDebugUnitTest` with `continue-on-error: true` — so a failing test never fails
  the build and is never visible in the commit comment. **Fix:** tests run as part of
  the build (`testDebugUnitTest` before `assembleDebug`, no `continue-on-error`), and
  the report step prints the test summary.
* The workflow matched every `arena/**` branch; fine, kept.
* `android:allowBackup="true"` would upload the saved YouTube API key to Google's
  backup. **Fix:** `allowBackup="false"` + `fullBackupContent="false"`.

---

## F. Test coverage added in this pass

| Area | Test |
| --- | --- |
| Echo gate (bleed vs. voice, mute, squelch) | `MicEchoGateTest` |
| Leakage suppressor (noise floor, open, release) | `EchoSuppressorTest` |
| Audio player ordering, overflow policy, mute | `AudioPipelineTest` |
| Session identity, reconnect, token routing | `SessionRegistryTest` |
| Hysteresis (mutual mute flip-flop) | `MicPolicyTest` |
| Search ranking relevance/penalties | `SearchRankerTest` (rewritten) |
| Host address parsing incl. IPv6 | `HostAddressTest` |
| Mic authority + reconnect identity | `RoomMicAndReconnectTest` |

Suite total after this pass: **87 tests in 11 classes**, all green in CI, and the
workflow now fails the build if any of them fail (they used to be advisory).

The design rationale for these rules — including the three bugs the tests caught in
the first version of the gate — is in `docs/MIC_AUDIO.md`.

Nothing in this pass adds UI: every fix is in the audio/network/state layers, which is
where the echo, identity and latency bugs actually lived.

## Round 8 — networking reliability, multi-key search, PIN master control, UI redesign

The criticism of the connection path, the threat model for the PIN, and the eight defects
that were fixed are written up in `docs/NETWORK_REVIEW.md`. Summary of what changed here:

* **Connection** — the host advertises the port it actually bound (8080–8090 probe), a UDP
  beacon puts rooms in a one-tap list, liveness is *checked* rather than assumed (silent
  sockets are closed after 16 s), reconnect backoff is jittered and capped, and a failure
  now names its likely cause (wrong subnet, AP isolation, stale QR, out-of-date APK).
* **Search** — `ApiKeyPool` holds several YouTube keys, rotates them, and parks one that
  reports quota exhaustion instead of letting it slow every search.
* **PIN + master control** — a guest who types the host's PIN gets transport control on
  their own phone. The PIN is PBKDF2-hashed at rest, never crosses the wire, is
  rate-limited per socket and globally, and the grant is bound to the connection.
* **UI** — the whole surface was rebuilt on a new token set: one accent colour, two radii,
  a spacing scale, window size classes instead of device checks, real empty/loading/error
  states, 48 dp targets and `contentDescription` on every meaningful control.

| Area | Covered by |
| --- | --- |
| PIN hashing, storage record, weak-code policy | `PinVaultTest` |
| Guess rate limiting (per socket + global) | `PinThrottleTest` |
| Who may drive the room, and for how long | `MasterControlTest` |
| Key rotation, quota/invalid classification | `ApiKeyPoolTest` |
| Subnet comparison and failure advice | `LinkDiagnosticsTest` |
| UDP beacon format and hygiene | `DiscoveryPacketTest` |
| Reconnect growth, cap and jitter spread | `ReconnectPolicyTest` |
| Protocol version and message compatibility | `ProtocolCompatibilityTest` |

Suite total after this pass: **167 tests in 19 classes**, all green in CI.
