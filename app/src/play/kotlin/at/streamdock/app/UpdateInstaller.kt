package at.streamdock.app

import android.content.Context
import java.io.File

/** Play-Variante: Updates kommen ausschließlich über Google Play (Play-Richtlinie), keine eigene Installation. */
object UpdateInstaller {
    const val SUPPORTED = false
    fun installApk(app: Context, file: File): String? = "Updates kommen über Google Play."
    fun afterUpdate(ctx: Context) = Unit
}
