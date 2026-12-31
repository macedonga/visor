package com.macedonga.visor.shared

import platform.AuthenticationServices.ASPresentationAnchor
import platform.AuthenticationServices.ASWebAuthenticationPresentationContextProvidingProtocol
import platform.AuthenticationServices.ASWebAuthenticationSession
import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController
import platform.UIKit.UIWindow
import platform.darwin.NSObject

/**
 * Pages over Visor, as Android's custom tab: Safari's view for a page, Apple's sign-in sheet for one that answers on an
 * app's own address. Visor stays in front meanwhile, so its listener on 127.0.0.1 hears a sign-in's answer.
 */
internal object InAppBrowser {
    private var page: SFSafariViewController? = null
    private var pageUrl: String? = null
    private var session: ASWebAuthenticationSession? = null
    private val anchor = Anchor()

    fun open(url: String) {
        val link = NSURL.URLWithString(url)
        val top = topController()
        // Safari's view takes web pages only.
        if (link == null || link.scheme?.lowercase() !in WEB || top == null) return openLink(url)
        close()
        val view = SFSafariViewController(uRL = link)
        page = view
        pageUrl = url
        top.presentViewController(view, animated = true, completion = null)
    }

    /** [url] in the sign-in sheet; an answer on [scheme] closes it and goes to [onBack]. The app need not claim the scheme. */
    fun signIn(url: String, scheme: String, onBack: (String) -> Unit) {
        val link = NSURL.URLWithString(url) ?: return
        close()
        var mine: ASWebAuthenticationSession? = null
        val sheet = ASWebAuthenticationSession(uRL = link, callbackURLScheme = scheme) { back, _ ->
            if (session === mine) session = null
            back?.absoluteString?.let(onBack)
        }
        mine = sheet
        sheet.presentationContextProvider = anchor
        session = sheet
        if (!sheet.start()) session = null
    }

    fun closePage(url: String) {
        if (url == pageUrl) close()
    }

    /** Closes what is open, once the answer came another way. */
    fun close() {
        session?.let {
            session = null
            it.cancel()
        }
        page?.let {
            page = null
            pageUrl = null
            if (it.presentingViewController != null) it.dismissViewControllerAnimated(true, completion = null)
        }
    }

    private val WEB = setOf("http", "https")
}

private class Anchor : NSObject(), ASWebAuthenticationPresentationContextProvidingProtocol {
    override fun presentationAnchorForWebAuthenticationSession(session: ASWebAuthenticationSession): ASPresentationAnchor =
        topController()?.view?.window ?: UIWindow()
}
