package com.scankaro.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint

/** Image enhancement filters for scanned pages. */
object Filters {

    enum class Type(val label: String) {
        NO_SHADOW("No Shadow"), ORIGINAL("Original"), LIGHTEN("Lighten"),
        MAGIC("Magic Color"), GRAY("Grayscale"), BW("B&W")
    }

    fun rotate(src: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return src
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** Returns a new bitmap; [src] is left untouched */
    fun apply(src: Bitmap, type: Type): Bitmap = when (type) {
        Type.ORIGINAL -> src.copy(Bitmap.Config.ARGB_8888, true)
        Type.LIGHTEN -> matrix(src, brightness(1.12f, 22f))
        Type.NO_SHADOW -> removeShadow(src, 238)
        Type.MAGIC -> matrix(removeShadow(src, 245), concat(contrast(1.25f, -10f), saturation(1.35f)), recycleSrc = true)
        Type.GRAY -> matrix(removeShadow(src, 242), concat(saturation(0f), contrast(1.15f, -8f)), recycleSrc = true)
        Type.BW -> threshold(removeShadow(src, 245))
    }

    // ---------------- colour matrices ----------------

    private fun brightness(scale: Float, add: Float) = ColorMatrix(floatArrayOf(
        scale, 0f, 0f, 0f, add,
        0f, scale, 0f, 0f, add,
        0f, 0f, scale, 0f, add,
        0f, 0f, 0f, 1f, 0f
    ))

    private fun contrast(c: Float, add: Float): ColorMatrix {
        val t = (1f - c) * 128f + add
        return ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f
        ))
    }

    private fun saturation(s: Float) = ColorMatrix().apply { setSaturation(s) }

    private fun concat(a: ColorMatrix, b: ColorMatrix) = ColorMatrix(a).apply { postConcat(b) }

    private fun matrix(src: Bitmap, cm: ColorMatrix, recycleSrc: Boolean = false): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) })
        if (recycleSrc) src.recycle()
        return out
    }

    // ---------------- shadow removal ----------------

    /**
     * Estimates the paper background with a heavy blur (down-scale then up-scale) and divides it out,
     * which flattens shadows and uneven lighting while keeping text dark.
     */
    private fun removeShadow(src: Bitmap, white: Int): Bitmap {
        val w = src.width
        val h = src.height
        val sw = (w / 32).coerceAtLeast(4)
        val sh = (h / 32).coerceAtLeast(4)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        // dilate (max filter) so ink strokes do not darken the background estimate
        val sp = IntArray(sw * sh)
        small.getPixels(sp, 0, sw, 0, 0, sw, sh)
        small.recycle()
        val dil = IntArray(sw * sh)
        for (y in 0 until sh) for (x in 0 until sw) {
            var r = 0; var g = 0; var b = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, sw - 1)
                val yy = (y + dy).coerceIn(0, sh - 1)
                val p = sp[yy * sw + xx]
                r = maxOf(r, (p shr 16) and 0xFF); g = maxOf(g, (p shr 8) and 0xFF); b = maxOf(b, p and 0xFF)
            }
            dil[y * sw + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val smallBg = Bitmap.createBitmap(dil, sw, sh, Bitmap.Config.ARGB_8888)
        val bg = Bitmap.createScaledBitmap(smallBg, w, h, true)
        smallBg.recycle()

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        val brow = IntArray(w)
        for (y in 0 until h) {
            src.getPixels(row, 0, w, 0, y, w, 1)
            bg.getPixels(brow, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                val q = brow[x]
                val r = div((p shr 16) and 0xFF, (q shr 16) and 0xFF, white)
                val g = div((p shr 8) and 0xFF, (q shr 8) and 0xFF, white)
                val b = div(p and 0xFF, q and 0xFF, white)
                row[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        bg.recycle()
        return out
    }

    private fun div(c: Int, bg: Int, white: Int): Int {
        if (bg <= 0) return c
        val v = c * white / bg
        return if (v > 255) 255 else v
    }

    /** Black & white with a threshold just below the paper tone */
    private fun threshold(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val row = IntArray(w)
        for (y in 0 until h) {
            src.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                val l = (((p shr 16) and 0xFF) * 30 + ((p shr 8) and 0xFF) * 59 + (p and 0xFF) * 11) / 100
                row[x] = if (l > 170) -0x1 else -0x1000000
            }
            src.setPixels(row, 0, w, 0, y, w, 1)
        }
        return src
    }
}
