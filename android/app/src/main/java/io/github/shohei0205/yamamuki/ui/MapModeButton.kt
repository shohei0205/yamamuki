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
import androidx.compose.ui.geometry.Offset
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

/**
 * 方位盤の下の角に置く丸いボタン。白地に影を付け、地図の上でも見分けやすくする。屋外で押しやすいよう 56dp にする
 * (眺望の下部中央の小さなボタンは [size] で小さくする)。アイコンはボタンごとに色を変える([iconColor])。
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

/** 事前ダウンロードのボタンのアイコンの色(橙)。 */
val DOWNLOAD_BUTTON_ICON_COLOR = Color(0xFFFB8C00)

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
 * 下部中央の 2D/3D の切り替えの左に、小さな丸いボタンで置く。右下の、どこから見ているかを示す矢印と照準マークと見分けられる
 * よう、方位盤のモード切替とは違うアイコンにする。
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

/**
 * 眺望(3D)の右下に出す、どこから見ているかを示すボタン。方位盤のモード切替と同じ位置で、アイコンも同じ考え方にする。
 * 検索した山から見ているとき([searching])は照準マークで、押すと現在地へ戻る。現在地から見ているときは青い矢印を
 * 押せない灰色で出す(戻る先が無いため)。
 */
@Composable
fun PanoramaLeaveButton(searching: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val state = stringResource(if (searching) R.string.map_mode_search else R.string.panorama_viewpoint_current)
    val action = stringResource(R.string.panorama_leave_viewpoint)
    RoundMapButton(
        onClick = onClick,
        enabled = searching,
        modifier = modifier.semantics {
            stateDescription = state
            contentDescription = action
        },
    ) {
        ModeIcon(manual = searching, enabled = searching)
    }
}

/** 眺望の下部中央の、2D/3D の切り替えの左右に置く小さな丸いボタンの大きさ。 */
val PANORAMA_BUTTON_SIZE = 44.dp
private val PANORAMA_ICON_SIZE = 22.dp

/** モード切替のアイコン。手動なら照準マーク、そうでなければ青い矢印。 */
@Composable
private fun ModeIcon(manual: Boolean, enabled: Boolean, iconSize: Dp = 28.dp) {
    Canvas(Modifier.size(iconSize)) {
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
 * 眺望を今の視点から作り直すボタン。下部中央の 2D/3D の切り替えの右に、小さな丸いボタンで置く。作っているあいだは進み具合([progress]、0〜1)を
 * 輪で出し、輪の中に停止の印を描く。そのあいだに押すと作るのをやめる(押したときの動きは呼び出し側が決める)。
 */
@Composable
fun PanoramaRefreshButton(progress: Float?, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(if (progress != null) R.string.panorama_cancel else R.string.panorama_refresh)
    RoundMapButton(
        onClick = onClick,
        enabled = enabled,
        iconColor = MODE_BUTTON_ICON_COLOR,
        modifier = modifier.semantics { contentDescription = description },
        size = PANORAMA_BUTTON_SIZE,
    ) {
        if (progress != null) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(PANORAMA_ICON_SIZE),
                    color = MODE_BUTTON_ICON_COLOR,
                    strokeWidth = 3.dp,
                    // 進みの少ないうちも輪の形が見えるよう、下地を描く。
                    trackColor = MODE_BUTTON_ICON_COLOR.copy(alpha = 0.25f),
                )
                Box(Modifier.size(8.dp).background(MODE_BUTTON_ICON_COLOR, RoundedCornerShape(2.dp)))
            }
        } else {
            Icon(
                Icons.Filled.Refresh,
                contentDescription = null,
                tint = if (enabled) MODE_BUTTON_ICON_COLOR else Color.LightGray,
                modifier = Modifier.size(PANORAMA_ICON_SIZE),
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
