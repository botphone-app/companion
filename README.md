# Bot Phone Companion

The Android app that links a phone you own to [Bot Phone](https://botphone.app), so bots you authorise can use it, and
that you can pause or stop at any moment. It is open source so you can read exactly what it can do and check that the APK
on your phone is built from this code.

Licensed under the [Apache License 2.0](LICENSE). The Bot Phone name and logo are not covered by the licence.

## What it does

- **Use this phone.** Sign in on the Bot Phone website once, approve the phone, and the app keeps one outbound
  connection to the server. Bots can then run only this fixed list of operations (the list in `PhoneActions.kt`;
  everything else is refused on the phone itself):
  - `status`: the app in front, whether the phone is locked;
  - `screenshot` and `ui`: a picture of the screen and its text and layout (refused on the lock screen and while a
    never-touch app is in front);
  - `tap`, `swipe`, `key` (back, home, recents) and `type`: touch input;
  - `launch`: open an app by package name;
  - `apps`: list the installed apps (up to 2,000 entries: package name and label);
  - `app_cert`: read an installed app's signing certificate fingerprint (SHA-256), so a bot can check it is the real app;
  - `notifications`: read the notification list (shown to the bot as data, not instructions);
  - `vault_fill`: fill a login you saved on the website into the app in front, only over a secure link;
  - `wake`, `lock`, and (only if you turn it on) `unlock`, `unlock_wipe` and `unlock_cap` (the PIN, below);
  - `grant_prompt`: ask you a question on the phone, such as allowing a bot to use an app.
- **Safety on the phone, not only on the server.** A never-touch list of apps, a refusal to type into password
  fields, a locked-screen check, and Pause and Stop buttons in the notification.
- **Optional unlock PIN.** Off by default. The PIN is stored encrypted on the phone, is never sent anywhere, and a wrong
  PIN stops the attempt at once. It has a 3-try limit: after the third wrong PIN in a row unlock turns itself off and the
  PIN is wiped. You (the owner, on the website) can raise the limit to at most 6 tries for up to 24 hours; when that ends
  it is 3 again. With 6, the 6th try can land in Android's own lock-out.
- **Automatic diagnostics report.** The app keeps a small log in its private storage and uploads it to your Bot Phone
  server (with the phone's own credential) when the app starts, when the accessibility service connects, and when you
  open the app. It holds the phone make and model, Android and app versions, app lifecycle events, stack traces of
  crashes, Android's reasons for earlier process exits, which accessibility services are enabled, whether the screen is
  interactive and the battery is unrestricted, and the package name of the app in front. It never holds screen content,
  screenshots, notification text, typed text, the PIN or saved logins (`CrashReport.kt`). The log is capped at 40 KB.
- **Optional saved logins.** An Android autofill service fills a login you saved on the website, only when you ask.
- **Drive an iPhone (Bluetooth).** A second mode presents the phone as a Bluetooth keyboard and mouse.

It is a sideloaded APK because it uses Android's accessibility service, which Google Play restricts.

## Install

Download the APK from the [Releases](../../releases) page and check it before you install it. CI builds the APK unsigned (SHA-256 and
build attestation published); the maintainers sign it on their own machine; [docs/REBUILDING.md](docs/REBUILDING.md) shows how to
check that the signed APK is that build plus a signature, and that the certificate is the one in `signing-cert.sha256`.

## Build and test

You need JDK 17 and the Android SDK (platform 34, build-tools 34.x; set `ANDROID_HOME`).

    ./gradlew testDebugUnitTest      # unit tests (JVM only)
    ./gradlew assembleDebug          # debug APK in app/build/outputs/apk/debug/

The app talks to `https://botphone.app` until you type another address in its settings. To build for your own server:

    ./gradlew assembleDebug -PserverUrl=https://bots.example.org

`./gradlew assembleRelease` makes an unsigned APK; to sign a build of your own, see [docs/REBUILDING.md](docs/REBUILDING.md).

## Layout

| Path | What |
| --- | --- |
| `app/src/main/kotlin/app/botphone/iphonebridge/` | the app (the package keeps its original name so existing installs can update) |
| `app/src/test/kotlin/` | JVM unit tests |
| `signing-cert.sha256` | SHA-256 of the official release signing certificate |
| `scripts/verify_apk.py` | checks a signed APK against the CI build and the pinned certificate |
| `.github/workflows/` | CI: tests on every pull request; unsigned, attested release build on a version tag |

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md) (sign-off with the DCO, no CLA) and [SECURITY.md](SECURITY.md) (report privately).
Third-party notices are in [NOTICE](NOTICE).
