# How the microphone path works (and why)

This is the part of OPENKaraoke that is hardest to get right, because the physical
setup is unusual: **the singer's phone captures the voice, and a different device —
the host — plays it, into the same room the singer is standing in.** Most of the
audio advice on the internet assumes one device captures and plays, so it does not
apply. This file records what is actually happening and why each piece exists.

---

## 1. The physical problem

```
        ┌────────────┐   voice    ┌──────────────┐
        │ guest phone│───────────▶│  host phone  │
        │  (mic)     │   Wi-Fi    │  (speaker)   │
        └────────────┘            └──────────────┘
              ▲                          │
              │        backing track     │
              └──────────────────────────┘
                   what the mic also hears
```

The guest phone's microphone hears two things: the singer, and the host's speaker.
If the speaker echo is passed back to the host, the loop closes and the room howls.

**Android's built-in echo canceller cannot fix this.** `AcousticEchoCanceler`
subtracts *the audio the same device is playing* from *the microphone of that same
device*. On the guest phone, playback is silence — so the canceller has nothing to
subtract, no matter how it is configured. (This is why `MicStreamer` used to look
correct — AEC attached, `enabled = true` — and did nothing.)

## 2. What the code does about it

Three layers, each catching what the one before it cannot.

### Layer 1 — capture the voice as a *voice*, not as a memo
`MicStreamer` opens `AudioSource.VOICE_COMMUNICATION`, the only source the Android
compatibility definition requires to expose echo cancellation and close-talk gain.
Fallbacks are `VOICE_RECOGNITION` (flat response, still good for singing) and `MIC`
(some devices refuse the communication path and return silence). The phone is held in
`MODE_IN_COMMUNICATION` while recording, restored afterwards, because several OEMs only
arm the echo path inside a communication session.

The effects are enabled **and verified** (`hasControl()`), so what the app shows the
singer — the little "AEC ✓" chip — is the truth, not an intention. AGC is deliberately
off: it equalises a quiet verse and a loud chorus, which destroys the level information
the next layer depends on.

### Layer 2 — the guest stops transmitting the room
`EchoSuppressor` runs on the guest phone, before the network. It keeps a running median
of recent frame levels (robust against the singer's peaks), uses that as the room's
noise floor, and transmits only frames that clear the floor with margin, with a slow
release so word endings are not chopped. A room that is only hearing the TV transmits
nothing at all: less bandwidth, less echo, and the host's gate has less to do.

### Layer 3 — the host decides what reaches the speaker
`MicEchoGate` on the host is the last line of defence, and the only component that
knows what the room is actually being played. It cannot cancel echo, so it *models* it:

* the host knows its own output level (volume × whether a song is playing);
* it learns the room's speaker→mic bleed ratio from frames whose level is *stable*
  (loudspeaker bleed is steady; a singer is not);
* a frame is played only if it rises above `bleed × hostLevel + margin`.

Details that matter, each one a bug that was caught by a test:

| Rule | Why |
| --- | --- |
| close after a short run of non-singer frames | an "only close if clearly below" rule could latch **open** while the host-level estimate was still ramping — the intro of a song, the worst moment for feedback |
| open on the *instantaneous* host level | between songs the room is quiet, so talking must get through immediately instead of waiting for the estimate to decay |
| a sustained note is not learned as bleed | learned levels used to creep up to the singer's own level and the gate shut mid-phrase; learning from singer frames is now allowed only after ~1 s of *flat* level, and ten times slower |
| a hard mute bypasses the gate entirely | the host's mute must be absolute |

The gate is pure Kotlin with no Android types, so `MicEchoGateTest` drives it frame by
frame (13 cases). If you change a threshold, change the test that justifies it.

## 3. Timing and format

* Frames are **1024 samples** of 16-bit mono. Guests negotiate 48 kHz when the device
  supports it (most Android audio hardware runs natively at 48 k, avoiding a resample on
  every frame) and fall back to 44.1 kHz. The host keeps one `AudioTrack` per rate; mixing
  rates would pitch-shift quietly and break the gate's timing.
* `EdgeTransport` has **one writer per socket**. Control frames are prioritised and never
  dropped; microphone frames are conflated (oldest dropped) because late audio is worse
  than a 20 ms gap — and because the alternative, a coroutine per frame behind a lock,
  reorders audio under load.
* Microphone audio is **binary only**. It used to also travel as JSON (`MicAudio`), which
  base64-encoded every frame and played each chunk twice.

## 4. What to try if a room still howls

1. **Wear headphones on the singing phone.** That breaks the loop physically; everything
   above is mitigation.
2. Check the guest's mic screen: if "AEC —" is shown, the phone does not expose a
   canceller and only the suppressor and gate are protecting you.
3. Turn down the room volume a little. The gate's threshold scales with it.
4. Use the host console's **Guest microphones** switch. It mutes the whole mic path at the
   speaker immediately — the panic button.

## 5. Deliberate non-goals

* **No adaptive filter.** A proper AEC needs the reference signal (what the speaker is
  playing) with sample-accurate timing. The host has it, the guest does not, and sending it
  over Wi-Fi with enough timing accuracy to cancel is a research project, not a feature.
* **No WebRTC/AEC3.** It would be the right tool, but it is a large native dependency and
  it would still need the playback reference, which is the actual problem.
* **No local monitoring on the guest phone.** Hearing yourself a few milliseconds late is
  unusable for singing, and it is a second feedback path. The guest hears the room.
