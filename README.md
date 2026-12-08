# SeniorGenie

A small Android phone app that **waits on hold for you**. Pick a service, tap
Start, and SeniorGenie places the call, presses the phone-menu keys for you,
then stays on hold. When a person answers, the phone rings and vibrates
with a big full-screen alert so you can pick up.

**0.2.1 is a diagnostic build.** It shows on the call screen exactly what
the microphone hears while waiting for a person, so one test call can tell
why detection did or did not work. See [Diagnostic build](#diagnostic-build-021).

New in 0.2.0:

- **Hears when a person answers** (on the phone, no internet). See
  [Human detection](#human-detection).
- **Learn mode**: add your own service by calling it once and pressing the
  keys yourself. See [Learn mode](#learn-mode).
- **Special steps**: menus that ask for your own phone number or for a code
  you got by text message.

Planned next: a **family scam guard** that can warn a trusted family member
about suspicious calls. It will only ever run with the **explicit, informed
consent of the older person who owns the phone**, and they can turn it off
at any time.

## Status: prototype

- Builds a debug APK. Not on any app store.
- **Phone menus are UNVERIFIED.** The only bundled script is Bezeq billing
  (`199`): wait 6 s, press 1, enter the user's ID number then `#`, press 2,
  press 0. It is based on public third-party reports and was not tested by
  this project. The menu may have changed. Bezeq technical support is `166`
  (no script yet, UNVERIFIED).
- **"A person answered" detection is new and only tested on synthetic
  audio.** The thresholds still need tuning on real phones and real hold
  music. The call screen keeps a manual "A person answered" button.

## How it works

| Part | File |
| --- | --- |
| Explanation screen, then the default dialer role request (`RoleManager.ROLE_DIALER`) | `RoleRequestActivity.kt` |
| Main screen: service picker, ID-number field (memory only), Start button | `MainActivity.kt` |
| `InCallService` (bound with `BIND_INCALL_SERVICE`, `IN_CALL_SERVICE_UI`) | `call/SeniorGenieInCallService.kt` |
| Tracks the active call; runs the script once the call connects | `call/CallSession.kt` |
| DTMF via `Call.playDtmfTone` / `stopDtmfTone`, with short pauses | `call/CallDtmfSink.kt`, `script/ScriptRunner.kt` |
| Service scripts (JSON) | `app/src/main/assets/services/*.json` |
| Script parser and planner (pure Kotlin, unit tested) | `script/ServiceParser.kt`, `script/ScriptPlanner.kt` |
| Full-screen alert with vibration and ringtone | `human/HumanAnsweredActivity.kt` |
| Speakerphone + microphone listener (Android side) | `human/MicHoldListener.kt`, `call/CallSession.kt` |
| Audio features, FFT, classifier, detector (pure Kotlin, unit tested) | `human/audio/` |
| Microphone explanation screen | `settings/MicPermissionActivity.kt` |
| Settings (your own phone number) | `settings/SettingsActivity.kt`, `settings/AppSettings.kt` |
| Learn mode screens | `learn/AddServiceActivity.kt`, `learn/LearnCallActivity.kt` |
| Recorded keys to script steps, and JSON writer (pure Kotlin, unit tested) | `script/RouteRecorder.kt`, `script/ServiceWriter.kt` |
| Bundled and user-saved services, delete | `script/ServiceRepository.kt` |

Android only lets the **default phone app** press keys during a call, so
SeniorGenie asks to become the phone app. It also includes a basic keypad,
so normal calling keeps working. You can switch back in
Settings → Apps → Default apps.

### Service file format

```json
{
  "id": "bezeq",
  "name": "Bezeq billing",
  "number": "199",
  "status": "unverified",
  "notes": "free text shown under the picker",
  "steps": [
    { "type": "wait",  "seconds": 6 },
    { "type": "press", "keys": "1" },
    { "type": "input", "field": "id_number", "label": "ID number", "then": "#" }
  ]
}
```

`press` keys may be `0-9`, `*` and `#`. `input` sends a value (digits
only), followed by the `then` keys. Where the value comes from depends on
`field`:

| `field` | Value |
| --- | --- |
| `own_phone` | Your phone number, typed once in **Settings** and saved on the phone. |
| `sms_code` | A one-time code. During the call, a dialog asks you to type the code you received; it is sent and then forgotten. If you cancel, the menu stops. |
| anything else (e.g. `id_number`) | Typed on the main screen before the call, kept in memory only. |

Reading the SMS code automatically (Android's SMS User Consent API) would
need Google Play services, which this app does not use. It is a possible
future option.

## Human detection

Android does not let apps hear the audio of a call. So, once the menu
script has pressed its **last** key, SeniorGenie switches the call to the
**speakerphone** (`InCallService.setAudioRoute(ROUTE_SPEAKER)`) and
listens with the **microphone** (`AudioRecord`, 16 kHz mono). This needs
the microphone permission, asked for after a plain explanation screen.
Without it, you tap the button yourself.

Each 30 ms frame gives three numbers: loudness (RMS), zero-crossing rate,
and spectral flatness (from a small FFT written in plain Kotlin). About one
second of frames is then labelled:

- **SILENCE**: nothing loud enough.
- **TONE**: one or two steady narrow pitches (key tones, beeps).
- **SPEECH**: loudness rising and falling 3 to 8 times a second (syllables),
  with pauses or changing sounds.
- **MUSIC**: anything else that is steady (hold music).

Recorded menu voices are speech too, so the detector only decides "a person
answered" after it has heard a stretch of hold (music, silence or tones,
default 5 s) **followed by** about 2.5 s of speech (short pauses allowed).
A short announcement in the middle of hold music does not count. When it
fires, the call goes back to the earpiece and the alert rings.

Still to check on real phones: that the speaker route works on each model,
that the microphone hears the call while it is on the speaker (some phones
mute or clean it), and the thresholds on real hold music.

### Silent call monitor (local integration, no live engine)

The call screen now has a separate, silent monitoring status driven by the
pure-Kotlin `CallMonitor`. Each real call starts a new in-memory session in
MENU; script completion or Learn mode's **Wait here for a person** enters
HOLD. Local acoustic windows report possible music, unconfirmed speech, or
unknown sound. Disconnect ends the monitor. Only the caller's explicit
**A person answered** action during an active call confirms a person; the
standalone simulation does not create monitoring history.

The existing speech-duration detector still rings/vibrates as before, but its
automatic alert is an **unconfirmed heuristic**, not proof of a live person.
Recorded menus, advertisements and long announcements can trigger it. The
monitor itself never speaks, rings or sends an announcement into the call.
Microphone listening still stops at the existing heuristic alert; the monitor
does not continuously analyze the rest of the conversation.

`SemanticObservationSink` is only an input boundary for a future silent engine,
not a provider or live integration. It accepts typed labels, a captured session
token and an `elapsedRealtime` timestamp—no text, audio, digits or numbers.
Semantic human claims remain tentative; the boundary cannot confirm a person,
change phase or end a call. Announcement labels require semantic/manual input;
the local classifier cannot recognize repeated announcement content.

Callbacks are applied on main, guarded by session/listener tokens. Stale,
wrong-session and future-dated semantic results are discarded; equal-time
semantic duplicates are dropped. The Android adapter advances same-millisecond
timestamps for the reducer's strictly increasing clock. State emissions and
monitor-label updates occur only on state changes; existing diagnostic meter
and log updates remain separate. There is no monitor history persisted to disk,
network access, new permission, provider, or verified far-end audio access.

## Diagnostic build (0.2.1)

On a real phone and a real call, the detector did not fire when a person
answered, and the screen gave no feedback. A likely cause is that Android
gives other apps a muted microphone during a call. 0.2.1 makes this visible:

- **Live meter** on the call screen while listening: the current class
  (SILENCE, MUSIC, SPEECH, TONE), the level in dBFS (number and bar) and
  the peak, updated about 4 times a second.
- **Mic problems are shown on screen** in red, not only in the system log:
  buffer-size errors, a recorder that does not start, read error codes, and
  "mic is returning digital silence" when every sample is zero for over 3 s.
- **Audio source fallback**: tries `VOICE_COMMUNICATION`,
  `VOICE_RECOGNITION`, `MIC`, `CAMCORDER`, then `UNPROCESSED` (if the phone
  supports it). Each is opened and read for 1 s; the first one that is not
  all zeros is kept. The screen shows which source won.
- **Listening log**: the last 60 lines (time, source, class, level). After
  the call the screen stays open with the log and a **Copy** button. It is
  kept in memory only, cleared when the next call starts, and contains no
  audio.
- **Less strict detector**: besides the normal rule (hold, then about
  2.5 s of speech), it also fires on 1.5 s of unbroken speech at any time
  after the menu is done. Both thresholds are in
  `HumanAnswerDetector.Config`; `DIAGNOSTIC_MODE` switches the extra rule.

## Learn mode

**Add a service** asks for a name and a number. **Learn by calling** places
the call and shows a big keypad. Every key you press is sent and remembered
with the time since the call connected. For private values, tap
**Type a private number** (ID number, your phone number, or a code from a
text message): the digits are sent, but only the *kind* of value is saved.
Tap **Wait here for a person** when the menu puts you on hold; the app then
waits on hold as usual.

The route is saved as a service file in the app's private storage
(`files/services` folder), in the same format as above, marked
`unverified`. Gaps become `wait` steps, rounded to half a second; keys
pressed within 1.5 s of each other become one `press` step. User services
can be deleted from the main screen.

## Building

The project is built **only in GitHub Actions**
(`.github/workflows/android.yml`). Nothing has to be installed locally.

- On every push and pull request, CI sets up JDK 17 and the Android SDK,
  runs the JVM unit tests (`./gradlew testDebugUnitTest`), builds
  `assembleDebug`, and uploads the APK as the `seniorgenie-debug-apk`
  workflow artifact.
- On a tag `v*` (e.g. `v0.1.0`), the same APK is attached to a GitHub
  Release, marked as a pre-release.

The Gradle wrapper is committed, including
`gradle/wrapper/gradle-wrapper.jar`, and CI checks it with
`gradle/actions/wrapper-validation`. The wrapper downloads Gradle 8.11.1.

Local build, if you have JDK 17 and the Android SDK:

```sh
./gradlew testDebugUnitTest assembleDebug
```

Toolchain: Android Gradle Plugin 8.9.2, Kotlin 2.0.21, compileSdk 35,
targetSdk 34, minSdk 29 (Android 10). The app has no runtime library
dependencies; the UI uses plain framework Views.

## Privacy

- **No internet permission.** The app cannot send anything anywhere.
- No analytics, no ads, no crash reporting, no accounts, no paid services.
- The ID number you type is kept **only in memory** for the current call.
  It is never written to disk, never logged, and never shown in the step
  progress. The field is excluded from autofill and saved state.
- **Microphone (`RECORD_AUDIO`)** is used only on the phone, only while
  waiting on hold after the menu is done, and stops when a person answers
  or the call ends. The sound is analysed in small pieces and dropped at
  once: nothing is recorded, stored or sent.
- The 0.2.1 listening log holds only times, source names, sound classes
  and levels, in memory, and is cleared on the next call.
- SMS codes are typed by you during the call, sent to the menu, and
  forgotten. The app cannot read your messages.
- Your own phone number (if you save it in Settings) and learned routes are
  stored in the app's private storage on this phone. Learned routes contain
  keys and timings only, never ID numbers or codes.
- App backup is disabled.
- Anything that watches calls on someone's behalf (the planned family scam
  guard) will require that person's explicit consent, given on their own
  phone, and can be revoked at any time.

## License

MIT. See [LICENSE](LICENSE).
