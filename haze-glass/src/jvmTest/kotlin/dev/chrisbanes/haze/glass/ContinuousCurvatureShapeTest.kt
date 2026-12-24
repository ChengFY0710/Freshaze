// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.PathHitTester
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isLessThan
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import dev.chrisbanes.haze.test.ContextTest
import kotlin.math.abs
import kotlin.test.Test
import org.jetbrains.skia.PathMeasure

/** Outlines and resolution of kyant shapes' exact corner geometry. */
class ContinuousCurvatureShapeTest : ContextTest() {

  @Test
  fun createOutline_allZeroCorners_isRectangle() {
    val outline = ContinuousCurvatureShape(0.dp).createOutline(Size(120f, 80f), LayoutDirection.Ltr, Density(1f))
    assertThat(outline).isInstanceOf<Outline.Rectangle>()
      .prop(Outline::bounds)
      .isEqualTo(Rect(0f, 0f, 120f, 80f))
  }

  @Test
  fun createOutline_circularStyle_returnsClampedRoundRect() {
    val shape = ContinuousCurvatureShape(
      topStart = 100.dp,
      topEnd = 150.dp,
      bottomEnd = 20.dp,
      bottomStart = 30.dp,
      style = CurvatureCornerStyle.Circular,
    )
    val size = Size(200f, 100f)
    val ltr = shape.createOutline(size, LayoutDirection.Ltr, Density(1f))
    assertThat(ltr).isInstanceOf<Outline.Rounded>()
    val ltrRect = (ltr as Outline.Rounded).roundRect
    assertThat(ltrRect).isEqualTo(
      RoundRect(
        left = 0f,
        top = 0f,
        right = 200f,
        bottom = 100f,
        topLeftCornerRadius = CornerRadius(50f),
        topRightCornerRadius = CornerRadius(50f),
        bottomRightCornerRadius = CornerRadius(20f),
        bottomLeftCornerRadius = CornerRadius(30f),
      ),
    )
    val rtl = shape.createOutline(size, LayoutDirection.Rtl, Density(1f)) as Outline.Rounded
    assertThat(rtl.roundRect.topLeftCornerRadius).isEqualTo(CornerRadius(50f))
    assertThat(rtl.roundRect.topRightCornerRadius).isEqualTo(CornerRadius(50f))
    assertThat(rtl.roundRect.bottomRightCornerRadius).isEqualTo(CornerRadius(30f))
    assertThat(rtl.roundRect.bottomLeftCornerRadius).isEqualTo(CornerRadius(20f))
  }

  @Test
  fun createOutline_continuousSquareFullRadius_isRoundedCircle() {
    val shape = ContinuousCurvatureShape(percent = 50)
    val outline = shape.createOutline(Size(160f, 160f), LayoutDirection.Ltr, Density(1f))
    assertThat(outline).isInstanceOf<Outline.Rounded>()
    val rect = (outline as Outline.Rounded).roundRect
    assertThat(rect.topLeftCornerRadius).isEqualTo(CornerRadius(80f))
    assertThat(rect.topRightCornerRadius).isEqualTo(CornerRadius(80f))
    assertThat(rect.bottomRightCornerRadius).isEqualTo(CornerRadius(80f))
    assertThat(rect.bottomLeftCornerRadius).isEqualTo(CornerRadius(80f))
  }

  @Test
  fun createOutline_continuousCapsule_isGenericPathMatchingKyantStartPoint() {
    val size = Size(400f, 120f)
    val shape = ContinuousCurvatureShape(percent = 50)
    val outline = shape.createOutline(size, LayoutDirection.Ltr, Density(1f))
    assertThat(outline).isInstanceOf<Outline.Generic>()
    assertThat(outline.bounds).isEqualTo(Rect(0f, 0f, 400f, 120f))
    val path = (outline as Outline.Generic).path
    // kyant's path starts at the top-right corner's top edge point: (w - r + x0 * r, 0).
    val corner = CurvatureCornerBuilder.cornersFor(size, resolveCurvatureRadii(shape, size))
    val topRight = corner[1]
    val expectedStartX = (400.0 - 60.0 + topRight.points[0] * 60.0).toFloat()
    PathMeasure(path.asSkiaPath(), false).use { measure ->
      val position = checkNotNull(measure.getPosition(0f))
      assertThat(position.x).isCloseTo(expectedStartX, 0.001f)
      assertThat(position.y).isCloseTo(0f, 0.001f)
    }
  }

  @Test
  fun createOutline_continuousBoundaryMatchesReferenceDistance() {
    val size = Size(300f, 220f)
    val shape = ContinuousCurvatureShape(topStart = 12.dp, topEnd = 36.dp, bottomEnd = 22.dp, bottomStart = 48.dp)
    val radii = resolveCurvatureRadii(shape, size)
    val outline = shape.createOutline(size, LayoutDirection.Ltr, Density(1f))
    assertThat(outline).isInstanceOf<Outline.Generic>()
    val path = (outline as Outline.Generic).path
    PathMeasure(path.asSkiaPath(), false).use { measure ->
      val length = measure.length
      assertThat(length).isGreaterThan(0f)
      val samples = 512
      for (i in 0 until samples) {
        val position = checkNotNull(measure.getPosition(length * i / samples))
        val sd = CurvatureReference.signedDistance(size, radii, Offset(position.x, position.y))
        assertThat(abs(sd), "boundary distance at $position").isLessThan(0.02)
      }
    }
  }

  @Test
  fun createOutline_layoutDirectionSwapsStartAndEndCorners() {
    val size = Size(240f, 180f)
    val ltrShape = ContinuousCurvatureShape(topStart = 12.dp, topEnd = 40.dp, bottomEnd = 24.dp, bottomStart = 56.dp)
    val rtlEquivalent = ContinuousCurvatureShape(topStart = 40.dp, topEnd = 12.dp, bottomEnd = 56.dp, bottomStart = 24.dp)
    val ltr = (ltrShape.createOutline(size, LayoutDirection.Ltr, Density(1f)) as Outline.Generic).path
    val rtl = (ltrShape.createOutline(size, LayoutDirection.Rtl, Density(1f)) as Outline.Generic).path
    val expected = (rtlEquivalent.createOutline(size, LayoutDirection.Ltr, Density(1f)) as Outline.Generic).path
    val ltrHit = PathHitTester().apply { updatePath(ltr) }
    val rtlHit = PathHitTester().apply { updatePath(rtl) }
    val expectedHit = PathHitTester().apply { updatePath(expected) }
    var distinguishesLtr = false
    for (x in 0..60 step 4) {
      for (y in 0..60 step 4) {
        for (point in listOf(
          Offset(x.toFloat(), y.toFloat()),
          Offset(size.width - x, y.toFloat()),
          Offset(size.width - x, size.height - y),
          Offset(x.toFloat(), size.height - y),
        )) {
          assertThat(rtlHit.contains(point)).isEqualTo(expectedHit.contains(point))
          if (ltrHit.contains(point) != rtlHit.contains(point)) distinguishesLtr = true
        }
      }
    }
    assertThat(distinguishesLtr).isTrue()
    val circular = ContinuousCurvatureShape(topStart = 12.dp, topEnd = 40.dp, style = CurvatureCornerStyle.Circular)
    val circularRtl = circular.createOutline(size, LayoutDirection.Rtl, Density(1f)) as Outline.Rounded
    assertThat(circularRtl.roundRect.topLeftCornerRadius).isEqualTo(CornerRadius(40f))
    assertThat(circularRtl.roundRect.topRightCornerRadius).isEqualTo(CornerRadius(12f))
  }

  @Test
  fun createOutline_capsuleHasAnisotropicContinuousEnds() {
    val size = Size(400f, 120f)
    val outline = ContinuousCurvatureShape(percent = 50).createOutline(size, LayoutDirection.Ltr, Density(1f))
    val hit = PathHitTester().apply { updatePath((outline as Outline.Generic).path) }
    // The continuous end reaches furthest right at the vertical centre and is cut on the top edge
    // by its extended fraction.
    assertThat(hit.contains(Offset(390f, 60f))).isTrue()
    assertThat(hit.contains(Offset(410f, 60f))).isFalse()
    assertThat(hit.contains(Offset(250f, 10f))).isTrue()
    assertThat(hit.contains(Offset(250f, -10f))).isFalse()
  }

  @Test
  fun createOutline_invalidCornerSize_throwsAndResolverFallsBack() {
    val invalid = ContinuousCurvatureShape(CornerSize(Float.NaN))
    assertThat(invalid.toValidCornerRadiiPxOrNull(Size(100f, 100f), Density(1f), LayoutDirection.Ltr)).isNull()
    val resolved = (GlassStyleShape.Curvature(invalid)).resolveCornerRadiiPx(Size(100f, 100f), Density(1f), LayoutDirection.Ltr)
    assertThat(resolved).isEqualTo(GlassDefaults.continuousShape.resolveCornerRadiiPx(Size(100f, 100f), Density(1f), LayoutDirection.Ltr))
  }

  @Test
  fun resolveCornerRadii_circularStyleIsLegacyCircular() {
    val size = Size(200f, 100f)
    val shape = ContinuousCurvatureShape(topStart = 30.dp, topEnd = 20.dp, style = CurvatureCornerStyle.Circular)
    val radii = resolveCurvatureRadii(shape, size)
    assertThat(radii.isCurvature).isFalse()
    assertThat(radii.isCircular).isTrue()
    assertThat(radii.topLeft).isEqualTo(30f)
    assertThat(radii.topRight).isEqualTo(20f)
    assertThat(radii.bottomRight).isEqualTo(0f)
    val rtl = (GlassStyleShape.Curvature(shape)).resolveCornerRadiiPx(size, Density(1f), LayoutDirection.Rtl)
    assertThat(rtl.topLeft).isEqualTo(20f)
    assertThat(rtl.topRight).isEqualTo(30f)
  }

  @Test
  fun resolveCornerRadii_continuousStyleClampsEachCornerToHalfShortestSide() {
    val size = Size(300f, 120f)
    val shape = ContinuousCurvatureShape(topStart = 100.dp, topEnd = 30.dp, bottomEnd = 10.dp, bottomStart = 90.dp)
    val radii = resolveCurvatureRadii(shape, size)
    assertThat(radii.isCurvature).isTrue()
    assertThat(radii.topLeft).isEqualTo(60f)
    assertThat(radii.topRight).isEqualTo(30f)
    assertThat(radii.bottomRight).isEqualTo(10f)
    assertThat(radii.bottomLeft).isEqualTo(60f)
    assertThat(radii.topLeftSmoothing).isEqualTo(0f)
    assertThat(radii.topRightSmoothing).isEqualTo(0f)
  }

  @Test
  fun resolveCornerRadii_capsuleDependsOnAspectRatio() {
    val shape = ContinuousCurvatureShape(percent = 50)
    val square = resolveCurvatureRadii(shape, Size(120f, 120f))
    assertThat(square.isCircular).isTrue()
    assertThat(square.topLeft).isEqualTo(60f)
    val capsule = resolveCurvatureRadii(shape, Size(200f, 80f))
    assertThat(capsule.isCurvature).isTrue()
    assertThat(capsule.topLeft).isEqualTo(40f)
  }

  @Test
  fun cornerBuilder_matchesKyantFractionEndpoints() {
    val even = CurvatureCornerBuilder.points(1.0, 1.0)
    assertThat(even[0]).isCloseTo(-2.0 / 3.0, 1e-12)
    assertThat(even[19]).isCloseTo(1.0 + 2.0 / 3.0, 1e-12)
    // P0..P2 lie on the top edge and P7..P9 on the vertical edge; P6 mirrors P3.
    assertThat(even[1]).isCloseTo(0.0, 0.0)
    assertThat(even[3]).isCloseTo(0.0, 0.0)
    assertThat(even[5]).isCloseTo(0.0, 0.0)
    assertThat(even[14]).isCloseTo(1.0, 0.0)
    assertThat(even[16]).isCloseTo(1.0, 0.0)
    assertThat(even[18]).isCloseTo(1.0, 0.0)
    assertThat(even[12]).isCloseTo(1.0 - even[7], 1e-12)
    assertThat(even[13]).isCloseTo(1.0 - even[6], 1e-12)
    val circular = CurvatureCornerBuilder.points(0.0, 0.0)
    // At zero fractions the corner starts and ends at the box's edges with C1 joins.
    assertThat(circular[0]).isCloseTo(0.0, 1e-12)
    assertThat(circular[19]).isCloseTo(1.0, 1e-12)
    assertThat(circular[12]).isCloseTo(1.0 - circular[7], 1e-12)
    assertThat(circular[13]).isCloseTo(1.0 - circular[6], 1e-12)
    val evenJoin = (even[6] - even[4]) * (even[9] - even[7]) - (even[7] - even[5]) * (even[8] - even[6])
    assertThat(evenJoin).isCloseTo(0.0, 1e-12)
    val unevenJoin = (circular[6] - circular[4]) * (circular[9] - circular[7]) - (circular[7] - circular[5]) * (circular[8] - circular[6])
    assertThat(unevenJoin).isCloseTo(0.0, 1e-12)
    val uneven = CurvatureCornerBuilder.points(1.0, 0.0)
    assertThat(uneven[0]).isCloseTo(-2.0 / 3.0, 1e-12)
    assertThat(uneven[19]).isCloseTo(1.0, 1e-12)
  }

  @Test
  fun cornerRadii_fitSmoothingToClampsCurvatureRadiiWithoutDegrading() {
    val oversized = CornerRadii(90f, 20f, 90f, 20f, family = CornerFamily.Curvature)
    val size = Size(120f, 100f)
    val fitted = oversized.fitSmoothingTo(size)
    assertThat(fitted.isCurvature).isTrue()
    assertThat(fitted.topLeft).isEqualTo(50f)
    assertThat(fitted.bottomRight).isEqualTo(50f)
    assertThat(fitted.topRight).isEqualTo(20f)
    assertThat(fitted.fitSmoothingTo(size)).isEqualTo(fitted)
  }

  @Test
  fun cornerRadii_lerpInterpolatesCurvatureRadiiAndSwitchesFamilyDiscretely() {
    val start = CornerRadii(10f, 20f, 30f, 40f, family = CornerFamily.Curvature)
    val end = CornerRadii(30f, 40f, 50f, 60f, family = CornerFamily.Curvature)
    val mid = lerp(start, end, 0.5f)
    assertThat(mid).isEqualTo(CornerRadii(20f, 30f, 40f, 50f, family = CornerFamily.Curvature))
    val legacy = CornerRadii(10f, 10f, 10f, 10f, 1f, 1f, 1f, 1f)
    assertThat(lerp(start, legacy, 0.49f)).isSameInstanceAs(start)
    assertThat(lerp(start, legacy, 0.5f)).isSameInstanceAs(legacy)
  }

  @Test
  fun fallbackUnionPath_matchesCurvatureOutline() {
    val size = Size(180f, 140f)
    val radii = resolveCurvatureRadii(ContinuousCurvatureShape(34.dp), size)
    val field = GlassMergedField(
      members = listOf(
        GlassMergedMember(Rect(10f, 10f, 190f, 150f), radii, Color.Transparent, Color.Transparent),
      ),
      mergeDistancePx = 0f,
      opticalSize = size,
    )
    val union = FallbackMergedPaths(field).union
    PathMeasure(union.asSkiaPath(), true).use { measure ->
      val length = measure.length
      assertThat(length).isGreaterThan(0f)
      val samples = 512
      for (i in 0 until samples) {
        val position = checkNotNull(measure.getPosition(length * i / samples))
        val local = Offset(position.x - 10f, position.y - 10f)
        val sd = CurvatureReference.signedDistance(size, radii, local)
        assertThat(abs(sd), "fallback distance at $position").isLessThan(0.05)
      }
    }
  }

  @Test
  fun shape_valueSemanticsFollowCornersAndStyle() {
    val shape = ContinuousCurvatureShape(topStart = 12.dp, topEnd = 8.dp, bottomEnd = 8.dp, bottomStart = 8.dp)
    val same = ContinuousCurvatureShape(CornerSize(12.dp), style = CurvatureCornerStyle.Continuous).copy(
      topEnd = CornerSize(8.dp),
      bottomEnd = CornerSize(8.dp),
      bottomStart = CornerSize(8.dp),
    )
    assertThat(shape).isEqualTo(same)
    assertThat(shape.hashCode()).isEqualTo(same.hashCode())
    assertThat(shape).isNotEqualTo(shape.copy(style = CurvatureCornerStyle.Circular))
    assertThat(shape.toString()).isEqualTo(
      "ContinuousCurvatureShape(topStart = CornerSize(size = 12.0.dp), topEnd = CornerSize(size = 8.0.dp), " +
        "bottomEnd = CornerSize(size = 8.0.dp), bottomStart = CornerSize(size = 8.0.dp), " +
        "style = Continuous)",
    )
    assertThat(ContinuousCurvatureShape(percent = 50)).isEqualTo(ContinuousCurvatureShape(CornerSize(50)))
  }

  @Test
  fun mergedField_withExactCornersNeverDegradesCurvatureMembers() {
    val size = Size(120f, 80f)
    val curvature = resolveCurvatureRadii(ContinuousCurvatureShape(24.dp), size)
    val legacy = CornerRadii(60f, 60f, 60f, 60f, 1f, 1f, 1f, 1f)
    val members = listOf(
      GlassMergedMember(Rect(0f, 0f, 120f, 80f), curvature, Color.Transparent, Color.Transparent),
      GlassMergedMember(Rect(0f, 0f, 120f, 80f), legacy, Color.Transparent, Color.Transparent),
    )
    val exact = members.withExactCorners()
    assertThat(exact[0].cornerRadii).isEqualTo(curvature)
    assertThat(exact[0].cornerRadii.isCurvature).isTrue()
    // The overlapping legacy member drops its smoothing, while the curvature member stays curved.
    assertThat(exact[1].cornerRadii.isLegacyContinuous).isFalse()
    assertThat(exact[1].cornerRadii.isCircular).isTrue()
    val field = GlassMergedField(exact, mergeDistancePx = 0f, opticalSize = size)
    assertThat(field.cornerShader).isEqualTo(GlassCornerShader.Curvature)
  }

  private fun resolveCurvatureRadii(shape: ContinuousCurvatureShape, size: Size): CornerRadii {
    val effect = GlassRuntimeEffect().apply { style = GlassStyle { shape(shape) } }
    return resolveGlassStyle(effect, size, Density(1f), LayoutDirection.Ltr).cornerRadii
  }
}
