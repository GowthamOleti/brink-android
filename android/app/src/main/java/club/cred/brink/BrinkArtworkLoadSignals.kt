package club.cred.brink

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.MutableIntState
import coil3.memory.MemoryCache
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Only mounted palette consumers subscribe. Image completions cannot accumulate library IDs. */
internal object BrinkArtworkLoadSignals {
    private val consumers = mutableMapOf<String, MutableSet<MutableIntState>>()
    private val imageKeys = LinkedHashMap<String, MemoryCache.Key>(96, .75f, true)
    private val connections = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val networkRestored = connections.asSharedFlow()

    fun observeConnectivity(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var validatedNetwork: Network? = null

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    if (validatedNetwork != network) {
                        validatedNetwork = network
                        connections.tryEmit(Unit)
                    }
                } else if (validatedNetwork == network) validatedNetwork = null
            }

            override fun onLost(network: Network) {
                if (validatedNetwork == network) validatedNetwork = null
            }
        })
    }

    fun key(resource: Int, url: String): String = "$resource|$url"
    fun placeholder(key: String): MemoryCache.Key? = imageKeys[key]
    fun subscribe(key: String, state: MutableIntState) { consumers.getOrPut(key) { mutableSetOf() }.add(state) }
    fun unsubscribe(key: String, state: MutableIntState) {
        consumers[key]?.let { values -> if (values.remove(state) && values.isEmpty()) consumers.remove(key) }
    }
    fun loaded(key: String, imageKey: MemoryCache.Key? = null) {
        if (imageKey != null) {
            imageKeys[key] = imageKey
            if (imageKeys.size > 96) imageKeys.remove(imageKeys.keys.first())
        }
        consumers[key]?.toList()?.forEach { it.intValue++ }
    }
}
