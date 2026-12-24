// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.isRuntimeShaderRenderEffectSupported

/**
 * Precompiles the Glass runtime shaders used by the default single-surface Glass material.
 *
 * Constructing a Glass runtime shader (SkSL compilation) is expensive, especially for the exact
 * continuous-curvature corners, and otherwise happens on the main thread on the first draw that
 * uses each variant. Call this once on a background thread — for example while the app starts or
 * before the user selects a Glass material — so the first Glass frames do not pay for compiling
 * their shaders.
 *
 * This precompiles the fused optics program without refraction detail or interaction optics for
 * circular, legacy continuous and curvature corners, with and without the edge coverage outset, its
 * rim programs, and the non-progressive blur passes. Merged containers, refraction detail,
 * interaction optics and progressive blur are not precompiled. Every variant is compiled at most
 * once per process; calling this again, or concurrently, reuses the compiled shaders.
 *
 * This function blocks the calling thread while compilers run and does nothing on platforms
 * without runtime shader effects (Android below API 33).
 *
 * @param performanceMode the performance mode the material will draw with. Modes below
 * [HazePerformanceMode.Balanced] also compile the circular-corner optics variants.
 */
public fun prewarmGlassShaders(
  performanceMode: HazePerformanceMode = HazePerformanceMode.Default,
) {
  if (!isRuntimeShaderRenderEffectSupported()) return
  val circularOptics = performanceMode.usesCircularCornerOptics()
  // Curvature first: it is the heaviest variant and what exact continuous shapes use.
  val cornerShaders = arrayOf(
    GlassCornerShader.Curvature,
    GlassCornerShader.Circular,
    GlassCornerShader.Continuous,
  )
  // Single surfaces which cover their node-bound edges are the common case, so every corner
  // family's outset variants compile before the rarer surfaces which do not cover them.
  for (cornerShader in cornerShaders) {
    prewarmGlassFusedProgram(cornerShader, coverageOutset = true, circularOptics = circularOptics)
    prewarmGlassRimProgram(cornerShader)
    runCatchingGlassRim {
      // Direct-draw rim providers compile their own program per corner family.
      createGlassRimBrushProvider(merged = false, corners = cornerShader)
    }
  }
  for (cornerShader in cornerShaders) {
    prewarmGlassFusedProgram(cornerShader, coverageOutset = false, circularOptics = circularOptics)
  }
  prewarmGlassBlurPrograms()
}
