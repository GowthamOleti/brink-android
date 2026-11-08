package club.cred.brink

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    private var pendingLaunch by mutableStateOf<BrinkShortcutRequest?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingLaunch = if (savedInstanceState == null) BrinkExternalLaunchIntents.parse(intent)
            else BrinkLaunchRequestState.restore(savedInstanceState)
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
        BrinkLaunchRequestState.save(this, outState, pendingLaunch)
        super.onSaveInstanceState(outState)
    }
}
