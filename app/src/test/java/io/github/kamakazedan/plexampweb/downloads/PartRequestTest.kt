package io.github.kamakazedan.plexampweb.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartRequestTest {
    private val bases = listOf(
        "https://10-0-0-5.abc123.plex.direct:32400",
        "https://player.example.com/pms",
        "https://203-0-113-9.abc123.plex.direct:32400/",
    )
    private val part = "/library/parts/4321/1700000000/file.flac"
    private val query = "?X-Plex-Token=abc&X-Plex-Product=plexamp-web"

    @Test
    fun aTracksFileAtOneOfTheServersAddressesIsItsPart() {
        assertEquals(part, PartRequest.partOf("https://10-0-0-5.abc123.plex.direct:32400$part$query", bases))
        // (Its address as the player's own /pms/, and one given with a / at the end.)
        assertEquals(part, PartRequest.partOf("https://player.example.com/pms$part$query", bases))
        assertEquals(part, PartRequest.partOf("https://203-0-113-9.abc123.plex.direct:32400$part", bases))
        // (Hosts and schemes as any case; the default port, said or not.)
        assertEquals(part, PartRequest.partOf("HTTPS://Player.Example.com:443/pms$part", bases))
    }

    @Test
    fun anythingElseIsnt() {
        // Another server, port, scheme or path.
        assertNull(PartRequest.partOf("https://10-0-0-6.abc123.plex.direct:32400$part", bases))
        assertNull(PartRequest.partOf("https://10-0-0-5.abc123.plex.direct:32401$part", bases))
        assertNull(PartRequest.partOf("http://10-0-0-5.abc123.plex.direct:32400$part", bases))
        assertNull(PartRequest.partOf("https://player.example.com/pmsx$part", bases))
        assertNull(PartRequest.partOf("https://player.example.com$part", bases))
        // Not a track's file: a picture, a converted stream, the server's other answers.
        assertNull(PartRequest.partOf("https://player.example.com/pms/photo/:/transcode?url=/library/metadata/1/thumb", bases))
        assertNull(PartRequest.partOf("https://player.example.com/pms/music/:/transcode/universal/start.m3u8?path=/library/metadata/1", bases))
        assertNull(PartRequest.partOf("https://player.example.com/pms/library/metadata/1?x=/library/parts/1/2/file.flac", bases))
        // One that climbs out of where it says, or can't be read.
        assertNull(PartRequest.partOf("https://player.example.com/pms/library/parts/../../api/x", bases))
        assertNull(PartRequest.partOf("https://player.example.com/pms/library/parts/1 2/file.flac", bases))
        // No addresses given.
        assertNull(PartRequest.partOf("https://player.example.com/pms$part", emptyList()))
    }

    @Test
    fun onlyATrackDownloadedAsItIsIsThatFile() {
        assertTrue(PartRequest.isFileOf("$part|31000000|original", part))
        // Converted (to a lower quality, or as the player can't play it as it is): another file.
        assertFalse(PartRequest.isFileOf("$part|31000000|320", part))
        // Another file of the server's.
        assertFalse(PartRequest.isFileOf("/library/parts/4321/1700000001/file.flac|31000000|original", part))
        assertFalse(PartRequest.isFileOf("${part}x|31000000|original", part))
    }

    @Test
    fun aVersionAsDownloadsMakeItIsMatched() {
        val spec = TrackSpec("9", part, 31_000_000, "flac", 180_000, 900, null)
        assertTrue(PartRequest.isFileOf(DownloadRules.versionOf(spec, DownloadSettings.ORIGINAL), part))
        assertFalse(PartRequest.isFileOf(DownloadRules.versionOf(spec, "320"), part))
        // (One the player can't play as it is is converted, even at Original.)
        val alac = spec.copy(partKey = "/library/parts/4321/1700000000/file.m4a", codec = "alac")
        assertFalse(PartRequest.isFileOf(DownloadRules.versionOf(alac, DownloadSettings.ORIGINAL), alac.partKey))
    }
}
