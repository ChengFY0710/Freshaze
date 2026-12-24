// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

@OptIn(InternalComposeUiApi::class)
class HazeAreaSourceSnapshotTest : ContextTest() {

  @Test
  fun publish_retiresAndReleasesThePreviousSnapshot() {
    val graphicsContext = SkiaGraphicsContext()
    val area = HazeArea()
    val first = snapshot(graphicsContext, area, inputBounds = Rect(-4f, -4f, 44f, 44f))
    area.publish(first)
    assertThat(area.publishedSnapshot).isSameInstanceAs(first)
    assertThat(area.inputBounds).isEqualTo(Rect(-4f, -4f, 44f, 44f))

    val second = snapshot(graphicsContext, area)
    area.publish(second)

    assertThat(area.publishedSnapshot).isSameInstanceAs(second)
    assertThat(area.inputBounds).isNull()
    assertThat(first.retired).isTrue()
    assertThat(first.layer.isReleased).isTrue()
    assertThat(first.isDrawable).isFalse()
    assertThat(second.retired).isFalse()
    assertThat(second.layer.isReleased).isFalse()
    assertThat(area.drawableSnapshot).isSameInstanceAs(second)
  }

  @Test
  fun releaseCapture_retiresAndReleasesThePublishedSnapshot() {
    val graphicsContext = SkiaGraphicsContext()
    val area = HazeArea()
    val snapshot = snapshot(graphicsContext, area, inputBounds = Rect(-4f, -4f, 44f, 44f))
    area.publish(snapshot)

    area.releaseCapture()

    assertThat(snapshot.retired).isTrue()
    assertThat(snapshot.layer.isReleased).isTrue()
    assertThat(area.publishedSnapshot).isNull()
    assertThat(area.inputBounds).isNull()
  }

  @Test
  fun releaseCapture_withoutASnapshot_releasesNothing() {
    val released = mutableListOf<GraphicsLayer>()
    val graphicsContext = object : GraphicsContext {
      override fun createGraphicsLayer(): GraphicsLayer = error("Unused")
      override fun releaseGraphicsLayer(layer: GraphicsLayer) {
        released += layer
      }
    }
    val area = HazeArea()

    area.releaseCapture()
    area.releaseCapture()

    assertThat(released).isEmpty()
    assertThat(area.publishedSnapshot).isNull()
  }

  @Test
  fun snapshotRelease_isIdempotent() {
    val released = mutableListOf<GraphicsLayer>()
    val graphicsContext = object : GraphicsContext {
      override fun createGraphicsLayer(): GraphicsLayer = error("Unused")
      override fun releaseGraphicsLayer(layer: GraphicsLayer) {
        released += layer
      }
    }
    val layer = SkiaGraphicsContext().createGraphicsLayer()
    val snapshot = HazeSourceSnapshot(
      generation = 1,
      layer = layer,
      size = Size(4f, 4f),
      inputBounds = null,
      contentVersion = 1,
      windowId = null,
      owner = graphicsContext,
    )

    snapshot.release()
    snapshot.release()

    assertThat(released).isEqualTo(listOf(layer))
  }

  @Test
  fun drawableSnapshot_requiresRoundableLogicalSizeAndUnretiredSnapshot() {
    val graphicsContext = SkiaGraphicsContext()
    val area = HazeArea()
    val snapshot = snapshot(graphicsContext, area)
    area.publish(snapshot)
    area.size = Size(0.4f, 60f)

    assertThat(area.drawableSnapshot).isNull()

    area.size = Size(0.6f, 60f)
    assertThat(area.drawableSnapshot).isSameInstanceAs(snapshot)

    snapshot.retire()
    assertThat(area.drawableSnapshot).isNull()
  }

  @Test
  fun reset_keepsThePublishedSnapshot() {
    val graphicsContext = SkiaGraphicsContext()
    val area = HazeArea()
    val snapshot = snapshot(graphicsContext, area, inputBounds = Rect(-4f, -4f, 44f, 44f))
    area.publish(snapshot)

    area.reset()

    assertThat(area.publishedSnapshot).isSameInstanceAs(snapshot)
    assertThat(area.inputBounds).isNull()
    assertThat(snapshot.retired).isFalse()
  }

  private fun snapshot(
    graphicsContext: GraphicsContext,
    area: HazeArea,
    inputBounds: Rect? = null,
  ): HazeSourceSnapshot {
    area.size = Size(40f, 40f)
    val layer = graphicsContext.createGraphicsLayer()
    layer.record(Density(1f), LayoutDirection.Ltr, IntSize(40, 40)) {
      drawRect(Color.Red)
    }
    return HazeSourceSnapshot(
      generation = area.nextSnapshotGeneration(),
      layer = layer,
      size = Size(40f, 40f),
      inputBounds = inputBounds,
      contentVersion = 1,
      windowId = null,
      owner = graphicsContext,
    )
  }
}
