package app.er605manager

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.io.IOException
import java.net.Socket
import java.net.URL
import java.net.URLConnection

/**
 * Keeps the way to the router open. Android prefers mobile data, or leaves Wi-Fi, when Wi-Fi has no
 * internet, which is just what happens while the router restarts. Asking for Wi-Fi keeps it connected,
 * and the app then uses it directly.
 */
class HomeNetwork(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var wifi: Network? = null
    private var callbacks = emptyList<ConnectivityManager.NetworkCallback>()

    private fun defaultHas(vararg kinds: Int): Boolean {
        val now = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return kinds.any(now::hasTransport)
    }

    val onVpn get() = defaultHas(NetworkCapabilities.TRANSPORT_VPN)
    val onWifi get() = wifi != null || defaultHas(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)

    /** [onChange] is called on another thread. */
    fun start(onChange: () -> Unit) {
        if (callbacks.isNotEmpty()) return
        val hold = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifi = network
                onChange()
            }

            override fun onLost(network: Network) {
                if (wifi == network) wifi = null
                onChange()
            }
        }
        // Notices a VPN coming up, or a move from one Wi-Fi to another.
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChange()
            override fun onLost(network: Network) = onChange()
        }
        // Without these the app still works over whatever network Android picks.
        runCatching {
            manager.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), hold)
            callbacks += hold
        }
        runCatching {
            manager.registerDefaultNetworkCallback(watch)
            callbacks += watch
        }
    }

    fun stop() {
        callbacks.forEach { runCatching { manager.unregisterNetworkCallback(it) } }
        callbacks = emptyList()
        wifi = null
    }

    /** Wi-Fi, but only when Android would otherwise use mobile data. A VPN may be the only way home, so it stays. */
    private fun detour() = wifi.takeUnless {
        defaultHas(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun open(url: URL): URLConnection = try {
        detour()?.openConnection(url)
    } catch (_: IOException) {
        null
    } ?: url.openConnection()

    fun socket(): Socket = Socket().also { socket ->
        try {
            detour()?.bindSocket(socket)
        } catch (_: IOException) {
            // The network just went away, and connecting will say so.
        }
    }
}
