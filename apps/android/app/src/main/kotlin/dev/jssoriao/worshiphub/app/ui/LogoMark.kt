package dev.jssoriao.worshiphub.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The mark's geometry, the same numbers as the web's `LogoMark` (`Wordmark.tsx`): view box 0 20 512 530.
private const val HAND = "M 25.500 64.807 C 20.389 65.850, 19.357 71.108, 23.500 75 C 25.521 76.899, 26.005 78.321, 26.024 82.424 C 26.037 85.216, 26.475 89.300, 26.998 91.500 C 27.602 94.039, 27.596 98.422, 26.984 103.500 C 24.159 126.913, 25.250 168.637, 28.941 178.345 C 29.523 179.877, 30 183.957, 30 187.412 C 30 193.237, 30.254 193.955, 33.500 197.297 C 35.425 199.279, 37 201.768, 37 202.828 C 37 206.535, 44.534 222.853, 47.118 224.743 C 48.156 225.502, 48.611 226.772, 48.288 228.008 C 47.934 229.359, 48.663 230.936, 50.480 232.753 C 51.976 234.249, 54.079 237.055, 55.153 238.987 C 58.705 245.381, 61.447 249.466, 66.249 255.516 C 68.862 258.807, 70.999 261.950, 71 262.500 C 71.001 263.641, 80.803 273.969, 92.353 285 C 96.672 289.125, 101.033 294.118, 102.044 296.095 C 103.825 299.577, 110.215 306, 111.899 306 C 117.112 306, 138.522 338.605, 140.607 349.719 C 141.015 351.895, 142.507 354.025, 145.012 356.009 C 150.635 360.463, 151.478 368.162, 148.431 387.239 C 146.586 398.793, 146.587 399.030, 148.484 402.239 C 149.874 404.591, 150.366 407.144, 150.249 411.397 C 150.160 414.640, 150.450 418.015, 150.895 418.897 C 151.340 419.779, 151.332 424.539, 150.878 429.476 C 150.397 434.699, 150.429 438.829, 150.953 439.353 C 152.623 441.023, 172.523 427.161, 173.597 423.579 C 173.940 422.436, 175.580 420.068, 177.241 418.318 C 183.925 411.275, 195.018 394.641, 202.795 380 C 206.247 373.500, 206.247 373.500, 206.374 354.336 C 206.545 328.372, 205.635 327.949, 197.051 350 C 187.009 375.798, 175.922 396.306, 172.996 394.497 C 171.040 393.288, 172.083 386.763, 177.905 363.795 C 188.413 322.339, 189.262 308.271, 182.864 281.681 C 181.159 274.593, 180.968 272.366, 181.892 270.337 C 182.907 268.109, 182.687 267.408, 180.021 264.371 C 177.586 261.598, 177 260.028, 177 256.281 C 177 252.013, 175.767 248.362, 171.192 239.086 C 168.126 232.868, 159.646 229.534, 154.027 232.336 C 151.317 233.689, 150.528 233.701, 147.504 232.437 C 145.612 231.647, 143.214 231, 142.175 231 C 139.148 231, 138.095 220.492, 139.547 204.773 C 140.129 198.461, 139.962 196.590, 138.630 194.558 C 137.734 193.190, 137 190.690, 137 189.002 C 137 186.828, 135.979 184.913, 133.500 182.433 C 131.575 180.508, 130 178.448, 130 177.855 C 130 177.263, 128.214 174.645, 126.032 172.038 C 123.850 169.432, 121.638 166.178, 121.117 164.809 C 119.998 161.864, 110.797 157, 106.347 157 C 101.855 157, 94.690 162.630, 95.430 165.578 C 95.747 166.842, 95.330 170.473, 94.503 173.648 C 90.966 187.227, 93.579 201.588, 103.054 220.650 C 113.460 241.586, 112.366 244.921, 98.402 234.827 C 85.098 225.211, 77.443 217.417, 75.982 212 C 73.078 201.238, 77.713 181.032, 86.910 164.354 C 91.126 156.709, 99 136.004, 99 132.564 C 99 129.985, 91.276 123.847, 87.372 123.323 C 82.157 122.624, 81.665 123.293, 73.061 142.783 C 66.048 158.670, 63.267 169.846, 68.466 161.250 C 73.103 153.582, 74.920 159.144, 72.585 173.861 C 71.657 179.713, 70.992 185.400, 71.107 186.500 C 71.757 192.703, 69.915 193.608, 65.667 189.175 C 58.001 181.173, 59.593 166.102, 71.231 136.500 C 74.258 128.800, 77.499 119.125, 78.432 115 C 79.366 110.875, 80.798 106.268, 81.614 104.762 C 84.537 99.371, 75.792 88, 68.722 88 C 62.924 88, 60.987 90.241, 57.490 101 C 51.688 118.848, 50.504 118.974, 50.485 101.750 C 50.458 77.058, 40.149 61.816, 25.500 64.807"
private const val ARCH = "M196 468 C 228 400 244 320 256 250 C 268 320 284 400 316 468"
private val RIPPLES = listOf("M222 488 Q256 500 290 488" to 0.95f, "M200 504 Q256 520 312 504" to 0.6f, "M178 520 Q256 540 334 520" to 0.32f)
private const val STAR = "M256 62 L266 130 L334 140 L266 150 L256 218 L246 150 L178 140 L246 130 Z"
private const val VIEW_TOP = 20f
private const val VIEW_WIDTH = 512f
private const val VIEW_HEIGHT = 530f

private fun path(data: String): Path = PathParser().parsePathString(data).toPath()

/**
 * The app's mark: two raised hands around a four-point star, the arch between them and three ripples. Its own colours per
 * theme (the `mark-*` tokens), never a church's. Not for the launcher icon, which is unchanged.
 */
@Composable
fun LogoMark(modifier: Modifier = Modifier, height: Dp = 72.dp) {
    val c = WorshipHubTheme.colors
    val hand = remember { path(HAND) }
    val arch = remember { path(ARCH) }
    val ripples = remember { RIPPLES.map { path(it.first) to it.second } }
    val star = remember { path(STAR) }
    Canvas(modifier.height(height).aspectRatio(VIEW_WIDTH / VIEW_HEIGHT)) {
        val k = size.width / VIEW_WIDTH
        withTransform({ scale(k, k, Offset.Zero); translate(0f, -VIEW_TOP) }) {
            val body = Brush.linearGradient(listOf(c.markTop, c.markBottom), start = Offset(0f, 60f), end = Offset(0f, 486f))
            drawPath(hand, body)
            withTransform({ scale(-1f, 1f, Offset(VIEW_WIDTH / 2, 0f)) }) { drawPath(hand, body) }
            drawPath(arch, body, style = Stroke(24f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            for ((ripple, alpha) in ripples) drawPath(ripple, body, alpha = alpha, style = Stroke(6f, cap = StrokeCap.Round))
            val glow = Brush.radialGradient(
                0f to c.markGlow, 0.35f to c.markTop.copy(alpha = 0.8f), 1f to c.markTop.copy(alpha = 0f),
                center = Offset(256f, 140f), radius = 78f,
            )
            drawCircle(glow, radius = 78f, center = Offset(256f, 140f))
            drawPath(star, c.markStar)
        }
    }
}
