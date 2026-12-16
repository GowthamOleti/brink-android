package club.cred.brink

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Launcher aliases can be disabled while Brink is open. The app task belongs to MainActivity. */
class BrinkLauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Stay in the launcher task. MainActivity is singleTop, so reuse it if it is already here.
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }
}
