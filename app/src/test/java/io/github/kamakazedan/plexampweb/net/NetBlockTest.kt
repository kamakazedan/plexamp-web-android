package io.github.kamakazedan.plexampweb.net

import io.github.kamakazedan.plexampweb.net.NetBlock.Reach
import io.github.kamakazedan.plexampweb.net.NetBlock.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class NetBlockTest {
    @Test
    fun anAnswerIsAnAnswer() {
        assertEquals(Reach.ANSWERED, NetBlock.reachOf(null))
    }

    // As Android words them: a firewall rule refusing the app's request, and a look-up
    // refused for want of the app's network permission.
    @Test
    fun thePhoneRefusingSaysSo() {
        val refusals = listOf(
            ConnectException("failed to connect to plex.tv/1.2.3.4 (port 443) from /:: (port 0) after 8000ms: connect failed: EPERM (Operation not permitted)"),
            SocketException("socket failed: EACCES (Permission denied)"),
            SecurityException("Permission denied (missing INTERNET permission?)"),
            IOException("The phone refused the app's request.", SecurityException("Permission denied (missing INTERNET permission?)")),
            IOException("The phone refused the app's request.", SecurityException()),
            SocketException("sendto failed: ECONNABORTED (Operation not permitted)"),
            // (Deep in what a secure connection threw: still the phone.)
            SSLHandshakeException("Handshake failed").apply { initCause(SocketException("connect failed: EPERM (Operation not permitted)")) },
        )
        for (e in refusals) assertEquals(e.toString(), Reach.REFUSED, NetBlock.reachOf(e))
    }

    @Test
    fun nothingAnsweringIsNoAnswer() {
        val silences = listOf(
            UnknownHostException("Unable to resolve host \"plex.tv\": No address associated with hostname"),
            UnknownHostException("Unable to resolve host \"plex.tv\": Non-recoverable failure in name resolution"),
            SocketTimeoutException("failed to connect to plex.tv/1.2.3.4 (port 443) from /10.0.2.16 (port 41234) after 8000ms"),
            ConnectException("failed to connect to /192.168.1.5 (port 32400) from /:: (port 0) after 8000ms: isConnected failed: ECONNREFUSED (Connection refused)"),
            NoRouteToHostException("Host unreachable"),
            SocketException("connect failed: ENETUNREACH (Network is unreachable)"),
            IOException("unexpected end of stream on https://plex.tv/..."),
        )
        for (e in silences) assertEquals(e.toString(), Reach.NO_ANSWER, NetBlock.reachOf(e))
    }

    @Test
    fun aSecureConnectionGoingWrongWasAnswered() {
        // (A hotel's sign-in page in the way, say: the connection got somewhere.)
        assertEquals(Reach.ANSWERED, NetBlock.reachOf(SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.")))
    }

    @Test
    fun aLoopingCauseEnds() {
        val a = IOException("a")
        val b = IOException("b", a)
        a.initCause(b)
        assertEquals(Reach.NO_ANSWER, NetBlock.reachOf(a))
    }

    @Test
    fun webViewRefusals() {
        assertTrue(NetBlock.refusedInWebView("net::ERR_ACCESS_DENIED"))
        assertTrue(NetBlock.refusedInWebView("net::ERR_NETWORK_ACCESS_DENIED"))
        assertFalse(NetBlock.refusedInWebView("net::ERR_NAME_NOT_RESOLVED"))
        assertFalse(NetBlock.refusedInWebView("net::ERR_CONNECTION_TIMED_OUT"))
        assertFalse(NetBlock.refusedInWebView("net::ERR_INTERNET_DISCONNECTED"))
        assertFalse(NetBlock.refusedInWebView(null))
    }

    @Test
    fun androidSayingSoIsBlocked() {
        assertEquals(Verdict.BLOCKED, NetBlock.verdict(osBlocked = true, validated = false, plexTv = Reach.NO_ANSWER, player = Reach.NO_ANSWER))
        assertEquals(Verdict.BLOCKED, NetBlock.verdict(osBlocked = true, validated = true, plexTv = Reach.NO_ANSWER, player = null))
    }

    @Test
    fun androidSayingSoWhileTheAppIsAnsweredIsOutOfDate() {
        // (As the app comes back on screen, Android's word can lag a moment behind.)
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = true, validated = true, plexTv = Reach.ANSWERED, player = null))
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = true, validated = false, plexTv = Reach.NO_ANSWER, player = Reach.ANSWERED))
    }

    @Test
    fun aRefusalIsBlockedWhateverElseAnswered() {
        assertEquals(Verdict.BLOCKED, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.NO_ANSWER, player = Reach.REFUSED))
        // (Some phones block only the home network: the player there, not plex.tv.)
        assertEquals(Verdict.BLOCKED, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.ANSWERED, player = Reach.REFUSED))
        assertEquals(Verdict.BLOCKED, NetBlock.verdict(osBlocked = false, validated = false, plexTv = Reach.REFUSED, player = null))
    }

    @Test
    fun anythingAnsweringIsClear() {
        // Your server away (a player only on your home network, while you're out): not the phone.
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.ANSWERED, player = Reach.NO_ANSWER))
        // plex.tv away, your server not.
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.NO_ANSWER, player = Reach.ANSWERED))
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.ANSWERED, player = null))
    }

    @Test
    fun nothingAnsweringOnAWorkingConnectionIsLikely() {
        assertEquals(Verdict.LIKELY, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.NO_ANSWER, player = Reach.NO_ANSWER))
        assertEquals(Verdict.LIKELY, NetBlock.verdict(osBlocked = false, validated = true, plexTv = Reach.NO_ANSWER, player = null))
    }

    @Test
    fun nothingAnsweringOnAConnectionNotSeenWorkingIsTheConnection() {
        // (Offline, or a hotel's sign-in page: not the phone blocking the app.)
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = false, validated = false, plexTv = Reach.NO_ANSWER, player = Reach.NO_ANSWER))
        assertEquals(Verdict.CLEAR, NetBlock.verdict(osBlocked = false, validated = false, plexTv = Reach.NO_ANSWER, player = null))
    }
}
