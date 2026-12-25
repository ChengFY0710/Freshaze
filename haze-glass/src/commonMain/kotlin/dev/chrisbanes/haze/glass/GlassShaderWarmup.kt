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
 * Constructing a Glass runtime shader (SkSL compilation) is expensive and otherwise happens on the
 * main thread on the first draw that uses each variant. Call this once on a background thread — for
 * example while the app starts or before the user selects a Glass material — so the first Glass
 * frames do not pay for compiling their shaders.
 *
 * This precompiles the fused program for circular corners without refraction detail or interaction
 * optics, with and without the edge coverage outset, its rim programs (including the direct-draw
 * rim), and the progressive blur passes. Exact continuous-curvature corners, merged containers,
 * refraction detail, interaction optics, legacy smoothed corners and the non-progressive blur passes
 * are not precompiled. Variants compile one at a time.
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
    for (coverageOutset in booleanArrayOf(true, false)) {
      add { prewarmGlassFusedProgram(GlassCornerShader.Circular, coverageOutset, circularOptics) }
    }
    add { prewarmGlassRimProgram(GlassCornerShader.Circular) }
    add { prewarmProgressiveBlurShader(vertical = true) }
    add { prewarmProgressiveBlurShader(vertical = false) }
  }
  runGlassPrewarmTasks(tasks)
}

/** Runs prewarm [tasks] one at a time, returning when all finish. */
internal expect fun runGlassPrewarmTasks(tasks: List<() -> Unit>)
