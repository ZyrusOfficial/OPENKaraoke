# Networking review — reliability, discovery and master control

This is an honest criticism of how the app connected phones before this round, what was
wrong, and what was changed. It is written to be read by whoever debugs the next
"it won't connect" report at a party, which is the only environment this app runs in.

## What was wrong

| # | Symptom at a party | Cause in the code |
| --- | --- | --- |
| N1 | Host is "hosting", QR shows `192.168.1.50:8080`, every guest times out. | `ServerSocket.bind` failures were swallowed. If anything else held 8080 (a second phone hosting, or the previous session's socket not yet released), the room looked alive and nothing was listening. |
| N2 | Guest cannot find the room without typing an IP on a TV screen. | No discovery. The only paths were a QR code (needs camera permission) or typing an address read from across the room. |
| N3 | A guest who left the room stayed in the guest list forever; a phone whose Wi-Fi died was never removed. | Keep-alives were sent but never *checked*. Nothing tracked inbound liveness, and there was no read timeout, so a half-open socket blocked its read loop indefinitely. |
| N4 | Router hiccup → all twelve phones reconnect at once, repeatedly. | Reconnect backoff had no jitter and no cap. Every phone retried on the same schedule and collided on the accept queue. |
| N5 | "Connection failed" for four different problems. | No diagnostics. A wrong subnet, AP isolation, a stale QR and a closed room all produced the same one-line error. |
| N6 | A guest app that was half a version behind connected and then did nothing useful. | No protocol version in the handshake, so an old client was accepted and then failed every message it did not understand. |
| N7 | Latency problems were invisible. | No round-trip measurement, so "it feels laggy" could not be confirmed or attributed. |
| N8 | The host had no way to hand transport control to a guest, and no way to see why an action was refused. | Transport was host-only; a guest pressing a control was silently ignored rather than told why. |

## What was changed

**N1 — probe for a free port.** `HostServer.bindServerSocket` walks 8080–8090 and records
`boundPort`. The QR, the discovery beacon and the room state all use the *bound* port, and
a failed bind now publishes `lastBindError` so the console can say what happened instead of
pretending the room is up.

**N2 — UDP discovery beacon.** `DiscoveryPacket` (wire format, pure) plus `RoomDiscovery`
(sockets). One line of UTF-8, sent to the /24 broadcast address *and* `255.255.255.255`
every 2 s on UDP 8087:

```
OKARAOKE/1|<roomId>|<hostName>|<port>|<tokenFingerprint>
```

No secret is in the beacon. The fingerprint is the first 4 bytes of SHA-256 of the room
token: enough for a guest to tell two rooms in the same house apart, not enough to mount a
join. Rooms that stop announcing disappear after 12 s. Guests get a one-tap "join" list.

**N3 — liveness that is checked, not just sent.** Both sides send a keep-alive every 5 s;
the host sends `Ping` every 4 s and the guest answers from the socket. Every transport
records `lastInboundMs`, and the heartbeat loop closes a client that has been silent for
16 s. Both sockets set `soTimeout` so a dead link cannot block a read forever.

**N4 — jittered, capped backoff.** `ReconnectPolicy`: 400 ms doubling to an 8 s cap, ±25 %
jitter. Twelve phones now spread out instead of retrying in lock-step, and someone who
walks back into range is reconnected within eight seconds, not two hours.

**N5 — diagnostics with advice.** `LinkDiagnostics` compares the host address with this
phone's own address before dialling. A different /24 says so and mentions guest networks;
a reachable subnet that still fails mentions AP isolation. Pure logic, unit-tested.

**N6 — protocol version in the handshake.** `NetworkProtocol.PROTOCOL_VERSION` (2) is sent
in `Join`. A guest below `MIN_SUPPORTED_VERSION` is refused with `JoinRejected(needsUpdate =
true)`; unknown *newer* fields are ignored, so a newer guest still works against this host.

**N7 — round-trip time.** `Ping`/`Pong` with the guest's own timestamp. The guest shows
"12 ms" in the room tab with a colour that is never the only signal, and the host records
RTT per socket for diagnostics.

**N8 — master control.** See below.

## PIN model and master control

The host sets a 4–8 digit PIN on first launch (or chooses "not now"). A guest who types it
gets the transport controls on their own phone; the host keeps their own controls
unconditionally.

Threat model, stated plainly: **this is spam protection, not authentication against a
hostile LAN.** It stops a bored guest from skipping songs; it does not stop someone who
controls the router. What it does do correctly:

* **the PIN never crosses the wire** — the guest sends a guess, the host answers yes/no;
* **stored as PBKDF2-HMAC-SHA256**, 120 000 iterations, 16-byte random salt, iteration count
  stored in the record so it can be raised without invalidating existing PINs;
* **constant-time comparison** (`MessageDigest.isEqual`), so response timing cannot narrow
  the space;
* **rate limited twice** — per socket after 3 free misses (exponential cooldown, capped at
  30 s), and globally after 8 misses across all sockets (60 s lockout). A 4-digit space is
  10 000 values; at one guess per 3 s that is hours, not seconds;
* **bound to a socket** — the grant dies with the connection, so reconnecting requires the
  PIN again, and only one guest can hold it at a time;
* **expires after 8 hours**, which is longer than a party and shorter than a forgotten
  phone;
* **revocable** by the host at any time, and automatically when the PIN changes.

Obvious codes (1234, 0000, 1111, ascending/descending runs) are *warned about but accepted*
— locking a host out of their own party over a weak code is worse than a guessable code.

## Test coverage added this round

| File | What it pins down |
| --- | --- |
| `PinVaultTest` | hashing round-trips, unique salts, storage encoding, junk decoding, weak-code policy |
| `PinThrottleTest` | free attempts, growing/capped cooldown, per-socket vs global limits, readable messages |
| `MasterControlTest` | one holder at a time, socket binding, expiry, revocation, refusal copy |
| `ApiKeyPoolTest` | dedupe, rotation order, quota/invalid classification, label masking |
| `LinkDiagnosticsTest` | subnet comparison, loopback, missing Wi-Fi, AP-isolation advice |
| `DiscoveryPacketTest` | wire round-trip, separator smuggling, malformed packets, TTL pruning |
| `ReconnectPolicyTest` | growth, cap, jitter spread, bounded give-up |
| `ProtocolCompatibilityTest` | version defaulting, new messages, unknown-field tolerance |

## Deliberate non-goals

* **No mDNS.** It needs a dependency and multicast locks that some phones refuse; a UDP
  broadcast to the /24 is enough for the one-router party this app targets.
* **No TLS on the LAN.** Self-signed certificates on a phone are more likely to break a
  connection than to protect anything in a living room.
* **The PIN is not used to gate joining the room.** Anyone on the Wi-Fi can join and queue a
  song; that is the point. It only gates transport control.

## Android 8.1 (API 27) and the setup matrix

Android 8.1 (`minSdk = 27`) is the floor and Android 9 a first-class target, so compatibility is verified
mechanically, not by hope:

* **CI runs `lintDebug` as a gate.** Lint's `NewApi` detector checks every call, field and
  superclass against `minSdk 28`; anything newer that is reached without a `SDK_INT` guard
  fails the build instead of failing on a user's phone. The report is uploaded as the
  `lint-report` artifact.
* **All version gates were audited by hand** and every branch is API-28 safe:
  `TIRAMISU` (notification permission), `M` (`getDevices`), `Q` (foreground-service type,
  Wi-Fi lock mode), `S` (dynamic colour), `LOLLIPOP` (mixed-content) — all ≤ 28 are the
  "old" branch, all > 28 are guarded. Foreground start/stop goes through `ServiceCompat`.
* **The one Android 9-specific gap found and fixed:** discovery never held a
  `WifiManager.MulticastLock`. Many Android 9 OEM builds filter broadcast packets in the
  chipset's power-save path unless the lock is held — the beacon socket binds fine, the
  app looks healthy, and the room list stays silently empty. `CHANGE_WIFI_MULTICAST_STATE`
  is now declared and the lock is held while announcing *or* listening (released only when
  both stop). Manual address entry remains the fallback if the lock cannot be taken.
* **Cleartext is not implicated:** everything the app fetches is `https`; the QR payload's
  `http://` is parsed as data, never requested, so API 28's cleartext block never fires.

### Situation-by-situation

| Situation | Mechanism | Behaviour |
| --- | --- | --- |
| Two phones, same Wi-Fi, camera works | QR (contains real bound port + room token) | One scan joins. |
| Two phones, same Wi-Fi, no camera | UDP beacon → room list, or typed address | Auto-discovered, or `192.168.x.x[:port]` (default 8080, host screen shows the real port). |
| Host phone runs a hotspot | `getHostIpAddress` prefers `ap`/`swlan0` site-local | Beacon and QR carry the hotspot subnet address. |
| Another app holds 8080 | `bindServerSocket` walks 8080–8090 | QR, beacon and room state all show the port that actually bound; failure is shown, not hidden. |
| Guest typed a stale/wrong IP | 5 s connect timeout, 12 attempts, exponential backoff + jitter | `LinkDiagnostics` names the likely cause (wrong network, AP isolation, port, room closed) instead of "failed". |
| Guest Wi-Fi off / joining over mobile data | Same diagnostics + clear warning | Explicit "Guests need to be on the same Wi-Fi" copy. |
| Router with AP isolation (common on guest networks) | Subnet matches but connect times out → AP-isolation advice | Named, with the hotspot alternative. |
| IPv6-only network | IPv4-only QR/beacon, address parser accepts IPv6 typed by hand | Typed `fe80::…` / `::1` still work; QR falls back to manual entry. |
| Host changes Wi-Fi mid-session | Reconnect loop re-resolves; lobby re-reads `getHostIpAddress` on entry | New session advertises the new address; stale QRs fail into diagnostics. |
| Screen dims during a session | Foreground service + partial wake lock (4 h cap) + Wi-Fi lock | Audio and mic reception keep running on every API level ≥ 26. |
| Android 9 broadcast power-save | Multicast lock held while announcing/listening | Beacon reception no longer silently dead on OEM builds that filter it. |
