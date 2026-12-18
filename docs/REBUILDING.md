# Verify and rebuild a release

How the release is made:

1. Public CI (`.github/workflows/release.yml`) builds the APK **unsigned** from a version tag and publishes it as
   `bot-phone-companion-X.Y.Z-unsigned.apk`, with `SHA256SUMS` and a build-provenance attestation. CI builds twice and
   requires identical bytes. There is **no signing key anywhere in this repository or its CI**.
2. The maintainers sign that exact APK with the release key on their own machine and attach the signed APK to the same
   release. The signing certificate's SHA-256 is in [`signing-cert.sha256`](../signing-cert.sha256):

       72e0b8c8a12f8723da81fcf4b652c2cb6062be2a707c9c3508f3b47b268b3fec

Signing adds a signature and nothing else. So the signed APK is trustworthy when (a) its files are exactly the CI build's
files and (b) it is signed by that certificate. Both are easy to check.

## 1. Check the CI build

    sha256sum -c SHA256SUMS                        # the unsigned APK matches the published checksum
    gh attestation verify bot-phone-companion-X.Y.Z-unsigned.apk --repo <owner>/<this-repo>
                                                   # built by this repo's workflow from the tagged commit

## 2. Check that the signed APK is that build plus a signature

    python3 scripts/verify_apk.py bot-phone-companion-X.Y.Z.apk bot-phone-companion-X.Y.Z-unsigned.apk

It compares every file inside the two APKs except `META-INF/` (where signatures live), by name and SHA-256, then, if
`apksigner` (Android SDK build-tools) is on your `PATH`, verifies the signature and checks the certificate against
`signing-cert.sha256`. It exits 0 only if everything matches. You can also do the two parts by hand:

    apksigner verify --print-certs bot-phone-companion-X.Y.Z.apk | grep "SHA-256 digest"     # must equal signing-cert.sha256
    mkdir s u && unzip -q -d s bot-phone-companion-X.Y.Z.apk && unzip -q -d u bot-phone-companion-X.Y.Z-unsigned.apk
    diff -r -x META-INF s u

## 3. Rebuild it yourself (do not trust the CI either)

    git clone <this repo> && cd <this repo> && git checkout vX.Y.Z
    ./gradlew assembleRelease                      # app/build/outputs/apk/release/app-release-unsigned.apk
    sha256sum app/build/outputs/apk/release/app-release-unsigned.apk

With JDK 17, the pinned Gradle wrapper (its distribution checksum is in `gradle/wrapper/gradle-wrapper.properties`) and the
pinned plugin and dependency versions, the build is meant to be reproducible: the checksum should equal the one in
`SHA256SUMS`. If it does not, compare with `scripts/verify_apk.py --unsigned yours.apk theirs.apk` (it compares the contents
of two unsigned files and checks no signature) to see which files differ, and open an issue. Builds with another Android SDK
build-tools or Gradle cache layout can differ; `verify_apk.py` shows whether the code or only packaging metadata differs.

## Building your own signed APK

A build is signed only if you give it a key. This gives you your own signed build; Android will not let it update an
official install (a different key), and it is not an official release:

    keytool -genkeypair -keystore my.jks -alias me -keyalg RSA -keysize 3072 -validity 3650
    BP_COMPANION_KEYSTORE=my.jks BP_COMPANION_STORE_PASSWORD=... BP_COMPANION_KEY_ALIAS=me BP_COMPANION_KEY_PASSWORD=... \
        ./gradlew assembleRelease

Forks should also rename the product and replace the logo: the Bot Phone name and logo are not covered by the licence.

## Why it is done this way

The release key never leaves the maintainers' machine, so a compromise of the repository, its CI or its GitHub account
cannot sign anything. The cost is one manual signing step per release; the check above makes that step verifiable by
everyone. Changing the key is a reviewed change to `signing-cert.sha256` together with an Android signature-scheme v3
rotation lineage, so installed apps can still update.
