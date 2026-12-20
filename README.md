# OPENKaraoke

Karaoke night, split across the phones in the room: one phone is the **host** (its screen
and speakers drive the song), everyone else joins as **guests** — scan a QR code or let the
app find the room on Wi-Fi, queue songs, vote, and stream their microphone into the host's
mix. A PIN separates the master controls from the party.

* **Host**: picks songs (YouTube search, links, or the queue), runs the stage, holds the
  master PIN for transport control.
* **Guests**: reserve songs, control only their own reservation, sing with their phone's
  mic — the host hears them on the room's speakers.
* **Networking**: plain TCP on your own LAN with reconnect/backoff, keep-alives, and
  in-app diagnostics that name the actual problem (wrong network, router AP isolation,
  port conflict, room closed) instead of a generic "connection failed".

Requires **Android 8.1 or newer** on every phone (the host included).

## Install (sideload)

1. **Open this page in Chrome** — not inside Facebook, Messenger, or any in-app browser.
   In-app browsers routinely corrupt large downloads, and the symptom is an installer
   error like *"Check the APK"* or *"There was a problem parsing the package"*.
2. Go to the **[latest debug build](https://github.com/ZyrusOfficial/OPENKaraoke/releases/tag/debug-latest)**
   and download `app-debug.apk` from **Assets** (about 58 MB).
3. Open the downloaded file. If Android asks, allow your browser to **install unknown
   apps** (one-time per browser).
4. If **Google Play Protect** warns, tap **More details → Install anyway**.

### If the installer says "Check the APK" / "problem parsing the package" / "App not installed"

In order of likelihood:

1. **The copy on your phone is corrupt.** Re-download it (USB cable or Google Drive beats
   chat apps), then check it: the release notes list the build's **SHA-256** — run
   `sha256sum app-debug.apk` on a computer and compare. Any difference: the transfer
   mangled it.
2. **A different-signed or older copy is already installed.** Builds from before
   2026-12-13 were each signed with a different key, so Android refuses to update over
   them. **Uninstall OPENKaraoke first**, then install the new APK. Your queue and settings
   are the only things lost.
3. **Not enough storage.** Free up a few hundred MB and retry.

Every build publishes its `versionCode`, byte size and SHA-256 in the release notes, and a
full compatibility audit (zip integrity, signature schemes, dex format, SDK versions) as a
comment on the build commit.

## Quick start at a party

1. **Host phone**: open the app → *Host*. It picks a free port, shows a **QR code** and the
   room's address, and starts announcing the room on Wi-Fi.
2. **Guest phones**: scan the QR (camera permission), or tap *Join* and pick the room from
   the scanned list, or type the address shown on the host.
3. Queue songs from search or a pasted YouTube link. Set a **master PIN** if you want the
   transport controls (skip, clear, mute) to stay with you.
4. Guests who want to sing tap *Sing* — their mic streams to the host and plays on the
   room's speakers.

**Host on a PC emulator (LDPlayer, etc.)?** Use its *shared/bridged network* mode so the
emulator gets a real LAN address — in NAT-only mode guests can never reach it, whatever
they ping. The app's QR shows the address it picked; **compare it with the address you
ping** — if they differ, that is the bug (the picker now refuses the emulator's internal
`10.0.2.15` whenever a real LAN address exists). In shared/bridged mode, also allow the
emulator through **Windows Firewall on private networks**: ICMP ping passes a firewall
that blocks TCP, which looks exactly like "ping works but the app cannot connect". The
app's diagnostics name the rest (wrong network, router AP isolation, port, room closed).

## Build from source

See [BUILD.md](BUILD.md). CI builds and publishes a debug APK on every push; unit tests
and Android Lint (minSdk 28 gate) run before anything is published.

## Documentation

* [docs/NETWORK_REVIEW.md](docs/NETWORK_REVIEW.md) — networking reliability, discovery,
  diagnostics, Android 8.1+ compatibility, and the situation-by-situation setup matrix.
* [docs/FUNCTION_AUDIT.md](docs/FUNCTION_AUDIT.md) — function-by-function audit trail.
* [docs/KARA_OKAY_REVIEW.md](docs/KARA_OKAY_REVIEW.md) — study of KARA-OKAY's documented
  feature set and what OPENKaraoke should take from it.
* [server/README.md](server/README.md) — the optional catalog server (Cloudflare R2 +
  Worker): drag-and-drop uploads with no accounts, an `index.json` search index, and
  free-to-download song files.
