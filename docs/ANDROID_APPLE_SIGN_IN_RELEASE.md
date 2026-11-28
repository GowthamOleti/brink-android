# Android Sign in with Apple: release acceptance

This flow signs into a Brink session with an Apple identity. It is separate from
checking a Brink+ purchase from iPhone, and it does not by itself import or sync
an iPhone library to Android. The linked-library flow requires verified Google
and Apple sessions, an explicit link, and confirmation on the iPhone.

## Current blocker

A read-only production probe on November 26, 2026 (17:44 UTC) against
`https://brink-sync.oletigowtham8803.workers.dev/health` returned 200. The
corresponding GET to `/v1/auth/android/apple/callback` with no state returned
`404 {"ok":false,"error":"not_found"}`. Do not mistake the healthy service for
a working Apple flow. The corresponding local Worker implementation responds
with a safe status page when configured, or 503 when its Apple web settings
are missing. The checked-in Worker config has no Android Apple web client ID
or callback URL; production service ID grouping, secret expiry, and the D1
migration state have not been verified. The probe did not create an attempt,
enter an account, or change production.

## Release checklist

1. Confirm or create the Sign in with Apple Services ID in the Brink Apple
   Developer team. Associate it with the primary native app ID
   `gow.ProjectBrink`. Register the domain and the exact HTTPS return URL
   `https://brink-sync.oletigowtham8803.workers.dev/v1/auth/android/apple/callback`
   if retaining the current Worker origin. Keep the native iOS audience enabled.
   [Apple's web setup instructions](https://developer.apple.com/help/account/capabilities/configure-sign-in-with-apple-for-the-web/).
2. Verify remote D1 migrations and apply the Apple pending attempts migration
   before deploying. Put `ANDROID_APPLE_CLIENT_ID` and
   `ANDROID_APPLE_CALLBACK_URL` in Worker config, and place
   `ANDROID_APPLE_CLIENT_SECRET` only in the Worker secrets store. Record the
   JWT expiry and rotation owner without recording the secret. Run the Worker
   test and type-check suites before changing production. Redeploy the Worker
   revision carrying the Android endpoints.
3. Probe the callback without state again. A safe failed-sign-in HTML page is
   expected and proves only that the configured handler is reachable. With a
   dedicated test Apple Account on a release-signed build, finish the browser
   flow, return, see the signed-in state, restart and see it restored. Verify
   cancellation, offline recovery, expiry, background/foreground return,
   local sign-out, and no token or verifier in browser URLs or app logs.
4. With the same test identity on iPhone and Android, prove Apple returns the
   same account to the Brink backend without using email as identity. Test the
   private-relay path, a user without a purchase, and a verified production
   purchase from the separate `Use Brink+ on Android` activation workflow.
   Verify linked library only after approved account linking and successful
   sync on both devices. Do not advertise purchase or library parity until the
   corresponding signed tests pass.
5. Finish the in-app and public account-deletion paths and verify that data
   deletion, sign-out, and unlinking are clearly distinct. Do not publish a
   build marketing working Apple sign-in until the tests above pass.

The native Android button uses the official Apple Design Resources Left Logo
Medium artwork translated to Android vector XML without cropping the viewport.
Source: [Apple Design Resources](https://developer.apple.com/design/resources/)
and [Sign in with Apple guidelines](https://developer.apple.com/design/human-interface-guidelines/sign-in-with-apple/).
