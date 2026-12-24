// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze

import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Warms the GPU pipeline of [shader] ahead of its first draw, so HWUI's RenderThread compiles the
 * pipeline while prewarming rather than on the first frame that draws [shader].
 *
 * The shader is rendered once into a tiny offscreen hardware surface. Only [shader]'s current
 * uniform and child state is snapshotted for the warm-up draw, so the caller must exclude
 * concurrent use of [shader] while this runs.
 *
 * Warm-up is best-effort and never throws: when the offscreen surface cannot be drawn, warming is
 * disabled for the rest of the process and first-draw compilation continues to work as before.
 */
@InternalHazeApi
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
public fun precompileRuntimeShaderGpu(shader: RuntimeShader) {
  AndroidRuntimeShaderGpuWarmup.warm(shader, lock = shader)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object AndroidRuntimeShaderGpuWarmup {
  private val warmupLock = Any()
  private var unavailable = false
  private var worker: ExecutorService? = null
  private var session: WarmSession? = null

  /**
   * Warms [shader] while holding [lock], which guards [shader] against concurrent use by the UI
   * thread. Once any warm-up attempt fails, later calls return immediately.
   */
  fun warm(shader: RuntimeShader, lock: Any) {
    synchronized(warmupLock) {
      if (unavailable) return
      val executor = worker ?: Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "haze-shader-gpu-warmup").apply { isDaemon = true }
      }.also { worker = it }
      val warmed = try {
        executor.submit(
          Callable {
            val active = session ?: WarmSession().also { session = it }
            active.warm(shader, lock)
          },
        ).get()
      } catch (_: Exception) {
        false
      }
      if (!warmed) {
        unavailable = true
        session?.let { active -> runCatching { active.close() } }
        session = null
        executor.shutdownNow()
        worker = null
      }
    }
  }
}

/**
 * A tiny offscreen hardware surface used to draw runtime shaders once for GPU pipeline warm-up.
 * Only touched by the dedicated warm-up thread, so its [RenderNode]s and surface see one thread.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class WarmSession {
  private val reader = ImageReader.newInstance(
    WARMUP_SIZE,
    WARMUP_SIZE,
    PixelFormat.RGBA_8888,
    1,
    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
  )
  private val surface = reader.surface
  private val root = RenderNode("HazeShaderWarmup")
  private val content = RenderNode("HazeShaderWarmupContent")
  private val paint = Paint().apply { color = Color.WHITE }

  init {
    content.setPosition(0, 0, WARMUP_SIZE, WARMUP_SIZE)
    content.beginRecording(WARMUP_SIZE, WARMUP_SIZE).apply {
      drawColor(Color.WHITE)
    }
    content.endRecording()
    root.setPosition(0, 0, WARMUP_SIZE, WARMUP_SIZE)
  }

  fun warm(shader: RuntimeShader, lock: Any): Boolean {
    val canvas = surface.lockHardwareCanvas() ?: return false
    try {
      synchronized(lock) {
        // Image-filter usage: fused, blur and progressive blur passes are drawn as RenderEffects.
        val effect = RenderEffect.createRuntimeShaderEffect(shader, CONTENT_SHADER_NAME)
        root.setRenderEffect(effect)
        val rootCanvas = root.beginRecording(WARMUP_SIZE, WARMUP_SIZE)
        rootCanvas.drawRenderNode(content)
        root.endRecording()

        // Shader usage: the direct-draw rim draws its program through a ShaderBrush.
        paint.setShader(shader)
        try {
          canvas.drawRenderNode(root)
          canvas.drawRect(0f, 0f, WARMUP_SIZE.toFloat(), WARMUP_SIZE.toFloat(), paint)
        } finally {
          paint.setShader(null)
        }
      }
    } finally {
      surface.unlockCanvasAndPost(canvas)
    }
    return awaitFrame()
  }

  /** Waits for HWUI to finish the frame, which is when the GPU pipelines are compiled. */
  private fun awaitFrame(): Boolean {
    val deadline = SystemClock.uptimeMillis() + FRAME_TIMEOUT_MILLIS
    while (true) {
      val image = reader.acquireLatestImage()
      if (image != null) {
        image.close()
        return true
      }
      if (SystemClock.uptimeMillis() >= deadline) return false
      try {
        Thread.sleep(FRAME_POLL_MILLIS)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return false
      }
    }
  }

  fun close() {
    runCatching { reader.close() }
  }

  private companion object {
    const val WARMUP_SIZE = 4
    const val FRAME_TIMEOUT_MILLIS = 2_000L
    const val FRAME_POLL_MILLIS = 2L
    const val CONTENT_SHADER_NAME = "content"
  }
}
