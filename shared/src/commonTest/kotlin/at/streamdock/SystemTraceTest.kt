package at.streamdock

import at.streamdock.app.data.SystemTrace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Systembericht eines Absturzes im Grafiktreiber, wie Android 12+ ihn liefert – hier von Hand zusammengesetzt. */
class SystemTraceTest {

    private class Msg {
        private val out = ArrayList<Byte>()
        fun number(field: Int, v: Long) = apply { varint((field shl 3).toLong()); varint(v) }
        fun string(field: Int, v: String) = bytes(field, v.encodeToByteArray())
        fun message(field: Int, m: Msg) = bytes(field, m.done())
        fun bytes(field: Int, v: ByteArray) = apply { varint((field shl 3 or 2).toLong()); varint(v.size.toLong()); v.forEach { out += it } }
        fun done() = out.toByteArray()
        private fun varint(value: Long) {
            var v = value
            while (v and 0x7fL.inv() != 0L) { out += ((v and 0x7f) or 0x80).toByte(); v = v ushr 7 }
            out += v.toByte()
        }
    }

    private fun frame(function: String, file: String) = Msg().number(1, 0x1a2b).number(2, 0xe0001a2bL).string(4, function).string(6, file)

    private fun thread(id: Int, name: String, vararg frames: Msg): Msg {
        val t = Msg().number(1, id.toLong()).string(2, name)
        t.message(3, Msg().string(1, "r0").number(2, -1))                  // Register: bleiben weg
        frames.forEach { t.message(4, it) }
        t.message(5, Msg().string(1, "r1").bytes(4, ByteArray(256) { (it * 7).toByte() }))   // Speicherauszug: bleibt weg
        return Msg().number(1, id.toLong()).message(2, t)
    }

    private fun mapping(begin: Long, mb: Int, name: String) = Msg().number(1, begin).number(2, begin + mb * 1024L * 1024).string(7, name)

    private fun tombstone(): ByteArray {
        val m = Msg()                                                       // Feld 1 (ARM32 = 0) schreibt Protobuf nicht
            .string(2, "Hersteller/geraet:14/release-keys").string(4, "2026-12-27 22:03:21")
            .number(5, 4000).number(6, 4007).number(7, 10370)
            .message(10, Msg().number(1, 6).string(2, "SIGABRT").string(4, "SI_QUEUE"))
            .string(14, "Failed to create context, error = EGL_BAD_ALLOC")
        // Der abgestürzte Thread steht nicht vorn
        for (i in 0 until 60) m.message(16, thread(5000 + i, "OkHttp $i", frame("__ppoll", "/apex/com.android.runtime/lib/bionic/libc.so")))
        m.message(16, thread(4000, "reamdock.app", frame("android.os.MessageQueue.next", "/system/framework/arm/boot-framework.oat")))
        m.message(16, thread(4007, "RenderThread",
            frame("abort", "/apex/com.android.runtime/lib/bionic/libc.so"),
            frame("android::uirenderer::renderthread::EglManager::createContext()", "/system/lib/libhwui.so"),
            Msg().number(1, 0xbeef).string(6, "/vendor/lib/egl/libGLES_mali.so")))
        m.message(17, mapping(0x10000000, 768, "[anon:dalvik-main space (region space)]"))
        m.message(17, mapping(0x50000000, 25, "/dev/mali0")).message(17, mapping(0x60000000, 25, "/dev/mali0"))
        m.message(17, mapping(0xf0000000L, 1, "[anon:stack_and_tls:4711]")).message(17, mapping(0xf1000000L, 1, "[anon:stack_and_tls:4712]"))
        m.message(18, Msg().string(1, "main").message(2, Msg().string(6, "http://geheim.example/live/benutzer/passwort/1.ts")))   // Protokoll: bleibt weg
        for (i in 0 until 30) m.message(19, Msg().number(1, i.toLong()).string(2, "anon_inode:sync_file"))
        m.message(19, Msg().number(1, 40).string(2, "socket:[991234]")).message(19, Msg().number(1, 41).string(2, "socket:[991235]"))
        return m.number(20, 3725).done()
    }

    @Test
    fun nativeCrashBecomesReadable() {
        val t = assertNotNull(SystemTrace.nativeCrash(tombstone()))
        assertTrue(t.startsWith("Signal: SIGABRT (SI_QUEUE)\nMeldung: Failed to create context, error = EGL_BAD_ALLOC\nApp lief seit 62 min 5 s\n"), t)
        assertTrue("Abgestürzt in: RenderThread (4007)\n  #00 abort (libc.so)\n" +
            "  #01 android::uirenderer::renderthread::EglManager::createContext() (libhwui.so)\n  #02 pc 0xbeef (libGLES_mali.so)\n" in t, t)
        assertTrue("Hauptthread: reamdock.app (4000)\n  #00 android.os.MessageQueue.next (boot-framework.oat)" in t, t)
        assertTrue("Threads: 62 – OkHttp # ×60" in t, t)
        assertTrue("Offene Dateien: 32 – anon_inode:sync_file ×30, socket:[#] ×2" in t, t)
        assertTrue("Adressraum: 820 MB von höchstens 4096 MB (32 Bit)" in t && "dalvik-main space (region space) 768 MB" in t && "/dev/mali# 50 MB (2×)" in t, t)
        assertFalse("geheim" in t || "passwort" in t, "Protokollzeilen gehören nicht in den Bericht")
        assertTrue(t.none { it != '\n' && it < ' ' || it == '\uFFFD' }, "nur lesbare Zeichen")
    }

    @Test
    fun cutOffDataStillTellsTheReason() {
        val all = tombstone()
        val t = assertNotNull(SystemTrace.nativeCrash(all.copyOf(all.size / 3)))
        assertTrue("Meldung: Failed to create context" in t && "Abgestürzter Thread (4007) fehlt im Bericht" in t, t)
    }

    @Test
    fun garbageIsNotAReport() {
        assertNull(SystemTrace.nativeCrash(ByteArray(0)))
        assertNull(SystemTrace.nativeCrash("*** *** *** kein Protobuf".encodeToByteArray()))
        assertNull(SystemTrace.nativeCrash(ByteArray(500) { (it * 31 + 7).toByte() }))
    }

    @Test
    fun anrStartsWithMainThread() {
        val stats = "----- pid 1 at 2026-12-27 -----\n" + "Speicherstatistik\n".repeat(900)
        val main = "\"main\" prio=5 tid=1 Blocked\n  at at.streamdock.app.Beispiel.warte(Beispiel.kt:7)"
        val t = SystemTrace.anr("$stats\nDALVIK THREADS (55):\n$main\n\n\"Signal Catcher\" daemon prio=10")
        assertTrue(t.startsWith(main + "\n\n----- pid 1"), t.take(200))
        assertEquals("ohne Hauptthread", SystemTrace.anr("ohne Hauptthread"))
    }
}
