package net.exyz.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/** Maps ConnectivityManager default-network transitions to deduplicated recovery events. */
internal class NetworkRecoveryTracker(
    initialNetwork: Any? = null,
    initialUsable: Boolean = false,
) {
    private var activeNetwork: Any? = initialNetwork
    private var activeUsable: Boolean = initialNetwork != null && initialUsable

    @Synchronized
    fun onAvailable(network: Any) {
        if (network != activeNetwork) {
            activeNetwork = network
            activeUsable = false
        }
    }

    @Synchronized
    fun onCapabilitiesChanged(network: Any, hasInternet: Boolean, isValidated: Boolean): Boolean {
        val usable = hasInternet && isValidated
        val wasUsable = activeUsable
        val previousNetwork = activeNetwork
        activeNetwork = network
        activeUsable = usable
        return usable && (!wasUsable || previousNetwork != network)
    }

    @Synchronized
    fun onLost(network: Any) {
        if (network == activeNetwork) {
            activeNetwork = null
            activeUsable = false
        }
    }

    @Synchronized
    fun onUnavailable() {
        activeNetwork = null
        activeUsable = false
    }
}

internal interface NetworkRecoveryMonitor {
    fun start(onRecovered: () -> Unit): () -> Unit
}

internal object NoOpNetworkRecoveryMonitor : NetworkRecoveryMonitor {
    override fun start(onRecovered: () -> Unit): () -> Unit = {}
}

internal class AndroidNetworkRecoveryMonitor(
    context: Context,
) : NetworkRecoveryMonitor {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun start(onRecovered: () -> Unit): () -> Unit {
        val manager = connectivity ?: return {}
        val initial = manager.activeNetwork
        val tracker = NetworkRecoveryTracker(
            initialNetwork = initial,
            initialUsable = initial?.let(manager::getNetworkCapabilities).isUsableInternet(),
        )
        val callback = createCallback(tracker, onRecovered)
        var registered = true
        manager.registerDefaultNetworkCallback(callback)
        return {
            if (registered) {
                registered = false
                try {
                    manager.unregisterNetworkCallback(callback)
                } catch (_: IllegalArgumentException) {
                    // Already unregistered by the platform.
                }
            }
        }
    }

    internal companion object {
        fun createCallback(
            tracker: NetworkRecoveryTracker,
            onRecovered: () -> Unit,
        ): ConnectivityManager.NetworkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                tracker.onAvailable(network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (tracker.onCapabilitiesChanged(
                        network = network,
                        hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    )
                ) {
                    onRecovered()
                }
            }

            override fun onLost(network: Network) {
                tracker.onLost(network)
            }

            override fun onUnavailable() {
                tracker.onUnavailable()
            }
        }
    }
}

internal fun NetworkCapabilities?.isUsableInternet(): Boolean =
    this != null &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
