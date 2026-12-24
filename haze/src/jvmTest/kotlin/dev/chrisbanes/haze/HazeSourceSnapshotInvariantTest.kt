// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotNull
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class, InternalHazeApi::class, InternalComposeUiApi::class)
class HazeSourceSnapshotInvariantTest : ContextTest() {

  @Test
  fun recordingContent_neverObservesTheRecordingLayer() = runComposeUiTest {
    val state = HazeState()
    val color = mutableStateOf(Color.Red)
    val sourceObservations = mutableListOf<SourceRecordObservation>()
    val effectObservations = mutableListOf<EffectDrawObservation>()
    val effectFactory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit> {
        override fun HazeEffectDrawScope.draw(style: Unit) {
          val area = state.areas.singleOrNull()
          val published = area?.publishedSnapshot
          effectObservations += EffectDrawObservation(
            published = published,
            publishedRetired = published?.retired,
            publishedLayerReleased = published?.layer?.isReleased,
            recording = area?.recordingSnapshotForTest,
          )
          drawInput()
        }
      }
    }
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(
          Modifier.fillMaxSize().hazeSource(state).drawBehind {
            val area = state.areas.singleOrNull()
            val recording = area?.recordingSnapshotForTest
            if (area != null && recording != null) {
              sourceObservations += SourceRecordObservation(
                published = area.publishedSnapshot,
                publishedRetired = area.publishedSnapshot?.retired,
                recording = recording,
              )
            }
            drawRect(color.value)
          },
        )
        Box(Modifier.fillMaxSize().hazeEffect(effectFactory, HazeInput.Sources(state), Unit))
      }
    }
    waitForIdle()
    runOnIdle { color.value = Color.Blue }
    waitForIdle()
    runOnIdle { color.value = Color.Green }
    waitForIdle()

    assertThat(sourceObservations).isNotEmpty()
    assertThat(sourceObservations.first().published).isNull()
    for (observation in sourceObservations) {
      val recording = observation.recording
      val published = observation.published
      if (published != null) {
        assertThat(published.layer).isNotSameInstanceAs(recording.layer)
        assertThat(published.generation).isLessThan(recording.generation)
        assertThat(observation.publishedRetired).isEqualTo(false)
      }
    }
    val area = state.areas.single()
    val lastRecording = sourceObservations.last().recording
    assertThat(area.publishedSnapshot?.generation).isEqualTo(lastRecording.generation)
    assertThat(area.publishedSnapshot?.layer).isSameInstanceAs(lastRecording.layer)

    assertThat(effectObservations).isNotEmpty()
    for (observation in effectObservations) {
      assertThat(observation.published).isNotNull()
      assertThat(observation.publishedRetired).isEqualTo(false)
      assertThat(observation.publishedLayerReleased).isEqualTo(false)
      assertThat(observation.recording).isNull()
    }
    assertThat(effectObservations.mapNotNull { it.published?.generation }.distinct().size)
      .isGreaterThan(1)
  }

  @Test
  fun sourceRedraw_publishesANewLayerAndRetiresThePreviousGeneration() = runComposeUiTest {
    val state = HazeState()
    val color = mutableStateOf(Color.Red)
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state).drawBehind { drawRect(color.value) })
        Box(Modifier.fillMaxSize().hazeEffect(TestEffectFactory, HazeInput.Sources(state), Unit))
      }
    }
    waitForIdle()
    val area = state.areas.single()
    val first = requireNotNull(area.publishedSnapshot)
    runOnIdle { color.value = Color.Blue }
    waitForIdle()

    val second = requireNotNull(area.publishedSnapshot)
    assertThat(second).isNotSameInstanceAs(first)
    assertThat(second.generation).isGreaterThan(first.generation)
    assertThat(second.layer).isNotSameInstanceAs(first.layer)
    assertThat(first.retired).isTrue()
    assertThat(first.layer.isReleased).isTrue()
    assertThat(second.retired).isFalse()
    assertThat(second.layer.isReleased).isFalse()
    assertThat(second.contentVersion).isGreaterThan(first.contentVersion)
    assertThat(area.contentVersion).isEqualTo(second.contentVersion)
  }

  @Test
  fun retiredSnapshot_remainsDrawableWhileARetainingLayerReferencesIt() {
    val graphicsContext = SkiaGraphicsContext()
    val area = HazeArea().apply { size = Size(8f, 8f) }
    fun publish(color: Color): HazeSourceSnapshot {
      val layer = graphicsContext.createGraphicsLayer()
      layer.record(Density(1f), LayoutDirection.Ltr, IntSize(8, 8)) { drawRect(color) }
      return HazeSourceSnapshot(
        generation = area.nextSnapshotGeneration(),
        layer = layer,
        size = Size(8f, 8f),
        inputBounds = null,
        contentVersion = area.contentVersion + 1,
        windowId = null,
        owner = graphicsContext,
      ).also {
        area.contentVersion = it.contentVersion
        area.publish(it)
      }
    }

    val first = publish(Color.Red)
    val retaining = graphicsContext.createGraphicsLayer()
    retaining.record(Density(1f), LayoutDirection.Ltr, IntSize(8, 8)) {
      drawLayer(first.layer)
    }
    assertThat(retaining.centerPixel()).isEqualTo(Color.Red)

    val second = publish(Color.Blue)
    assertThat(first.retired).isTrue()
    assertThat(first.layer.isReleased).isTrue()
    // Compose defers discarding a released layer's display list while a parent still records it.
    assertThat(retaining.centerPixel()).isEqualTo(Color.Red)

    retaining.record(Density(1f), LayoutDirection.Ltr, IntSize(8, 8)) {
      drawLayer(second.layer)
    }
    assertThat(retaining.centerPixel()).isEqualTo(Color.Blue)
  }

  @Test
  fun demandLossAndRecovery_publishFreshSnapshots() = runComposeUiTest {
    val state = HazeState()
    val showEffect = mutableStateOf(true)
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
        if (showEffect.value) {
          Box(Modifier.fillMaxSize().hazeEffect(TestEffectFactory, HazeInput.Sources(state), Unit))
        }
      }
    }
    waitForIdle()
    val area = state.areas.single()
    val first = requireNotNull(area.publishedSnapshot)

    runOnIdle { showEffect.value = false }
    waitForIdle()
    assertThat(area.publishedSnapshot).isNull()
    assertThat(area.inputBounds).isNull()
    assertThat(first.retired).isTrue()
    assertThat(first.layer.isReleased).isTrue()

    runOnIdle { showEffect.value = true }
    waitForIdle()
    val second = requireNotNull(area.publishedSnapshot)
    assertThat(second).isNotSameInstanceAs(first)
    assertThat(second.layer).isNotSameInstanceAs(first.layer)
    assertThat(second.generation).isGreaterThan(first.generation)
    assertThat(second.retired).isFalse()
    assertThat(second.layer.isReleased).isFalse()
  }

  @Test
  fun reusedSourceReset_releasesAndRecreatesTheSnapshot() = runComposeUiTest {
    val state = HazeState()
    val reuseKey = mutableIntStateOf(0)
    setContent {
      Box(Modifier.size(100.dp)) {
        ReusableContent(reuseKey.intValue) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
        }
        Box(Modifier.fillMaxSize().hazeEffect(TestEffectFactory, HazeInput.Sources(state), Unit))
      }
    }
    waitForIdle()
    val area = state.areas.single()
    val first = requireNotNull(area.publishedSnapshot)

    runOnIdle { reuseKey.intValue++ }
    waitForIdle()

    assertThat(state.areas.single()).isSameInstanceAs(area)
    assertThat(first.retired).isTrue()
    assertThat(first.layer.isReleased).isTrue()
    val second = requireNotNull(area.publishedSnapshot)
    assertThat(second.layer).isNotSameInstanceAs(first.layer)
    assertThat(second.generation).isGreaterThan(first.generation)
    assertThat(second.layer.isReleased).isFalse()
  }

  @Test
  fun relocatedMember_usesOnlyPublishedSnapshotsAfterRewrites() = runComposeUiTest {
    val state = HazeState()
    val color = mutableStateOf(Color.Red)
    val owner = InvariantOwnerNode()
    var member: HazeEffectNode? = null
    setContent {
      Box(Modifier.size(160.dp)) {
        Box(Modifier.size(60.dp).hazeSource(state).drawBehind { drawRect(color.value) })
        Box(Modifier.size(60.dp).onGloballyPositioned { coordinates -> owner.coordinates = coordinates })
        Box(
          Modifier.size(60.dp)
            .hazeEffect(
              factory = InvariantRelocatingFactory(owner),
              input = HazeInput.Sources(state, HazeSourceSelection.All),
              style = Unit,
            )
            .captureEffectNode { member = it },
        )
      }
    }
    waitForIdle()
    val area = state.areas.single()
    val node = checkNotNull(member)
    assertThat(node.surface.owner).isSameInstanceAs(owner)
    val first = requireNotNull(area.publishedSnapshot)
    val samplingLayer = requireNotNull(area.drawableSamplingLayer)
    val firstEntries = requireNotNull(node.surfaceRelocation.inputEntries(owner.coordinates))
    assertThat(firstEntries).hasSize(1)
    assertThat(firstEntries.single().snapshot).isSameInstanceAs(first)
    assertThat(firstEntries.single().layer).isSameInstanceAs(samplingLayer)
    assertThat(first.retired).isFalse()

    runOnIdle { color.value = Color.Blue }
    waitForIdle()
    val second = requireNotNull(area.publishedSnapshot)
    assertThat(second).isNotSameInstanceAs(first)
    assertThat(first.retired).isTrue()
    assertThat(first.layer.isReleased).isTrue()
    val secondEntries = requireNotNull(node.surfaceRelocation.inputEntries(owner.coordinates))
    assertThat(secondEntries).hasSize(1)
    assertThat(secondEntries.single().snapshot).isSameInstanceAs(second)
    assertThat(secondEntries.single().layer).isSameInstanceAs(samplingLayer)
    assertThat(secondEntries.single().layer).isNotSameInstanceAs(first.layer)
    assertThat(second.retired).isFalse()
  }

  @Test
  fun retainedOutput_keepsDrawingTheOldSnapshotUntilTheNextGeneration() = runComposeUiTest {
    val state = HazeState()
    val showSource = mutableStateOf(true)
    val color = mutableStateOf(Color.Red)
    val renderer = RetainedInputRenderer()
    val factory = HazeEffectFactory<Unit> { renderer }
    setContent {
      Box(Modifier.size(100.dp)) {
        if (showSource.value) {
          Box(
            Modifier.fillMaxSize().hazeSource(state).drawBehind { drawRect(color.value) },
          )
        }
        Box(
          Modifier.fillMaxSize()
            .hazeEffect(factory, HazeInput.Sources(state), Unit)
            .testTag("retained-effect"),
        )
      }
    }
    waitForIdle()
    assertThat(effectCenterPixel()).isEqualTo(Color.Red)

    runOnIdle { showSource.value = false }
    waitForIdle()
    assertThat(renderer.sawDrawableInput).isFalse()
    assertThat(effectCenterPixel()).isEqualTo(Color.Red)

    runOnIdle {
      color.value = Color.Blue
      showSource.value = true
    }
    waitForIdle()
    assertThat(state.areas.single().publishedSnapshot).isNotNull()
    assertThat(renderer.sawDrawableInput).isTrue()
    assertThat(effectCenterPixel()).isEqualTo(Color.Blue)
  }

  private fun androidx.compose.ui.test.ComposeUiTest.effectCenterPixel(): Color =
    onNodeWithTag("retained-effect").captureToImage().toPixelMap()[50, 50]

  private class SourceRecordObservation(
    val published: HazeSourceSnapshot?,
    val publishedRetired: Boolean?,
    val recording: HazeSourceSnapshot,
  )

  private class EffectDrawObservation(
    val published: HazeSourceSnapshot?,
    val publishedRetired: Boolean?,
    val publishedLayerReleased: Boolean?,
    val recording: HazeSourceSnapshot?,
  )
}

private class InvariantOwnerNode : HazeEffectSurfaceOwner {
  var coordinates: LayoutCoordinates? = null

  override val surfaceCoordinates: LayoutCoordinates? get() = coordinates

  override fun onSurfaceChanged(surface: HazeEffectSurface) = Unit

  override fun onSurfaceReleased(surface: HazeEffectSurface) = Unit

  override fun canComposeNativeSurfaces(bounds: Rect): Boolean = true
}

private class InvariantRelocatingFactory(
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

@OptIn(InternalHazeApi::class)
private class RetainedInputRenderer : HazeEffectRenderer<Unit>, HazeEffectRendererRetainedOutput {
  private var graphicsContext: GraphicsContext? = null
  private var retainedLayer: GraphicsLayer? = null
  var sawDrawableInput: Boolean = false
    private set

  override fun HazeEffectDrawScope.draw(style: Unit) {
    val runtime = this as HazeEffectRuntimeDrawScope
    graphicsContext = runtime.requireGraphicsContext()
    sawDrawableInput = runtime.hasDrawableInput
    if (runtime.hasDrawableInput) {
      val layer = retainedLayer?.takeUnless { it.isReleased }
        ?: runtime.requireGraphicsContext().createGraphicsLayer().also { retainedLayer = it }
      layer.record(size = runtime.layerSize.toIntSize()) record@{
        with(runtime) { this@record.drawInput() }
      }
    }
    retainedLayer?.takeUnless { it.isReleased }?.let { drawLayer(it) }
  }

  override fun canDrawRetainedOutput(): Boolean = retainedLayer?.isReleased == false

  override fun clearRetainedOutput() {
    retainedLayer?.let { layer -> graphicsContext?.releaseGraphicsLayer(layer) }
    retainedLayer = null
  }
}

@OptIn(InternalHazeApi::class)
private fun GraphicsLayer.centerPixel(): Color {
  val bitmap = ImageBitmap(8, 8)
  CanvasDrawScope().draw(
    density = Density(1f),
    layoutDirection = LayoutDirection.Ltr,
    canvas = Canvas(bitmap),
    size = Size(8f, 8f),
  ) {
    drawLayer(this@centerPixel)
  }
  return bitmap.toPixelMap()[4, 4]
}
