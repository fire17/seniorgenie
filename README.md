# SeniorGenie

A small Android phone app that **waits on hold for you**. Pick a service, tap
Start, and SeniorGenie places the call, presses the phone-menu keys for you,
then stays on hold. When a person answers, the phone rings and vibrates
with a big full-screen alert so you can pick up.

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
- **"A person answered" detection is not implemented yet.** The alert is
  triggered by a **"Simulate: a person answered"** button. Real detection
  goes behind the `HumanDetector` interface
  (`app/src/main/java/org/seniorgenie/app/human/HumanDetector.kt`).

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

`press` keys may be `0-9`, `*` and `#`. `input` asks the user for a value
(digits only) and sends it, followed by the `then` keys.

## Building

The project is built **only in GitHub Actions**
(`.github/workflows/android.yml`). Nothing has to be installed locally.

- On every push and pull request, CI sets up JDK 17 and the Android SDK,
  runs the JVM unit tests (`./gradlew testDebugUnitTest`), builds
  `assembleDebug`, and uploads the APK as the `seniorgenie-debug-apk`
  workflow artifact.
- On a tag `v*` (e.g. `v0.1.0`), the same APK is attached to a GitHub
  Release, marked as a pre-release.

The Gradle wrapper (Gradle 8.7) is committed, including
`gradle/wrapper/gradle-wrapper.jar`. That jar is the standard Gradle 8.7
wrapper jar, and CI checks it with `gradle/actions/wrapper-validation`.

Local build, if you have JDK 17 and the Android SDK:

```sh
./gradlew testDebugUnitTest assembleDebug
```

Toolchain: Android Gradle Plugin 8.5.2, Kotlin 1.9.24, compileSdk and
targetSdk 34, minSdk 29 (Android 10). The app has no runtime library
dependencies; the UI uses plain framework Views.

## Privacy

- **No internet permission.** The app cannot send anything anywhere.
- No analytics, no ads, no crash reporting, no accounts, no paid services.
- The ID number you type is kept **only in memory** for the current call.
  It is never written to disk, never logged, and never shown in the step
  progress. The field is excluded from autofill and saved state.
- App backup is disabled.
- Anything that watches calls on someone's behalf (the planned family scam
  guard) will require that person's explicit consent, given on their own
  phone, and can be revoked at any time.

## License

MIT. See [LICENSE](LICENSE).
