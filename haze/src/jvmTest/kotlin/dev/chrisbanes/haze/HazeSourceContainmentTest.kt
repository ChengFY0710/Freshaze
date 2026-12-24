// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.ContextTest
import dev.chrisbanes.haze.test.createTestWindow
import kotlin.test.Test

@OptIn(
  ExperimentalTestApi::class,
  InternalHazeApi::class,
  ExperimentalComposeUiApi::class,
)
class HazeSourceContainmentTest : ContextTest() {

  @Test
  fun ancestorSource_excludedByAll() = assertAncestorSourceExcluded(HazeSourceSelection.All)

  @Test
  fun ancestorSource_excludedByBehind() = assertAncestorSourceExcluded(HazeSourceSelection.Behind)

  @Test
  fun ancestorSource_excludedByWhere() =
    assertAncestorSourceExcluded(HazeSourceSelection.All.where { true })

  @Test
  fun ancestorSource_excluded_siblingInsideIsSelected() = runComposeUiTest {
    val state = HazeState()
    var effectNode: HazeEffectNode? = null
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state, key = "outer", zIndex = 2f)) {
          Box(Modifier.size(30.dp).hazeSource(state, key = "inner", zIndex = 0f))
          Box(
            Modifier.size(30.dp)
              .hazeEffect(
                factory = TestEffectFactory,
                input = HazeInput.Sources(state, HazeSourceSelection.Behind),
                style = Unit,
              )
              .captureEffectNode { effectNode = it },
          )
        }
      }
    }
    waitForIdle()

    assertThat(checkNotNull(effectNode).areas.map { it.key }).isEqualTo(listOf("inner"))
  }

  @Test
  fun withoutAncestor_behindSelectsEverySource() = assertSiblingSourcesSelected(HazeSourceSelection.Behind)

  @Test
  fun withoutAncestor_allSelectsEverySource() = assertSiblingSourcesSelected(HazeSourceSelection.All)

  @Test
  fun crossWindow_effectStillSelectsOtherWindowSource() = runComposeUiTest {
    val state = HazeState()
    val sourceWindow = createTestWindow("ContainmentSourceWindow")
    val effectWindow = createTestWindow("ContainmentEffectWindow")
    var effectNode: HazeEffectNode? = null
    try {
      setContent {
        CompositionLocalProvider(LocalAwtWindow provides sourceWindow) {
          Box(Modifier.size(100.dp).hazeSource(state, key = "main"))
        }
        CompositionLocalProvider(LocalAwtWindow provides effectWindow) {
          Box(
            Modifier.size(100.dp)
              .hazeEffect(
                factory = TestEffectFactory,
                input = HazeInput.Sources(state, HazeSourceSelection.All),
                style = Unit,
              )
              .captureEffectNode { effectNode = it },
          )
        }
      }
      waitForIdle()

      val area = state.areas.single()
      assertThat(area in checkNotNull(effectNode).areas).isTrue()
    } finally {
      sourceWindow.dispose()
      effectWindow.dispose()
    }
  }

  @Test
  fun relocatedMember_doesNotSelectSourceContainingItsOwner() = runComposeUiTest {
    val state = HazeState()
    val owner = ContainmentOwnerNode()
    var effectNode: HazeEffectNode? = null
    setContent {
      Box(Modifier.size(160.dp)) {
        Box(Modifier.size(80.dp).hazeSource(state, key = "containing").background(Color.Red)) {
          Box(Modifier.size(40.dp).then(ContainmentOwnerElement(owner)))
        }
        Box(
          Modifier.size(40.dp)
            .hazeEffect(
              factory = OwnerRelocatingFactory(owner),
              input = HazeInput.Sources(state, HazeSourceSelection.All),
              style = Unit,
            )
            .captureEffectNode { effectNode = it },
        )
      }
    }
    waitForIdle()

    val node = checkNotNull(effectNode)
    assertThat(node.surface.owner).isSameInstanceAs(owner)
    assertThat(owner.isAttached).isTrue()
    val containingArea = state.areas.single()
    assertThat(containingArea in node.areas).isFalse()
    assertThat(node.areas).isEmpty()
  }

  private fun assertAncestorSourceExcluded(selection: HazeSourceSelection) = runComposeUiTest {
    val state = HazeState()
    var effectNode: HazeEffectNode? = null
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state, key = "ancestor")) {
          Box(
            Modifier.fillMaxSize()
              .hazeEffect(
                factory = TestEffectFactory,
                input = HazeInput.Sources(state, selection),
                style = Unit,
              )
              .captureEffectNode { effectNode = it },
          )
        }
      }
    }
    waitForIdle()

    val area = state.areas.single()
    val node = checkNotNull(effectNode)
    assertThat(area in node.areas, "ancestor source selected by $selection").isFalse()
    assertThat(node.areas, "selected areas for $selection").isEmpty()
  }

  private fun assertSiblingSourcesSelected(selection: HazeSourceSelection) = runComposeUiTest {
    val state = HazeState()
    var effectNode: HazeEffectNode? = null
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.size(30.dp).hazeSource(state, key = "a", zIndex = 0f))
        Box(Modifier.size(30.dp).hazeSource(state, key = "b", zIndex = 1f))
        Box(
          Modifier.size(30.dp)
            .hazeEffect(
              factory = TestEffectFactory,
              input = HazeInput.Sources(state, selection),
              style = Unit,
            )
            .captureEffectNode { effectNode = it },
        )
      }
    }
    waitForIdle()

    assertThat(checkNotNull(effectNode).areas.map { it.key }).isEqualTo(listOf("a", "b"))
  }
}

private class OwnerRelocatingFactory(
  private val owner: HazeEffectSurfaceOwner,
) : HazeEffectFactory<Unit> {
  override fun createRenderer(): HazeEffectRenderer<Unit> =
    object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
      override fun attach(scope: HazeEffectLifecycleScope) {
        scope.surface.relocateTo(owner)
      }

      override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
    }
}

private class ContainmentOwnerNode :
  Modifier.Node(),
  LayoutAwareModifierNode,
  HazeEffectSurfaceOwner {
  private var placedCoordinates: LayoutCoordinates? = null

  override val surfaceCoordinates: LayoutCoordinates? get() = placedCoordinates

  override fun onPlaced(coordinates: LayoutCoordinates) {
    placedCoordinates = coordinates
  }

  override fun onSurfaceChanged(surface: HazeEffectSurface) = Unit

  override fun onSurfaceReleased(surface: HazeEffectSurface) = Unit

  override fun canComposeNativeSurfaces(bounds: Rect): Boolean = true
}

private data class ContainmentOwnerElement(
  val owner: ContainmentOwnerNode,
) : ModifierNodeElement<ContainmentOwnerNode>() {
  override fun create(): ContainmentOwnerNode = owner

  override fun update(node: ContainmentOwnerNode) = Unit

  override fun InspectorInfo.inspectableProperties() {
    name = "containmentOwner"
  }
}
