// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.util.fastCoerceIn
import kotlin.math.acos
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The continuous-curvature corner geometry of kyant shapes 1.2.1
 * (`com.kyant.shapes.ContinuousCurvatureRoundedRectangleCornerBuilder`).
 *
 * A corner is three cubic Bezier segments running from the horizontal edge to the vertical edge.
 * Its shape depends only on the corner's normalized fractions
 * `tW = clamp((width / 2 - r) / r, 0, 1)` and `tH = clamp((height / 2 - r) / r, 0, 1)`, computed
 * in Double precision exactly as kyant does. The CPU paths, fallback paths, and shader uniforms all
 * consume this one description, so every surface matches kyant's `Shape.createOutline`.
 */
internal object CurvatureCornerBuilder {

  private const val EXTENDED_FRACTION: Double = 2.0 / 3.0
  private const val ARC_FRACTION: Double = 0.5

  private const val SQRT_2: Double = 1.4142135623730951
  private const val FRAC_PI_4: Double = 0.7853981633974483
  private const val FRAC_1_SQRT_2: Double = 0.7071067811865476

  private val theta = (1.0 - ARC_FRACTION) * FRAC_PI_4
  private val cos = cos(theta)
  private val sin = sin(theta)
  private val cot = 1.0 / tan(theta)
  private val cos2 = cos * cos
  private val sin2 = sin * sin
  private val cos3 = cos2 * cos
  private val sin3 = sin2 * sin

  private val k0 =
    27.0 * (SQRT_2 - 6.0 * cos + 6.0 * SQRT_2 * cos2 - 4.0 * cos3) * cot +
      2.0 * sin * (-9.0 + 2.0 * (SQRT_2 - 2.0 * sin) * sin3 + 2.0 * SQRT_2 * cos * (9.0 + sin2) - 2.0 * cos2 * (9.0 + 2.0 * sin2))
  private val k1 =
    -81.0 * (-2.0 + SQRT_2 + 4.0 * (-1.0 + SQRT_2) * cos + 2.0 * (-2.0 + SQRT_2) * cos2) * cot -
      4.0 * sin * (-9.0 + 9.0 * SQRT_2 + SQRT_2 * sin3 + (-2.0 + SQRT_2) * cos * (9.0 + sin2))
  private val k2 =
    9.0 * (9.0 * (-4.0 + 3.0 * SQRT_2 + (-6.0 + 4.0 * SQRT_2) * cos) * cot + (-6.0 + 4.0 * SQRT_2) * sin)
  private val k3 =
    27.0 * (10.0 - 7.0 * SQRT_2) * cot

  private val cache: Array<Array<DoubleArray>> =
    arrayOf(
      arrayOf(
        buildEvenCornerBezierPoints(0.0),
        buildUnevenCornerBezierPoints(0.0, 1.0),
      ),
      arrayOf(
        buildUnevenCornerBezierPoints(1.0, 0.0),
        buildEvenCornerBezierPoints(1.0),
      ),
    )

  /**
   * The 20 normalized coordinates of one corner: ten points `P0..P9` of the three cubic segments
   * `P0..P3`, `P3..P6` and `P6..P9`. [horizontal] and [vertical] are kyant's `tW` and `tH`.
   */
  fun points(horizontal: Double, vertical: Double): DoubleArray {
    val i = when (horizontal) {
      0.0 -> 0
      1.0 -> 1
      else -> return buildCornerBezierPoints(horizontal, vertical)
    }
    val j = when (vertical) {
      0.0 -> 0
      1.0 -> 1
      else -> return buildCornerBezierPoints(horizontal, vertical)
    }
    return cache[i][j]
  }

  /**
   * The normalized points of a corner with [radius] on a shape of [width] and [height], using
   * kyant's fractions from the shape size and radius. Degenerate zero sizes keep finite points;
   * callers skip zero-radius corners.
   */
  fun pointsFor(width: Float, height: Float, radius: Float): DoubleArray {
    if (radius <= 0f || width <= 0f || height <= 0f) return cache[1][1]
    val r = radius.toDouble()
    val horizontal = ((width * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
    val vertical = ((height * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
    return points(horizontal, vertical)
  }

  /** The four corners of [size] with [radii], in top-left, top-right, bottom-right, bottom-left order. */
  fun cornersFor(size: Size, radii: CornerRadii): List<CurvatureCorner> = listOf(
    CurvatureCorner(size, radii.topLeft),
    CurvatureCorner(size, radii.topRight),
    CurvatureCorner(size, radii.bottomRight),
    CurvatureCorner(size, radii.bottomLeft),
  )

  /**
   * Packs one corner's normalized curve as four float4 blocks at [offset]:
   * `(x0, x1, x2, x3)`, `(y3, x4, y4, x5)`, `(y5, x6, y6, y7)`, `(y8, y9, 0, 0)`.
   * The omitted coordinates are fixed by construction: `P0..P2` lie on `y = 0` and `P7..P9` on `x = 1`.
   */
  fun packCorner(size: Size, radius: Float, out: FloatArray, offset: Int) {
    packCorner(pointsFor(size.width, size.height, radius), out, offset)
  }

  /** Packs [points] as four float4 blocks at [offset]; see [packCorner]. */
  fun packCorner(points: DoubleArray, out: FloatArray, offset: Int) {
    out[offset] = points[0].toFloat()
    out[offset + 1] = points[2].toFloat()
    out[offset + 2] = points[4].toFloat()
    out[offset + 3] = points[6].toFloat()
    out[offset + 4] = points[7].toFloat()
    out[offset + 5] = points[8].toFloat()
    out[offset + 6] = points[9].toFloat()
    out[offset + 7] = points[10].toFloat()
    out[offset + 8] = points[11].toFloat()
    out[offset + 9] = points[12].toFloat()
    out[offset + 10] = points[13].toFloat()
    out[offset + 11] = points[15].toFloat()
    out[offset + 12] = points[17].toFloat()
    out[offset + 13] = points[19].toFloat()
    out[offset + 14] = 0f
    out[offset + 15] = 0f
  }

  /** Packs all four corners of [radii] on [size] into 64 floats at [offset]. */
  fun packCorners(size: Size, radii: CornerRadii, out: FloatArray, offset: Int = 0) {
    packCorner(size, radii.topLeft, out, offset)
    packCorner(size, radii.topRight, out, offset + 16)
    packCorner(size, radii.bottomRight, out, offset + 32)
    packCorner(size, radii.bottomLeft, out, offset + 48)
  }

  private fun buildCornerBezierPoints(tH: Double, tV: Double): DoubleArray =
    if (tH == tV) buildEvenCornerBezierPoints(tH) else buildUnevenCornerBezierPoints(tH, tV)

  private fun buildEvenCornerBezierPoints(t: Double = 1.0): DoubleArray {
    val k = EXTENDED_FRACTION * t

    val kappa = solveCubicSingle(k3, k2, k1 + 8.0 * (-k) * sin3 * sin, k0)

    val x3 = FRAC_1_SQRT_2 + (-FRAC_1_SQRT_2 + sin) / kappa
    val y3 = 1.0 - FRAC_1_SQRT_2 + (FRAC_1_SQRT_2 - cos) / kappa
    val x2 = x3 - y3 * cot
    val x1 = x2 - 1.5 * kappa * y3 * y3 / sin3
    val x0 = -k

    val x6 = 1.0 - y3
    val y6 = 1.0 - x3
    val y7 = 1.0 - x2
    val y8 = 1.0 - x1
    val y9 = 1.0 - x0

    val a = 1.5 * kappa
    val g = cos2 - sin2
    val x36 = x6 - x3
    val y36 = y6 - y3
    val c = -(cos * y36 - sin * x36)
    val lambda = (-g + sqrt(g * g - 4.0 * a * c)) / (2.0 * a)
    val x4 = x3 + lambda * cos
    val y4 = y3 + lambda * sin
    val x5 = x6 - lambda * sin
    val y5 = y6 - lambda * cos

    return doubleArrayOf(x0, 0.0, x1, 0.0, x2, 0.0, x3, y3, x4, y4, x5, y5, x6, y6, 1.0, y7, 1.0, y8, 1.0, y9)
  }

  private fun buildUnevenCornerBezierPoints(tH: Double = 1.0, tV: Double = 1.0): DoubleArray {
    val kH = EXTENDED_FRACTION * tH
    val kV = EXTENDED_FRACTION * tV

    val kappa3 = solveCubicSingle(k3, k2, k1 + 8.0 * (-kH) * sin3 * sin, k0)
    val kappa6 = solveCubicSingle(k3, k2, k1 + 8.0 * (-kV) * sin3 * sin, k0)

    val x3 = FRAC_1_SQRT_2 + (-FRAC_1_SQRT_2 + sin) / kappa3
    val y3 = 1.0 - FRAC_1_SQRT_2 + (FRAC_1_SQRT_2 - cos) / kappa3
    val x2 = x3 - y3 * cot
    val x1 = x2 - 1.5 * kappa3 * y3 * y3 / sin3
    val x0 = -kH

    val x3p = FRAC_1_SQRT_2 + (-FRAC_1_SQRT_2 + sin) / kappa6
    val y3p = 1.0 - FRAC_1_SQRT_2 + (FRAC_1_SQRT_2 - cos) / kappa6
    val x2p = x3p - y3p * cot
    val x1p = x2p - 1.5 * kappa6 * y3p * y3p / sin3
    val x0p = -kV
    val x6 = 1.0 - y3p
    val y6 = 1.0 - x3p
    val y7 = 1.0 - x2p
    val y8 = 1.0 - x1p
    val y9 = 1.0 - x0p

    val a = 1.5 * kappa3
    val b = 1.5 * kappa6
    val g = cos2 - sin2
    val x36 = x6 - x3
    val y36 = y6 - y3
    val c = -(cos * y36 - sin * x36)
    val d = sin * y36 - cos * x36
    val p = 2.0 * (d / b)
    val q = g * g * g / (a * b * b)
    val r = (a * d * d + c * g * g) / (a * b * b)
    val lambda6 = solveDepressedQuarticSingle(p, q, r)
    val lambda3 = (-d - b * lambda6 * lambda6) / g
    val x4 = x3 + lambda3 * cos
    val y4 = y3 + lambda3 * sin
    val x5 = x6 - lambda6 * sin
    val y5 = y6 - lambda6 * cos

    return doubleArrayOf(x0, 0.0, x1, 0.0, x2, 0.0, x3, y3, x4, y4, x5, y5, x6, y6, 1.0, y7, 1.0, y8, 1.0, y9)
  }

  private fun solveCubicSingle(a: Double, b: Double, c: Double, d: Double): Double {
    val f = ((3.0 * c / a) - (b * b) / (a * a)) / 3.0
    val g = ((2.0 * b * b * b) / (a * a * a) - (9.0 * b * c) / (a * a) + (27.0 * d) / a) / 27.0
    val h = g * g / 4.0 + f * f * f / 27.0
    val sqrtH = sqrt(h)
    return cbrt(-g / 2.0 + sqrtH) + cbrt(-g / 2.0 - sqrtH) - b / (3.0 * a)
  }

  private fun solveDepressedQuarticSingle(p: Double, q: Double, r: Double): Double {
    val b = -p / 2.0
    val c = -r
    val d = r * p / 2.0 - q * q / 8.0
    val f = ((3.0 * c) - (b * b)) / 3.0
    val g = ((2.0 * b * b * b) - (9.0 * b * c) + (27.0 * d)) / 27.0
    val r = sqrt(-f * f * f / 27.0)
    val phi = acos(-g / (2.0 * r))
    val y = 2.0 * sqrt(-f / 3.0) * cos(phi / 3.0)
    val z = y - b / 3.0
    val u = sqrt(2.0 * z - p)
    return (u - sqrt(u * u - 4.0 * (z + q / (2.0 * u)))) / 2.0
  }
}

/**
 * One continuous-curvature corner of a shape: its clamped [radius] and the 20 normalized points from
 * [CurvatureCornerBuilder]. [extentX] and [extentY] are how far its corner box reaches along each
 * edge, in pixels.
 */
internal class CurvatureCorner(size: Size, val radius: Float) {
  val points: DoubleArray = CurvatureCornerBuilder.pointsFor(size.width, size.height, radius)
  val extentX: Float = (radius.toDouble() - points[0] * radius).toFloat()
  val extentY: Float = (points[19] * radius).toFloat()
}

/**
 * Adds the exact kyant continuous-curvature rounded rectangle in [rect], with per-corner clamped
 * radii, matching `com.kyant.shapes`' `continuousCurvatureRoundedRectanglePath` point for point.
 * Negative or degenerate rects and all-zero radii add the plain rectangle.
 */
internal fun Path.addContinuousCurvatureRoundRect(
  rect: Rect,
  topLeft: Float,
  topRight: Float,
  bottomRight: Float,
  bottomLeft: Float,
) {
  val width = rect.width
  val height = rect.height
  if (
    width <= 0f || height <= 0f ||
    (topLeft == 0f && topRight == 0f && bottomRight == 0f && bottomLeft == 0f)
  ) {
    addRect(rect)
    return
  }
  val w = width.toDouble()
  val h = height.toDouble()
  val originX = rect.left.toDouble()
  val originY = rect.top.toDouble()

  var r = topRight.toDouble()
  var tW = ((width * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  var tH = ((height * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  var p = CurvatureCornerBuilder.points(tW, tH)

  var x = w - r
  var y = 0.0
  moveTo((originX + x + p[0] * r).toFloat(), (originY + y + p[1] * r).toFloat())
  cubicTo(
    (originX + x + p[2] * r).toFloat(),
    (originY + y + p[3] * r).toFloat(),
    (originX + x + p[4] * r).toFloat(),
    (originY + y + p[5] * r).toFloat(),
    (originX + x + p[6] * r).toFloat(),
    (originY + y + p[7] * r).toFloat(),
  )
  cubicTo(
    (originX + x + p[8] * r).toFloat(),
    (originY + y + p[9] * r).toFloat(),
    (originX + x + p[10] * r).toFloat(),
    (originY + y + p[11] * r).toFloat(),
    (originX + x + p[12] * r).toFloat(),
    (originY + y + p[13] * r).toFloat(),
  )
  cubicTo(
    (originX + x + p[14] * r).toFloat(),
    (originY + y + p[15] * r).toFloat(),
    (originX + x + p[16] * r).toFloat(),
    (originY + y + p[17] * r).toFloat(),
    (originX + x + p[18] * r).toFloat(),
    (originY + y + p[19] * r).toFloat(),
  )

  r = bottomRight.toDouble()
  tW = ((width * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  tH = ((height * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  p = CurvatureCornerBuilder.points(tW, tH)

  x = w - r
  y = h
  lineTo((originX + x + p[18] * r).toFloat(), (originY + y - p[19] * r).toFloat())
  cubicTo(
    (originX + x + p[16] * r).toFloat(),
    (originY + y - p[17] * r).toFloat(),
    (originX + x + p[14] * r).toFloat(),
    (originY + y - p[15] * r).toFloat(),
    (originX + x + p[12] * r).toFloat(),
    (originY + y - p[13] * r).toFloat(),
  )
  cubicTo(
    (originX + x + p[10] * r).toFloat(),
    (originY + y - p[11] * r).toFloat(),
    (originX + x + p[8] * r).toFloat(),
    (originY + y - p[9] * r).toFloat(),
    (originX + x + p[6] * r).toFloat(),
    (originY + y - p[7] * r).toFloat(),
  )
  cubicTo(
    (originX + x + p[4] * r).toFloat(),
    (originY + y - p[5] * r).toFloat(),
    (originX + x + p[2] * r).toFloat(),
    (originY + y - p[3] * r).toFloat(),
    (originX + x + p[0] * r).toFloat(),
    (originY + y - p[1] * r).toFloat(),
  )

  r = bottomLeft.toDouble()
  tW = ((width * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  tH = ((height * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  p = CurvatureCornerBuilder.points(tW, tH)

  x = r
  y = h
  lineTo((originX + x - p[0] * r).toFloat(), (originY + y - p[1] * r).toFloat())
  cubicTo(
    (originX + x - p[2] * r).toFloat(),
    (originY + y - p[3] * r).toFloat(),
    (originX + x - p[4] * r).toFloat(),
    (originY + y - p[5] * r).toFloat(),
    (originX + x - p[6] * r).toFloat(),
    (originY + y - p[7] * r).toFloat(),
  )
  cubicTo(
    (originX + x - p[8] * r).toFloat(),
    (originY + y - p[9] * r).toFloat(),
    (originX + x - p[10] * r).toFloat(),
    (originY + y - p[11] * r).toFloat(),
    (originX + x - p[12] * r).toFloat(),
    (originY + y - p[13] * r).toFloat(),
  )
  cubicTo(
    (originX + x - p[14] * r).toFloat(),
    (originY + y - p[15] * r).toFloat(),
    (originX + x - p[16] * r).toFloat(),
    (originY + y - p[17] * r).toFloat(),
    (originX + x - p[18] * r).toFloat(),
    (originY + y - p[19] * r).toFloat(),
  )

  r = topLeft.toDouble()
  tW = ((width * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  tH = ((height * 0.5 - r) / r).fastCoerceIn(0.0, 1.0)
  p = CurvatureCornerBuilder.points(tW, tH)

  x = r
  y = 0.0
  lineTo((originX + x - p[18] * r).toFloat(), (originY + y + p[19] * r).toFloat())
  cubicTo(
    (originX + x - p[16] * r).toFloat(),
    (originY + y + p[17] * r).toFloat(),
    (originX + x - p[14] * r).toFloat(),
    (originY + y + p[15] * r).toFloat(),
    (originX + x - p[12] * r).toFloat(),
    (originY + y + p[13] * r).toFloat(),
  )
  cubicTo(
    (originX + x - p[10] * r).toFloat(),
    (originY + y + p[11] * r).toFloat(),
    (originX + x - p[8] * r).toFloat(),
    (originY + y + p[9] * r).toFloat(),
    (originX + x - p[6] * r).toFloat(),
    (originY + y + p[7] * r).toFloat(),
  )
  cubicTo(
    (originX + x - p[4] * r).toFloat(),
    (originY + y + p[5] * r).toFloat(),
    (originX + x - p[2] * r).toFloat(),
    (originY + y + p[3] * r).toFloat(),
    (originX + x - p[0] * r).toFloat(),
    (originY + y + p[1] * r).toFloat(),
  )

  close()
}
