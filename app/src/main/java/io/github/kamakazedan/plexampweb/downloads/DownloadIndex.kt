package io.github.kamakazedan.plexampweb.downloads

import org.json.JSONArray
import org.json.JSONObject

/** A track on the phone: its file, once however many playlists have it. */
data class SavedTrack(
    val id: String,
    /** Its file's name, in tracks/. */
    val file: String,
    val bytes: Long,
    /** "audio/flac", "audio/mpeg"… */
    val mime: String,
    /** What it was downloaded as (see DownloadRules.versionOf): downloaded again where that changes. */
    val version: String,
    /** Its album's cover, as the server names it. */
    val cover: String?,
    /**
     * Not as it was downloaded (see DownloadStore.recheck): it's downloaded again at the next
     * sync, and kept till the new file takes its place.
     */
    val again: Boolean = false,
)

/** A playlist kept on the phone. */
data class SavedPlaylist(
    val id: String,
    val title: String,
    /** When it was added: they're listed, and downloaded, in that order. */
    val added: Long,
    /** Its tracks' ids, in its order, as the server last said. */
    val tracks: List<String>,
    /** When the server was last asked about it (0: not yet). */
    val checkedAt: Long = 0,
    /** Why some of its tracks aren't on the phone, after the last sync: SPACE, FAILED, or null. */
    val problem: String? = null,
    /**
     * When the server first said it's gone, or that most of its tracks on the phone are
     * (0: it hasn't): kept as it is till the server says so again a while later (see
     * DownloadSync.refresh).
     */
    val doubtedAt: Long = 0,
) {
    companion object {
        /** Not enough room for some of its tracks. */
        const val SPACE = "space"

        /** Some of its tracks didn't come (they're tried again). */
        const val FAILED = "failed"
    }
}

/** What's downloaded from a server: the playlists kept, the tracks they have, and their albums' covers. */
data class DownloadIndex(
    val playlists: List<SavedPlaylist> = emptyList(),
    val tracks: Map<String, SavedTrack> = emptyMap(),
    /** Covers kept, by the server's name for each: their files' names, in covers/. */
    val covers: Map<String, String> = emptyMap(),
    /** When everything was last brought up to date (0: not yet). */
    val syncedAt: Long = 0,
    /** The server's name, as the player last gave it (null: not given yet), so the player can say where these are from. */
    val name: String? = null,
    /** Whose these are, as a fingerprint (see DownloadAccount.ownerOf): null for downloads from before 0.3.0, not yet claimed. */
    val owner: String? = null,
) {
    /** Every track some playlist has. */
    fun wanted(): Set<String> = playlists.flatMapTo(HashSet()) { it.tracks }

    fun playlist(id: String): SavedPlaylist? = playlists.firstOrNull { it.id == id }

    /** The bytes a playlist's tracks take on the phone (each once). */
    fun bytesOf(playlist: SavedPlaylist): Long = playlist.tracks.toSet().sumOf { tracks[it]?.bytes ?: 0L }

    /** How many of a playlist's tracks are on the phone (a track it has twice counts twice). */
    fun savedOf(playlist: SavedPlaylist): Int = playlist.tracks.count { it in tracks }

    fun toJson(): String {
        val lists = JSONArray()
        for (p in playlists) {
            lists.put(
                JSONObject()
                    .put("id", p.id)
                    .put("title", p.title)
                    .put("added", p.added)
                    .put("tracks", JSONArray(p.tracks))
                    .put("checkedAt", p.checkedAt)
                    .putOpt("problem", p.problem)
                    .apply { if (p.doubtedAt != 0L) put("doubtedAt", p.doubtedAt) },
            )
        }
        val saved = JSONObject()
        for ((id, t) in tracks) {
            saved.put(
                id,
                JSONObject()
                    .put("file", t.file)
                    .put("bytes", t.bytes)
                    .put("mime", t.mime)
                    .put("version", t.version)
                    .putOpt("cover", t.cover)
                    .apply { if (t.again) put("again", true) },
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("playlists", lists)
            .put("tracks", saved)
            .put("covers", JSONObject(covers))
            .put("syncedAt", syncedAt)
            .putOpt("name", name)
            .putOpt("owner", owner)
            .toString()
    }

    companion object {
        fun fromJson(text: String): DownloadIndex {
            val json = JSONObject(text)
            val lists = json.optJSONArray("playlists") ?: JSONArray()
            val playlists = (0 until lists.length()).mapNotNull { i ->
                val p = lists.optJSONObject(i) ?: return@mapNotNull null
                val ids = p.optJSONArray("tracks") ?: JSONArray()
                SavedPlaylist(
                    id = p.getString("id"),
                    title = p.optString("title"),
                    added = p.optLong("added"),
                    tracks = (0 until ids.length()).map { ids.getString(it) },
                    checkedAt = p.optLong("checkedAt"),
                    problem = p.stringOrNull("problem"),
                    doubtedAt = p.optLong("doubtedAt"),
                )
            }
            val tracks = HashMap<String, SavedTrack>()
            json.optJSONObject("tracks")?.let { saved ->
                for (id in saved.keys()) {
                    val t = saved.getJSONObject(id)
                    tracks[id] = SavedTrack(id, t.getString("file"), t.getLong("bytes"), t.getString("mime"), t.getString("version"), t.stringOrNull("cover"), t.optBoolean("again"))
                }
            }
            val covers = HashMap<String, String>()
            json.optJSONObject("covers")?.let { c -> for (path in c.keys()) covers[path] = c.getString(path) }
            return DownloadIndex(playlists, tracks, covers, json.optLong("syncedAt"), json.stringOrNull("name"), json.stringOrNull("owner"))
        }

        private fun JSONObject.stringOrNull(name: String): String? = if (!has(name) || isNull(name)) null else getString(name)
    }
}
