# Proposed Android privacy policy additions

Reviewable copy for the owner of `https://www.gowthamoleti.com/brink/privacy`.
These additions have **not** been published. Integrate them with the existing policy,
confirm the support contact and retention statements, and update its revision date.

## Optional Google sign-in

You can use Brink without signing in. If you choose Google sign-in, Google shares
your email address, name and profile picture with Brink. Brink uses these details to
display your account and to keep your optional Google Drive backup connection linked
to the same account. These profile details are stored on your device and are excluded
from Android system backup and device transfer. Brink sends the Google ID token
to its sign-in service to verify your account. The service derives an account
identifier and issues a revocable session; it does not store the Google token in
the account record. Brink keeps its session encrypted on this Android device.
Separate Google Drive access tokens are used in memory and not saved by Brink.

Brink's use and transfer of information received from Google APIs will adhere to the
[Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy),
including its Limited Use requirements.

## Optional Google Drive backups

Google Drive backup is a separate, optional connection. Brink requests access only
to its own hidden application-data folder in your Drive. It cannot browse your other
Drive files with this permission. When you back up your library, a recovery snapshot
is uploaded directly from your device to Google Drive. It contains the saved library,
listening progress and preferences shown in the backup preview. It can contain private
podcast feed addresses; treat these snapshots as personal data. Imported audio bytes,
downloaded episode files and Google sign-in details are not included in the snapshot.

Automatic backups are opt-in and subject to Android's background scheduling. Brink
normally retains the latest three successful snapshots; additional snapshots can
remain if cleanup fails. Google stores these snapshots under its own terms and privacy
policy. Brink does not add end-to-end encryption to Drive backups.

## Paired watch copies

If you save an episode on a paired Wear OS watch, Brink can copy the phone's downloaded
audio directly to that watch through Google's Wear Data Layer. This includes private
podcast downloads you select. Automatic progress synchronization exchanges playback
position, completion state and listening time for saved watch episodes. These features
do not use a Brink backend. Removing a saved watch episode removes its watch copy;
the phone's copy is managed separately.

## Disconnecting and deleting data

Signing out removes Brink's saved Google profile and session from this device,
stops automatic Drive backups, and attempts to revoke the corresponding session and
Drive authorization. Signing out does not delete the Brink account. Your local podcast library
and existing Drive snapshots are retained. Disconnecting Drive likewise stops future
backups without deleting existing snapshots. You can remove the app's hidden Drive
data using Google Drive's application-management settings. You can also revoke Brink's
access through your Google Account's third-party connections settings.

Uninstalling Brink removes its private local app data, subject to Android's normal
uninstall behavior. Copies you explicitly exported or shared, and snapshots already
stored in Drive, remain until you delete them in their respective destinations.

Use the contact information in the policy for privacy questions. Do not state that
Brink automatically deletes existing cloud backups when an account is disconnected.
