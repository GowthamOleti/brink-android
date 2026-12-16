package club.cred.brink

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** The default network can exist before Android has verified that it can reach the internet. */
internal object BrinkConnectivity {
    private val cost = MutableStateFlow<Boolean?>(null)
    val metered = cost.asStateFlow()
    private val connected = MutableStateFlow<Boolean?>(null)
    private val connections = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val online = connected.asStateFlow()
    val networkRestored = connections.asSharedFlow()

    fun observe(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        var currentNetwork: Network? = null
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var validatedNetwork: Network? = null

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                currentNetwork = network
                val validated = capabilities.hasInternet()
                connected.value = validated
                if (validated) cost.value = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                if (validated && validatedNetwork != network) connections.tryEmit(Unit)
                validatedNetwork = network.takeIf { validated }
            }

            override fun onLost(network: Network) {
                if (currentNetwork != network) return
                currentNetwork = null
                validatedNetwork = null
                connected.value = false
            }
        }, Handler(Looper.getMainLooper()))
        // Called on the application main thread. Register first so changes during the initial
        // read are queued behind it, including loss of the sampled network.
        val initialNetwork = manager.activeNetwork
        currentNetwork = initialNetwork
        val initial = initialNetwork?.let(manager::getNetworkCapabilities)
        connected.value = initial?.hasInternet() == true
        if (initial?.hasInternet() == true) cost.value = !initial.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun NetworkCapabilities.hasInternet(): Boolean = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
