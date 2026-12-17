package me.anno.remsengine.android

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.core.math.MathUtils.clamp
import me.anno.extensions.plugins.Plugin
import me.anno.fonts.Font
import me.anno.fonts.FontStats
import me.anno.fonts.signeddistfields.Contour
import me.anno.fonts.signeddistfields.Contours
import me.anno.fonts.signeddistfields.edges.LinearSegment
import me.anno.gpu.GPUTasks.addGPUTask
import me.anno.gpu.texture.Texture2D
import me.anno.image.Image
import me.anno.image.ImageCache
import me.anno.image.ImageStreamWriter
import me.anno.image.raw.IFloatImage
import me.anno.image.raw.IntImage
import me.anno.io.MediaMetadata
import me.anno.maths.geometry.MarchingSquares
import me.anno.utils.types.Booleans.toInt
import me.anno.utils.types.Strings.joinChars
import me.anno.video.VideoCache
import org.joml.AABBf
import org.joml.Vector2f
import java.io.File
import java.io.OutputStream
import kotlin.math.max

object AndroidPlugin : Plugin() {

    override fun onEnable() {
        super.onEnable()

        MediaMetadata.registerSignatureHandler(100, "ImageIO") { file, signature, dst, _ ->
            when (signature) {
                "png", "jpg", "webp" -> {
                    val options = BitmapFactory.Options()
                    options.inJustDecodeBounds = true
                    val bitmap = BitmapFactory.decodeStream(file.inputStreamSync(), null, options)
                    dst.setImageSize(options.outWidth, options.outHeight)
                    bitmap?.recycle() // should be null
                    true
                }
                else -> false
            }
        }

        for (signature in listOf("png", "jpg", "gif", "bmp", "webp")) {
            ImageCache.registerStreamReader(signature) { _, stream, callback ->
                val bitmap = BitmapFactory.decodeStream(stream)
                val values = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val image = IntImage(bitmap.width, bitmap.height, values, bitmap.hasAlpha())
                bitmap.recycle()
                callback.ok(image)
            }
        }

        VideoCache.generateImageTexture = { file, callback ->
            file.inputStream { stream, ex ->
                if (stream != null) {
                    val bitmap = BitmapFactory.decodeStream(stream)
                    val values = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    flipVertically(values, bitmap.width, bitmap.height)
                    addGPUTask(file.absolutePath, bitmap.width, bitmap.height) {
                        val image = Texture2D(file.absolutePath, bitmap.width, bitmap.height, 1)
                        image.createBGRA(values, checkRedundancy = false)
                        image.numChannels = if (bitmap.hasAlpha()) 4 else 3
                        bitmap.recycle()
                        callback.ok(image)
                    }
                } else callback.err(ex)
            }
        }

        Image.writeImageImpl = ImageStreamWriter(this::writeImage)

        FontStats.getDefaultFontSizeImpl = {
            val dm = Resources.getSystem().displayMetrics
            clamp(max(dm.widthPixels, dm.heightPixels) / 70, 15, 60)
        }
        FontStats.queryInstalledFontsImpl = ::getFonts
        FontStats.getTextGeneratorImpl = ::TextGeneratorImpl
        Contour.calculateContoursImpl = ::createContours
    }

    private fun flipVertically(values: IntArray, width: Int, height: Int) {
        for (y0 in 0 until height.shr(1)) {
            val y1 = height - 1 - y0
            var i1 = y1 * width
            for (i0 in y0 * width until (y0 + 1) * width) {
                val tmp = values[i0]
                values[i0] = values[i1]
                values[i1] = tmp
                i1++
            }
        }
    }

    private fun createContours(font: Font, codepoint: Int): Contours {
        val pixels = TextToPixels.createPixels(getPaint(font), codepoint.joinChars())
        val contours = if (pixels != null) MarchingSquares.march(
            pixels.w, pixels.h, pixels.values, 127.5f,
            AABBf(0f, 0f, 0f, (pixels.w - 1).toFloat(), (pixels.h - 1).toFloat(), 0f)
        ).map(::createContour) else emptyList()
        return Contours(contours, false) // todo do we need an inside-check?
    }

    private fun createContour(pts: List<Vector2f>): Contour {
        val segments = ArrayList<LinearSegment>(pts.size)
        var prev = pts.last()
        for (i in pts.indices) {
            val curr = pts[i]
            segments.add(LinearSegment(prev, curr))
            prev = curr
        }
        return Contour(segments, 0f, -1)
    }

    fun getPaint(font: Font): Paint {
        return getPaint(font.name, font.size, font.isBold, font.isItalic)
    }

    private fun getPaint(name: String, size: Float, isBold: Boolean, isItalic: Boolean): Paint {
        val paint = Paint()
        val style = isBold.toInt(Typeface.BOLD) +
                isItalic.toInt(Typeface.ITALIC)
        paint.typeface = Typeface.create(name, style)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = size
        paint.isAntiAlias = true
        return paint
    }

    private fun getFonts(): List<String> {
        val fontFiles = File("/system/fonts").listFiles()
        return fontFiles?.filter { !it.isDirectory }?.map { it.nameWithoutExtension }
            ?: listOf("Droid Sans", "Droid Serif", "Droid Sans Mono", "Roboto")
    }

    private fun chooseFormat(format: String, quality: Float): CompressFormat {
        return when {
            "webp".equals(format, true) -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (quality == 1f) CompressFormat.WEBP_LOSSLESS
                    else CompressFormat.WEBP_LOSSY
                } else {
                    // better versions not available
                    @Suppress("DEPRECATION")
                    CompressFormat.WEBP
                }
            }
            "jpg".equals(format, true) || "jpeg".equals(format, true) -> {
                CompressFormat.JPEG
            }
            else -> {
                if (!"png".equals(format, true)) {
                    println("$format cannot be properly exported, using PNG")
                }
                CompressFormat.PNG
            }
        }
    }

    private fun writeImage(image: Image, output: OutputStream, format: String, quality: Float) {
        if (image is IFloatImage && format == "hdr") {
            Image.writeHDR(image, output)
        } else {
            val intImage = image.asIntImage()
            val intData = intImage.data
            val bitmap =
                Bitmap.createBitmap(intData, image.width, image.height, Bitmap.Config.ARGB_8888)
            bitmap.compress(chooseFormat(format, quality), (quality * 100).toInt(), output)
            bitmap.recycle()
        }
    }
}