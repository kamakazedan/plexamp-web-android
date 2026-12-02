package io.github.kamakazedan.plexampweb.downloads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class RangeStreamTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val bytes = ByteArray(100_000) { (it * 7 + it / 251).toByte() }
    private val file: File by lazy { temp.newFile("track.flac").apply { writeBytes(bytes) } }

    /**
     * What WebView reads of a stream an intercepted request is answered with, as Chromium does
     * it (AndroidStreamReaderURLLoader::ParseRange, then InputStreamReader::Seek, which checks
     * the request's range against available() and skips to its start, whatever the answer's
     * status; then it reads to the stream's end): null where it fails the request.
     */
    private fun asWebViewReads(stream: InputStream, rangeHeader: String?): ByteArray? {
        var first = -1L
        var suffix = -1L
        var last = -1L
        if (rangeHeader != null) {
            val m = Regex("^bytes=(\\d*)-(\\d*)$").matchEntire(rangeHeader) ?: return null
            val (a, b) = m.destructured
            if (a.isEmpty()) suffix = b.toLong() else first = a.toLong()
            if (a.isNotEmpty() && b.isNotEmpty()) last = b.toLong()
        }
        val size = stream.available().toLong()
        if (rangeHeader != null && size > 0) {
            // HttpByteRange::ComputeBounds.
            if (suffix >= 0) {
                first = size - minOf(size, suffix)
            } else {
                if (first >= size) return null
                if (last < 0 || last >= size) last = size - 1
            }
        }
        // InputStreamReader::SkipToRequestedRange.
        var toSkip = maxOf(first, 0)
        while (toSkip > 0) {
            val skipped = stream.skip(toSkip)
            if (skipped <= 0) return null
            toSkip -= skipped
        }
        return stream.use { it.readBytes() }
    }

    private fun part(from: Int, to: Int) = bytes.copyOfRange(from, to + 1)

    /** As DownloadServer answers a request: the range it asks for, as a stream. */
    private fun answer(header: String) = RangeStream(file, ByteRange.of(header, bytes.size.toLong())!!)

    @Test
    fun webViewReadsThePartAskedFor() {
        assertArrayEquals(bytes, asWebViewReads(answer("bytes=0-"), "bytes=0-"))
        // The rest of a track, asked for part-way (as its audio does once the track playing
        // has loaded ahead), from before its middle and past it.
        assertArrayEquals(part(3_000, 99_999), asWebViewReads(answer("bytes=3000-"), "bytes=3000-"))
        assertArrayEquals(part(70_000, 99_999), asWebViewReads(answer("bytes=70000-"), "bytes=70000-"))
        // A part with an end, one past the file's end, and the last so many bytes.
        assertArrayEquals(part(500, 1_499), asWebViewReads(answer("bytes=500-1499"), "bytes=500-1499"))
        assertArrayEquals(part(99_000, 99_999), asWebViewReads(answer("bytes=99000-200000"), "bytes=99000-200000"))
        assertArrayEquals(part(99_000, 99_999), asWebViewReads(answer("bytes=-1000"), "bytes=-1000"))
    }

    @Test
    fun thePartAloneIsCutTwice() {
        // How it broke: an answer that's the part already is skipped into again, from twice as
        // far into the file (the track's audio, which had played its first few seconds, then
        // decoded what came as rubbish), and past its middle, not answered at all.
        val alone = { from: Int -> ByteArrayInputStream(part(from, 99_999)) }
        val wrong = asWebViewReads(alone(3_000), "bytes=3000-")!!
        assertArrayEquals(part(6_000, 99_999), wrong)
        assertFalse(wrong.contentEquals(part(3_000, 99_999)))
        assertNull(asWebViewReads(alone(70_000), "bytes=70000-"))
    }

    @Test
    fun readWithoutSkippingItsThePartToo() {
        // (A WebView that didn't skip would get the part's own bytes all the same.)
        assertArrayEquals(part(3_000, 99_999), answer("bytes=3000-").use { it.readBytes() })
        assertArrayEquals(part(500, 1_499), answer("bytes=500-1499").use { it.readBytes() })
        val one = answer("bytes=10-11")
        assertEquals(bytes[10].toInt() and 0xFF, one.read())
        assertEquals(bytes[11].toInt() and 0xFF, one.read())
        assertEquals(-1, one.read())
    }

    @Test
    fun itsSizeCountsTheGapBeforeIt() {
        val stream = answer("bytes=3000-3999")
        assertEquals(4_000, stream.available())
        assertEquals(3_000L, stream.skip(5_000))
        assertEquals(1_000, stream.available())
        // (Past the gap, skipped through the part itself.)
        assertEquals(10L, stream.skip(10))
        assertEquals(990, stream.available())
        assertArrayEquals(part(3_010, 3_999), stream.readBytes())
        assertEquals(0, stream.available())
        assertEquals(0L, stream.skip(10))
    }
}
