// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.shohei0205.yamamuki.Features
import io.github.shohei0205.yamamuki.R
import io.github.shohei0205.yamamuki.core.OnlineSurface
import io.github.shohei0205.yamamuki.core.SurfaceDataset
import io.github.shohei0205.yamamuki.core.SurfaceSetSummary
import io.github.shohei0205.yamamuki.core.SurfaceType
import io.github.shohei0205.yamamuki.core.TerrainPanorama
import io.github.shohei0205.yamamuki.core.byteSizeText
import io.github.shohei0205.yamamuki.settings.Settings

/** 地表データの種類の名前。アプリが名前を知らない種類(カタログに足した新しい種類)は、カタログのキーを出す。 */
@Composable
fun SurfaceDataset.labelText(): String = when (this) {
    SurfaceDataset.ESA_WORLDCOVER_Z9 -> stringResource(R.string.surface_dataset_esa_worldcover_z9)
    SurfaceDataset.ESA_WORLDCOVER_Z10 -> stringResource(R.string.surface_dataset_esa_worldcover_z10)
    SurfaceDataset.ESA_WORLDCOVER_Z11 -> stringResource(R.string.surface_dataset_esa_worldcover_z11)
    SurfaceDataset.ESA_WORLDCOVER_Z12 -> stringResource(R.string.surface_dataset_esa_worldcover_z12)
    SurfaceDataset.GSI_TERRAIN_Z9 -> stringResource(R.string.surface_dataset_gsi_terrain_z9)
    SurfaceDataset.GSI_TERRAIN_Z10 -> stringResource(R.string.surface_dataset_gsi_terrain_z10)
    SurfaceDataset.GSI_TERRAIN_Z11 -> stringResource(R.string.surface_dataset_gsi_terrain_z11)
    SurfaceDataset.GSI_TERRAIN_Z12 -> stringResource(R.string.surface_dataset_gsi_terrain_z12)
    SurfaceDataset.GSI_TERRAIN_Z13 -> stringResource(R.string.surface_dataset_gsi_terrain_z13)
    else -> id
}

/** 地表データのタイプの名前。 */
@get:StringRes
val SurfaceType.label: Int
    get() = when (this) {
        SurfaceType.LOW -> R.string.surface_type_low
        SurfaceType.STANDARD -> R.string.surface_type_standard
    }

/** 通信して取る地図の種類の名前。 */
@get:StringRes
val OnlineSurface.label: Int
    get() = when (this) {
        OnlineSurface.GSI_PALE -> R.string.online_surface_gsi_pale
        OnlineSurface.GSI_STD -> R.string.online_surface_gsi_std
        OnlineSurface.GSI_HILLSHADE -> R.string.online_surface_gsi_hillshade
        OnlineSurface.GSI_RELIEF -> R.string.online_surface_gsi_relief
        OnlineSurface.GSI_PHOTO -> R.string.online_surface_gsi_photo
    }

/** 地表データの選択画面の、オフラインデータで選んでいるもの。オンラインデータは別に選ぶ([Settings.onlineSurface])。 */
sealed interface SurfaceChoice {
    /** 使用しない。 */
    data object None : SurfaceChoice

    /** オフラインデータ(yamamuki-data の地表データ)のタイプ。 */
    data class Type(val type: SurfaceType) : SurfaceChoice

    /** オフラインデータの種類を直接選んだもの(開発用のアプリだけ)。 */
    data class Offline(val dataset: SurfaceDataset) : SurfaceChoice

    companion object {
        /** 設定から、選んでいるものを決める。取得していない地表データは「使用しない」とする(方位盤にも描かない)。 */
        fun of(settings: Settings, state: SurfaceUiState): SurfaceChoice {
            if (!settings.showSurface) return None
            settings.surfaceType?.let { t ->
                return if (state.types.firstOrNull { it.type == t }?.installed != null) Type(t) else None
            }
            return if (state.installed(settings.surfaceDataset)) Offline(settings.surfaceDataset) else None
        }
    }
}

/**
 * 地表データの選択画面([SurfaceDataScreen])の中身。方位盤の背景と眺望に描くものを、オフラインデータ
 * (yamamuki-data の地表データ)とオンラインデータ(地理院タイル)で別々に選ぶ。どちらも「使用しない」を選べる。
 * 両方を選んでいるときは、オンラインデータを優先する。
 * オフラインデータはタイプ(「低精細」「標準」)を並べ、選ぶとそのタイプを表示する(取得していなければダウンロードするかを
 * 聞く)。取得済みのタイプは更新と削除ができ、陰影を重ねるかと、3D の眺望を GPU で描くかもここで切り替える。開発用のアプリは、取得済みの種類と
 * カタログで取得できる種類も並べ、種類を直接選べる。
 * オンラインデータはダウンロードせず、選ぶとすぐ表示する。
 * 眺望の設定と説明は、眺望に使う地形があるときだけ出す([SurfaceUiState.panoramaOffered])。
 */
@Composable
fun SurfaceDataSection(
    state: SurfaceUiState,
    settings: Settings,
    onChooseNone: () -> Unit,
    onChooseType: (SurfaceType) -> Unit,
    onUpdateType: (SurfaceType) -> Unit,
    onDeleteType: (SurfaceType) -> Unit,
    onChoose: (SurfaceDataset) -> Unit,
    onChooseOnline: (OnlineSurface?) -> Unit,
    onHillshadeChange: (Boolean) -> Unit,
    onHardwareAccelerationChange: (Boolean) -> Unit,
    onPanoramaDistanceChange: (Int) -> Unit,
    onOnlineSurfaceWifiOnlyChange: (Boolean) -> Unit,
    onUpdate: (SurfaceDataset) -> Unit,
    onDelete: (SurfaceDataset) -> Unit,
    onCancelCheck: () -> Unit,
    onCancelDownload: () -> Unit,
    onAnswerOffer: (Boolean) -> Unit,
    onDismissError: () -> Unit,
) {
    var deleting by remember { mutableStateOf<SurfaceDataset?>(null) }
    var deletingType by remember { mutableStateOf<SurfaceType?>(null) }
    // 開発用のアプリの「個別のデータ」を開いている。この画面を開いているあいだだけ覚える(画面を回しても残す)。
    var datasetsExpanded by rememberSaveable { mutableStateOf(false) }
    val choice = SurfaceChoice.of(settings, state)
    val enabled = !state.busy
    // 取得済みか、カタログで取得できるタイプだけを並べる。
    val types = state.types.filter { it.installed != null || it.available != null }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(if (state.panoramaOffered) R.string.surface_data_section_description else R.string.surface_data_section_description_2d),
            style = MaterialTheme.typography.bodySmall,
        )

        // 開発用のビルドは試用版の地表データも選べるので、山データの試験版と同じ印を見出しに付ける。
        SectionHeading(
            stringResource(R.string.surface_offline_section_title),
            stringResource(if (state.panoramaOffered) R.string.surface_offline_section_description else R.string.surface_offline_section_description_2d),
            badge = if (Features.SURFACE_EXPERIMENTAL_BADGE) stringResource(R.string.peak_data_list_experimental) else null,
        )
        HorizontalDivider()
        ChoiceRow(stringResource(R.string.surface_none), selected = choice == SurfaceChoice.None, enabled = enabled, onClick = onChooseNone)
        if (state.checking) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(R.string.surface_data_checking),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCancelCheck) { Text(stringResource(R.string.surface_data_cancel)) }
            }
        } else if (types.isEmpty() && state.entries.isEmpty()) {
            val message = if (state.checkIncomplete) R.string.surface_data_unchecked else R.string.surface_data_none
            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
        }
        types.forEach { entry ->
            HorizontalDivider()
            SurfaceDataRow(
                label = stringResource(entry.type.label),
                installed = entry.installedSummary,
                available = entry.available,
                experimental = entry.experimental,
                updateFound = entry.updateFound,
                selected = choice == SurfaceChoice.Type(entry.type),
                enabled = enabled,
                dataEnabled = !state.dataLocked,
                progress = state.progress.takeIf { state.updatingType == entry.type },
                onChoose = { onChooseType(entry.type) },
                onUpdate = { onUpdateType(entry.type) },
                onDelete = { deletingType = entry.type },
                onCancel = onCancelDownload,
            )
        }
        // 個別のデータは、使っているときかダウンロードしているときだけ開いて出し、それ以外は見出しだけにする(見出しで開け閉めできる)。
        val datasetInUse = choice is SurfaceChoice.Offline || (state.updating != null && state.updatingType == null)
        val datasetsShown = datasetsExpanded || datasetInUse
        // 使っているあいだは開いたことにしておき、タイプを選んだり削除したりして使うのをやめても、一覧が急に閉じないようにする。
        LaunchedEffect(datasetInUse) {
            if (datasetInUse) datasetsExpanded = true
        }
        if (Features.SURFACE_DATASET_LIST && state.entries.isNotEmpty()) {
            CollapsibleHeading(
                title = stringResource(R.string.surface_datasets_section_title),
                description = stringResource(R.string.surface_datasets_section_description),
                expanded = datasetsShown,
                // 使っているあいだは閉じられないようにする(使っている行が隠れないように)。
                enabled = !datasetInUse,
                onToggle = { datasetsExpanded = !datasetsExpanded },
            )
        }
        if (datasetsShown) state.entries.forEach { entry ->
            HorizontalDivider()
            SurfaceDataRow(
                label = entry.dataset.labelText(),
                installed = entry.installed?.let { SurfaceSetSummary(it.sizeBytes, it.releaseDate, it.experimental) },
                available = entry.available?.let { SurfaceSetSummary(it.sizeBytes, it.releaseDate, it.experimental) },
                experimental = entry.experimental,
                updateFound = entry.updateFound,
                selected = choice == SurfaceChoice.Offline(entry.dataset),
                enabled = enabled,
                dataEnabled = !state.dataLocked,
                progress = state.progress.takeIf { state.updating == entry.dataset && state.updatingType == null },
                onChoose = { onChoose(entry.dataset) },
                onUpdate = { onUpdate(entry.dataset) },
                onDelete = { deleting = entry.dataset },
                onCancel = onCancelDownload,
            )
        }
        HorizontalDivider()
        SwitchRow(
            title = stringResource(R.string.settings_show_hillshade),
            description = stringResource(R.string.settings_show_hillshade_description),
            checked = settings.showHillshade,
            onChange = onHillshadeChange,
        )
        if (state.panoramaOffered) {
            HorizontalDivider()
            SwitchRow(
                title = stringResource(R.string.settings_hardware_acceleration),
                description = stringResource(R.string.settings_hardware_acceleration_description),
                checked = settings.hardwareAcceleration,
                onChange = onHardwareAccelerationChange,
            )
            HorizontalDivider()
            Choice(
                title = stringResource(R.string.settings_panorama_distance),
                description = stringResource(R.string.settings_panorama_distance_description),
                options = TerrainPanorama.DISTANCE_CHOICES_KM,
                selected = settings.panoramaDistanceKm,
                label = { stringResource(R.string.settings_panorama_distance_km, it) },
                onSelect = onPanoramaDistanceChange,
            )
        }

        SectionHeading(
            stringResource(R.string.online_surface_section_title),
            stringResource(if (state.panoramaOffered) R.string.online_surface_section_description else R.string.online_surface_section_description_2d),
        )
        HorizontalDivider()
        ChoiceRow(stringResource(R.string.surface_none), selected = settings.onlineSurface == null, enabled = enabled) { onChooseOnline(null) }
        OnlineSurface.entries.forEach { surface ->
            HorizontalDivider()
            ChoiceRow(stringResource(surface.label), selected = settings.onlineSurface == surface, enabled = enabled) { onChooseOnline(surface) }
        }
        HorizontalDivider()
        SwitchRow(
            title = stringResource(R.string.online_surface_wifi_only),
            description = stringResource(R.string.online_surface_wifi_only_description),
            checked = settings.onlineSurfaceWifiOnly,
            onChange = onOnlineSurfaceWifiOnlyChange,
        )
    }

    state.offer?.let { offer -> SurfaceOfferDialog(offer, onAnswerOffer) }
    state.errorMessage?.let { message -> SurfaceErrorDialog(message, onDismissError) }

    deleting?.let { d ->
        DeleteDialog(d.labelText(), onDismiss = { deleting = null }) { onDelete(d) }
    }
    deletingType?.let { t ->
        DeleteDialog(stringResource(t.label), onDismiss = { deletingType = null }) { onDeleteType(t) }
    }
}

/** 地表データの大きさ(タイプなら地表と地形の合計)を見せて、ダウンロードするかを聞く。方位盤の 2D/3D の切り替えからも使う。 */
@Composable
internal fun SurfaceOfferDialog(offer: SurfaceOffer, onAnswer: (Boolean) -> Unit) {
    val summary = offer.summary
    val size = byteSizeText(summary.sizeBytes)
    val detail = summary.releaseDate?.let { stringResource(R.string.peak_data_offer_detail, it, size) }
        ?: stringResource(R.string.peak_data_offer_size, size)
    val label = offer.type?.let { stringResource(it.label) } ?: offer.parts.first().dataset.labelText()
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.surface_data_offer_title)) },
        text = { Text(stringResource(R.string.surface_data_offer_message, label, detail)) },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.peak_data_offer_download)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.peak_data_offer_later)) } },
    )
}

/** 地表データの取得・確認に失敗したことを知らせる。 */
@Composable
internal fun SurfaceErrorDialog(message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.surface_data_error_title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
    )
}

/** [label] の地表データを削除するかを聞く。 */
@Composable
private fun DeleteDialog(label: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.surface_data_delete_title, label)) },
        text = { Text(stringResource(R.string.surface_data_delete_message)) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onDelete()
            }) { Text(stringResource(R.string.peak_data_list_delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/** タイプ・種類ごとの行。名前と印(試験版・選択中・更新あり)、リリース日と大きさ(タイプなら、地表と地形の新しい方の日付と大きさの合計)、ダウンロード中は進み具合を出す。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SurfaceDataRow(
    label: String,
    installed: SurfaceSetSummary?,
    available: SurfaceSetSummary?,
    experimental: Boolean,
    updateFound: Boolean,
    selected: Boolean,
    enabled: Boolean,
    dataEnabled: Boolean,
    progress: Float?,
    onChoose: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    val inUse = selected && installed != null
    // 取得済みなら選ぶと表示を切り替えるだけ、まだならダウンロードするので、データを変えられないあいだは選べないようにする。
    val choosable = enabled && (installed != null || dataEnabled)
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = inUse, enabled = choosable, role = Role.RadioButton, onClick = onChoose)
            .alpha(if (choosable || progress != null) 1f else DISABLED_ALPHA)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = inUse, onClick = null, enabled = choosable)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                val badges = listOfNotNull(
                    R.string.peak_data_list_experimental.takeIf { experimental },
                    R.string.surface_selected.takeIf { inUse },
                    R.string.peak_data_list_update_found.takeIf { updateFound },
                )
                if (badges.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        badges.forEach { Badge(stringResource(it)) }
                    }
                }
            }
            val summary = (installed ?: available)?.let {
                val size = byteSizeText(it.sizeBytes)
                it.releaseDate?.let { date -> stringResource(R.string.surface_data_summary, date, size) }
                    ?: stringResource(R.string.peak_data_offer_size, size)
            }.orEmpty()
            Text(summary, style = MaterialTheme.typography.bodyMedium)
            if (progress != null) {
                Text(stringResource(R.string.surface_data_fetching, (progress * 100).toInt()), style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (progress != null) {
            // ダウンロード中は、中止のボタンだけを出す。
            TextButton(onClick = onCancel) { Text(stringResource(R.string.surface_data_cancel)) }
        } else if (installed != null) {
            Column(horizontalAlignment = Alignment.End) {
                if (updateFound) TextButton(onClick = onUpdate, enabled = dataEnabled) { Text(stringResource(R.string.surface_data_update)) }
                TextButton(onClick = onDelete, enabled = dataEnabled) { Text(stringResource(R.string.peak_data_list_delete)) }
            }
        }
    }
}

/** 押せない行の不透明度。Material の無効な部品と同じ値。 */
private const val DISABLED_ALPHA = 0.38f

/** 節の見出しと説明。[badge] があれば、見出しの右に印を付ける。 */
@Composable
private fun SectionHeading(title: String, description: String, badge: String? = null) {
    Row(
        Modifier.padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (badge != null) Badge(badge)
    }
    Text(description, style = MaterialTheme.typography.bodySmall)
}

/**
 * 開け閉めできる節の見出し。タップすると [onToggle] を呼ぶ。[enabled] が false なら開いたままにし、矢印を出さない。
 */
@Composable
private fun CollapsibleHeading(title: String, description: String, expanded: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val action = stringResource(if (expanded) R.string.surface_datasets_collapse else R.string.surface_datasets_expand)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClickLabel = action, role = Role.Button, onClick = onToggle),
        // ほかの節の見出しと同じく、見出しと説明のあいだを 8dp あける。
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (enabled) {
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Text(description, style = MaterialTheme.typography.bodySmall)
    }
}

/** 名前だけの選択肢の行。選んでいれば「選択中」の印を付ける。 */
@Composable
private fun ChoiceRow(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (selected) Badge(stringResource(R.string.surface_selected))
    }
}
