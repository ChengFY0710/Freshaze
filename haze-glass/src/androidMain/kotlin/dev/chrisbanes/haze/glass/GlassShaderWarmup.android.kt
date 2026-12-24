// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal actual fun runGlassPrewarmTasks(tasks: List<() -> Unit>) {
  if (tasks.size <= 1) {
    tasks.forEach { task -> task() }
    return
  }
  val threadCount = minOf(tasks.size, Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
  val threadIndex = AtomicInteger(1)
  val executor = Executors.newFixedThreadPool(threadCount) { runnable ->
    Thread(runnable, "haze-glass-prewarm-${threadIndex.getAndIncrement()}").apply { isDaemon = true }
  }
  try {
    val pending = tasks.map { task -> executor.submit { task() } }
    for (future in pending) {
      try {
        future.get()
      } catch (_: ExecutionException) {
        // Every task already reports its own failures; keep waiting for the remaining ones.
      }
    }
  } catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
  } finally {
    executor.shutdown()
  }
}
