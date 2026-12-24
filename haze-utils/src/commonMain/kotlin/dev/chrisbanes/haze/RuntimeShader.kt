// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader

/**
 * Platform-specific runtime effect type for compiling shaders.
 * - On Android (API 33+): Uses `android.graphics.RuntimeShader` directly
 * - On Skiko: `org.jetbrains.skia.RuntimeEffect`
 */
@InternalHazeApi
public expect class PlatformRuntimeEffect

/**
 * A platform runtime shader or its native render-effect graph could not be constructed.
 *
 * This exception is limited to native construction calls so callers can recover without hiding
 * failures from uniform configuration or content drawing.
 *
 * The message includes the [cause]'s message when it has one, which carries the shader compiler's
 * error and line.
 */
@InternalHazeApi
public class RuntimeShaderRenderEffectException(
  cause: Throwable,
) : RuntimeException(
  "Unable to construct a runtime shader render effect" +
    (cause.message?.let { ": $it" } ?: ""),
  cause,
)

/**
 * Runs native runtime-shader construction in [block], reporting a [RuntimeException] as a
 * [RuntimeShaderRenderEffectException] that callers can recover from. A
 * [RuntimeShaderRenderEffectException] is rethrown unchanged, and errors are not caught.
 */
@InternalHazeApi
public inline fun <T> wrapRuntimeShaderConstruction(block: () -> T): T = try {
  block()
} catch (failure: RuntimeShaderRenderEffectException) {
  throw failure
} catch (failure: RuntimeException) {
  throw RuntimeShaderRenderEffectException(failure)
}

/**
 * Creates a [PlatformRuntimeEffect] from SKSL shader code.
 */
@InternalHazeApi
public expect fun createRuntimeEffect(sksl: String): PlatformRuntimeEffect

/**
 * Compiles [effect]'s shader ahead of its first use on platforms which compile lazily, and does
 * nothing where [createRuntimeEffect] already compiles eagerly.
 *
 * Compilation can be expensive, so prefer calling this from a background thread. Construction
 * failures throw the same way they would on first use.
 */
@InternalHazeApi
public expect fun precompileRuntimeEffect(effect: PlatformRuntimeEffect)

/**
 * Warms [effect]'s GPU pipeline ahead of its first draw on platforms which compile GPU programs
 * lazily, and does nothing elsewhere.
 *
 * On Android this renders [effect] once into a tiny offscreen hardware surface so the RenderThread
 * compiles its GPU program while prewarming rather than on the first frame that draws it. Warming
 * is best-effort: unsupported environments and failed warm-up attempts are ignored and leave the
 * regular first-draw compilation in place.
 */
@InternalHazeApi
public expect fun precompileRuntimeEffectGpu(effect: PlatformRuntimeEffect)

/** Returns whether runtime-shader render effects are supported on the current platform. */
@InternalHazeApi
public expect fun isRuntimeShaderRenderEffectSupported(): Boolean

/**
 * Creates a runtime shader [PlatformRenderEffect] with the given effect and child shaders.
 *
 * Pass exactly one name in [shaderNames] and exactly one entry in [inputs]. Platforms handle more
 * differently: Skiko binds `inputs[i]` to `shaderNames[i]` and requires the two arrays to be the
 * same size, while Android applies a single content shader and chains every non-null input ahead
 * of it.
 *
 * @param effect The runtime effect to use.
 * @param shaderNames Names of the shader uniforms in the SKSL code. Pass exactly one.
 * @param inputs The input render effects to use for each shader. Pass exactly one entry: null for
 * the content shader, or an effect to apply ahead of it.
 * @param uniforms Block to configure uniforms on the shader.
 */
@InternalHazeApi
public expect fun createRuntimeShaderRenderEffect(
  effect: PlatformRuntimeEffect,
  shaderNames: Array<String>,
  inputs: Array<PlatformRenderEffect?>,
  uniforms: RuntimeShaderUniformProvider.() -> Unit = {},
): PlatformRenderEffect

/** A runtime shader render effect whose uniforms can be updated without recompiling its source. */
@InternalHazeApi
public interface MutableRuntimeShaderRenderEffect {
  /** Applies [uniforms] and returns the render effect containing the updated values. */
  public fun updateUniforms(
    uniforms: RuntimeShaderUniformProvider.() -> Unit,
  ): PlatformRenderEffect

  /**
   * Replaces the child [inputs], applies [uniforms], and returns the updated render effect.
   *
   * The compiled runtime shader is retained when the platform supports it.
   *
   * @throws UnsupportedOperationException if replacing child inputs is not supported.
   */
  public fun updateInputs(
    inputs: Array<PlatformRenderEffect?>,
    uniforms: RuntimeShaderUniformProvider.() -> Unit,
  ): PlatformRenderEffect = throw UnsupportedOperationException(
    "Updating runtime shader inputs is not supported by this implementation",
  )
}

/**
 * Creates a mutable-uniform runtime shader render effect with the given child shaders.
 *
 * Platform implementations may retain different resources while preserving the same update
 * semantics. The contract for [shaderNames] and [inputs], including on update, is the same as for
 * [createRuntimeShaderRenderEffect]: exactly one name and exactly one input.
 */
@InternalHazeApi
public expect fun createMutableRuntimeShaderRenderEffect(
  effect: PlatformRuntimeEffect,
  shaderNames: Array<String>,
  inputs: Array<PlatformRenderEffect?>,
): MutableRuntimeShaderRenderEffect

/**
 * Interface for setting uniforms on runtime shaders.
 */
@InternalHazeApi
public interface RuntimeShaderUniformProvider {
  /**
   * Sets a color-managed uniform.
   */
  public fun setColorUniform(name: String, color: Color)

  /**
   * Sets a float uniform.
   */
  public fun setFloatUniform(name: String, value: Float)

  /**
   * Sets a float2 uniform.
   */
  public fun setFloatUniform(name: String, value1: Float, value2: Float)

  /**
   * Sets a float4 uniform.
   */
  public fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float)

  /**
   * Sets a float array uniform, such as `uniform float4 values[4]`, from consecutive [values].
   */
  public fun setFloatUniform(name: String, values: FloatArray)

  /**
   * Sets an int uniform.
   */
  public fun setIntUniform(name: String, value: Int)

  /**
   * Sets a child shader uniform.
   */
  public fun setChildShader(name: String, shader: Shader)
}
