package com.macedonga.visor.core.media

import kotlin.math.sqrt

/**
 * A Google Motion Photo (format 1.0): the JPEG with an XMP packet that says a [clipLength]-byte MP4 follows it,
 * then the MP4. [presentationUs] is the clip's instant the photo shows, or -1.
 */
fun motionPhoto(jpeg: ByteArray, clip: ByteArray, presentationUs: Long): ByteArray {
    val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Visor">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
    xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
   GCamera:MotionPhoto="1"
   GCamera:MotionPhotoVersion="1"
   GCamera:MotionPhotoPresentationTimestampUs="$presentationUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${clip.size}" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>"""
    return withXmp(jpeg, xmp) + clip
}

/** [jpeg] with an XMP APP1 segment after its leading APPn segments (JFIF, Exif). */
private fun withXmp(jpeg: ByteArray, xmp: String): ByteArray {
    require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "not a JPEG" }
    var at = 2
    while (at + 4 <= jpeg.size && jpeg[at] == 0xFF.toByte() && (jpeg[at + 1].toInt() and 0xF0) == 0xE0) {
        at += 2 + (((jpeg[at + 2].toInt() and 0xFF) shl 8) or (jpeg[at + 3].toInt() and 0xFF))
    }
    val body = XMP_NAMESPACE + xmp.encodeToByteArray()
    val length = body.size + 2
    require(length <= 0xFFFF) { "XMP too long" }
    val marker = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), (length and 0xFF).toByte())
    return jpeg.copyOfRange(0, at) + marker + body + jpeg.copyOfRange(at, jpeg.size)
}

private val XMP_NAMESPACE = "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()

/** How many of a clip's first frames are compared with its still: the still is one of them. */
const val MATCH_FRAMES = 8

/** The small grey image a still and its clip's frames are compared as. */
const val MATCH_WIDTH = 27
const val MATCH_HEIGHT = 36

/** [pixels], 0xRRGGBB at [MATCH_WIDTH] by [MATCH_HEIGHT], as grey with zero mean and unit spread. */
fun matchGrey(pixels: IntArray): DoubleArray {
    val g = DoubleArray(pixels.size) { 0.299 * (pixels[it] shr 16 and 0xFF) + 0.587 * (pixels[it] shr 8 and 0xFF) + 0.114 * (pixels[it] and 0xFF) }
    val mean = g.average()
    val spread = sqrt(g.sumOf { (it - mean) * (it - mean) } / g.size).coerceAtLeast(1e-6)
    for (k in g.indices) g[k] = (g[k] - mean) / spread
    return g
}

/** The index of the frame among [frames] that looks most like [still], both from [matchGrey]; -1 for none. */
fun nearestFrame(still: DoubleArray, frames: List<DoubleArray>): Int {
    var best = -1
    var bestError = Double.MAX_VALUE
    for ((i, g) in frames.withIndex()) {
        var e = 0.0
        for (k in g.indices) e += (g[k] - still[k]) * (g[k] - still[k])
        if (e < bestError) {
            bestError = e
            best = i
        }
    }
    return best
}
