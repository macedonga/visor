@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.shared

import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import com.macedonga.visor.display.KeptFile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISceneActivationStateForegroundInactive
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController

/** The clipboard's text, if it holds any. */
internal fun pasteboardText(): String? = UIPasteboard.generalPasteboard.string

/** The share sheet for plain [text]. */
internal fun shareText(text: String) = shareSheet(text)

/** The share sheet for the file at [path], which also saves it to Files. */
internal fun shareFile(path: String) = shareSheet(NSURL.fileURLWithPath(path))

/**
 * What a sheet is shown over: the key window of the scene in front, or of the first one there is, and the top of what
 * it shows. Null before any scene has a window.
 */
internal fun topController(): UIViewController? {
    val scenes = UIApplication.sharedApplication.connectedScenes.mapNotNull { it as? UIWindowScene }
    val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
        ?: scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundInactive }
        ?: scenes.firstOrNull()
    val windows = scene?.windows?.mapNotNull { it as? UIWindow }.orEmpty()
    val window = scene?.keyWindow ?: windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
    var top = window?.rootViewController ?: return null
    while (true) top = top.presentedViewController ?: break
    return top
}

internal fun shareSheet(item: Any) {
    val top = topController() ?: return
    val sheet = UIActivityViewController(activityItems = listOf(item), applicationActivities = null)
    // An iPad shows it as a popover, which needs a place to point at.
    sheet.popoverPresentationController?.sourceView = top.view
    top.presentViewController(sheet, animated = true, completion = null)
}

/** The app's own folder for what it keeps, made when first asked for. */
internal fun appFiles(): String {
    val dir = (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String).orEmpty()
    NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
    return dir
}

/** A text in a file at [path], written whole or not at all. */
internal class TextFile(private val path: String) : KeptFile {
    override fun read(): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    override fun write(text: String) {
        NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }
}

/** A responder that needs the link it answers on: asked for when the first message comes. */
internal class Later(private val responder: () -> Responder) : Responder {
    override suspend fun respond(message: DataXMessage, connection: DataXConnection) = responder().respond(message, connection)
    override suspend fun closed(channelId: Int, connection: DataXConnection) = responder().closed(channelId, connection)
}
