package club.cred.brink.wear

import android.app.Activity
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.input.RemoteInputIntentHelper

private const val QUERY = "brink.watch.library.query"

@Composable
internal fun rememberBrinkWatchSearch(@StringRes prompt: Int, onSearch: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val label = stringResource(prompt)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.let(RemoteInput::getResultsFromIntent)?.getCharSequence(QUERY)?.toString()
                ?.trim()?.takeIf(String::isNotBlank)?.let(onSearch)
        }
    }
    return {
        val input = RemoteInput.Builder(QUERY).setLabel(label).build()
        val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(input))
        try { launcher.launch(intent) }
        catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.brink_watch_search_input_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
}
