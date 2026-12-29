package at.streamdock.app.net

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.buffer
import platform.Foundation.HTTPBody
import platform.Foundation.HTTPMethod
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.downloadTaskWithRequest
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.NSObject
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait

actual fun createHttpClient(): HttpClient = NSUrlHttpClient()

/**
 * HTTP über NSURLSession. Antworten landen erst in einer temporären Datei (Download-Task) und werden
 * von dort gestreamt gelesen – auch Listen mit 100.000 Einträgen brauchen so kaum Speicher.
 */
class NSUrlHttpClient : HttpClient {

    private val follow: NSURLSession =
        NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.defaultSessionConfiguration)
    private val noFollow: NSURLSession = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.defaultSessionConfiguration, NoRedirect(), null,
    )

    @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
    override fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        contentType: String,
        followRedirects: Boolean,
        readTimeoutSeconds: Int,
    ): HttpResponse {
        val nsUrl = NSURL.URLWithString(url) ?: throw IOException("Ungültige Adresse")
        val req = NSMutableURLRequest(uRL = nsUrl)
        req.HTTPMethod = method
        req.setTimeoutInterval(readTimeoutSeconds.toDouble())
        headers.forEach { (k, v) -> req.setValue(v, forHTTPHeaderField = k) }
        if (body != null) {
            req.setValue(contentType, forHTTPHeaderField = "Content-Type")
            req.HTTPBody = body.encodeToByteArray().toNSData()
        } else if (method != "GET" && method != "HEAD" && method != "DELETE") {
            req.HTTPBody = ByteArray(0).toNSData()
        }

        val sem = dispatch_semaphore_create(0)
        var file: String? = null
        var response: NSURLResponse? = null
        var failure: NSError? = null
        val session = if (followRedirects) follow else noFollow
        val task = session.downloadTaskWithRequest(req) { location: NSURL?, resp: NSURLResponse?, err: NSError? ->
            if (location != null) {
                val dest = NSTemporaryDirectory() + "streamdock-" + NSUUID().UUIDString
                val ok = NSFileManager.defaultManager.moveItemAtURL(location, toURL = NSURL.fileURLWithPath(dest), error = null)
                if (ok) file = dest
            }
            response = resp
            failure = err
            dispatch_semaphore_signal(sem)
        }
        task.resume()
        dispatch_semaphore_wait(sem, DISPATCH_TIME_FOREVER)

        // Reißt die Verbindung mittendrin ab, gibt es eine Antwort und einen Fehler – der zählt (sonst käme eine leere Antwort an)
        val http = (response as? NSHTTPURLResponse)?.takeIf { failure == null }
            ?: throw NetworkException(failure?.localizedDescription ?: "Keine Antwort vom Server")
        val names = HashMap<String, String>()
        for ((k, v) in http.allHeaderFields) names[k.toString().lowercase()] = v.toString()
        val path = file
        val source = if (path != null) FileSystem.SYSTEM.source(path.toPath()).buffer() else Buffer()
        return HttpResponse(http.statusCode.toInt(), names, http.expectedContentLength, source) {
            if (path != null) runCatching { FileSystem.SYSTEM.delete(path.toPath()) }
        }
    }
}

/** Weiterleitungen nicht folgen (der Sync-Client behandelt sie selbst, damit aus POST kein GET wird). */
private class NoRedirect : NSObject(), NSURLSessionTaskDelegateProtocol {
    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) {
        completionHandler(null)
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
