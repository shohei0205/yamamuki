// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.core.DialGeometry

/**
 * 方位盤の下の角に置く丸いボタン。白地に影を付け、地図の上でも見分けやすくする。屋外で押しやすいよう 56dp にする
 * (眺望の右上の小さなボタンは [size] で小さくする)。アイコンはボタンごとに色を変える([iconColor])。
 */
@Composable
fun RoundMapButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconColor: Color = MAP_BUTTON_ICON_COLOR,
    size: Dp = 56.dp,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = Color.White,
        contentColor = iconColor,
        shadowElevation = 6.dp,
        modifier = modifier.size(size),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/** 丸いボタンのアイコンの色(灰色)。 */
val MAP_BUTTON_ICON_COLOR = Color(0xFF5F6368)

/** 設定ボタンのアイコンの色(緑)。 */
val SETTINGS_BUTTON_ICON_COLOR = Color(0xFF43A047)

/** 山データの更新などを知らせるラベルのアイコンの色(橙)。 */
val PEAK_DATA_LABEL_ICON_COLOR = Color(0xFFFB8C00)

/** 山の検索ボタンのアイコンの色(紫)。 */
val SEARCH_BUTTON_ICON_COLOR = Color(0xFF8E24AA)

/** モード切替ボタンのアイコンの色(青)。 */
internal val MODE_BUTTON_ICON_COLOR = Color(0xFF1A73E8)

/** 現在地・方位への追従と手動操作を切り替える。[searching] は検索位置モード(手動位置モードの一種で、押すと現在地のヘディングアップに戻る)。 */
@Composable
fun MapModeButton(manual: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, searching: Boolean = false) {
    val state = stringResource(
        when {
            searching -> R.string.map_mode_search
            manual -> R.string.map_mode_manual
            else -> R.string.map_mode_heading_up
        },
    )
    val action = stringResource(
        when {
            searching || manual -> R.string.map_mode_to_heading_up
            else -> R.string.map_mode_to_manual
        },
    )
    RoundMapButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics {
            stateDescription = state
            contentDescription = action
        },
    ) {
        ModeIcon(manual, enabled)
    }
}

/**
 * 眺望(3D)の、方位モード(端末の向きに合わせる。方位磁針)と手動モード(左右のスワイプで向きを変える。左右の矢印)の切り替え。
 * 右上(方位目盛りの下)に、小さな丸いボタンで置く。右下の照準マーク(現在地へ戻る)と見分けられるよう、方位盤のモード切替とは
 * 違うアイコンにする。
 */
@Composable
fun PanoramaModeButton(manual: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val state = stringResource(if (manual) R.string.panorama_mode_manual else R.string.panorama_mode_compass)
    val action = stringResource(if (manual) R.string.panorama_mode_to_compass else R.string.panorama_mode_to_manual)
    RoundMapButton(
        onClick = onClick,
        modifier = modifier.semantics {
            stateDescription = state
            contentDescription = action
        },
        size = PANORAMA_BUTTON_SIZE,
    ) {
        if (manual) SwipeIcon(PANORAMA_ICON_SIZE) else CompassIcon(PANORAMA_ICON_SIZE)
    }
}

/** 眺望(3D)の左上に置く、横画面プレビューとの切り替え。アイコンは、押したあとの画面の向きの端末を描く。 */
@Composable
fun PanoramaOrientationButton(landscape: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val action = stringResource(if (landscape) R.string.panorama_to_portrait else R.string.panorama_to_landscape)
    RoundMapButton(
        onClick = onClick,
        modifier = modifier.semantics { contentDescription = action },
        size = PANORAMA_BUTTON_SIZE,
    ) {
        PhoneIcon(PANORAMA_ICON_SIZE, landscape = !landscape)
    }
}

/** 山を映した端末のアイコン。[landscape] なら横長、違えば縦長。iOS と同じ形。 */
@Composable
private fun PhoneIcon(iconSize: Dp, landscape: Boolean) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        val (left, top) = if (landscape) 2f to 6f else 6f to 2f
        drawRoundRect(
            MODE_BUTTON_ICON_COLOR,
            topLeft = Offset(left * u, top * u),
            size = Size((28 - 2 * left) * u, (28 - 2 * top) * u),
            cornerRadius = CornerRadius(3 * u),
            style = Stroke(2 * u),
        )
        val points = if (landscape) {
            listOf(5f to 19f, 11f to 10f, 14.5f to 15f, 17f to 12f, 23f to 19f)
        } else {
            listOf(8.5f to 20f, 12.5f to 11.5f, 14.8f to 15.5f, 16.3f to 13.5f, 19.5f to 20f)
        }
        val mountains = Path().apply {
            points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * u, y * u) else lineTo(x * u, y * u) }
            close()
        }
        drawPath(mountains, MODE_BUTTON_ICON_COLOR)
    }
}

/** 左右の矢印のアイコン(左右のスワイプで向きを変える手動モード)。iOS と同じ形。 */
@Composable
private fun SwipeIcon(iconSize: Dp) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        drawLine(MODE_BUTTON_ICON_COLOR, Offset(8 * u, 14 * u), Offset(20 * u, 14 * u), strokeWidth = 2.5f * u)
        val left = Path().apply {
            moveTo(2 * u, 14 * u)
            lineTo(10 * u, 8 * u)
            lineTo(10 * u, 20 * u)
            close()
        }
        val right = Path().apply {
            moveTo(26 * u, 14 * u)
            lineTo(18 * u, 8 * u)
            lineTo(18 * u, 20 * u)
            close()
        }
        drawPath(left, MODE_BUTTON_ICON_COLOR)
        drawPath(right, MODE_BUTTON_ICON_COLOR)
    }
}

/** 方位磁針のアイコン。丸い枠の中に、右上を指す針を描き、北の半分を塗る(iOS と同じ形)。 */
@Composable
private fun CompassIcon(iconSize: Dp) {
    Canvas(Modifier.size(iconSize)) {
        val u = size.width / 28f
        drawCircle(MODE_BUTTON_ICON_COLOR, radius = 12 * u, style = Stroke(2 * u))
        val north = Path().apply {
            moveTo(20.4f * u, 7.6f * u)
            lineTo(15.8f * u, 15.8f * u)
            lineTo(12.2f * u, 12.2f * u)
            close()
        }
        val south = Path().apply {
            moveTo(7.6f * u, 20.4f * u)
            lineTo(12.2f * u, 12.2f * u)
            lineTo(15.8f * u, 15.8f * u)
            close()
        }
        drawPath(north, MODE_BUTTON_ICON_COLOR)
        drawPath(south, MODE_BUTTON_ICON_COLOR, style = Stroke(1.5f * u))
    }
}

/** 眺望の右上に置く、方位モードと手動モードの切り替えの大きさ。 */
val PANORAMA_BUTTON_SIZE = 44.dp

/** その切り替えの、画面の上端からの位置(方位目盛りのすぐ下)。眺望の山名の札も、ここを避けて並べる。 */
val PANORAMA_BUTTON_TOP = (DialGeometry.HEADER_HEIGHT_DP + DialGeometry.TAPE_HEIGHT_DP).dp + 8.dp
private val PANORAMA_ICON_SIZE = 22.dp

/** モード切替のアイコン。手動なら照準マーク、そうでなければ青い矢印。 */
@Composable
private fun ModeIcon(manual: Boolean, enabled: Boolean) {
    Canvas(Modifier.size(28.dp)) {
        val color = if (!enabled) Color.LightGray else MODE_BUTTON_ICON_COLOR
        val u = size.width / 28f
        if (manual) {
            drawCircle(color, radius = 8 * u, style = Stroke(2 * u))
            for (direction in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) {
                drawLine(color, center + direction * (8 * u), center + direction * (13 * u), strokeWidth = 2 * u)
            }
        } else {
            val arrow = Path().apply {
                moveTo(14 * u, 2 * u)
                lineTo(24 * u, 25 * u)
                lineTo(14 * u, 20 * u)
                lineTo(4 * u, 25 * u)
                close()
            }
            drawPath(arrow, color)
        }
    }
}

/**
 * 眺望(3D)の右下のボタン。方位盤のモード切替と同じ位置に置き、そのときにできることを 1 つだけ出す。
 * - 作っているあいだ([progress]、0〜1): 進み具合を輪で出し、輪の中に停止の印を描く。押すと作るのをやめる。
 * - 検索した山から見ているとき([searching]): 照準マーク。押すと現在地へ戻る(山は動かないので、作り直す必要が無い)。
 * - 現在地から見ているとき: 丸い矢印。押すと今の現在地から作り直す。
 *
 * 押したときの動きは呼び出し側が決める。
 */
@Composable
fun PanoramaActionButton(progress: Float?, searching: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(
        when {
            progress != null -> R.string.panorama_cancel
            searching -> R.string.panorama_leave_viewpoint
            else -> R.string.panorama_refresh
        },
    )
    RoundMapButton(
        onClick = onClick,
        enabled = enabled,
        iconColor = MODE_BUTTON_ICON_COLOR,
        modifier = modifier.semantics { contentDescription = description },
    ) {
        if (progress != null) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(28.dp),
                    color = MODE_BUTTON_ICON_COLOR,
                    strokeWidth = 3.dp,
                    // 進みの少ないうちも輪の形が見えるよう、下地を描く。
                    trackColor = MODE_BUTTON_ICON_COLOR.copy(alpha = 0.25f),
                )
                Box(Modifier.size(10.dp).background(MODE_BUTTON_ICON_COLOR, RoundedCornerShape(2.dp)))
            }
        } else if (searching) {
            ModeIcon(manual = true, enabled = enabled)
        } else {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = null,
                tint = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * 方位盤(2D)と眺望(3D)を切り替えるボタン。方位盤の下部中央(双眼鏡の下)に置く。「2D」「3D」を並べ、今の表示を青地に白い字で示し、
 * どこを押しても切り替わる。地形をダウンロードしているあいだは、「3D」の代わりに進み具合([progress]、0〜1)を輪で出す。
 */
@Composable
fun ViewModeToggle(panorama: Boolean, progress: Float?, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val state = stringResource(if (panorama) R.string.view_mode_3d else R.string.view_mode_2d)
    val action = stringResource(if (panorama) R.string.view_mode_to_dial else R.string.view_mode_to_panorama)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(50),
        color = Color.White,
        shadowElevation = 6.dp,
        modifier = modifier.semantics {
            stateDescription = state
            contentDescription = action
        },
    ) {
        Row(Modifier.padding(3.dp)) {
            ViewModeSegment(stringResource(R.string.view_mode_2d), selected = !panorama, enabled = enabled)
            if (progress != null) {
                Box(Modifier.size(width = 40.dp, height = 30.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(18.dp),
                        color = MODE_BUTTON_ICON_COLOR,
                        strokeWidth = 2.dp,
                        trackColor = MODE_BUTTON_ICON_COLOR.copy(alpha = 0.25f),
                    )
                }
            } else {
                ViewModeSegment(stringResource(R.string.view_mode_3d), selected = panorama, enabled = enabled)
            }
        }
    }
}

/** 2D/3D の切り替えの片方。選んでいる方は青地に白い字にする。 */
@Composable
private fun ViewModeSegment(text: String, selected: Boolean, enabled: Boolean) {
    val accent = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray
    Box(
        Modifier
            .size(width = 40.dp, height = 30.dp)
            .then(if (selected) Modifier.background(accent, RoundedCornerShape(50)) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (selected) Color.White else MAP_BUTTON_ICON_COLOR,
        )
    }
}
