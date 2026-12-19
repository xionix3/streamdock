package at.streamdock.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CoreSpecTest {
    @Test
    fun sharedSpec() {
        val dir = File(System.getProperty("spec.dir") ?: "../spec")
        val failures = CoreSpec.run(dir)
        failures.forEach { println("FEHLER: $it") }
        assertTrue("${failures.size} Fehler:\n" + failures.joinToString("\n"), failures.isEmpty())
    }
}
