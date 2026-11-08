package club.cred.brink

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.os.BundleCompat
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    private var pendingLaunch by mutableStateOf<BrinkShortcutRequest?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingLaunch = if (savedInstanceState == null) BrinkExternalLaunchIntents.parse(intent) else {
            BundleCompat.getParcelable(savedInstanceState, "brink.launch.pending", Intent::class.java)?.let { restored ->
                BrinkExternalLaunchIntents.parse(restored)?.let { it.copy(token = savedInstanceState.getString("brink.launch.token") ?: it.token,
                    voiceQuery = savedInstanceState.getString("brink.launch.voice")) }
            }
        }
        enableEdgeToEdge()
        setContent { BrinkApp(viewModel(), pendingLaunch) { consumed ->
            if (pendingLaunch?.token == consumed) pendingLaunch = null
        } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingLaunch = BrinkExternalLaunchIntents.parse(intent)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        pendingLaunch?.let {
            outState.putParcelable("brink.launch.pending", BrinkLauncherShortcuts.intent(this, it.target))
            outState.putString("brink.launch.token", it.token)
            it.voiceQuery?.let { query -> outState.putString("brink.launch.voice", query) }
        }
        super.onSaveInstanceState(outState)
    }
}
