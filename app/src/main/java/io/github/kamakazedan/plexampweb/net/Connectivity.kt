package io.github.kamakazedan.plexampweb.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo

/**
 * The phone's connection: whether it's online, on Wi-Fi (or another connection that isn't
 * paid for by the megabyte), and whether Android is blocking the app's.
 */
object Connectivity {
    fun isUnmetered(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return unmetered(caps)
    }

    /** Whether the phone's connection is Wi-Fi (for keeping Wi-Fi up while music plays: see MediaBridge). */
    fun isWifi(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return online(caps)
    }

    /** Whether Android has seen the phone's connection reach the internet (its own check, which an app's block doesn't stop). */
    fun isValidated(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return online(caps) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * Whether Android says it's blocking this app's connection (battery or data saver
     * rules, say). (NetworkInfo's the one place it says so on every version: deprecated,
     * but it still does.) Blocks of the phone maker's own often go unsaid: see NetBlock.
     */
    @Suppress("DEPRECATION")
    fun isBlockedByAndroid(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.activeNetworkInfo?.detailedState == NetworkInfo.DetailedState.BLOCKED
    }

    /** Tells Android the app's requests get no answer on the phone's connection, so it checks the connection again. */
    fun reportNoAnswer(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val network = manager.activeNetwork ?: return
        try {
            manager.reportNetworkConnectivity(network, false)
        } catch (e: RuntimeException) {
            // (Only a hint: where Android won't take it, the check goes on without.)
        }
    }

    /**
     * Calls `onChange` (on a background thread) as the phone's connection changes: whether
     * it's online, and whether it's Wi-Fi (or the like), and working. And `onBlocked` as
     * Android starts or stops blocking this app's connection (Android 10 and later).
     */
    fun watch(context: Context, onBlocked: (Boolean) -> Unit, onChange: (online: Boolean, unmetered: Boolean) -> Unit) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                onChange(online(caps), unmetered(caps))
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                onBlocked(blocked)
            }

            // (No connection to take its place: offline.)
            override fun onLost(network: Network) {
                onBlocked(false)
                val caps = manager.getNetworkCapabilities(manager.activeNetwork)
                onChange(caps != null && online(caps), caps != null && unmetered(caps))
            }
        })
    }

    private fun online(caps: NetworkCapabilities) = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

    // (Validated: it's been seen to reach the internet, so not a hotel's sign-in page.)
    private fun unmetered(caps: NetworkCapabilities) =
        online(caps) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
