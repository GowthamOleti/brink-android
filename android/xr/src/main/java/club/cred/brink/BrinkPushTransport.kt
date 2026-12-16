package club.cred.brink

// No Firebase in these builds: new-episode alerts come from the on-device check alone.
internal val brinkPushTransport: BrinkPushTransport? = null

internal suspend fun brinkWakeToken(context: android.content.Context): String? = null
