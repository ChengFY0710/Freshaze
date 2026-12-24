// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn

/**
 * Which corner curve a [ContinuousCurvatureShape] draws, matching kyant shapes'
 * `RoundedCornerStyle`.
 *
 * Future minor releases may add entries. Keep an `else` branch when you match exhaustively with `when`.
 */
public enum class CurvatureCornerStyle {
  /** Circular arcs, as `RoundedCornerStyle.Circular` draws. */
  Circular,

  /**
   * Continuous-curvature corners, as `RoundedCornerStyle.Continuous` draws: three cubic Bezier
   * segments per corner, easing from each edge over up to 5/3 of the corner's radius.
   */
  Continuous,
}

/**
 * A rounded-rectangle shape with per-corner sizes and kyant shapes' exact corner curves, matching
 * `RoundedRectangle`, `UnevenRoundedRectangle`, `Capsule` and `Rectangle` from kyant shapes 1.2.1.
 *
 * This is the shape Glass renders natively with zero contour error: pass it to [GlassStyleScope.shape]
 * for Glass masking, refraction, lighting, and rim, and pass the same shape to `Modifier.clip`,
 * `Modifier.border`, or an indication so they match the Glass silhouette. The outline is computed
 * with kyant's own corner construction, so it coincides with the shapes library's outline to
 * floating-point precision.
 *
 * Each corner size resolves at the actual size and density and is clamped to `minDimension / 2` on
 * its own, as kyant shapes clamp it; start and end corners follow layout direction. A shape whose
 * corners all clamp to zero draws a rectangle. With [CurvatureCornerStyle.Circular], or with
 * [CurvatureCornerStyle.Continuous] on a square whose corners all reach half its side, the outline
 * is a rounded rectangle of circular arcs; otherwise it is a path of three cubic Bezier segments
 * per non-zero corner. A capsule, whose corners reach half the shortest side, therefore draws
 * circular ends with [CurvatureCornerStyle.Circular], and anisotropic continuous ends on a
 * non-square rectangle with [CurvatureCornerStyle.Continuous].
 *
 * @param topStart The top-start corner size.
 * @param topEnd The top-end corner size.
 * @param bottomEnd The bottom-end corner size.
 * @param bottomStart The bottom-start corner size.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
@Immutable
public class ContinuousCurvatureShape(
  public val topStart: CornerSize,
  public val topEnd: CornerSize,
  public val bottomEnd: CornerSize,
  public val bottomStart: CornerSize,
  public val style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
) : Shape {

  /**
   * Creates the outline for [size] at [density], exactly as kyant shapes' `createOutline` does:
   * a rectangle when every corner is square, a rounded rectangle when the style is
   * [CurvatureCornerStyle.Circular] or a square's corners all reach half its side, and otherwise a
   * path of three cubic Bezier segments per corner.
   */
  override fun createOutline(
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
  ): Outline {
    val width = size.width
    val height = size.height
    val maxRadius = size.minDimension * 0.5f
    val topStartPx = topStart.toPx(size, density).fastCoerceIn(0f, maxRadius)
    val topEndPx = topEnd.toPx(size, density).fastCoerceIn(0f, maxRadius)
    val bottomEndPx = bottomEnd.toPx(size, density).fastCoerceIn(0f, maxRadius)
    val bottomStartPx = bottomStart.toPx(size, density).fastCoerceIn(0f, maxRadius)
    val topLeft: Float
    val topRight: Float
    val bottomRight: Float
    val bottomLeft: Float
    when (layoutDirection) {
      LayoutDirection.Ltr -> {
        topLeft = topStartPx
        topRight = topEndPx
        bottomRight = bottomEndPx
        bottomLeft = bottomStartPx
      }

      LayoutDirection.Rtl -> {
        topLeft = topEndPx
        topRight = topStartPx
        bottomRight = bottomStartPx
        bottomLeft = bottomEndPx
      }
    }
    return when {
      topLeft == 0f && topRight == 0f && bottomRight == 0f && bottomLeft == 0f ->
        Outline.Rectangle(Rect(0f, 0f, width, height))

      style == CurvatureCornerStyle.Circular ||
        (
          width == height && topLeft >= maxRadius && topRight >= maxRadius &&
            bottomRight >= maxRadius && bottomLeft >= maxRadius
          ) ->
        Outline.Rounded(
          RoundRect(
            left = 0f,
            top = 0f,
            right = width,
            bottom = height,
            topLeftCornerRadius = CornerRadius(topLeft),
            topRightCornerRadius = CornerRadius(topRight),
            bottomRightCornerRadius = CornerRadius(bottomRight),
            bottomLeftCornerRadius = CornerRadius(bottomLeft),
          ),
        )

      else ->
        Outline.Generic(
          Path().apply {
            addContinuousCurvatureRoundRect(
              Rect(0f, 0f, width, height),
              topLeft = topLeft,
              topRight = topRight,
              bottomRight = bottomRight,
              bottomLeft = bottomLeft,
            )
          },
        )
    }
  }

  /** Returns a copy of this shape, replacing the given corner sizes and [style]. */
  public fun copy(
    topStart: CornerSize = this.topStart,
    topEnd: CornerSize = this.topEnd,
    bottomEnd: CornerSize = this.bottomEnd,
    bottomStart: CornerSize = this.bottomStart,
    style: CurvatureCornerStyle = this.style,
  ): ContinuousCurvatureShape = ContinuousCurvatureShape(
    topStart = topStart,
    topEnd = topEnd,
    bottomEnd = bottomEnd,
    bottomStart = bottomStart,
    style = style,
  )

  /** Whether [other] is a [ContinuousCurvatureShape] with equal corner sizes and [style]. */
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ContinuousCurvatureShape) return false
    return topStart == other.topStart &&
      topEnd == other.topEnd &&
      bottomEnd == other.bottomEnd &&
      bottomStart == other.bottomStart &&
      style == other.style
  }

  /** A hash code consistent with [equals]. */
  override fun hashCode(): Int {
    var result = topStart.hashCode()
    result = 31 * result + topEnd.hashCode()
    result = 31 * result + bottomEnd.hashCode()
    result = 31 * result + bottomStart.hashCode()
    result = 31 * result + style.hashCode()
    return result
  }

  /** Describes the corner sizes and [style]. */
  override fun toString(): String = "ContinuousCurvatureShape(topStart = $topStart, " +
    "topEnd = $topEnd, bottomEnd = $bottomEnd, bottomStart = $bottomStart, style = $style)"
}

/**
 * Creates a [ContinuousCurvatureShape] with the same size applied to all four corners.
 *
 * @param corner The size to apply to each corner.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  corner: CornerSize,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(corner, corner, corner, corner, style)

/**
 * Creates a [ContinuousCurvatureShape] with the same size applied to all four corners.
 *
 * @param size The size in [Dp] to apply to each corner.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  size: Dp,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(CornerSize(size), style)

/**
 * Creates a [ContinuousCurvatureShape] with the same size applied to all four corners.
 *
 * @param size The size in pixels to apply to each corner.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  size: Float,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(CornerSize(size), style)

/**
 * Creates a [ContinuousCurvatureShape] with the same size applied to all four corners.
 *
 * @param percent The size in percent of the shape's shortest side to apply to each corner. `50`
 * makes a capsule, matching kyant shapes' `Capsule`.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  percent: Int,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(CornerSize(percent), style)

/**
 * Creates a [ContinuousCurvatureShape] with sizes defined in [Dp].
 *
 * @param topStart The top-start corner size.
 * @param topEnd The top-end corner size.
 * @param bottomEnd The bottom-end corner size.
 * @param bottomStart The bottom-start corner size.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  topStart: Dp = 0.dp,
  topEnd: Dp = 0.dp,
  bottomEnd: Dp = 0.dp,
  bottomStart: Dp = 0.dp,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(
  topStart = CornerSize(topStart),
  topEnd = CornerSize(topEnd),
  bottomEnd = CornerSize(bottomEnd),
  bottomStart = CornerSize(bottomStart),
  style = style,
)

/**
 * Creates a [ContinuousCurvatureShape] with sizes defined in pixels.
 *
 * @param topStart The top-start corner size in pixels.
 * @param topEnd The top-end corner size in pixels.
 * @param bottomEnd The bottom-end corner size in pixels.
 * @param bottomStart The bottom-start corner size in pixels.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  topStart: Float = 0f,
  topEnd: Float = 0f,
  bottomEnd: Float = 0f,
  bottomStart: Float = 0f,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(
  topStart = CornerSize(topStart),
  topEnd = CornerSize(topEnd),
  bottomEnd = CornerSize(bottomEnd),
  bottomStart = CornerSize(bottomStart),
  style = style,
)

/**
 * Creates a [ContinuousCurvatureShape] with sizes defined in percent of the shape's shortest side.
 *
 * @param topStartPercent The top-start corner size in percent.
 * @param topEndPercent The top-end corner size in percent.
 * @param bottomEndPercent The bottom-end corner size in percent.
 * @param bottomStartPercent The bottom-start corner size in percent.
 * @param style The corner curve style. Defaults to [CurvatureCornerStyle.Continuous].
 */
public fun ContinuousCurvatureShape(
  topStartPercent: Int = 0,
  topEndPercent: Int = 0,
  bottomEndPercent: Int = 0,
  bottomStartPercent: Int = 0,
  style: CurvatureCornerStyle = CurvatureCornerStyle.Continuous,
): ContinuousCurvatureShape = ContinuousCurvatureShape(
  topStart = CornerSize(topStartPercent),
  topEnd = CornerSize(topEndPercent),
  bottomEnd = CornerSize(bottomEndPercent),
  bottomStart = CornerSize(bottomStartPercent),
  style = style,
)
