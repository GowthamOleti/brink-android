# Android Google login and release setup

Status checked in Google Cloud and Play Console on 10 November 2026.

## Configured

- Google Cloud project: `future-mystery-447509-g1` (number `1043029872848`).
- Google Auth app name: **Brink**; External audience, **Testing**.
- Android debug client: **Brink Android Debug**.
- Client ID: `1043029872848-l9jfs8t06o5ol2nbikf16qo4qavecjmr.apps.googleusercontent.com`.
- Package: `club.cred.brink`.
- Debug SHA-1: `30:FB:3E:44:91:4B:D4:C7:5E:BD:A0:6D:51:78:D2:16:AA:8B:99:F4`.
- Owner account added as a test user. Google Drive API enabled.
- Consent home/privacy links saved for `www.gowthamoleti.com/brink` and
  `www.gowthamoleti.com/brink/privacy`; `gowthamoleti.com` added as an authorized domain.
- Declared scopes: `openid`, `https://www.googleapis.com/auth/userinfo.email`,
  `https://www.googleapis.com/auth/userinfo.profile`, `https://www.googleapis.com/auth/drive.appdata`.

These identifiers are public configuration, not secrets. No Web client, client secret,
Firebase JSON, service-account key or server is required by the implemented flow.
The client ID is not embedded in the app: Google identifies the Android caller by
its package and signing certificate. Keep release clients in this same Cloud project
so the hidden Drive backup namespace stays consistent across builds.

## Current production blockers

Play Console reports that the existing developer account was **closed for inactivity**
on 28 September 2026. Its policy page directs the owner to create a new developer
account before publishing. Brink has no Play app yet. Enrollment, identity verification,
payment and agreements must be completed by the owner. No new account or Play app
was created, and nothing was submitted for review or released.

The live privacy page at `https://www.gowthamoleti.com/brink/privacy` is accessible but
does not describe the Android Google profile and Drive backup flow. Review and publish
the accompanying [privacy additions](ANDROID_GOOGLE_PRIVACY_ADDITIONS.md) on the actual
website before consent publication. The home page request timed out during this check;
confirm it loads publicly, including without a Google session. Verify domain ownership
if Google requires it, then finish any branding review. Do not confuse adding an
authorized domain with proving its ownership.

## Release signing

All four Android app modules use `android/gradle/brink-release-signing.gradle`.
Supply an upload keystore through environment variables or the user's private
`~/.gradle/gradle.properties`. Do not put passwords on the command line or commit them.

| Environment variable | Gradle property |
| --- | --- |
| `BRINK_RELEASE_STORE_FILE` | `brink.releaseStoreFile` |
| `BRINK_RELEASE_STORE_PASSWORD` | `brink.releaseStorePassword` |
| `BRINK_RELEASE_KEY_ALIAS` | `brink.releaseKeyAlias` |
| `BRINK_RELEASE_KEY_PASSWORD` | `brink.releaseKeyPassword` |

Use an absolute keystore path (relative paths resolve from `android/`). Configure all
four values together. Phone, watch, Automotive and TV use the same upload identity;
debug signing remains separate. Keep an encrypted backup of the upload keystore and
store its passwords in a password manager. No production key has been generated here.

Unsigned release builds remain available for CI compilation checks. A distributable
build must opt into the signing gate:

```sh
./gradlew :app:bundleRelease :wear:bundleRelease -Pbrink.requireReleaseSigning=true --max-workers=1
```

This fails during configuration when signing is absent or incomplete. There is no
automatic fallback to a debug key. Check the resulting certificates before upload.

## After the new Play developer account is ready

1. Create the Brink app and use package `club.cred.brink` for its first uploaded bundle.
   Confirm the package choice first: Play package identities cannot later be renamed.
2. Set up Play App Signing, then obtain the **app signing** SHA-1 from Play's app
   integrity/signing page. The upload certificate and debug certificate are different
   identities from the certificate installed on Play users' devices.
3. Register **Brink Android Production** in the Cloud project above, using that exact
   package and app signing SHA-1. Register any additional distribution certificate
   separately if supporting direct signed APKs. Add a new Android client before any
   app signing key upgrade affects users.
4. Ensure Play signs the phone and Wear OS app with the same app signing certificate.
   The Wear Data Layer requires matching package names and certificates, including
   for automatic sync and private download transfers.
5. Publish the corrected privacy page, finish branding/required domain verification,
   and move Google Auth from Testing to Production after reviewing Google's summary.
   OAuth publication and a Play production rollout are separate actions.
6. Test Google login and sign-out on a physical device; test Drive connect, backup,
   restore, revocation, process death and a new installation using the Play-signed
   internal-track build. A debug build cannot validate the production certificate.

No app installation, simulator, UI suite or physical-device validation was performed.
Production Google authorization is not yet verified.

Build preparation verified: all four debug APKs and unsigned phone/Wear release AABs
build; all four debug lint tasks have zero errors; 948 host tests pass. Missing and
partial release signing inputs are rejected. Explicit test-certificate wiring was
checked for all four release variants using `signingReport` only; no release artifact
was built with that test upload identity. The resulting default phone/watch debug
APKs both have the registered debug SHA-1. These checks do not exercise Google's
real-account authorization flow on a device.

References: [Android authorization](https://developer.android.com/identity/authorization),
[app signing](https://developer.android.com/studio/publish/app-signing),
[Drive app storage](https://developers.google.com/workspace/drive/api/guides/appdata),
[consent configuration](https://developers.google.com/workspace/guides/configure-oauth-consent).
