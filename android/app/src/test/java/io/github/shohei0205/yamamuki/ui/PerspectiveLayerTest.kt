// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.shohei0205.yamamuki.core.PanoramaPerspective
import io.github.shohei0205.yamamuki.core.PanoramaScreen
import io.github.shohei0205.yamamuki.core.PanoramaRing
import io.github.shohei0205.yamamuki.core.PanoramaGrid
import io.github.shohei0205.yamamuki.core.PanoramaTone
import io.github.shohei0205.yamamuki.core.PanoramaView
import io.github.shohei0205.yamamuki.core.TimeOfDay
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PerspectiveLayerTest {
    @Test
    fun repeatedHeadingDoesNotQueueAnotherGlFrame() {
        val image = testImage()
        fun frame(heading: Double) = GlFrame(image, null, PanoramaScreen(900.0, heading, 10.0, 300.0),
            600, PanoramaTone.of(TimeOfDay.DAY), 1f, 48f)
        assertEquals(frame(350.0), frame(350.0))
        org.junit.Assert.assertNotEquals(frame(350.0), frame(10.0))
        org.junit.Assert.assertNotEquals(frame(350.0), frame(350.0).copy(ridgeWidth = 2f))
        org.junit.Assert.assertNotEquals(frame(350.0), frame(350.0).copy(image = testImage()))
    }

    private fun testImage() = PanoramaImage(
        emptyList(), PanoramaView(), PanoramaGrid(listOf(PanoramaRing(4.0, 3)), listOf(FloatArray(9))), 0.0, 0.0, 0.0, 0.0, 0.0, 0,
        null, null,
    )

    @Test
    fun switchOffUsesBitmapEvenOnHardwareCanvas() = checkAcceleration(false)

    @Test
    fun shaderRecordsTerrainOnHardwareCanvas() = checkAcceleration(true)

    private fun checkAcceleration(enabled: Boolean) {
        val node = android.graphics.RenderNode("test")
        node.setPosition(0, 0, 900, 600)
        val camera = PanoramaPerspective(PanoramaScreen(900.0, 350.0, 10.0, 300.0), 600.0)
        val canvas = Canvas(node.beginRecording())
        var accelerated: Boolean? = null
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(900f, 600f)) {
            PerspectiveLayer(enabled).draw(this, camera) {
                accelerated = drawContext.canvas.nativeCanvas.isHardwareAccelerated
                drawRect(Color.Red)
            }
        }
        node.endRecording()
        assertEquals(enabled, accelerated)
    }

    @Test
    fun cylindricalTerrainKeepsOriginalPixels() {
        val bitmap = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(android.graphics.Canvas(bitmap))
        val screen = PanoramaScreen(900.0, 350.0, 10.0, 300.0)
        val camera = PanoramaPerspective(screen, 600.0, false)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(900f, 600f)) {
            PerspectiveLayer().draw(this, camera) { source ->
                drawRect(Color.Red, Offset(source.x(20.0).toFloat(), source.y(20.0).toFloat()), Size(1f, 1f))
            }
        }
        assertEquals(Color.Red.toArgb(), bitmap.getPixel(750, 100))
        assertEquals(0, bitmap.getPixel(751, 100))
    }

    @Test
    fun terrainAndPeakUseSameProjection() {
        val bitmap = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(android.graphics.Canvas(bitmap))
        val camera = PanoramaPerspective(PanoramaScreen(900.0, 350.0, 10.0, 300.0), 600.0)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(900f, 600f)) {
            PerspectiveLayer().draw(this, camera) { source ->
                drawRect(Color.Red, Offset(source.x(20.0).toFloat() - 5, source.y(20.0).toFloat() - 5), Size(10f, 10f))
            }
        }
        val x = camera.x(30.0).toInt()
        val y = camera.y(30.0, 20.0).toInt()
        assertEquals(Color.Red.toArgb(), bitmap.getPixel(x, y))
        assertEquals(0, bitmap.getPixel(750, 100))
    }
}
