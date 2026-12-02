package io.github.kamakazedan.plexampweb.downloads

import org.json.JSONObject

/**
 * Brings downloads up to date with the server: each playlist as it is there now (tracks
 * added, and tracks gone let go), each track's file as it is now (one changed on the
 * server, or wanted at another quality, downloaded again), and their albums' covers.
 * Playlists go in the order they were added. A track that won't fit (see `room`) is left
 * out, and its playlists say so; one the server won't give is tried again next time.
 *
 * Blocking: run off the main thread, one at a time.
 */
class DownloadSync(
    private val store: DownloadStore,
    private val source: PlexSource,
    private val settings: DownloadSettings,
    /** The bytes downloads may take still: the phone's free space, less what it keeps for itself. */
    private val room: () -> Long,
    private val playable: Set<String> = DownloadRules.PLAYABLE,
    private val clock: () -> Long = System::currentTimeMillis,
    private val stopped: () -> Boolean = { false },
    private val onProgress: (Progress) -> Unit = {},
) {
    /**
     * What it's doing: asking the server about `playlist` (`checking`), or downloading its
     * tracks, `done` of its `total` on the phone as they should be (counted as Settings ›
     * Downloads counts a playlist's). `playlist` is null while it's neither (starting, say).
     */
    data class Progress(val playlist: String?, val done: Int = 0, val total: Int = 0, val checking: Boolean = false)

    enum class Outcome {
        /** Up to date (save for what didn't fit, or didn't come: see each playlist's problem). */
        DONE,

        /** The server couldn't be reached: tried again later. */
        RETRY,

        /** The server refused the sign-in: nothing more till the player gives a new one. */
        SIGN_IN,

        /** Called off part-way. */
        STOPPED,
    }

    fun run(): Outcome {
        // (Again where a playlist was added or removed meanwhile.)
        repeat(MAX_ROUNDS) {
            val generation = store.generation
            val outcome = try {
                pass()
            } catch (e: PlexSource.Unreachable) {
                Outcome.RETRY
            } catch (e: PlexSource.SignInRefused) {
                Outcome.SIGN_IN
            } catch (e: PlexSource.Stopped) {
                Outcome.STOPPED
            } finally {
                store.flush()
            }
            if (outcome != Outcome.DONE || store.generation == generation) return outcome
        }
        return Outcome.DONE
    }

    private fun pass(): Outcome {
        refresh()
        store.removeUnwanted()
        store.flush()
        val index = store.index()
        val queue = toDownload(index)
        val counts = Counting(index, queue)
        val problems = HashMap<String, String?>()
        index.playlists.forEach { problems[it.id] = null }
        var troubleInARow = 0
        var lastFlush = clock()
        for (item in queue) {
            if (stopped()) throw PlexSource.Stopped()
            val kbps = DownloadRules.kbpsFor(item.spec, settings.quality, playable)
            if (DownloadRules.estimate(item.spec, kbps) > room()) {
                item.playlists.forEach { problems[it] = SavedPlaylist.SPACE }
            } else {
                // (The first playlist it's in: the one the queue's got to.)
                onProgress(counts.of(item.playlists.first()))
                try {
                    if (fetch(item.spec, kbps)) counts.got(item.spec.id)
                    troubleInARow = 0
                } catch (e: Exception) {
                    if (e is PlexSource.Unreachable || e is PlexSource.SignInRefused || e is PlexSource.Stopped) throw e
                    item.playlists.forEach { if (problems[it] == null) problems[it] = SavedPlaylist.FAILED }
                    // (Trouble with the connection, not this track, time after time: the server's tried again later.)
                    val trackOnly = e is PlexSource.TrackFailed || e is TsDemuxer.NotAudio
                    if (!trackOnly && ++troubleInARow >= MAX_TROUBLE) throw PlexSource.Unreachable(e)
                }
            }
            if (clock() - lastFlush > FLUSH_MS) {
                store.flush()
                lastFlush = clock()
            }
        }
        store.setProblems(problems)
        store.update { it.copy(syncedAt = clock()) }
        return Outcome.DONE
    }

    // Each playlist as the server has it now (unless it was asked about only just now). One
    // the server says is gone, or says has lost more than half of its tracks on the phone,
    // stays as it is till the server says so again, an hour or more later: a server that
    // answers wrongly for a while (part-way through a scan or an upgrade, say) deletes
    // nothing. Gone from the server then, it's gone from the phone too.
    private fun refresh() {
        for (p in store.index().playlists) {
            if (stopped()) throw PlexSource.Stopped()
            if (clock() - p.checkedAt in 0 until FRESH_MS) continue
            onProgress(Progress(p.id, checking = true))
            val now = try {
                source.playlist(p.id)
            } catch (e: Exception) {
                if (e is PlexSource.Unreachable || e is PlexSource.SignInRefused || e is PlexSource.Stopped) throw e
                continue // (As it was last time, for now.)
            }
            val index = store.index()
            val tracks = now?.let { tracksOf(it, index) }
            if (tracks == null || losesMost(p, tracks, index)) {
                val since = clock() - p.doubtedAt
                if (p.doubtedAt == 0L || since < 0) store.doubt(p.id)
                if (p.doubtedAt == 0L || since !in DOUBT_MS..Long.MAX_VALUE) continue
            }
            if (now == null || tracks == null) store.removePlaylist(p.id) else store.refreshPlaylist(p.id, now.title, tracks, now.json)
        }
    }

    // A playlist's tracks as the server has them now: those with a file to download, and
    // those without one just now (as the server can describe a track part-way through a
    // scan) that are on the phone already, which stay as they are.
    private fun tracksOf(now: FetchedPlaylist, index: DownloadIndex): List<String> {
        val downloadable = now.tracks.mapTo(HashSet()) { it.id }
        return trackIdsIn(now.json).filter { it in downloadable || it in index.tracks }
    }

    // Whether `tracks` leaves out more than half of a playlist's tracks on the phone.
    private fun losesMost(p: SavedPlaylist, tracks: List<String>, index: DownloadIndex): Boolean {
        val onPhone = p.tracks.filterTo(HashSet()) { it in index.tracks }
        val kept = tracks.toHashSet()
        return onPhone.count { it !in kept } * 2 > onPhone.size
    }

    private class Wanted(val spec: TrackSpec, val playlists: MutableList<String>)

    // Each playlist's tracks on the phone as they should be, as the queue goes: counted as
    // Settings › Downloads counts a playlist's (a track it has twice, twice).
    private class Counting(index: DownloadIndex, queue: List<Wanted>) {
        private val total = HashMap<String, Int>()
        private val done = HashMap<String, Int>()

        /** Each track still to come: the playlists it's in, once for each time it's there. */
        private val within = HashMap<String, MutableList<String>>()

        init {
            val coming = queue.mapTo(HashSet()) { it.spec.id }
            for (p in index.playlists) {
                total[p.id] = p.tracks.size
                var have = 0
                for (id in p.tracks) {
                    when {
                        id in coming -> within.getOrPut(id) { ArrayList() } += p.id
                        id in index.tracks -> have++
                    }
                }
                done[p.id] = have
            }
        }

        fun of(playlist: String) = Progress(playlist, done[playlist] ?: 0, total[playlist] ?: 0)

        /** A track's on the phone now, as it should be. */
        fun got(track: String) {
            within.remove(track)?.forEach { done[it] = (done[it] ?: 0) + 1 }
        }
    }

    // Tracks not on the phone as they should be (or not at all), each once, in the playlists' order.
    private fun toDownload(index: DownloadIndex): List<Wanted> {
        val queue = LinkedHashMap<String, Wanted>()
        for (p in index.playlists) {
            for (spec in specsIn(store.playlistJson(p.id))) {
                if (!needed(spec, index, settings, playable)) continue
                val wanted = queue.getOrPut(spec.id) { Wanted(spec, ArrayList()) }
                if (p.id !in wanted.playlists) wanted.playlists += p.id
            }
        }
        return queue.values.toList()
    }

    // Whether it's kept (it isn't where no playlist wants it any more).
    private fun fetch(spec: TrackSpec, kbps: Int?): Boolean {
        val version = DownloadRules.versionOf(spec, settings.quality, playable)
        val part = store.partFile(spec.id, version)
        val extension = if (kbps == null) {
            source.download(spec, part) {}
            DownloadRules.extensionOf(spec.partKey)
        } else {
            source.convert(spec, kbps, part) {}
        }
        if (part.length() == 0L) {
            part.delete()
            throw PlexSource.TrackFailed("The server gave an empty file.")
        }
        val name = store.fileName(spec.id, version, extension)
        val saved = SavedTrack(spec.id, name, part.length(), DownloadRules.mimeOf(name), version, spec.cover)
        if (!store.commit(saved, part)) return false
        spec.cover?.let(::fetchCover)
        return true
    }

    // An album's cover, once (best effort: one that doesn't come is asked for next time).
    private fun fetchCover(path: String) {
        if (path in store.index().covers || room() < COVER_ROOM) return
        val part = store.coverPart(path)
        try {
            source.cover(path, part)
            store.putCover(path, part)
        } catch (e: Exception) {
            part.delete()
            if (e is PlexSource.Unreachable || e is PlexSource.SignInRefused || e is PlexSource.Stopped) throw e
        }
    }

    companion object {
        /**
         * Every track's id in a playlist's JSON, in its order: those with a file to download,
         * and those without one (see specsIn).
         */
        fun trackIdsIn(json: String?): List<String> {
            val items = json?.let { runCatching { JSONObject(it).optJSONArray("items") }.getOrNull() } ?: return emptyList()
            return (0 until items.length()).mapNotNull { i ->
                items.optJSONObject(i)?.takeIf { it.optString("type") == "track" }?.optString("ratingKey")?.takeIf { DownloadStore.ID.matches(it) }
            }
        }

        /** The tracks in a playlist's JSON, as it's kept (see DownloadStore.playlistJson). */
        fun specsIn(json: String?): List<TrackSpec> {
            val items = json?.let { runCatching { JSONObject(it).optJSONArray("items") }.getOrNull() } ?: return emptyList()
            return (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let(TrackSpec::of) }
        }

        /**
         * Whether a track's to be downloaded: it isn't on the phone, or not as it should be now
         * (downloaded at another quality, or not as it was downloaded: see DownloadStore.recheck).
         */
        fun needed(spec: TrackSpec, index: DownloadIndex, settings: DownloadSettings, playable: Set<String> = DownloadRules.PLAYABLE): Boolean {
            val saved = index.tracks[spec.id] ?: return true
            return saved.again || saved.version != DownloadRules.versionOf(spec, settings.quality, playable)
        }

        /** About how many bytes downloading `specs` takes: those needed, each once, but those in `except`. */
        fun bytesFor(
            specs: Iterable<TrackSpec>,
            index: DownloadIndex,
            settings: DownloadSettings,
            playable: Set<String> = DownloadRules.PLAYABLE,
            except: Set<String> = emptySet(),
        ): Long {
            val seen = HashSet(except)
            return specs.filter { seen.add(it.id) && needed(it, index, settings, playable) }
                .sumOf { DownloadRules.estimate(it, DownloadRules.kbpsFor(it, settings.quality, playable)) }
        }

        private const val MAX_ROUNDS = 5
        private const val MAX_TROUBLE = 3

        /** A playlist asked about this lately isn't asked about again (one just added, say). */
        private const val FRESH_MS = 5 * 60 * 1000L

        /** How long after the server first says a playlist's gone (or most of it is) it's taken at its word, if it says so again. */
        private const val DOUBT_MS = 60 * 60 * 1000L

        private const val FLUSH_MS = 15_000L
        private const val COVER_ROOM = 8L shl 20
    }
}
