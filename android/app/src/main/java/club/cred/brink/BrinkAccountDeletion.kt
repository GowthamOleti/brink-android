package club.cred.brink

import androidx.annotation.StringRes

/**
 * Where a Delete account request ended. `DELETE /v1/account` on the sync Worker queues the deletion, revokes every
 * session for the account and removes its server data: at once (HTTP 200) or in the background (HTTP 202,
 * `deletionPending`), retried every minute until done.
 */
internal enum class BrinkAccountDeletionOutcome(@StringRes val message: Int) {
    Deleted(R.string.brink_account_deleted),
    Pending(R.string.brink_account_delete_pending),
    /** The session was missing, expired or refused, so nothing could be deleted with it. */
    SignInAgain(R.string.brink_account_delete_sign_in_again),
    /** The request didn't reach the server or it failed there. The account stays signed in to retry. */
    Failed(R.string.brink_account_delete_failed),
}

internal object BrinkAccountDeletionPolicy {
    fun completed(pending: Boolean) = if (pending) BrinkAccountDeletionOutcome.Pending else BrinkAccountDeletionOutcome.Deleted

    /** [status] is the HTTP status of a refused request, or null when the request never got a response. */
    fun failed(status: Int?) = if (status == 401 || status == 403) BrinkAccountDeletionOutcome.SignInAgain
        else BrinkAccountDeletionOutcome.Failed

    /** Only a deletion that couldn't reach the server leaves the account signed in on this phone. */
    fun signsOut(outcome: BrinkAccountDeletionOutcome) = outcome != BrinkAccountDeletionOutcome.Failed

    /**
     * Accounts start selected in the confirmation. The Apple account is also Brink on iPhone's account, so it is
     * preselected only when it is the one account signed in here.
     */
    fun preselected(google: Boolean, apple: Boolean): Pair<Boolean, Boolean> = google to (apple && !google)

    fun canConfirm(deleteGoogle: Boolean, deleteApple: Boolean, busy: Boolean) = !busy && (deleteGoogle || deleteApple)
}
