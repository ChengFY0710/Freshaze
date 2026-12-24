// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isTrue
import dev.chrisbanes.haze.createRuntimeShaderRenderEffect
import dev.chrisbanes.haze.test.ContextTest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import org.jetbrains.skia.RuntimeEffect

/**
 * Evaluates the curvature shader helpers in Skia against the Double-precision Kotlin reference
 * geometry ([CurvatureReference]) built from kyant shapes' corner builder.
 */
class ContinuousCurvatureShaderTest : ContextTest() {

  @Test
  fun sdRoundedRect_matchesReferenceForRoundedAndUnevenCorners() {
    val shapes = listOf(
      ContinuousCurvatureShape(24.dp) to Size(200f, 160f),
      ContinuousCurvatureShape(topStart = 12.dp, topEnd = 30.dp, bottomEnd = 20.dp, bottomStart = 44.dp) to Size(300f, 220f),
      ContinuousCurvatureShape(72.dp) to Size(160f, 120f),
    )
    for ((shape, size) in shapes) {
      val key = opticalKey(shape, size)
      val radii = key.cornerRadii
      assertThat(radii.isCurvature).isTrue()
      assertThat(glassCornerShader(radii, size, key.mergedField)).isEqualTo(GlassCornerShader.Curvature)
      for (point in samplePoints(size)) {
        val expected = CurvatureReference.signedDistance(size, radii, point)
        val difference = probeDifference(key, point, SD, expected, size)
        assertThat(abs(difference), "sd at $point for $shape").isLessThan(0.006f)
      }
    }
  }

  @Test
  fun sdRoundedRect_capsuleMatchesAnisotropicReference() {
    val size = Size(400f, 120f)
    val key = opticalKey(ContinuousCurvatureShape(percent = 50), size)
    val radii = key.cornerRadii
    assertThat(radii.isCurvature).isTrue()
    assertThat(glassCornerShader(radii, size, key.mergedField)).isEqualTo(GlassCornerShader.Curvature)
    for (point in samplePoints(size)) {
      val expected = CurvatureReference.signedDistance(size, radii, point)
      assertThat(abs(probeDifference(key, point, SD, expected, size)), "capsule sd at $point")
        .isLessThan(0.006f)
    }
  }

  @Test
  fun sdRoundedRect_overlappingCornersEvaluateBothCurves() {
    val size = Size(96f, 64f)
    val oversized = CornerRadii(60f, 0f, 60f, 0f, family = CornerFamily.Curvature)
    val key = opticalKey(ContinuousCurvatureShape(16.dp), size).copy(cornerRadii = oversized)
    assertThat(glassCornerShader(key.cornerRadii, size, key.mergedField))
      .isEqualTo(GlassCornerShader.CurvatureOverlapping)
    for (point in samplePoints(size)) {
      val expected = CurvatureReference.signedDistance(size, oversized, point)
      val difference = probeVec2(
        key = key,
        point = point,
        value = "($SD) - (${formatFloat(expected)})",
        overlapping = true,
        vec2 = false,
        scale = 0.04f,
      ).x
      assertThat(abs(difference), "overlapping sd at $point").isLessThan(0.006f)
    }
  }

  @Test
  fun edgeRefractionGradient_followsCurvatureNormal() {
    val size = Size(240f, 200f)
    val key = opticalKey(ContinuousCurvatureShape(40.dp), size)
    val radii = key.cornerRadii
    for (corner in 0 until 4) {
      for (segment in 0 until 3) {
        for (step in 1..3) {
          val (point, expectedNormal) = CurvatureReference.cornerBoundary(size, radii, corner, segment, step / 4.0)
          val difference = probeVec2(
            key = key,
            point = point,
            value = "edgeRefractionGradient(probe, materialSize, cornerRadii) - " +
              "vec2(${formatFloat(expectedNormal.x)}, ${formatFloat(expectedNormal.y)})",
            vec2 = true,
            scale = 0.04f,
          )
          val gradient = Offset(expectedNormal.x.toFloat(), expectedNormal.y.toFloat()) + difference
          val dot = (gradient.x.toDouble() * expectedNormal.x + gradient.y.toDouble() * expectedNormal.y) /
            hypot(gradient.x.toDouble(), gradient.y.toDouble())
          assertThat(dot, "normal at $point").isGreaterThan(0.995)
          assertThat(difference.getDistance(), "normal error at $point").isLessThan(0.01f)
        }
      }
    }
  }

  @Test
  fun shapeSd_mergedCurvatureMemberMatchesStandalone() {
    val size = Size(160f, 120f)
    val radii = resolveCurvatureRadii(ContinuousCurvatureShape(20.dp), size)
    val field = GlassMergedField(
      members = listOf(
        GlassMergedMember(Rect(Offset.Zero, size), radii, Color.Transparent, Color.Transparent),
        GlassMergedMember(Rect(Offset(1000f, 0f), size), radii, Color.Transparent, Color.Transparent),
      ),
      mergeDistancePx = 0f,
      opticalSize = size,
    )
    assertThat(field.cornerShader).isEqualTo(GlassCornerShader.Curvature)
    val key = mergedKey(field)
    val standaloneKey = opticalKey(ContinuousCurvatureShape(20.dp), size)
    for (point in samplePoints(size)) {
      val inner = point + Offset(3f, 3f)
      val expected = CurvatureReference.signedDistance(size, radii, inner)
      val difference = probeDifferenceForField(key, inner, "shapeSd(probe)", expected, merged = true)
      val standalone = probeDifference(standaloneKey, inner, SD, expected, size)
      assertThat(abs(difference), "merged sd at $inner").isLessThan(0.006f)
      assertThat(abs(standalone), "standalone sd at $inner").isLessThan(0.006f)
      assertThat(abs(difference - standalone), "agreement at $inner").isLessThan(0.006f)
    }
  }

  @Test
  fun shapeSd_mixedLegacyAndCurvatureMembersMatchEachGeometry() {
    val size = Size(120f, 96f)
    val curvatureBox = Rect(0f, 0f, 120f, 96f)
    val legacyBox = Rect(140f, 0f, 260f, 96f)
    val curvatureRadii = resolveCurvatureRadii(ContinuousCurvatureShape(18.dp), size)
    val legacyRadii = CornerRadii(10f, 16f, 12f, 20f, topLeftSmoothing = 1f, topRightSmoothing = 0.5f, bottomRightSmoothing = 1f, bottomLeftSmoothing = 0.25f)
    val field = GlassMergedField(
      members = listOf(
        GlassMergedMember(curvatureBox, curvatureRadii, Color.Transparent, Color.Transparent),
        GlassMergedMember(legacyBox, legacyRadii, Color.Transparent, Color.Transparent),
      ),
      mergeDistancePx = 0f,
      opticalSize = Size(260f, 96f),
    )
    assertThat(field.cornerShader).isEqualTo(GlassCornerShader.Curvature)
    val materialSize = Size(280f, 110f)
    val key = mergedKey(field, materialSize)
    for (point in samplePoints(size)) {
      val local = point + Offset(2f, 2f)
      val expectedCurvature = CurvatureReference.signedDistance(size, curvatureRadii, local)
      val expectedLegacy = CurvatureReference.legacySignedDistance(size, legacyRadii, local)
      assertThat(abs(probeDifferenceForField(key, local, "shapeSd(probe)", expectedCurvature, merged = true)), "curvature member at $local")
        .isLessThan(0.008f)
      val legacyPoint = local + Offset(140f, 0f)
      assertThat(abs(probeDifferenceForField(key, legacyPoint, "shapeSd(probe)", expectedLegacy, merged = true)), "legacy member at $legacyPoint")
        .isLessThan(0.02f)
    }
  }

  @Test
  fun squareFullRadius_resolvesCircularShader() {
    val square = Size(400f, 400f)
    val radii = resolveCurvatureRadii(ContinuousCurvatureShape(percent = 50), square)
    assertThat(radii.isCircular).isTrue()
    assertThat(glassCornerShader(radii, square, null)).isEqualTo(GlassCornerShader.Circular)
    val capsule = Size(400f, 120f)
    val capsuleRadii = resolveCurvatureRadii(ContinuousCurvatureShape(percent = 50), capsule)
    assertThat(capsuleRadii.isCurvature).isTrue()
    assertThat(glassCornerShader(capsuleRadii, capsule, null)).isEqualTo(GlassCornerShader.Curvature)
    val zero = resolveCurvatureRadii(ContinuousCurvatureShape(0.dp), capsule)
    assertThat(glassCornerShader(zero, capsule, null)).isEqualTo(GlassCornerShader.Circular)
  }

  @Test
  fun circularOptics_silhouetteUsesCurvatureDistanceWhileOpticsKeepCircularRadius() {
    val size = Size(200f, 160f)
    val key = opticalKey(ContinuousCurvatureShape(32.dp), size)
    val radii = key.cornerRadii
    val circularRadii = CornerRadii(radii.topLeft, radii.topRight, radii.bottomRight, radii.bottomLeft)
    for (point in samplePoints(size)) {
      val expectedSilhouette = CurvatureReference.signedDistance(size, radii, point)
      val silhouetteDifference = probeCurvatureCircularOptics(
        key = key,
        point = point,
        expression = "silhouetteSd(probe, materialSize, cornerRadii)",
        expected = expectedSilhouette,
      )
      assertThat(abs(silhouetteDifference), "silhouette at $point").isLessThan(0.006f)
      val expectedCircular = CurvatureReference.legacySignedDistance(size, circularRadii, point)
      val opticDifference = probeCurvatureCircularOptics(
        key = key,
        point = point,
        expression = "sdRoundedRect(probe, materialSize, circularCornerRadii)",
        expected = expectedCircular,
      )
      assertThat(abs(opticDifference), "circular optics at $point").isLessThan(0.01f)
    }
  }

  @Test
  fun circularOptics_mergedSilhouetteUsesMemberCurvatureDistance() {
    val size = Size(160f, 120f)
    val radii = resolveCurvatureRadii(ContinuousCurvatureShape(24.dp), size)
    val field = GlassMergedField(
      members = listOf(
        GlassMergedMember(Rect(Offset.Zero, size), radii, Color.Transparent, Color.Transparent),
        GlassMergedMember(Rect(Offset(1000f, 0f), size), radii, Color.Transparent, Color.Transparent),
      ),
      mergeDistancePx = 0f,
      opticalSize = size,
    )
    val key = mergedKey(field)
    for (point in samplePoints(size)) {
      val inner = point + Offset(3f, 3f)
      val expected = CurvatureReference.signedDistance(size, radii, inner)
      val difference = probeCurvatureCircularOptics(
        key = key,
        point = inner,
        expression = "shapeSdFromDistances(silhouetteMemberDistances(probe))",
        expected = expected,
        merged = true,
      )
      assertThat(abs(difference), "merged silhouette at $inner").isLessThan(0.006f)
    }
  }

  private fun resolveCurvatureRadii(shape: ContinuousCurvatureShape, size: Size): CornerRadii {
    val effect = GlassRuntimeEffect().apply { style = GlassStyle { shape(shape) } }
    return resolveGlassStyle(effect, size, Density(1f), LayoutDirection.Ltr).cornerRadii
  }

  private fun opticalKey(shape: ContinuousCurvatureShape, size: Size): GlassOpticalEffectKey {
    val effect = GlassRuntimeEffect().apply { style = GlassStyle { shape(shape) } }
    val resolved = resolveGlassStyle(effect, size, Density(1f), LayoutDirection.Ltr)
    return buildGlassRenderParams(resolved, GlassCoordinates(size, Offset.Zero, size, 1f)).opticalEffectKey()
  }

  private fun mergedKey(field: GlassMergedField, materialSize: Size = field.opticalSize): GlassOpticalEffectKey {
    val effect = GlassRuntimeEffect().apply { style = GlassStyle { shape(ContinuousCurvatureShape(16.dp)) } }
    val resolved = resolveGlassStyle(effect, materialSize, Density(1f), LayoutDirection.Ltr)
    return buildGlassRenderParams(resolved, GlassCoordinates(materialSize, Offset.Zero, materialSize, 1f))
      .copy(mergedField = field)
      .opticalEffectKey()
  }

  /** Points across the shape, dense around each corner box and the straight edges. */
  private fun samplePoints(size: Size): List<Offset> {
    val points = mutableListOf<Offset>()
    val steps = listOf(0f, 0.04f, 0.1f, 0.2f, 0.35f, 0.5f)
    for (fx in steps) {
      for (fy in steps) {
        val x = size.width * fx
        val y = size.height * fy
        points += Offset(x, y)
        points += Offset(size.width - x, y)
        points += Offset(size.width - x, size.height - y)
        points += Offset(x, size.height - y)
      }
    }
    points += Offset(size.width / 2f, size.height / 2f)
    return points.distinct()
  }

  private companion object {
    const val SD = "sdRoundedRect(probe, materialSize, cornerRadii)"
  }

  private fun probeDifference(
    key: GlassOpticalEffectKey,
    point: Offset,
    value: String,
    expected: Double,
    size: Size,
  ): Float = probeVec2(
    key = key,
    point = point,
    value = "($value) - (${formatFloat(expected)})",
    vec2 = false,
    scale = 0.04f,
  ).x

  private fun probeDifferenceForField(
    key: GlassOpticalEffectKey,
    point: Offset,
    value: String,
    expected: Double,
    merged: Boolean,
  ): Float = probeVec2(
    key = key,
    point = point,
    value = "($value) - (${formatFloat(expected)})",
    merged = merged,
    vec2 = false,
    scale = 0.04f,
  ).x

  private fun formatFloat(value: Double): String = String.format(Locale.ROOT, "%.6f", value)

  private fun probeCurvatureCircularOptics(
    key: GlassOpticalEffectKey,
    point: Offset,
    expression: String,
    expected: Double,
    merged: Boolean = false,
  ): Float {
    val source = GlassShaders.buildFusedWithCircularOptics(merged = merged, curvature = true)
      .substringBefore("vec4 main(vec2 coord)") + """
      uniform float2 probe;
      vec4 main(vec2 coord) {
        return vec4(0.5 + (($expression) - (${formatFloat(expected)})) / 0.04, 0.0, 0.0, 1.0);
      }
    """.trimIndent()
    val filter = createRuntimeShaderRenderEffect(RuntimeEffect.makeForShader(source), arrayOf("content"), arrayOf(null)) {
      setOpticalUniforms(key)
      setCircularOpticsUniforms(key.cornerRadii, key.mergedField)
      setFloatUniform("probe", point.x, point.y)
    }
    return evaluate(filter, scale = 0.04f).x
  }

  private fun probeVec2(
    key: GlassOpticalEffectKey,
    point: Offset,
    value: String,
    merged: Boolean = false,
    overlapping: Boolean = false,
    vec2: Boolean = true,
    scale: Float = 0.04f,
  ): Offset {
    val source = GlassShaders.buildOptical(
      merged = merged,
      continuous = false,
      overlapping = overlapping,
      curvature = true,
    ).substringBefore("vec4 main(vec2 coord)") + """
      uniform float2 probe;
      vec4 main(vec2 coord) {
        return vec4(vec2(0.5) + vec2(($value)) / $scale, 0.0, 1.0);
      }
    """.trimIndent()
    val filter = createRuntimeShaderRenderEffect(RuntimeEffect.makeForShader(source), arrayOf("content"), arrayOf(null)) {
      setOpticalUniforms(key)
      setFloatUniform("probe", point.x, point.y)
    }
    val decoded = evaluate(filter, scale)
    return if (vec2) decoded else Offset(decoded.x, 0f)
  }

  private fun evaluate(filter: dev.chrisbanes.haze.PlatformRenderEffect, scale: Float): Offset {
    val image = ImageBitmap(1, 1)
    with(Canvas(image)) {
      val bounds = Rect(0f, 0f, 1f, 1f)
      saveLayer(bounds, Paint().apply { skiaPaint.imageFilter = filter })
      drawRect(bounds, Paint().apply { color = Color.Black })
      restore()
    }
    val pixel = image.toPixelMap()[0, 0]
    return Offset((pixel.red - 0.5f) * scale, (pixel.green - 0.5f) * scale)
  }
}
