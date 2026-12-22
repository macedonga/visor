package com.macedonga.visor.core.assistant.mcp

import kotlin.io.encoding.Base64

/**
 * A server's icon: the ones it declares, else its website's, else what its own address and the domain above it serve.
 * Only images the phone decodes (PNG, JPEG, WebP, GIF, ICO); no credentials go with these requests.
 */
internal class ServerIcons(http: Web) {
    private val http = http.with(readMs = READ_MS, callMs = 8_000)

    suspend fun find(server: HttpUrl, info: ServerInfo?): ByteArray? {
        val declared = info?.icons.orEmpty().filterNot { it.mimeType.contains("svg") || it.src.substringBefore('?').endsWith(".svg") }
            .sortedByDescending(::score)
        for (icon in declared) image(icon.src)?.let { return it }
        val sites = (listOfNotNull(info?.website?.toHttpUrlOrNull(), server) + listOfNotNull(parent(server))).distinctBy { it.host }
        for (site in sites) {
            for (href in pageIcons(site)) image(href)?.let { return it }
            site.resolve("/favicon.ico")?.let { url -> image(url.toString())?.let { return it } }
        }
        return null
    }

    /** Dark-theme icons first, since the app is dark, then the largest. */
    private fun score(icon: IconRef): Int {
        val size = icon.sizes.split(' ').maxOfOrNull { s -> if (s == "any") 512 else s.substringBefore('x').toIntOrNull() ?: 0 } ?: 0
        return (if (icon.theme == "dark") 10_000 else 0) + size.coerceAtMost(512)
    }

    /** The icons a site's home page links, the larger touch icons first. */
    private suspend fun pageIcons(site: HttpUrl): List<String> = runCatching {
        val home = site.resolve("/") ?: return emptyList()
        http.fetch(WebRequest("GET", home, listOf("Accept" to "text/html"))) { r ->
            if (!r.isSuccessful) return@fetch emptyList()
            val html = r.peek(MAX_PAGE).decodeToString()
            val base = r.url
            LINK.findAll(html).mapNotNull { m ->
                val tag = m.value
                val rel = REL.find(tag)?.groupValues?.get(1)?.lowercase() ?: return@mapNotNull null
                val href = HREF.find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
                if ("icon" !in rel || href.substringBefore('?').endsWith(".svg")) return@mapNotNull null
                val url = base.resolve(href.replace("&amp;", "&"))?.toString() ?: return@mapNotNull null
                (if ("apple-touch" in rel) 0 else 1) to url
            }.sortedBy { it.first }.map { it.second }.toList()
        }
    }.getOrDefault(emptyList())

    /** The image at [src], a web address or a data URI, when it is small and decodes. */
    private suspend fun image(src: String): ByteArray? = runCatching {
        val bytes = if (src.startsWith("data:")) {
            Base64.Mime.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(src.substringAfter("base64,", ""))
        } else {
            val url = src.toHttpUrlOrNull() ?: return null
            http.fetch(WebRequest("GET", url, listOf("Accept" to "image/*"))) { r ->
                if (!r.isSuccessful || r.contentLength > MAX_IMAGE) return@fetch null
                r.peek(MAX_IMAGE + 1).takeIf { it.size <= MAX_IMAGE }
            } ?: return null
        }
        val (width, height) = imageSides(bytes) ?: return null
        bytes.takeIf { width >= MIN_SIDE && height >= MIN_SIDE }
    }.getOrNull()

    private companion object {
        // The hub's own read timeout.
        const val READ_MS = 30_000L
        const val MAX_PAGE = 256L * 1024
        const val MAX_IMAGE = 512L * 1024
        const val MIN_SIDE = 16
        val LINK = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
        val REL = Regex("\\brel\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val HREF = Regex("\\bhref\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

        /** mcp.example.com's parent, example.com, where the brand's own icon usually is. */
        fun parent(url: HttpUrl): HttpUrl? {
            val labels = url.host.split('.')
            if (labels.size < 3 || url.host.all { it.isDigit() || it == '.' }) return null
            return url.newBuilder().host(labels.drop(1).joinToString(".")).port(HttpUrl.defaultPort(url.scheme)).encodedPath("/").query(null).build()
        }
    }
}

/** The width and height of the image in [bytes], read from its header; null when the phone does not decode it. */
internal expect fun imageSides(bytes: ByteArray): Pair<Int, Int>?
