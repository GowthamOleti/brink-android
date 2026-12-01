# Android Sign in with Apple: release acceptance

On iPhone, open **Profile → App Settings → Import & Export → Move to Android**,
choose **Send to Android**, and continue with Apple. Brink prepares a seven-day
library copy and checks for an eligible App Store purchase. On Android, the same Apple Account
checks Brink+ access and merges an available library additively after sign-in.
When playback is active, Brink asks before applying the import. This one-time
handoff uses only the Apple account. The optional two-way linked library uses
the existing Google and Apple account link.

## Production configuration

On November 28, 2026, Apple Developer associated the Services ID
`gow.ProjectBrink.android` with the primary native App ID `gow.ProjectBrink`
and the production callback. The Cloudflare Worker uses an encrypted signing
key binding to issue short-lived Apple client secrets. Production health and
readiness checks passed. A real Apple sign-in returned to Brink, issued a
session accepted by `/v1/session`, rejected a second redemption of the same
attempt, and rejected the test session after revocation. Release-signed Android
device acceptance remains pending.
The App Store lookup credentials are used on iPhone to link a purchase that
has never been associated with the Brink account.

## November 29 verification

- All 24 targeted Android host tests passed. They covered browser sign-in
  across restart, sign-out and account switching, cancellation during sign-in,
  expired sessions, library import independent of entitlement lookup, and Play
  checkout gating. They exercised checksum failure, truncation, a 4,096-episode
  import, transaction rollback and retry, and compatibility with existing
  import receipts.
- All 111 Sync Worker tests passed. They exercised the native and Android
  sign-in routes with fixture identities, delivered the iPhone library only to
  the matching Apple account, and checked App Store lifetime, subscription,
  grace period, expiry, refund, sandbox, and cross-account ownership cases.
  App Store API responses in these host tests were fixtures.
- Production `/health` and `/ready` returned 200. The entitlement and library
  endpoints both returned 401 without a session. The private transfer bucket
  has seven-day expiry for `apple-library/`. The required D1 tables and the App
  Store lookup secret bindings are present. A real App Store lookup and
  notification delivery remain to be verified.
- The `com.brinkpod.app` 0.1.1 (2) bundle passed R8 and release lint using a
  one-off 5 GiB Gradle heap. Its upload certificate matches the version 1 internal
  bundle. Simulator, UI, and physical-device checks remain pending.
- The Worker deployed with a dedicated `ANDROID_SIGN_IN_LIMITER` namespace.
  Production readiness, authenticated-route protection, Apple authorization
  URL creation, and pending completion passed after deployment. Android uses
  the legacy browser callback. Requiring a browser completion code needs the
  Android App Link client and verification on the Play-signed build.
  [Cloudflare rate-limit namespace settings](https://developers.cloudflare.com/workers/runtime-apis/bindings/rate-limit/).

## Release checklist

1. Confirm or create the Sign in with Apple Services ID in the Brink Apple
   Developer team. Associate it with the primary native app ID
   `gow.ProjectBrink`. Register the domain and the exact HTTPS return URL
   `https://brink-sync.oletigowtham8803.workers.dev/v1/auth/android/apple/callback`
   if retaining the current Worker origin. Keep the native iOS audience enabled.
   [Apple's web setup instructions](https://developer.apple.com/help/account/capabilities/configure-sign-in-with-apple-for-the-web/).
2. Verify the Apple attempts and library transfer D1 migrations. Bind a private
   transfer bucket with seven-day object expiry. Configure
   `ANDROID_APPLE_CLIENT_ID` and `ANDROID_APPLE_CALLBACK_URL` in Worker config.
   Set `ANDROID_APPLE_SIGN_IN_KEY_ID` and `APPLE_TEAM_ID` in configuration and
   store `ANDROID_APPLE_SIGN_IN_KEY` in the Worker secrets store. A rotating
   `ANDROID_APPLE_CLIENT_SECRET` is also supported. For existing purchases,
   configure the separate App Store Server API In-App Purchase credentials and
   verify Server Notifications V2. Run the Worker tests and type check before
   deploying the matching revision.
3. Probe the callback without state again. A safe failed-sign-in HTML page is
   expected and proves only that the configured handler is reachable. With a
   dedicated test Apple Account on a release-signed build, finish the browser
   flow, return, see the signed-in state, restart and see it restored. Verify
   cancellation, offline recovery, expiry, background/foreground return,
   local sign-out, and no token or verifier in browser URLs or app logs.
4. On a physical iPhone and a Play-signed internal Android install, test the
   same Apple Account with Hide My Email and a second Apple Account without a
   purchase. Verify a real already-linked production purchase and a legacy
   purchase first restored and linked from iPhone. Check expiry or refund
   propagation, and verify that the entitled user cannot start Play checkout.
   Confirm the transfer imports without Google. Cover existing Android data,
   cancel and retry, sign-out and account switch, and a large transfer on an
   entry-level phone. Verify the optional two-way link separately.
5. Finish the in-app and public account-deletion paths and verify that data
   deletion, sign-out, and unlinking are clearly distinct. Do not publish a
   build marketing working Apple sign-in until the tests above pass.

The native Android button uses the official Apple Design Resources Left Logo
Medium artwork translated to Android vector XML without cropping the viewport.
Source: [Apple Design Resources](https://developer.apple.com/design/resources/)
and [Sign in with Apple guidelines](https://developer.apple.com/design/human-interface-guidelines/sign-in-with-apple/).
