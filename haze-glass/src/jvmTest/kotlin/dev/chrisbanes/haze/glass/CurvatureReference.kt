// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Double-precision geometry for the continuous-curvature tests: closest points on kyant's cubic
 * Bezier corners and the signed distance, outward normal, boundary points and legacy superellipse
 * distances they imply. Independent of the shader's fixed-iteration float math.
 */
internal object CurvatureReference {

  class Vec2(val x: Double, val y: Double) {
    operator fun plus(other: Vec2) = Vec2(x + other.x, y + other.y)
    operator fun minus(other: Vec2) = Vec2(x - other.x, y - other.y)
    operator fun times(scale: Double) = Vec2(x * scale, y * scale)
    fun dot(other: Vec2) = x * other.x + y * other.y
    fun cross(other: Vec2) = x * other.y - y * other.x
    fun length() = hypot(x, y)
    fun normalized() = length().let { if (it > 1e-12) Vec2(x / it, y / it) else Vec2(0.0, 0.0) }
  }

  fun vec(offset: Offset) = Vec2(offset.x.toDouble(), offset.y.toDouble())
  fun offset(v: Vec2) = Offset(v.x.toFloat(), v.y.toFloat())

  private class Corner(
    val radius: Double,
    val left: Boolean,
    val top: Boolean,
    val segments: List<Array<Vec2>>,
    val extentX: Double,
    val extentY: Double,
  )

  private fun corners(size: Size, radii: CornerRadii): List<Corner> {
    val corners = CurvatureCornerBuilder.cornersFor(size, radii)
    val specs = listOf(
      Triple(corners[0], true, true),
      Triple(corners[1], false, true),
      Triple(corners[2], false, false),
      Triple(corners[3], true, false),
    )
    return specs.map { (corner, left, top) ->
      val points = corner.points
      val pts = (0 until 10).map { Vec2(points[it * 2], points[it * 2 + 1]) }
      Corner(
        radius = corner.radius.toDouble(),
        left = left,
        top = top,
        segments = listOf(
          arrayOf(pts[0], pts[1], pts[2], pts[3]),
          arrayOf(pts[3], pts[4], pts[5], pts[6]),
          arrayOf(pts[6], pts[7], pts[8], pts[9]),
        ),
        extentX = corner.extentX.toDouble(),
        extentY = corner.extentY.toDouble(),
      )
    }
  }

  /** Edge distances of [point] from corner [index]'s two edges. */
  private fun edgeDistance(point: Vec2, size: Size, index: Int): Vec2 = when (index) {
    0 -> point
    1 -> Vec2(size.width - point.x, point.y)
    2 -> Vec2(size.width - point.x, size.height - point.y)
    else -> Vec2(point.x, size.height - point.y)
  }

  private fun cubicPoint(seg: Array<Vec2>, t: Double): Vec2 {
    val u = 1.0 - t
    return seg[0] * (u * u * u) + seg[1] * (3.0 * u * u * t) + seg[2] * (3.0 * u * t * t) + seg[3] * (t * t * t)
  }

  private fun cubicTangent(seg: Array<Vec2>, t: Double): Vec2 {
    val u = 1.0 - t
    return ((seg[1] - seg[0]) * (u * u) + (seg[2] - seg[1]) * (2.0 * u * t) + (seg[3] - seg[2]) * (t * t)) * 3.0
  }

  private fun cubicSecondDerivative(seg: Array<Vec2>, t: Double): Vec2 {
    val u = 1.0 - t
    return (seg[2] - seg[1] * 2.0 + seg[0]) * (6.0 * u) + (seg[3] - seg[2] * 2.0 + seg[1]) * (6.0 * t)
  }

  private class Closest(val point: Vec2, val tangent: Vec2, val distanceSquared: Double)

  private fun closestOnSegment(q: Vec2, seg: Array<Vec2>): Closest {
    // Dense coarse search followed by Double Newton refinement for the global minimum.
    val samples = 256
    var bestT = 0.0
    var best = Double.POSITIVE_INFINITY
    for (i in 0..samples) {
      val t = i.toDouble() / samples
      val d = (cubicPoint(seg, t) - q)
      val d2 = d.dot(d)
      if (d2 < best) {
        best = d2
        bestT = t
      }
    }
    var t = bestT
    repeat(32) {
      val point = cubicPoint(seg, t)
      val tangent = cubicTangent(seg, t)
      val second = cubicSecondDerivative(seg, t)
      val offset = point - q
      val f = offset.dot(tangent)
      val fp = tangent.dot(tangent) + offset.dot(second)
      if (abs(fp) > 1e-14) t = (t - f / fp).coerceIn(0.0, 1.0)
    }
    var result = Closest(cubicPoint(seg, t), cubicTangent(seg, t), 0.0).let {
      val d = it.point - q
      Closest(it.point, it.tangent, d.dot(d))
    }
    for ((endT, point) in listOf(0.0 to seg[0], 1.0 to seg[3])) {
      val d = point - q
      val d2 = d.dot(d)
      if (d2 < result.distanceSquared) {
        val tangent = if (endT == 0.0) seg[1] - seg[0] else seg[3] - seg[2]
        result = Closest(point, tangent, d2)
      }
    }
    return result
  }

  /** Signed distance (negative inside) and outward normal at [localPoint] in material-local pixels. */
  fun signedDistanceAndNormal(size: Size, radii: CornerRadii, localPoint: Offset): Pair<Double, Vec2> {
    val point = vec(localPoint)
    val hx = size.width / 2.0
    val hy = size.height / 2.0
    val ex = abs(point.x - hx) - hx
    val ey = abs(point.y - hy) - hy
    val outside = hypot(max(ex, 0.0), max(ey, 0.0))
    val inside = min(max(ex, ey), 0.0)
    var sd = outside + inside
    var normal = if (ex > ey) {
      Vec2(if (point.x < hx) -1.0 else 1.0, 0.0)
    } else {
      Vec2(0.0, if (point.y < hy) -1.0 else 1.0)
    }
    val cornerList = corners(size, radii)
    for ((index, corner) in cornerList.withIndex()) {
      if (corner.radius <= 0.0) continue
      val u = edgeDistance(point, size, index)
      if (!(u.x < corner.extentX && u.y < corner.extentY)) continue
      // deltaMirror maps legacy corner deltas; the gradient orientation is the opposite in x.
      val deltaMirror = Vec2(if (corner.left) 1.0 else -1.0, if (corner.top) 1.0 else -1.0)
      val q = Vec2((corner.radius - u.x) / corner.radius, u.y / corner.radius)
      var best: Closest? = null
      for (segment in corner.segments) {
        val candidate = closestOnSegment(q, segment)
        if (best == null || candidate.distanceSquared < best.distanceSquared) best = candidate
      }
      val closest = checkNotNull(best)
      val offset = q - closest.point
      val distance = sqrt(closest.distanceSquared)
      val side = closest.tangent.cross(offset)
      val sign = if (side >= 0.0) -1.0 else 1.0
      val cornerSd = sign * distance * corner.radius
      if (cornerSd > sd) {
        sd = cornerSd
        val tangentOutward = Vec2(closest.tangent.y, -closest.tangent.x).normalized()
        normal = Vec2(
          deltaMirror.x * -tangentOutward.x,
          deltaMirror.y * tangentOutward.y,
        )
      }
    }
    return sd to normal
  }

  fun signedDistance(size: Size, radii: CornerRadii, localPoint: Offset): Double =
    signedDistanceAndNormal(size, radii, localPoint).first

  /** Legacy superellipse or circular corner distance, following the legacy continuous shader. */
  fun legacySignedDistance(size: Size, radii: CornerRadii, localPoint: Offset): Double {
    val point = vec(localPoint)
    val hx = size.width / 2.0
    val hy = size.height / 2.0
    val ex = abs(point.x - hx) - hx
    val ey = abs(point.y - hy) - hy
    var sd = hypot(max(ex, 0.0), max(ey, 0.0)) + min(max(ex, ey), 0.0)
    val radiusList = listOf(radii.topLeft, radii.topRight, radii.bottomRight, radii.bottomLeft)
    val smoothingList = listOf(
      radii.topLeftSmoothing,
      radii.topRightSmoothing,
      radii.bottomRightSmoothing,
      radii.bottomLeftSmoothing,
    )
    for (index in 0 until 4) {
      val extentF = continuousCornerExtent(radiusList[index], smoothingList[index])
      if (extentF <= 0f) continue
      val extent = extentF.toDouble()
      val u = edgeDistance(point, size, index)
      if (!(u.x < extent && u.y < extent)) continue
      val center = when (index) {
        0 -> Vec2(extent, extent)
        1 -> Vec2(size.width - extent, extent)
        2 -> Vec2(size.width - extent, size.height - extent)
        else -> Vec2(extent, size.height - extent)
      }
      val exponent = continuousCornerExponent(smoothingList[index]).toDouble()
      val delta = point - center
      val cornerSd = if (exponent <= 2.0) {
        delta.length() - extent
      } else {
        val a = Vec2(abs(delta.x) / extent, abs(delta.y) / extent)
        val norm = (a.x.pow(exponent) + a.y.pow(exponent)).pow(1.0 / exponent)
        val g = Vec2((a.x / norm).pow(exponent - 1.0), (a.y / norm).pow(exponent - 1.0))
        (norm - 1.0) * extent / max(g.length(), 1e-12)
      }
      sd = max(sd, cornerSd)
    }
    return sd
  }

  /**
   * Boundary points and outward normals of corner [cornerIndex] (top-left, top-right,
   * bottom-right, bottom-left) at segment [segment] parameter [t], in material-local pixels.
   */
  fun cornerBoundary(size: Size, radii: CornerRadii, cornerIndex: Int, segment: Int, t: Double): Pair<Offset, Vec2> {
    val corner = corners(size, radii)[cornerIndex]
    val seg = corner.segments[segment]
    val q = cubicPoint(seg, t)
    val tangent = cubicTangent(seg, t)
    val u = Vec2((1.0 - q.x) * corner.radius, q.y * corner.radius)
    val local = when (cornerIndex) {
      0 -> Vec2(u.x, u.y)
      1 -> Vec2(size.width - u.x, u.y)
      2 -> Vec2(size.width - u.x, size.height - u.y)
      else -> Vec2(u.x, size.height - u.y)
    }
    val deltaMirror = Vec2(if (corner.left) 1.0 else -1.0, if (corner.top) 1.0 else -1.0)
    val tangentOutward = Vec2(tangent.y, -tangent.x)
    val normal = Vec2(deltaMirror.x * -tangentOutward.x, deltaMirror.y * tangentOutward.y).normalized()
    return offset(local) to normal
  }
}
