// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanoramaClipTest {
    @Test
    fun enlargedGroundLeavesStatusBarClearAndCoversBottomInset() {
        val bitmap = Bitmap.createBitmap(10, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.Blue.toArgb())
        val canvas = Canvas(android.graphics.Canvas(bitmap))
        canvas.translate(0f, 4f)
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, canvas, Size(10f, 10f)) {
            clipPanorama(2.dp) {
                drawRect(Color.Green, Offset(0f, -10f), Size(10f, 30f))
            }
        }
        for (y in 0 until bitmap.height) {
            val expected = if (y in 4 until 18) Color.Green else Color.Blue
            assertEquals("y=$y", expected.toArgb(), bitmap.getPixel(5, y))
        }
    }
}
