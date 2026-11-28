# Android Google login and release setup

Google Cloud and Play Console settings below were last verified on 10 November 2026.
On 26 November, unauthenticated smoke checks confirmed the deployed Brink sync Worker
and database are healthy but both Google authentication routes return `404 not_found`.
The current local Worker source defines those routes; its configuration and migration
must be applied and the Worker deployed before verified Google sign-in works.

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

These identifiers are public configuration. The Drive backup flow uses the Android
OAuth client identified by the installed package and signing certificate. Keep
release clients in the same Cloud project so they share the Drive backup namespace.
Identity sign-in uses a single Credential Manager account chooser and exchanges the
Google ID token for a Worker-verified Brink session. Signing in does not connect
Google Drive or turn on automatic backups. Drive has its own authorization screen.
Identity sign-in requires the same public Web OAuth audience in the Android build
and Worker. A build without that Web client ID signs in on the device through
AuthorizationClient and Google's userinfo endpoint instead; it never creates a sync
session, so no server trusts that identity and cross-device sync stays off. See
[Android Google sync setup](../android/README.md#google-sign-in-and-library-sync).

## Current production blockers

The old developer account was closed for inactivity on 28 September 2026. On
27 November IST, Gowtham reported that the Google Play developer account is
approved and ready. Treat developer account access as cleared by the owner,
not as evidence of approved production access for Brink. The app entry,
account type, app-signing certificate, and testing tracks have not yet been
verified in the approved Play Console. No app was created or build uploaded
in this pass.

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

## First Play-signed internal build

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
6. In the same Cloud project, create or verify the Web application OAuth client.
   Set its exact ID as `brinkGoogleSyncClientId` in the signed Android build and as
   an allowed audience in the backend's `GOOGLE_SYNC_CLIENT_IDS`. Do not copy the
   Android client ID here or put the Web client secret into Android.
7. Confirm the production D1 migration history and apply the additive Google auth
   migrations before deploying the matching Worker. Verify that the Google
   challenge route no longer returns 404 or 503 and that an empty sign-in exchange
   is rejected without creating a session. A healthy generic Worker endpoint does
   not prove Google sign-in works.
8. Test new and returning Google sign-in, chooser cancellation, sign-out, expired
   session reconnect and guest mode on a physical device. Test Drive opt-in,
   decline, backup, restore, revocation, account mismatch, process death and a
   fresh installation using the Play-signed internal-track build. A debug build
   cannot validate the production certificate.
9. Verify the Android account deletion UI and a publicly accessible deletion
   request path before store submission; signing out does not delete an account.

If this is a newly created personal developer account subject to Google's testing
rule, internal testing does not count toward the closed-test clock. Before applying
for production access, at least 12 testers must stay opted in to closed testing
for 14 consecutive days. Verify the account's exact requirements on Brink's Play
Console dashboard. See [Google Play testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465).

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
