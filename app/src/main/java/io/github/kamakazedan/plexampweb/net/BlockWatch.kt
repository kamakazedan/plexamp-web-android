package io.github.kamakazedan.plexampweb.net

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.kamakazedan.plexampweb.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether the phone is blocking the app's connection now (see NetBlock), for the screen to
 * say so. Found out while the app's on screen (`watching`), as it finds it can't connect
 * (`failed`), never otherwise, by asking plex.tv and the player whether the app's requests
 * reach them; and again while it says so (`recheck`), so it clears by itself once the
 * block's lifted. (Not while the app's out of sight: Android 15 stops apps' connections
 * then, which isn't a block to tell anyone about.) Its methods are for the main thread
 * (`scope`'s).
 */
class BlockWatch(
    private val context: Context,
    private val scope: CoroutineScope,
    private val playerUrl: () -> String?,
) {
    private val _blocked = MutableStateFlow(false)

    /** Whether the phone is blocking the app's connection, as last found. */
    val blocked: StateFlow<Boolean> = _blocked.asStateFlow()

    /** The app's on screen: found out only then. */
    var watching = false

    private var checking: Job? = null
    private var checkedAt = Long.MIN_VALUE / 2

    /** Android's own word, as it starts or stops blocking the app (Connectivity.watch; any thread). */
    @Volatile
    private var androidSays = false

    /**
     * A request failed for want of the connection: found out whether that's the phone,
     * unless that's being found out, or was in the last minute, or it says so already
     * (`recheck` finds out again then). `refused`, the phone refused it outright, and
     * `asked`, it was a tap's (signing in, say), are found out at once.
     */
    fun failed(refused: Boolean = false, asked: Boolean = false) {
        if (!watching || _blocked.value || checking?.isActive == true) return
        if (!refused && !asked && SystemClock.elapsedRealtime() - checkedAt < MIN_GAP_MS) return
        check()
    }

    /** Found out again, where it says the phone's blocking the app (as the app's opened, and every so often). */
    fun recheck() {
        if (!watching || !_blocked.value || checking?.isActive == true) return
        check()
    }

    /** As recheck, waiting for the answer. */
    suspend fun recheckNow() {
        recheck()
        checking?.join()
    }

    fun androidSays(blocked: Boolean) {
        androidSays = blocked
        scope.launch { if (blocked) failed(refused = true) else recheck() }
    }

    private fun check() {
        checkedAt = SystemClock.elapsedRealtime()
        checking = scope.launch {
            val (blocked, why) = withContext(Dispatchers.IO) { blockedNow() }
            if (BuildConfig.DEBUG) Log.i(TAG, "blocked: $blocked ($why)")
            _blocked.value = blocked
        }
    }

    private suspend fun blockedNow(): Pair<Boolean, String> {
        // (No connection at all: offline, which the player says itself. Where Android's
        // blocking the app, it hides the connection from it too.)
        if (!Connectivity.isOnline(context) && !androidBlocks()) return false to "offline"
        var verdict = probe()
        if (verdict == NetBlock.Verdict.CLEAR) return false to "clear"
        if (_blocked.value) return true to "still $verdict"
        // Not said yet: asked again to be sure, a moment later (a connection changing, or
        // Android's block on an app out of sight lifting as it comes back, passes). Where
        // nothing answered on a connection Android has seen working, twice more, and
        // longer, with Android asked to check the connection again meanwhile: where it's
        // stopped working (in a tunnel, say, or a router that's lost the internet), Android
        // finds so, and it isn't the phone.
        val seen = mutableListOf(verdict)
        val waits = if (verdict == NetBlock.Verdict.LIKELY) CONFIRM_LIKELY_MS else CONFIRM_BLOCKED_MS
        for (wait in waits) {
            if (verdict == NetBlock.Verdict.LIKELY) Connectivity.reportNoAnswer(context)
            delay(wait)
            verdict = probe()
            seen += verdict
            if (verdict == NetBlock.Verdict.CLEAR) break
        }
        return (verdict != NetBlock.Verdict.CLEAR) to seen.joinToString(", then ")
    }

    private fun androidBlocks() = androidSays || Connectivity.isBlockedByAndroid(context)

    private suspend fun probe(): NetBlock.Verdict {
        val player = playerUrl()
        // (Each in the app's scope, so one still waiting at the deadline is left to end by
        // itself, as no answer.)
        val plexTv = scope.async(Dispatchers.IO) { reach(PLEX_TV) }
        val atPlayer = player?.let { scope.async(Dispatchers.IO) { reach(it) } }
        val deadline = SystemClock.elapsedRealtime() + PROBE_DEADLINE_MS
        val plexTvReach = answer(plexTv, deadline)
        val playerReach = atPlayer?.let { answer(it, deadline) }
        // (What Android says once they're answered, or not: it may have checked the
        // connection again meanwhile.)
        return NetBlock.verdict(
            osBlocked = androidBlocks(),
            validated = Connectivity.isValidated(context),
            plexTv = plexTvReach,
            player = playerReach,
        )
    }

    private suspend fun answer(reach: Deferred<NetBlock.Reach>, deadline: Long): NetBlock.Reach {
        val left = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)
        return withTimeoutOrNull(left) { reach.await() } ?: NetBlock.Reach.NO_ANSWER
    }

    /** What a request for `url`'s first page meets (nothing of yours sent: no sign-in, nor id). */
    private fun reach(url: String): NetBlock.Reach {
        val error = try {
            Http.request(url, method = "HEAD", maxBytes = 64 shl 10, connectTimeoutMs = PROBE_TIMEOUT_MS, readTimeoutMs = PROBE_TIMEOUT_MS)
            null
        } catch (e: Exception) {
            e
        }
        val reach = NetBlock.reachOf(error)
        // (In test builds only: the address is yours.)
        if (BuildConfig.DEBUG) Log.i(TAG, "$url: $reach${error?.let { " ($it)" }.orEmpty()}")
        return reach
    }

    private companion object {
        const val TAG = "BlockWatch"
        const val PLEX_TV = "https://plex.tv/"
        const val PROBE_TIMEOUT_MS = 8000

        /** The most a probe waits for both answers (a name with several addresses is tried at each in turn). */
        const val PROBE_DEADLINE_MS = 10_000L

        /** Between checks the page's failed requests ask for: it asks its server every 30 s while it can't reach it. */
        const val MIN_GAP_MS = 60_000L

        /** Before asking again, to be sure: time for Android to check the connection, where it's asked to. */
        val CONFIRM_LIKELY_MS = listOf(10_000L, 20_000L)
        val CONFIRM_BLOCKED_MS = listOf(3000L)
    }
}
