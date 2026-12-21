@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.core.identity

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.memcpy

actual fun httpPost(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
    val nsUrl = NSURL.URLWithString(url) ?: throw IllegalArgumentException("invalid URL: $url")
    val request = NSMutableURLRequest.requestWithURL(nsUrl).apply {
        setHTTPMethod("POST")
        setTimeoutInterval(30.0)
        headers.forEach { (name, value) -> setValue(value, forHTTPHeaderField = name) }
        setHTTPBody(body.toNSData())
    }
    val semaphore = dispatch_semaphore_create(0)
    var reply: HttpReply? = null
    var failure: NSError? = null
    val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
        if (error != null) {
            failure = error
        } else {
            val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
            reply = HttpReply(status, data?.toByteArray() ?: ByteArray(0))
        }
        dispatch_semaphore_signal(semaphore)
    }
    task.resume()
    dispatch_semaphore_wait(semaphore, DISPATCH_TIME_FOREVER)
    failure?.let { throw RuntimeException(it.localizedDescription) }
    return reply ?: throw RuntimeException("no HTTP response")
}

private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { memcpy(it.addressOf(0), bytes, size.convert()) }
    return out
}
