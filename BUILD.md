# OPENKaraoke — Build & Test Instructions

## ✅ Easiest way to get an APK: GitHub Actions

A workflow (`.github/workflows/build-apk.yml`) builds the debug APK on every push
to `main` and to `arena/**` branches, runs the unit tests and publishes the APK to
a rolling release:

**https://github.com/ZyrusOfficial/OPENKaraoke/releases/tag/debug-latest**

Download `app-debug.apk` and install it with
`adb install app-debug.apk` (or tap the file on the phone, allowing installs from
unknown sources). It is a debug build, signed with the standard debug keystore.

## ⚠️ Sandbox Limitation

This sandbox **cannot download the Android SDK or a JDK** because Google's servers
(dl.google.com, developer.android.com, maven.google.com) are unreachable from here,
and GitHub release binaries redirect to a blocked host. As a result:

* The Gradle build **cannot be compiled** in this sandbox.
* A debug APK **cannot be produced** here.
* Compose previews/screenshots **cannot be rendered** here.
* Unit tests **cannot be executed** here.

All of the following must be done on your own development machine with
Android Studio + Android SDK installed.

---

## 1. Prerequisites (install on your machine)

| Tool | Version | Notes |
|------|---------|-------|
| JDK | 17 | Required by AGP 8.2 |
| Android Studio | Giraffe (2022.3.1) or newer | Includes SDK |
| Android SDK | compileSdk 36 | Install "Android SDK Platform 36" |
| Android SDK Build-Tools | 36.0.0 | |
| Android Emulator | API 28+ | For testing |

Install via Android Studio SDK Manager:
* SDK Platforms → Android 13.0 (Tiramisu, API 33) and Android 15.0 (API 35) / 36
* SDK Tools → Android SDK Build-Tools 36.0.0, Android Emulator, Android SDK Platform-Tools

Set environment variables:
```bash
export ANDROID_HOME=$HOME/Android/Sdk
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk   # or your JDK 17 path
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/tools/bin:$PATH
```

---

## 2. Clone and open

```bash
git clone <your-repo-url>
cd OPENKaraoke
```

Open the project in **Android Studio** → File → Open → select `OPENKaraoke/`.
Android Studio will sync Gradle and download dependencies.

---

## 3. Build the debug APK

### Using Gradle wrapper (recommended)

```bash
# On Linux/macOS
./gradlew assembleDebug

# On Windows
gradlew.bat assembleDebug
```

The APK will be at:
```
app/build/outputs/apk/debug/app-debug.apk
```

### Using Android Studio

1. Open the project
2. Build → Build Bundle(s) / APK(s) → Build APK(s)
3. Find the APK in `app/build/outputs/apk/debug/`

---

## 4. Run unit tests

```bash
./gradlew testDebugUnitTest
```

Tests cover search ranking logic (`SearchRankerTest`). HTML report at:
```
app/build/reports/tests/testDebugUnitTest/index.html
```

---

## 5. Run lint

```bash
./gradlew lintDebug
```

Report at:
```
app/build/reports/lint-results.html
```

---

## 6. Install on a device

```bash
# Install debug APK
adb install app/build/outputs/apk/debug/app-debug.apk

# Or install and run
./gradlew installDebug
```

---

## 7. YouTube API Key

The app requires a YouTube Data API v3 key. Get one from:

1. https://console.cloud.google.com/
2. Create a project → Enable "YouTube Data API v3"
3. Credentials → Create credentials → API key
4. Add the key to the app (see `YouTubeApi.kt` constructor — pass it at startup)

The key is **not** included in the repo for security. The app will prompt for it
or read it from a secure source at runtime.

---

## 8. Device Testing Checklist

### Cannot be tested in this sandbox (must test on real devices):

| Feature | How to test |
|---------|-------------|
| **Separate TV display** | Connect host phone to TV via HDMI or wireless casting. Verify TV shows different content than phone (Presentation API). |
| **Bluetooth audio** | Pair a Bluetooth speaker to the host. Verify audio plays from the speaker, not the phone speaker. |
| **Mic echo & latency** | Have a guest sing while music plays. Listen for echo/feedback. Verify guest voice is heard on TV speaker with minimal delay. |
| **QR code scanning** | Print or display the QR code on TV. Scan with guest phone camera/app. Verify guest joins the room. |
| **TV appearance from couch** | Sit 3+ meters from TV. Verify text is readable at 48sp+, 5% edge margin, 7:1 contrast. |
| **Small phone (360x640dp)** | Test on a small phone (e.g. older Android Go device). Verify no cut-off text, no overlapping buttons. |
| **Host phone becomes remote** | After first guest joins, verify host phone switches to remote mode (play/pause, skip, volume, queue). |
| **Queue empty state** | Remove all songs. Verify TV shows "Add a song!" with QR code. |

### Can be verified in this sandbox:

* Source code compiles logically (review by Android Studio)
* Unit test logic for search ranking
* Color contrast values (defined in `colors.xml`)
* Typography sizes (defined in themes, Compose `TextStyle`)

---

## 9. Architecture Summary

```
Host Phone                          TV (Presentation)                 Guest Phone
┌─────────────┐                     ┌─────────────┐                 ┌─────────────┐
│  Remote     │                     │  Video      │                 │  Songs      │
│  Controls   │  TCP (port 8080)    │  Player     │  ←─────────────│  Search +   │
│  Queue      │                     │  Now Playing│                 │  Add        │
│  QR Code    │                     │  Up Next    │                 │  Mic        │
└─────────────┘                     │  Guests     │                 │  Controls   │
                                    └─────────────┘                 └─────────────┘
                                           ▲                              ▲
                                           │ TCP (port 8080)              │
                                           └──────────────────────────────┘
```

* Host = TCP server (port 8080). Guests = TCP clients.
* Audio: Guest mic → `AudioRecord` → TCP → host → `AudioTrack` → speaker/Bluetooth.
* Video: YouTube IFrame Player API in WebView on host → HDMI/cast to TV.
* No stream extraction — only official YouTube APIs.

---

## 10. Echo — Why It Happens and the Fix

**Why echo happens:** When a guest's mic audio is streamed to the host and played back through the host's speakers, the guest's own phone (if also playing the mix) can pick up the host's audio through its mic, creating a feedback loop. Also, if the guest monitors their own mic locally (hears themselves with delay), it sounds like echo.

**Simplest fix:** Disable local mic monitoring on the guest — the guest does NOT hear their own mic through their own speaker. The host mixes all guest mic audio into its output stream. Guests only hear the music mix + other guests' mics through the host's TV/speaker system. On the host, use `AudioManager.MODE_IN_COMMUNICATION` and enable the acoustic echo canceler if available:

```kotlin
val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
```

Additionally, use `AudioRecord.AudioSource.MIC` (not `VOICE_COMMUNICATION`) to avoid built-in voice processing that adds latency.

---

## 11. Known Limitations (by design)

* **No stream extraction:** Only official YouTube Data API v3 (search) + IFrame Player API (playback). This means playback requires the YouTube WebView on the host, which requires an internet connection and YouTube's terms of service compliance.
* **Single room per host:** One host can run one karaoke room at a time.
* **TCP over Wi-Fi:** All devices must be on the same LAN. No mobile data relay.
* **No user accounts:** Guests are identified by a generated ID and chosen name only.
