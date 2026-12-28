package at.streamdock

import at.streamdock.app.data.FavoriteStore
import at.streamdock.app.data.FavoritesData
import at.streamdock.app.data.SafeFile
import at.streamdock.app.data.readTextLine
import at.streamdock.core.Channel
import at.streamdock.core.Catalog
import at.streamdock.core.Favorite
import at.streamdock.core.M3uParser
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import okio.Buffer
import okio.IOException
import okio.Path.Companion.toPath
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Was auf dem Gerät gespeichert ist, muss Stromausfall, vollen Speicher und kaputte Einträge überstehen. */
class StorageTest {
    private val dir = Files.createTempDirectory("sd-storage").toFile()
    private val file = File(dir, "favorites.json")
    private val store = FavoriteStore(file.path.toPath())
    private fun fav(i: Int) = Favorite.from(Catalog.index(Channel("$i", "Sender $i")), "f$i", position = i)
    private fun ids(d: FavoritesData?) = d?.favorites?.map { it.id }

    @Test
    fun powerCutWhileSaving() {
        assertNull(store.loadOrNull())
        store.save(FavoritesData(listOf(fav(1))))
        store.save(FavoritesData(listOf(fav(1), fav(2))))
        assertEquals(listOf("f1", "f2"), ids(store.load()))
        // Strom weg: die Datei ist da, aber leer bzw. abgeschnitten → der vorige Stand gilt
        for (rest in listOf("", "{\"version\":1,\"fav", "\u0000\u0000\u0000")) {
            file.writeText(rest)
            assertEquals(listOf("f1"), ids(store.load()), "Rest „$rest“")
        }
        // … und wird beim nächsten Speichern nicht durch die kaputte Datei ersetzt
        file.writeText("")
        store.save(FavoritesData(listOf(fav(1), fav(3))))
        file.delete()
        assertEquals(listOf("f1"), ids(store.load()), "zwischen den beiden Umbenennungen unterbrochen")
        assertEquals(listOf("favorites.json.bak"), dir.list()!!.toList(), "nichts Angefangenes bleibt liegen")
        store.delete()
        assertNull(store.loadOrNull())
    }

    @Test
    fun failedWriteKeepsTheOldFile() {
        store.save(FavoritesData(listOf(fav(1))))
        assertFailsWith<IOException> { SafeFile.write(file.path.toPath(), keep = true) { writeUtf8("halb"); throw IOException("No space left on device") } }
        assertEquals(listOf("f1"), ids(store.load()))
        assertEquals(listOf("favorites.json"), dir.list()!!.toList())
    }

    @Test
    fun brokenEntriesDoNotTakeTheOthersAlong() {
        val o = store.toJson(FavoritesData(listOf(fav(1), fav(2), fav(3)), listOf("Favoriten", "Sport")))
        val list = o.getJSONArray("favorites")
        list.getJSONObject(1).remove("id")
        list.put(JSONObject(list.getJSONObject(0).toString()))                    // doppelte Kennung
        list.put("Unsinn").put(JSONObject()).put(JSONArray())
        o.getJSONArray("groups").put("Sport").put(JSONObject.NULL)
        val d = store.fromJson(o)
        assertEquals(listOf("f1", "f3"), ids(d))
        assertEquals(listOf("Favoriten", "Sport"), d.groups)
        assertEquals(emptyList(), ids(store.fromJson(JSONObject())))
    }

    @Test
    fun oldPlaylistsInLatin1() {
        val m3u = "#EXTM3U\r\n#EXTINF:-1 group-title=\"Österreich\",Kärnten TV\r\nhttp://x/1.ts\r\n#EXTINF:-1,Ohne Ende\nhttp://x/2.ts"
        fun names(b: ByteArray) = Buffer().write(b).let { s -> M3uParser.parse(generateSequence { s.readTextLine() }).map { it.categoryName to it.name } }
        val want = listOf("Österreich" to "Kärnten TV", null to "Ohne Ende")
        assertEquals(want, names(m3u.toByteArray(Charsets.UTF_8)))
        assertEquals(want, names(m3u.toByteArray(Charsets.ISO_8859_1)))
        assertEquals(want, names("\uFEFF$m3u".toByteArray(Charsets.UTF_8)))
        assertTrue(names(ByteArray(0)).isEmpty())
    }
}
