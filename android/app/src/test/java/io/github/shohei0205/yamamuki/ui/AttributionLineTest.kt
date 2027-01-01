// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.material3.Typography
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import io.github.shohei0205.yamamuki.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ja-rJP", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AttributionLineTest {
    @Test fun textScalesProportionallyWithinFixedLineHeight() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val text = activity.getString(R.string.online_water_attribution)
            data class Line(val size: IntSize, val inkHeight: Int)
            fun measure(width: Int, scale: Float): Line {
                val view = ComposeView(activity)
                var size = IntSize.Zero
                view.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                        AttributionLine(text, Typography().labelSmall, Modifier.onSizeChanged { size = it })
                    }
                }
                activity.setContentView(view)
                view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(200, MeasureSpec.AT_MOST))
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                val bitmap = Bitmap.createBitmap(width, 200, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                // レイアウトだけでなく、実際に描いた文字の高さも比べる。
                val inkHeight = (0 until size.height).count { y ->
                    (0 until size.width).any { x -> bitmap.getPixel(x, y) ushr 24 > 10 }
                }
                return Line(size, inkHeight)
            }
            val normal = measure(1200, 1f)
            assertTrue(normal.inkHeight > 0)
            assertTrue(normal.size.width > 296)
            for (scale in listOf(1f, 1.1f, 1.3f, 2f)) {
                val wide = measure(1200, scale)
                for (width in listOf(296, 336, 388)) {
                    val line = measure(width, scale)
                    assertEquals(minOf(width, wide.size.width), line.size.width)
                    assertEquals(wide.size.height, line.size.height)
                    // 縮小時の画素の丸めとアンチエイリアスを考慮する。
                    val ratio = line.size.width.toDouble() / wide.size.width
                    assertEquals(wide.inkHeight * ratio, line.inkHeight.toDouble(), 2.0)
                }
            }
            val large = measure(296, 2f)
            assertTrue(large.size.height > normal.size.height)
            assertTrue(large.inkHeight < measure(1200, 2f).inkHeight)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
