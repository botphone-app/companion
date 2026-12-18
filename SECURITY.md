# Security policy

The Bot Phone Companion lets a bot you authorised drive the phone it is installed on, so we treat its security as the
product. Thank you for reporting problems privately.

## Report a problem

- Use **GitHub's private vulnerability reporting** for this repository (Security tab, "Report a vulnerability"), or
  email **security@botphone.app**.
- Please do not open a public issue or post details elsewhere until we have agreed a date.
- Include what you found, the steps to repeat it, the app version (Android Settings › Apps › Bot Phone Companion, or the release tag), the Android
  version and phone model, and what you think the impact is. Test only on phones and accounts you own.

## What happens next

- We acknowledge your report within 3 working days.
- We send an assessment and a plan within 10 working days and update you at least every 14 days until it is fixed.
- Fixes ship as a new signed release; the release notes and a GitHub security advisory credit you if you wish.

## Disclosure: 90 days

Please keep the report private for 90 days from our acknowledgement, or until a fix is released, whichever is first. If a
fix needs longer we will say why and ask you for more time. If we have not answered within 14 days you may disclose. If a
problem is being used against people right now, we publish a notice as soon as the fix is out.

## Supported versions

Only the latest release is supported. Older builds do not get fixes.

## In scope

The Companion app and its link to the Bot Phone service: the allowed operations, the never-touch app list, pause and
stop, the opt-in unlock PIN and its try limit, saved-login autofill, pairing and device credentials, and anything that lets
a bot do more than the person allowed. Problems in the hosted service at botphone.app can be sent to the same address.

## Verifying what you install

Every release lists the CI build's SHA-256 and a build attestation, and the signing certificate fingerprint is in `signing-cert.sha256`. See
[docs/REBUILDING.md](docs/REBUILDING.md). An APK that does not match is not an official release.
