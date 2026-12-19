package at.streamdock.ios

import at.streamdock.app.data.PlayItem
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.play
import platform.AVKit.AVPlayerViewController
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController

/**
 * Wiedergabe mit dem System-Player (AVPlayer): Bild-in-Bild, AirPlay, Sperrbildschirm.
 * AVPlayer spielt HLS (.m3u8) und MP4 – kein MPEG-TS über HTTP, deshalb werden Xtream-Live-Streams als HLS angefordert.
 */
internal object IosPlayer {

    fun play(items: List<PlayItem>, index: Int, userAgent: String?) {
        val item = items.getOrNull(index) ?: return
        val url = NSURL.URLWithString(adapt(item)) ?: return
        val options: Map<Any?, *>? = userAgent?.let { ua -> mapOf<Any?, Any?>("AVURLAssetHTTPHeaderFieldsKey" to mapOf<Any?, Any?>("User-Agent" to ua)) }
        val asset = AVURLAsset(uRL = url, options = options)
        val player = AVPlayer(playerItem = AVPlayerItem(asset = asset))
        val vc = AVPlayerViewController()
        vc.player = player
        vc.allowsPictureInPicturePlayback = true
        topController()?.presentViewController(vc, animated = true) { player.play() }
    }

    /** Live-Streams von Xtream-Anbietern: „…/123.ts“ → „…/123.m3u8“ (gleicher Stream als HLS). */
    fun adapt(item: PlayItem): String {
        val u = item.url
        val path = u.substringBefore('?')
        val query = u.substring(path.length)
        return if (item.live && path.endsWith(".ts", ignoreCase = true)) path.dropLast(3) + ".m3u8" + query else u
    }

    private fun topController(): UIViewController? {
        @Suppress("DEPRECATION")
        var vc = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (vc?.presentedViewController != null) vc = vc.presentedViewController
        return vc
    }
}
