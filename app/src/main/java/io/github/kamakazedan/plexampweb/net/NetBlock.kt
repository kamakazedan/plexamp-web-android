package io.github.kamakazedan.plexampweb.net

import javax.net.ssl.SSLException

/**
 * Whether the phone itself is stopping this app's connection, told apart from a
 * connection that's down or a server that's away: from what Android says, and what the
 * app's own requests met (BlockWatch asks). Phones block one app in more than one way.
 * A firewall rule may refuse its requests outright ("Operation not permitted"), which says
 * so. Others drop them, or refuse its look-ups (as Android 13 and later does for an app
 * it's blocking), so nothing answers the app while Android itself, and other apps, get
 * through: that shows only as nothing answering on a connection Android has seen working.
 */
object NetBlock {
    /** What a request met. */
    enum class Reach {
        /** Something answered: any HTTP status, even an error, or a secure connection begun. */
        ANSWERED,

        /** The phone refused to send it. */
        REFUSED,

        /** Nothing answered: no address for the name, no connection, or no reply in time. */
        NO_ANSWER,
    }

    enum class Verdict {
        /** Not the phone: something answered, or the phone's offline. */
        CLEAR,

        /** Nothing answers the app on a connection Android has seen working: the phone, most likely (asked again to be sure). */
        LIKELY,

        /** Android says so, or the phone refused the app's request. */
        BLOCKED,
    }

    /** What a request met, from what it threw: null where it was answered. */
    fun reachOf(error: Throwable?): Reach {
        if (error == null) return Reach.ANSWERED
        val chain = generateSequence(error) { e -> e.cause?.takeIf { it !== e } }.take(MAX_CAUSES).toList()
        // (Android throws SecurityException where an app's look-up is refused for want of
        // its network permission.)
        if (chain.any { it is SecurityException || refusal(it.message) }) return Reach.REFUSED
        // (A secure connection that went wrong once begun: something answered.)
        if (chain.any { it is SSLException }) return Reach.ANSWERED
        return Reach.NO_ANSWER
    }

    /** Whether a WebView's error (its description, "net::ERR_ACCESS_DENIED", say) is the phone refusing the request. */
    fun refusedInWebView(description: CharSequence?): Boolean {
        val text = description?.toString() ?: return false
        return WEBVIEW_REFUSALS.any { text.contains(it) }
    }

    /**
     * Whether the phone is blocking the app: `osBlocked`, Android says so; `validated`,
     * Android has seen its connection reach the internet; and what the app's requests to
     * plex.tv and to the player met (`player` null where there's none yet).
     */
    fun verdict(osBlocked: Boolean, validated: Boolean, plexTv: Reach, player: Reach?): Verdict {
        val reaches = listOfNotNull(plexTv, player)
        return when {
            Reach.REFUSED in reaches -> Verdict.BLOCKED
            // (Whatever Android says: its word is out of date where the app's requests are
            // answered, as it can be for a moment as the app comes back on screen.)
            Reach.ANSWERED in reaches -> Verdict.CLEAR
            osBlocked -> Verdict.BLOCKED
            // (Nothing answered on a connection Android has seen working: not the
            // connection, then. Offline, or behind a hotel's sign-in page, it's not.)
            validated -> Verdict.LIKELY
            else -> Verdict.CLEAR
        }
    }

    private fun refusal(message: String?): Boolean = message != null && REFUSALS.any { message.contains(it) }

    // What Android says as it refuses: "connect failed: EPERM (Operation not permitted)",
    // say, or "socket failed: EACCES (Permission denied)".
    private val REFUSALS = listOf("EPERM", "EACCES", "Operation not permitted", "Permission denied")

    // (Chromium's names: ERR_NETWORK_ACCESS_DENIED where it blames a firewall.)
    private val WEBVIEW_REFUSALS = listOf("ERR_ACCESS_DENIED", "ERR_NETWORK_ACCESS_DENIED")

    private const val MAX_CAUSES = 8
}
