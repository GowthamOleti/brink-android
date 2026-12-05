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

Google Drive backup is a separate, optional connection. On the Android phone beta, choose
**Connect Google Drive** in **Library Backup** and approve the permission to view saved versions
or make a backup. Signing in to Brink does not open Drive or restore a library. Brink requests access only
to its own hidden application-data folder in your Drive. It cannot browse your other
Drive files with this permission. When you back up your library, a recovery snapshot
is uploaded directly from your device to Google Drive. It contains the saved library,
listening progress and preferences shown in the backup preview. It can contain private
podcast feed addresses. Downloaded podcast copies and Google sign-in details are excluded.
If you turn on **Back up imported audio**, Brink can also store copies of audio files you
imported. Turning this off stops new audio uploads and can leave copies in earlier backups.

In the Android phone beta, Brink uploads a Drive backup when you choose **Back up now**.
Brink keeps the latest three verified snapshots per installation and the latest snapshot of
each day within the latest seven days of saved versions. Additional versions can remain if
cleanup fails. You can choose a saved version by its date and source before restoring it.
Google stores the backups under its terms and privacy policy. Brink does not add end-to-end
encryption to Drive backups.

Android may also back up a trimmed library using the device’s system backup settings.
Android device-to-device transfer can include the local library database. Both paths exclude
Brink’s Google profile and Drive connection settings.

## Paired watch copies

If you save an episode on a paired Wear OS watch, Brink can copy the phone's downloaded
audio directly to that watch through Google's Wear Data Layer. This includes private
podcast downloads you select. Automatic progress synchronization exchanges playback
position, completion state and listening time for saved watch episodes. These features
do not use a Brink backend. Removing a saved watch episode removes its watch copy;
the phone's copy is managed separately.

## Disconnecting and deleting data

On Android, open **Profile → Account → Delete account** to request deletion of your
Brink account and its associated server data. The app confirms the request and can
show that cleanup is still in progress. If you have already uninstalled Brink,
use the public account-deletion request page once its address is published.

Signing out removes Brink's saved Google profile and session from this device and attempts
to revoke the corresponding session and Drive authorization. Signing out does not delete the Brink account. Your local podcast library
and existing Drive snapshots are retained. Disconnecting Drive likewise stops future
backups without deleting existing snapshots. You can remove the app's hidden Drive
data using Google Drive's application-management settings. You can also revoke Brink's
access through your Google Account's third-party connections settings.

Uninstalling Brink removes its private local app data, subject to Android's normal
uninstall behavior. Copies you explicitly exported or shared, and snapshots already
stored in Drive, remain until you delete them in their respective destinations.

Use the contact information in the policy for privacy questions. Do not state that
Brink automatically deletes existing cloud backups when an account is disconnected.
