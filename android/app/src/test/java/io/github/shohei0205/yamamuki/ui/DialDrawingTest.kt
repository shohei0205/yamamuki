// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.shohei0205.yamamuki.core.ElevationClass
import io.github.shohei0205.yamamuki.core.MapCenter
import io.github.shohei0205.yamamuki.core.PanoramaAim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DialDrawingTest {
    @Test
    fun labelsSurviveNewStylesWithSameValuesAndExpireWhenSizeChanges() {
        val labels = PeakLabelCache<Int>(2)
        var calls = 0
        fun measure(name: String, elevation: ElevationClass = ElevationClass.LOW) =
            labels.get(name, elevation) { ++calls }
        fun prepare(size: Int = 13, density: Float = 2f) =
            labels.prepare(TextStyle(fontSize = size.sp), density, 1f, LayoutDirection.Ltr)
        prepare()
        assertEquals(1, measure("A"))
        assertEquals(2, measure("A", ElevationClass.HIGH))
        prepare()
        assertEquals(1, measure("A"))
        assertEquals(3, measure("B"))
        assertEquals(4, measure("A", ElevationClass.HIGH))
        prepare(15)
        assertEquals(5, measure("B"))
        prepare(15, 3f)
        assertEquals(6, measure("B"))
    }

    @Test
    fun iconsSurviveNewCanvasAtSameDensity() {
        val cache = DialGroupCache()
        fun icon(density: Float): PeakIconSprites.Sprite {
            lateinit var sprite: PeakIconSprites.Sprite
            val canvas = Canvas(android.graphics.Canvas(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)))
            CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, canvas, Size(100f, 100f)) {
                sprite = cache.sprites.get(this, PeakIcon.MIDDLE, true)
            }
            return sprite
        }
        val original = icon(2f)
        assertSame(original, icon(2f))
        assertNotSame(original, icon(3f))
    }

    @Test
    fun compassTurnsBlueConeWithoutMovingMapOrOrangeFan() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val root = ComposeView(controller.get())
            var heading = 0.0
            root.setContent {
                DialCanvas(0.0, emptyList(), 50.0, modifier = Modifier.fillMaxSize(),
                    latitude = 35.0, longitude = 137.0, headingUp = false, viewFanAlpha = 0f,
                    readCompassHeading = { heading }, originBottom = 160.dp,
                    bearingHint = PanoramaBearing(MapCenter(35.0, 137.0), PanoramaAim(0.0, 60.0), 50.0))
            }
            controller.get().setContentView(root)
            val spec = MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY)
            root.measure(spec, spec)
            root.layout(0, 0, 800, 800)
            fun render() = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888).also { root.draw(android.graphics.Canvas(it)) }
            val north = render()
            heading = 90.0
            val east = render()
            val density = root.resources.displayMetrics.density
            val y = (800 - 160 * density).toInt()
            val distance = (40 * density).toInt()
            // 白い丸の内側は双眼鏡だけが回る。青い扇と重ならない範囲でも画像が変わる。
            val half = (12 * density).toInt()
            assertTrue((-half..half).any { dx ->
                north.getPixel(400 + dx, y) != east.getPixel(400 + dx, y)
            })
            assertTrue(north.getPixel(400, y - distance) != east.getPixel(400, y - distance))
            assertTrue(north.getPixel(400 + distance, y) != east.getPixel(400 + distance, y))
            assertEquals(north.getPixel(400, y - 3 * distance), east.getPixel(400, y - 3 * distance))
            heading = 0.0
            assertTrue(north.sameAs(render()))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun bearingLayerDrawsOnlyInsideFan() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            fun render(hint: PanoramaBearing?): Bitmap {
                val root = ComposeView(controller.get())
                root.setContent {
                    DialCanvas(0.0, emptyList(), 50.0, modifier = Modifier.fillMaxSize(),
                        latitude = 35.0, longitude = 137.0, bearingHint = hint)
                }
                controller.get().setContentView(root)
                val spec = MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY)
                root.measure(spec, spec)
                root.layout(0, 0, 800, 800)
                return Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888).also { root.draw(android.graphics.Canvas(it)) }
            }
            val plain = render(null)
            val fan = render(PanoramaBearing(MapCenter(35.0, 137.0), PanoramaAim(0.0, 60.0), 50.0))
            assertEquals(plain.getPixel(10, 400), fan.getPixel(10, 400))
            assertTrue((350..450).any { plain.getPixel(it, 400) != fan.getPixel(it, 400) })
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
