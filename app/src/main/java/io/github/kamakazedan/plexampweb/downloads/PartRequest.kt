package io.github.kamakazedan.plexampweb.downloads

import io.github.kamakazedan.plexampweb.gui.GuiRefs
import java.net.URI

/**
 * The player asking its server for a track's file as it is (its part, /library/parts/…),
 * as it does to stream one: see Downloads.partOnPhone, which has one that's downloaded
 * as it is played from the phone instead.
 */
object PartRequest {
    /** In every such address (looked for first: WebView asks about every request). */
    const val MARK = "/library/parts/"

    /**
     * The part `url` asks for, as the server names it (a track's partKey: /library/parts/…),
     * where `url` is at one of `bases` (the server's addresses, as the player gave them: see
     * DownloadAccount.uris), or null.
     */
    fun partOf(url: String, bases: List<String>): String? {
        if (!url.contains(MARK)) return null
        val u = try {
            URI(url)
        } catch (e: Exception) {
            return null
        }
        for (base in bases) {
            val b = try {
                URI(base.trimEnd('/') + "/")
            } catch (e: Exception) {
                continue
            }
            val rel = GuiRefs.relative(b, u.scheme, u.host, u.port, u.rawPath) ?: continue
            if (rel.startsWith(MARK.substring(1))) return "/$rel"
        }
        return null
    }

    /** Whether a track downloaded as `version` (see DownloadRules.versionOf) is `part`'s file as it is (not converted). */
    fun isFileOf(version: String, part: String): Boolean =
        version.startsWith("$part|") && version.endsWith("|${DownloadSettings.ORIGINAL}")
}
