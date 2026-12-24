// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isGreaterThan
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class HazeFrozenEffectRefreshTest : ContextTest() {

  @Test
  fun sourceUpdateWhilePageParkedAndEffectFrozen_refreshesWhenUnfrozen() = runComposeUiTest {
    val state = HazeState()
    val sourceColor = mutableStateOf(Color.Red)
    // 0 = in place, 1 = parked offscreen (alpha 0)
    val position = mutableFloatStateOf(0f)
    var freezeLayer: GraphicsLayer? = null
    val blurStyle = HazeBlurStyle {
      blurRadius(25.dp)
      progressive(
        HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f),
      )
      noiseFactor(0f)
    }
    setContent {
      val layer = rememberGraphicsLayer()
      freezeLayer = layer
      Box(
        Modifier
          .testTag("root")
          .size(100.dp)
          .graphicsLayer {
            translationX = position.floatValue * 2000f
            alpha = if (position.floatValue >= 1f) 0f else 1f
          },
      ) {
        // Mimic ScheduleScreen's pageOverlayParallax layers wrapping both source & header.
        Box(
          Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = 0f }
            .graphicsLayer { translationX = 0f },
        ) {
          Box(Modifier.fillMaxSize().hazeSource(state).drawBehind { drawRect(sourceColor.value) })
          Box(
            Modifier
              .fillMaxSize()
              .drawWithContent {
                if (position.floatValue > 0f) {
                  drawLayer(layer)
                } else {
                  layer.record { this@drawWithContent.drawContent() }
                  drawLayer(layer)
                }
              }
              .hazeBlur(
                input = HazeInput.Sources(state),
                style = blurStyle,
                performanceMode = HazePerformanceMode.Balanced,
              ),
          )
        }
      }
    }
    waitForIdle()
    val initialPixel = effectCenterPixel()
    assertThat(initialPixel.red).isGreaterThan(initialPixel.blue)

    // Leave the page: parked offscreen and header frozen on its replay layer.
    runOnIdle { position.floatValue = 1f }
    waitForIdle()

    // Switch the background image while the page is parked.
    runOnIdle { sourceColor.value = Color.Blue }
    waitForIdle()

    // The frozen replay frame used during the transition must already show the new image.
    val frozenPixel = requireNotNull(freezeLayer).centerPixel()
    assertThat(frozenPixel.blue).isGreaterThan(frozenPixel.red)

    // Return to the page through animation frames (x 1 -> 0, alpha 1).
    for (value in listOf(0.8f, 0.5f, 0.2f, 0f)) {
      runOnIdle { position.floatValue = value }
      waitForIdle()
    }

    val pixel = effectCenterPixel()
    assertThat(pixel.blue).isGreaterThan(pixel.red)
  }

  private fun androidx.compose.ui.test.ComposeUiTest.effectCenterPixel(): Color {
    val image = onNodeWithTag("root").captureToImage().toPixelMap()
    return image[10, 10]
  }

  private fun GraphicsLayer.centerPixel(): Color {
    val bitmap = ImageBitmap(size.width, size.height)
    CanvasDrawScope().draw(
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
      canvas = Canvas(bitmap),
      size = Size(size.width.toFloat(), size.height.toFloat()),
    ) {
      drawLayer(this@centerPixel)
    }
    return bitmap.toPixelMap()[size.width / 2, size.height / 2]
  }
}
