package club.cred.brink

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle

/** Launcher aliases can be disabled while Brink is open. The app task belongs to MainActivity. */
class BrinkLauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launch = Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(launch)
        finish()
    }
}
