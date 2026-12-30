package dev.jssoriao.worshiphub.app.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** WCAG contrast on ARGB colours (alpha ignored: pass opaque colours), the same maths as the web's `theme.ts`. */
object Contrast {
    private fun linear(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(argb: Long): Double {
        val r = linear(((argb shr 16) and 0xFF).toInt())
        val g = linear(((argb shr 8) and 0xFF).toInt())
        val b = linear((argb and 0xFF).toInt())
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun ratio(a: Long, b: Long): Double {
        val (x, y) = luminance(a) to luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    /** [top] (its own alpha) drawn over the opaque [base], as an opaque colour. */
    fun over(top: Long, base: Long): Long = blend(top, (top ushr 24).toInt() / 255.0, base)

    /** [top]'s colour at [alpha] over the opaque [base]. */
    fun blend(top: Long, alpha: Double, base: Long): Long {
        fun mix(shift: Int): Long {
            val t = ((top shr shift) and 0xFF).toDouble()
            val b = ((base shr shift) and 0xFF).toDouble()
            return Math.round(t * alpha + b * (1 - alpha))
        }
        return 0xFF000000 or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}
