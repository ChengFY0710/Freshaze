// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(
  androidx.compose.ui.test.ExperimentalTestApi::class,
  dev.chrisbanes.haze.ExperimentalHazeApi::class,
  dev.chrisbanes.haze.InternalHazeApi::class,
)

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEmpty
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

class GlassContainerSourceContainmentTest : ContextTest() {

  @Test
  fun containerInsideSource_memberNeverSelectsTheContainingSource() = runComposeUiTest {
    val state = HazeState()
    val effect = GlassRuntimeEffect()
    val factory = HazeEffectFactory { effect }
    setContent {
      Box(Modifier.size(200.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state, key = "containing").background(Color.Red)) {
          Box(Modifier.size(120.dp).hazeGlassContainer(0.dp)) {
            Box(
              Modifier.size(60.dp).hazeGlass(
                factory = factory,
                input = HazeInput.Sources(state, HazeSourceSelection.All),
                style = containerTestStyle(Color.Transparent),
                performanceMode = HazePerformanceMode.Quality,
                expandLayerBounds = true,
                interactionSource = null,
              ),
            )
          }
        }
      }
    }
    waitForIdle()

    val surface = checkNotNull(effect.memberBindingForTest?.surface)
    assertThat(surface.inputSelection()).isEmpty()
  }
}
