// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.isRuntimeShaderRenderEffectSupported
import dev.chrisbanes.haze.prewarmProgressiveBlurShader

/**
 * Precompiles the runtime shaders used by the default single-surface Glass material, and the
 * progressive blur passes Haze Blur uses for gradient surfaces such as top bars.
 *
 * Constructing a Glass runtime shader (SkSL compilation) is expensive, especially for the exact
 * continuous-curvature corners, and otherwise happens on the main thread on the first draw that
 * uses each variant. Call this once on a background thread — for example while the app starts or
 * before the user selects a Glass material — so the first Glass frames do not pay for compiling
 * their shaders.
 *
 * This precompiles the fused optics program without refraction detail or interaction optics for
 * curvature and circular corners, with and without the edge coverage outset, its rim programs
 * (including the direct-draw rim), and the progressive blur passes. Merged containers, refraction
 * detail, interaction optics, legacy smoothed corners and the non-progressive blur passes are not
 * precompiled. Variants compile one at a time, starting with the curvature programs that exact
 * continuous shapes draw with.
 *
 * Every variant is compiled at most once per process; calling this again, or concurrently, reuses
 * the compiled shaders. This function blocks the calling thread while compilers run and does
 * nothing on platforms without runtime shader effects (Android below API 33). On Android it only
 * compiles SkSL; GPU pipelines are still created by HWUI on first draw.
 *
 * @param performanceMode the performance mode the material will draw with. Modes below
 * [HazePerformanceMode.Balanced] also compile the circular-corner optics variants.
 */
public fun prewarmGlassShaders(
  performanceMode: HazePerformanceMode = HazePerformanceMode.Default,
) {
  if (!isRuntimeShaderRenderEffectSupported()) return
  val circularOptics = performanceMode.usesCircularCornerOptics()
  val tasks = buildList {
    // Curvature variants come first: they are the heaviest and what exact continuous shapes use,
    // so the most common first frames are ready earliest even when prewarming races a draw.
    for (cornerShader in arrayOf(GlassCornerShader.Curvature, GlassCornerShader.Circular)) {
      for (coverageOutset in booleanArrayOf(true, false)) {
        add { prewarmGlassFusedProgram(cornerShader, coverageOutset, circularOptics) }
      }
      add { prewarmGlassRimProgram(cornerShader) }
    }
    add { prewarmProgressiveBlurShader(vertical = true) }
    add { prewarmProgressiveBlurShader(vertical = false) }
  }
  runGlassPrewarmTasks(tasks)
}

/** Runs prewarm [tasks] one at a time, returning when all finish. */
internal expect fun runGlassPrewarmTasks(tasks: List<() -> Unit>)
