# Brink Android: Account deletion request route

Draft only. Do not list an unverified URL in Google Play or claim deletion is live.

## Public page copy

**Request deletion of your Brink: Podcast Player account**

You can request deletion even if you’ve already uninstalled Brink. Email support@trybrink.app with the subject **Brink account deletion** from the email address you use to sign in. If you used Sign in with Apple and chose Hide My Email, tell us you used it so we can help verify the account. Do not send passwords, verification codes, payment details, identity documents or private feed links.

We’ll verify the request and confirm what we delete and what, if anything, needs to be retained. Uninstalling the app or signing out does not delete your account. Files you exported and backups you saved to your own Google Drive are managed separately. If you have an active subscription, manage it in the store you purchased it from; requesting account deletion does not automatically cancel a store subscription.

## Before publishing

- Confirm support ownership, identity verification (including Apple relay), expected response/completion time, retained data and reasons, and which backup copy is user-managed. Add the actual completion and retention statement before publishing.
- Match Play Data safety disclosures to the shipped build and its real services. Verify deletion of associated cloud data and provider processing; do not promise cloud deletion from local sign-out. Billing records or subscriptions must not be conflated with the account.
- The current Android source presents **Delete account** under **Profile → Account** when a Google or Apple account is signed in. Verify that native action on the Play-signed build and confirm the public HTTPS request page separately.
- Verify public page and mail-request mechanism without an installed app; verify the Android entry on a Play-signed build. Use separate disposable Google-only and Apple-only test identities to test request receipt, ownership verification, session invalidation and associated data cleanup. Do not change actual owner or customer accounts. Verify which non-mobile surfaces can rely on the same discoverable public request page.
- Verify support can give two distinct updates: **Request received** and **Deletion complete**. The pinned Worker source returns HTTP 202 with `deletionPending: true` while cleanup is outstanding. HTTP 200 indicates the Worker job cleared; verify associated data and required provider cleanup before claiming completion. The pinned source does not prove current deployment behavior. Verify support can complete the request before entering the URL in Console.

[Google Play: account deletion requirements](https://support.google.com/googleplay/android-developer/answer/13327111)
