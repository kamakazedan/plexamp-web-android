package io.github.kamakazedan.plexampweb.downloads

import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Part of a file (`range`), as the stream a request for it is answered with (see
 * DownloadServer).
 *
 * WebView applies a request's Range header itself to the stream it's answered with, whatever
 * the answer's status (Chromium's AndroidStreamReaderURLLoader, InputStreamReader::Seek): it
 * checks the range against available(), skip()s to where the range starts, and reads on from
 * there. An answer that's the part already would be cut a second time: read from twice as far
 * into the file, or, from past its middle, not at all. A track's audio asks for the rest of it
 * part-way (once the next track, loaded ahead, starts playing, say), so the track broke a few
 * seconds in.
 *
 * So the part comes after a gap as long as where it starts, which skip() passes over without
 * reading and available() counts: WebView skips the gap, and reads the part. read() gives
 * only the part's own bytes, so a WebView that didn't skip would get the right ones too.
 */
class RangeStream(file: File, range: ByteRange) : InputStream() {
    private val input = FileInputStream(file).also { it.channel.position(range.start) }

    /** What's still to be skipped before the part: as long as where it starts, at first. */
    private var gap = range.start

    /** What's still to be read of the part. */
    private var left = range.length

    override fun read(): Int {
        if (left <= 0) return -1
        return input.read().also { if (it >= 0) left-- }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (left <= 0) return -1
        val n = input.read(b, off, minOf(len.toLong(), left).toInt())
        if (n > 0) left -= n
        return n
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        if (gap > 0) {
            val skipped = minOf(n, gap)
            gap -= skipped
            return skipped
        }
        // (Past the gap: through the part itself, as a file's stream would be.)
        val skipped = input.skip(minOf(n, left)).coerceAtLeast(0)
        left -= skipped
        return skipped
    }

    override fun available(): Int = minOf(gap + minOf(input.available().toLong(), left), Int.MAX_VALUE.toLong()).toInt()

    override fun close() = input.close()
}
