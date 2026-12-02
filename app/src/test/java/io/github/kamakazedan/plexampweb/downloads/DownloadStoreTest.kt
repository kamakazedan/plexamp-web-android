package io.github.kamakazedan.plexampweb.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var now = System.currentTimeMillis()
    private val root by lazy { File(temp.root, "downloads") }
    private fun store() = DownloadStore(root) { now }

    private fun playlist(id: String, vararg tracks: String) = SavedPlaylist(id, "List $id", added = now, tracks = tracks.toList())

    // A track downloaded, as a sync does it.
    private fun download(store: DownloadStore, id: String, text: String, cover: String? = null): Boolean {
        val part = store.partFile(id, "v-$text")
        part.writeText(text)
        val name = store.fileName(id, "v-$text", "flac")
        return store.commit(SavedTrack(id, name, part.length(), "audio/flac", "v-$text", cover), part)
    }

    @Test
    fun playlistsAndTheirTracksComeAndGo() {
        val store = DownloadStore(root) { now }
        store.addPlaylist(playlist("10", "1", "2"), """{"playlist":{},"items":[]}""")
        store.addPlaylist(playlist("11", "2", "3"), "{}")
        assertEquals(listOf("10", "11"), store.index().playlists.map { it.id })
        assertEquals("""{"playlist":{},"items":[]}""", store.playlistJson("10"))
        assertTrue(download(store, "1", "one", cover = "/c/1"))
        assertTrue(download(store, "2", "two"))
        store.putCover("/c/1", store.coverPart("/c/1").apply { writeText("jpeg") })
        assertEquals("one", store.trackFile(store.index().tracks.getValue("1").file).readText())

        // A playlist removed: its tracks no other playlist has go, with their covers.
        val generation = store.generation
        store.removePlaylist("10")
        assertNotEquals(generation, store.generation)
        assertEquals(setOf("2"), store.index().tracks.keys)
        assertTrue(store.index().covers.isEmpty())
        assertNull(store.playlistJson("10"))
        assertEquals(listOf("2-"), root.resolve("tracks").list()!!.map { it.take(2) })
        assertEquals(0, root.resolve("covers").list()!!.size)
    }

    @Test
    fun aPlaylistsSizeIsCountedAsWhatDownloadsUseIs() {
        val store = store()
        store.addPlaylist(playlist("10", "1", "2", "2"), "{}")
        download(store, "1", "one", cover = "/c/1")
        download(store, "2", "two!", cover = "/c/1")
        store.putCover("/c/1", store.coverPart("/c/1").apply { writeText("jpeg") })
        // Its tracks and their album's cover, each once: all there is, here.
        assertEquals(3L + 4L + 4L, store.bytesOf(store.index().playlist("10")!!))
        assertEquals(store.bytesUsed(), store.bytesOf(store.index().playlist("10")!!))
    }

    @Test
    fun claimedWithTheServersName() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        store.claim("owner-a", "Home")
        assertEquals("owner-a", store().index().owner)
        assertEquals("Home", store().index().name)
        // (No name given, or a blank one: the one it had.)
        store.claim("owner-a", null)
        store.claim("owner-a", "  ")
        assertEquals("Home", store().index().name)
        store.claim("owner-a", "Home 2")
        assertEquals("Home 2", store().index().name)
    }

    @Test
    fun askedAboutAgain() {
        val store = store()
        store.addPlaylist(playlist("10", "1").copy(checkedAt = now), "{}")
        val generation = store.generation
        store.askAgain()
        assertEquals(0L, store.index().playlist("10")!!.checkedAt)
        assertNotEquals(generation, store.generation)
        assertEquals(0L, store().index().playlist("10")!!.checkedAt)
    }

    @Test
    fun aTrackNoPlaylistHasAnyMoreIsntKept() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        store.removePlaylist("10")
        val part = store.partFile("1", "v")
        part.writeText("late")
        assertFalse(store.commit(SavedTrack("1", store.fileName("1", "v", "flac"), 4, "audio/flac", "v", null), part))
        assertFalse(part.exists())
        assertTrue(store.index().tracks.isEmpty())
    }

    @Test
    fun aNewVersionReplacesTheOldFile() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "old")
        val old = store.trackFile(store.index().tracks.getValue("1").file)
        download(store, "1", "new")
        assertFalse(old.exists())
        assertEquals("new", store.trackFile(store.index().tracks.getValue("1").file).readText())
    }

    @Test
    fun aTrackThatDidntPlayIsLookedAtNeverDeleted() {
        val store = store()
        store.addPlaylist(playlist("10", "1", "2", "3"), "{}")
        download(store, "1", "fLaC one")
        download(store, "2", "fLaC two")
        download(store, "3", "fLaC three")
        store.flush()
        val files = root.resolve("tracks").list()!!.toSet()
        val fileOf = { id: String -> store.trackFile(store.index().tracks.getValue(id).file) }

        // As it was downloaded: left as it is (its playing failed, not the file).
        var generation = store.generation
        assertEquals(DownloadStore.Looked.INTACT, store.recheck("1"))
        assertEquals("fLaC one", fileOf("1").readText())
        assertFalse(store.index().tracks.getValue("1").again)
        assertEquals(generation, store.generation)

        // Not as it was downloaded (another size): kept, and downloaded again at the next sync.
        fileOf("2").appendText("!")
        assertEquals(DownloadStore.Looked.DAMAGED, store.recheck("2"))
        assertTrue(fileOf("2").isFile)
        assertTrue(store.index().tracks.getValue("2").again)
        assertTrue(store().index().tracks.getValue("2").again)
        assertNotEquals(generation, store.generation)
        val spec = TrackSpec("2", "/library/parts/2/1/file.flac", 8, "flac", 1000, 900, null)
        assertTrue(DownloadSync.needed(spec, store.index(), DownloadSettings()))
        // ...or not audio of its type at all.
        fileOf("1").writeText("<html>  ")
        assertEquals(DownloadStore.Looked.DAMAGED, store.recheck("1"))
        assertTrue(store.index().tracks.getValue("1").again)

        // Not there any more (taken from the phone's storage, say): let go of from the index,
        // to be downloaded again. Nothing else goes.
        fileOf("3").delete()
        generation = store.generation
        assertEquals(DownloadStore.Looked.MISSING, store.recheck("3"))
        assertEquals(setOf("1", "2"), store.index().tracks.keys)
        assertEquals(setOf("1", "2"), store().index().tracks.keys)
        assertNotEquals(generation, store.generation)
        assertEquals(files - files.first { it.startsWith("3-") }, root.resolve("tracks").list()!!.toSet())
        assertEquals(DownloadStore.Looked.NONE, store.recheck("3"))
        assertEquals(DownloadStore.Looked.NONE, store.recheck("9"))

        // Downloaded again: the new file takes the damaged one's place.
        download(store, "2", "fLaC two")
        assertFalse(store.index().tracks.getValue("2").again)
        assertEquals("fLaC two", fileOf("2").readText())
        assertEquals(DownloadStore.Looked.INTACT, store.recheck("2"))
    }

    @Test
    fun aFileIsTakenAsItsTypeAsItBegins() {
        val f = { text: String -> temp.newFile().apply { writeBytes(text.toByteArray(Charsets.ISO_8859_1)) } }
        assertTrue(DownloadRules.looksLike(f("fLaC\u0000\u0000\u0000\u0010"), "audio/flac"))
        assertTrue(DownloadRules.looksLike(f("ID3\u0004\u0000fLaC"), "audio/flac"))
        assertFalse(DownloadRules.looksLike(f("<html><body>"), "audio/flac"))
        assertFalse(DownloadRules.looksLike(f(""), "audio/flac"))
        assertTrue(DownloadRules.looksLike(f("\u0000\u0000\u0000\u0020ftypM4A "), "audio/mp4"))
        assertTrue(DownloadRules.looksLike(f("OggS\u0000\u0002"), "audio/ogg"))
        assertTrue(DownloadRules.looksLike(f("RIFF\u0024\u0000\u0000\u0000WAVE"), "audio/wav"))
        assertTrue(DownloadRules.looksLike(f("\u00ff\u00f1\u0050\u0080"), "audio/aac"))
        assertFalse(DownloadRules.looksLike(f("\u00ff\u00fb\u0090\u0000"), "audio/aac"))
        // (An MP3 may begin with a little padding: it's taken as it is.)
        assertTrue(DownloadRules.looksLike(f("\u0000\u0000\u00ff\u00fb"), "audio/mpeg"))
        assertFalse(DownloadRules.looksLike(File(temp.root, "not-there"), "audio/flac"))
    }

    @Test
    fun keptOnDiskAtEachFlush() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "one")
        store.refreshPlaylist("10", "Renamed", listOf("1", "5"), "{}")
        store.setProblems(mapOf("10" to SavedPlaylist.FAILED))
        store.flush()
        val again = store()
        assertEquals(store.index(), again.index())
        assertEquals("Renamed", again.index().playlist("10")!!.title)
        assertEquals(now, again.index().playlist("10")!!.checkedAt)
        assertEquals(SavedPlaylist.FAILED, again.index().playlist("10")!!.problem)
        assertEquals(3L, again.bytesUsed())
        // (A playlist removed meanwhile isn't brought back.)
        again.removePlaylist("10")
        again.refreshPlaylist("10", "Back", listOf("1"), "{}")
        assertNull(again.index().playlist("10"))
    }

    @Test
    fun theIndexBeforeIsReadWhereTheLastCantBe() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "one")
        store.flush()
        store.addPlaylist(playlist("11", "2"), "{}")
        root.resolve("index.json").writeText("{ not json")
        val again = store()
        assertFalse(again.damaged)
        assertEquals(listOf("10"), again.index().playlists.map { it.id })
        assertEquals(setOf("1"), again.index().tracks.keys)
        // ...and it stays the one before at the next flush.
        again.claim("owner-a", "Home")
        assertEquals(listOf("10"), DownloadIndex.fromJson(root.resolve("index.json.bak").readText()).playlists.map { it.id })
        assertEquals("owner-a", store().index().owner)
        // Saving cut short, with only the one before there: that one.
        root.resolve("index.json").delete()
        assertEquals(listOf("10"), store().index().playlists.map { it.id })
    }

    @Test
    fun anIndexThatCantBeReadLetsGoOfNothing() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "one")
        store.flush()
        val tracks = root.resolve("tracks").list()!!.toSet()
        root.resolve("index.json").writeText("{ not json")
        root.resolve("index.json.bak").writeText("")
        val again = store()
        assertTrue(again.damaged)
        assertEquals(DownloadIndex(), again.index())
        // Not swept away: those files are all there is of these downloads.
        again.sweep()
        assertEquals(tracks, root.resolve("tracks").list()!!.toSet())
        assertEquals(setOf("10.json"), root.resolve("playlists").list()!!.toSet())
    }

    @Test
    fun aReplacedFileGoesOnlyOnceTheIndexOnDiskNamesTheNewOne() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "old")
        store.flush()
        download(store, "1", "new")
        // (No flush: as if the app were stopped now.)
        val onDisk = store().index().tracks.getValue("1")
        assertEquals(store.index().tracks.getValue("1"), onDisk)
        assertEquals("new", store.trackFile(onDisk.file).readText())
    }

    @Test
    fun aPlaylistDoubtedTillTheServerSaysItsAsItWas() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        store.doubt("10")
        assertEquals(now, store.index().playlist("10")!!.doubtedAt)
        assertEquals(now, store.index().playlist("10")!!.checkedAt)
        store.flush()
        assertEquals(now, store().index().playlist("10")!!.doubtedAt)
        store.refreshPlaylist("10", "List 10", listOf("1"), "{}")
        assertEquals(0L, store.index().playlist("10")!!.doubtedAt)
    }

    @Test
    fun theSweepLetsGoOfWhatTheIndexDoesntName() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "one")
        store.flush()
        val tracks = root.resolve("tracks")
        tracks.resolve("9-stray.flac").writeText("x")
        val fresh = tracks.resolve("2-abc.part").apply { writeText("coming") }
        val stale = tracks.resolve("3-abc.part").apply { writeText("old") }
        stale.setLastModified(now - 3 * 24 * 60 * 60 * 1000L)
        fresh.setLastModified(now)
        root.resolve("playlists/12.json").writeText("{}")
        root.resolve("covers").mkdirs()
        root.resolve("covers/stray").writeText("x")
        store.sweep()
        assertEquals(setOf(store.index().tracks.getValue("1").file, "2-abc.part"), tracks.list()!!.toSet())
        assertEquals(setOf("10.json"), root.resolve("playlists").list()!!.toSet())
        assertEquals(0, root.resolve("covers").list()!!.size)
    }

    @Test
    fun clearLetsGoOfEverything() {
        val store = store()
        store.addPlaylist(playlist("10", "1"), "{}")
        download(store, "1", "one")
        store.clear()
        assertFalse(root.exists())
        assertEquals(DownloadIndex(), store.index())
        assertEquals(DownloadIndex(), store().index())
    }

    @Test
    fun onlyIdsAsTheServerHasThem() {
        val store = store()
        assertNull(store.playlistJson("../index"))
        try {
            store.addPlaylist(playlist("../x"), "{}")
            throw AssertionError("A playlist id that isn't one was kept.")
        } catch (e: IllegalArgumentException) {
            // as it should be
        }
    }
}
