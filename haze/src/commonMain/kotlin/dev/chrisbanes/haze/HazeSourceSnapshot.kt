// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer

/** Receives notification when a source publishes a new snapshot generation. */
internal fun interface HazeSnapshotConsumer {
  fun onSourceSnapshotPublished()
}

/**
 * One published, immutable recording of a source's content.
 *
 * [layer] is recorded once before publication and never recorded again. Every later source draw
 * publishes a new generation with a new layer, so consumers never hold a reference to a layer that
 * is being recorded.
 */
internal class HazeSourceSnapshot(
  val generation: Long,
  val layer: GraphicsLayer,
  val size: Size,
  val inputBounds: Rect?,
  val contentVersion: Long,
  val windowId: Any?,
  private val owner: GraphicsContext,
) {
  var retired: Boolean = false
    private set

  private var released: Boolean = false

  val isDrawable: Boolean
    get() = !retired && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0

  /** Marks this snapshot as no longer handed to consumers. */
  fun retire() {
    retired = true
  }

  /**
   * Releases [layer] through its creating [GraphicsContext], once. Compose keeps the display list
   * of a still-referenced layer until its parents re-record, so retained output keeps drawing.
   */
  fun release() {
    if (released) return
    released = true
    owner.releaseGraphicsLayer(layer)
  }
}
