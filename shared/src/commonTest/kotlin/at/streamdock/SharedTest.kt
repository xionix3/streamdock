package at.streamdock

import at.streamdock.app.data.Pairing
import at.streamdock.app.data.Pin
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.net.Url
import at.streamdock.app.sys.Utf8CodePointInput
import at.streamdock.app.sys.localTime
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import at.streamdock.json.JsonReader
import at.streamdock.json.JsonToken
import at.streamdock.json.StringCharInput
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonTest {
    @Test
    fun roundTripKeepsOrderAndTypes() {
        val o = JSONObject().put("b", 1).put("a", "x\"y\n").put("c", true).put("l", 5_000_000_000L)
            .put("arr", JSONArray(listOf("p", "q"))).put("n", JSONObject.NULL).put("gone", null)
        val text = o.toString()
        assertEquals("""{"b":1,"a":"x\"y\n","c":true,"l":5000000000,"arr":["p","q"],"n":null}""", text)
        val back = JSONObject(text)
        assertEquals(1, back.getInt("b"))
        assertEquals("x\"y\n", back.getString("a"))
        assertTrue(back.optBoolean("c"))
        assertEquals(5_000_000_000L, back.optLong("l"))
        assertEquals(listOf("p", "q"), (0 until back.getJSONArray("arr").length()).map { back.getJSONArray("arr").getString(it) })
        assertTrue(back.isNull("n"))
        assertTrue(back.has("n"))
        assertFalse(back.has("gone"))
        assertEquals(text, back.toString())
    }

    @Test
    fun orgJsonLikeConversions() {
        val o = JSONObject("""{"i":"42","d":3.0,"s":7,"t":"TRUE","u":"\u00e4\ud83d\ude00","e":""}""")
        assertEquals(42, o.optInt("i"))
        assertEquals(3, o.optInt("d"))
        assertEquals("7", o.optString("s"))
        assertTrue(o.optBoolean("t"))
        assertEquals("ä😀", o.optString("u"))
        assertEquals("", o.optString("missing"))
        assertEquals("fallback", o.optString("missing", "fallback"))
        assertEquals(9, o.optInt("missing", 9))
        assertNull(o.optJSONObject("i"))
        assertEquals("""{"d":3}""", JSONObject().put("d", 3.0).toString())
        assertFailsWith<RuntimeException> { JSONObject("{broken") }
        assertFailsWith<RuntimeException> { JSONObject("[1]") }
    }

    @Test
    fun streamingReader() {
        val json = """ {"user_info":{"auth":1,"exp_date":"1700000000","x":[1,{"y":null}]},
            "list":[{"stream_id":12,"name":"ORF 1 \"HD\"","tags":[]},{"stream_id":"13","name":"Ö3"}], 'lenient': abc } """
        // kleiner Puffer zwingt Nachladen mitten in Texten
        val input = StringCharInput(json)
        val r = JsonReader { buf, off, len -> input.read(buf, off, minOf(len, 3)) }
        r.beginObject()
        assertEquals("user_info", r.nextName())
        r.beginObject()
        assertEquals("auth", r.nextName()); assertEquals(JsonToken.NUMBER, r.peek()); assertEquals("1", r.nextString())
        assertEquals("exp_date", r.nextName()); assertEquals(1700000000L, r.nextLong())
        assertEquals("x", r.nextName()); r.skipValue()
        r.endObject()
        assertEquals("list", r.nextName())
        r.beginArray()
        val names = ArrayList<String>()
        while (r.hasNext()) {
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "name" -> names += r.nextString()
                    "stream_id" -> r.nextString()
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
        r.endArray()
        assertEquals(listOf("ORF 1 \"HD\"", "Ö3"), names)
        assertEquals("lenient", r.nextName())
        assertEquals("abc", r.nextString())
        r.endObject()
        assertEquals(JsonToken.END_DOCUMENT, r.peek())
    }

    @Test
    fun utf8Decoding() {
        val text = "Grüße 😀 – ok"
        val input = Utf8CodePointInput(Buffer().writeUtf8(text))
        val out = StringBuilder()
        val buf = CharArray(2)
        while (true) {
            val n = input.read(buf, 0, buf.size)
            if (n < 0) break
            out.appendRange(buf, 0, n)
        }
        assertEquals(text, out.toString())
    }
}

class UrlTest {
    @Test
    fun parseAndQuery() {
        val u = Url.parse("http://Example.tv:8080/get.php?username=a%20b&password=p+w&type=m3u")!!
        assertEquals("example.tv", u.host)
        assertEquals(8080, u.effectivePort)
        assertEquals("/get.php", u.path)
        assertEquals("a b", u.queryParameter("username"))
        assertEquals("p w", u.queryParameter("password"))
        assertNull(Url.parse("ftp://x"))
        assertNull(Url.parse("kein link"))
        assertEquals(443, Url.parse("https://x.at")!!.effectivePort)
    }

    @Test
    fun encodeQuery() {
        assertEquals("a%20b%26c%3D%C3%A4", Url.encode("a b&c=ä"))
        assertEquals("http://s/p?u=x%2By&a=b", Url.withQuery("http://s/p", listOf("u" to "x+y", "a" to "b")))
    }

    @Test
    fun m3uLinkBecomesXtream() {
        val p = PlaylistConfig.fromM3uLink("1", "Test", "http://iptv.example:8080/get.php?username=u&password=p&type=m3u_plus")
        assertEquals(PlaylistConfig.Type.XTREAM, p.type)
        assertEquals("http://iptv.example:8080", p.server)
        val q = PlaylistConfig.fromM3uLink("2", "Test", "http://iptv.example:80/get.php?username=u&password=p")
        assertEquals("http://iptv.example", q.server)
        val m = PlaylistConfig.fromM3uLink("3", "Test", "https://lists.example/my.m3u")
        assertEquals(PlaylistConfig.Type.M3U, m.type)
    }

    @Test
    fun pairingCodes() {
        assertEquals("ABC234", Pairing.codeOf("https://sync.example/pair?c=abc234"))
        assertEquals("ABC234", Pairing.codeOf(" abc234 "))
        assertNull(Pairing.codeOf("https://sync.example/other"))
        assertEquals("k3y", Pairing.keyOf("http://192.168.1.5:8790/pair?k=k3y"))
        assertNull(Pairing.keyOf("hallo"))
    }
}

class PinTest {
    @Test
    fun hashAndMatch() {
        val h = Pin.hash("1234")
        assertTrue(h.startsWith("s1:"))
        assertTrue(Pin.matches(h, " 1234 "))
        assertFalse(Pin.matches(h, "1235"))
        // gleiches Verfahren wie der Server (sdcore.pin_matches): sha256("salt:pin")
        assertTrue(Pin.matches("s1:00ff:2e4bec8d812c9abf04c6bca19fa3440fe085281e9ef4a94748a8cf13089ce9a7", "1234"))
        assertFalse(Pin.matches("s1:00ff:2e4bec8d812c9abf04c6bca19fa3440fe085281e9ef4a94748a8cf13089ce9a7", "4321"))
    }

    @Test
    fun localTimeIsSane() {
        val t = localTime(0L)
        assertTrue(t.year in 1969..1970)
        assertTrue(t.dayOfWeek in 1..7)
        assertTrue(t.hour in 0..23)
    }
}
