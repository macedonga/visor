package com.macedonga.visor.desktop

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.GDI32
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinGDI
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** A small picture of a photo or video that is a file on this computer, made here: the phone is not asked. */
object Frames {
    /** The picture of [file] with its short side near [px], or null when this computer cannot read it. */
    fun of(file: File, video: Boolean, px: Int): Image? {
        if (!video) photo(file, px)?.let { return it }
        return runCatching {
            when (Platform.os) {
                Os.WINDOWS -> Shell.picture(file, px * 4 / 3)
                Os.MAC -> told(file, px, "qlmanage", "-t", "-s", (px * 4 / 3).toString(), "-o", "{dir}", "{file}")
                Os.LINUX -> told(file, px, "ffmpegthumbnailer", "-i", "{file}", "-o", "{out}", "-s", (px * 4 / 3).toString())
                    ?: told(file, px, "totem-video-thumbnailer", "-s", (px * 4 / 3).toString(), "{file}", "{out}")
            }
        }.getOrNull()
    }

    private fun photo(file: File, px: Int): Image? = runCatching { Image.makeFromEncoded(file.readBytes()).use { shrink(it, px) } }.getOrNull()

    /** [image] with its short side at [px], or as it is when it is smaller. Always a picture of its own, so [image] can go. */
    fun shrink(image: Image, px: Int): Image {
        val scale = (px.toFloat() / minOf(image.width, image.height)).coerceAtMost(1f)
        val width = (image.width * scale).roundToInt().coerceAtLeast(1)
        val height = (image.height * scale).roundToInt().coerceAtLeast(1)
        return Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.drawImageRect(
                image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(width.toFloat(), height.toFloat()),
                FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true,
            )
            surface.makeImageSnapshot()
        }
    }

    // The system's own maker of pictures, as a program: it writes a file, which is read and removed.
    private fun told(file: File, px: Int, vararg command: String): Image? {
        val dir = File(Platform.cache, "frames").apply { mkdirs() }
        val out = File(dir, "${System.nanoTime()}.png")
        val args = command.map { it.replace("{file}", file.absolutePath).replace("{dir}", dir.absolutePath).replace("{out}", out.absolutePath) }
        return try {
            val run = ProcessBuilder(args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!run.waitFor(TOLD_MS, TimeUnit.MILLISECONDS)) {
                run.destroyForcibly()
                return null
            }
            // One names its own file after the video.
            val made = out.takeIf { it.isFile } ?: File(dir, "${file.name}.png").takeIf { it.isFile } ?: return null
            try {
                Image.makeFromEncoded(made.readBytes()).use { shrink(it, px) }
            } finally {
                made.delete()
            }
        } catch (e: java.io.IOException) {
            // No such program here.
            null
        }
    }

    private const val TOLD_MS = 15_000L

    /** Windows' own pictures of files, the ones its folders show. */
    private object Shell {
        private interface Shell32 : StdCallLibrary {
            fun SHCreateItemFromParsingName(path: WString, context: Pointer?, id: Guid.REFIID, item: PointerByReference): WinNT.HRESULT
        }

        private val shell32: Shell32 by lazy { Native.load("shell32", Shell32::class.java, W32APIOptions.DEFAULT_OPTIONS) }

        // The shell's objects belong to the thread that made them: one thread asks, for as long as the app runs.
        private val lane = Executors.newSingleThreadExecutor { work ->
            Thread({
                Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, Ole32.COINIT_APARTMENTTHREADED)
                work.run()
            }, "visor-shell").apply { isDaemon = true }
        }
        private val FACTORY = Guid.IID("{bcc18b79-ba16-442f-80c4-8a59c30c463b}")
        private const val THUMBNAIL_ONLY = 0x8
        private const val GET_IMAGE = 3L
        private const val RELEASE = 2L

        fun picture(file: File, px: Int): Image? = lane.submit(Callable { ask(file, px) }).get(ASK_MS, TimeUnit.MILLISECONDS)

        private fun ask(file: File, px: Int): Image? {
            val item = PointerByReference()
            if (shell32.SHCreateItemFromParsingName(WString(file.absolutePath), null, Guid.REFIID(FACTORY), item).toInt() < 0) return null
            val factory = item.value ?: return null
            val methods = factory.getPointer(0)
            fun method(n: Long) = Function.getFunction(methods.getPointer(n * Native.POINTER_SIZE), Function.ALT_CONVENTION)
            try {
                val made = PointerByReference()
                // The size is a pair of numbers passed as one value.
                val size = (px.toLong() shl 32) or px.toLong()
                if (method(GET_IMAGE).invokeInt(arrayOf(factory, size, THUMBNAIL_ONLY, made)) < 0) return null
                val bitmap = WinDef.HBITMAP(made.value ?: return null)
                try {
                    val about = WinGDI.BITMAP()
                    if (GDI32.INSTANCE.GetObject(bitmap, about.size(), about.pointer) == 0) return null
                    about.read()
                    val width = about.bmWidth.toInt()
                    val height = about.bmHeight.toInt()
                    if (width <= 0 || height <= 0) return null
                    val info = WinGDI.BITMAPINFO().apply {
                        bmiHeader.biWidth = width
                        bmiHeader.biHeight = -height
                        bmiHeader.biPlanes = 1
                        bmiHeader.biBitCount = 32
                        bmiHeader.biCompression = WinGDI.BI_RGB
                    }
                    val pixels = Memory(width.toLong() * height * 4)
                    val screen = User32.INSTANCE.GetDC(null)
                    val rows = try {
                        GDI32.INSTANCE.GetDIBits(screen, bitmap, 0, height, pixels, info, WinGDI.DIB_RGB_COLORS)
                    } finally {
                        User32.INSTANCE.ReleaseDC(null, screen)
                    }
                    if (rows == 0) return null
                    return Image.makeRaster(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), pixels.getByteArray(0, width * height * 4), width * 4)
                } finally {
                    GDI32.INSTANCE.DeleteObject(bitmap)
                }
            } finally {
                method(RELEASE).invokeInt(arrayOf(factory))
            }
        }

        private const val ASK_MS = 15_000L
    }
}
