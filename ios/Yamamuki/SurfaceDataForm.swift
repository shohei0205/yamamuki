// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import SwiftUI
import YamamukiCore

extension SurfaceDataset {
    /// 地表データの種類の名前。アプリが名前を知らない種類(カタログに足した新しい種類)は、カタログのキーを出す。
    var label: String {
        switch self {
        case .esaWorldcoverZ9: return Strings.text("surface_dataset_esa_worldcover_z9")
        case .esaWorldcoverZ10: return Strings.text("surface_dataset_esa_worldcover_z10")
        case .esaWorldcoverZ11: return Strings.text("surface_dataset_esa_worldcover_z11")
        case .esaWorldcoverZ12: return Strings.text("surface_dataset_esa_worldcover_z12")
        case .gsiTerrainZ9: return Strings.text("surface_dataset_gsi_terrain_z9")
        case .gsiTerrainZ10: return Strings.text("surface_dataset_gsi_terrain_z10")
        case .gsiTerrainZ11: return Strings.text("surface_dataset_gsi_terrain_z11")
        case .gsiTerrainZ12: return Strings.text("surface_dataset_gsi_terrain_z12")
        case .gsiTerrainZ13: return Strings.text("surface_dataset_gsi_terrain_z13")
        default: return id
        }
    }
}

extension SurfaceType {
    /// 地表データのタイプの名前。
    var label: String {
        switch self {
        case .low: return Strings.text("surface_type_low")
        case .standard: return Strings.text("surface_type_standard")
        }
    }
}

extension OnlineSurface {
    /// 通信して取る地図の種類の名前。
    var label: String {
        switch self {
        case .gsiPale: return Strings.text("online_surface_gsi_pale")
        case .gsiStd: return Strings.text("online_surface_gsi_std")
        case .gsiHillshade: return Strings.text("online_surface_gsi_hillshade")
        case .gsiRelief: return Strings.text("online_surface_gsi_relief")
        case .gsiPhoto: return Strings.text("online_surface_gsi_photo")
        }
    }
}

/// 地表データの選択画面の、使うオフラインデータ。表示する地表は別に選ぶ(`SurfaceSelection.display`)。
enum SurfaceChoice: Equatable {
    /// 使えるオフラインデータが無い。
    case none
    /// オフラインデータ(yamamuki-data の地表データ)のタイプ。
    case type(SurfaceType)
    /// オフラインデータの種類を直接選んだもの(開発用のアプリだけ)。
    case offline(SurfaceDataset)

    /// 設定から、使うデータを決める。取得していない地表データは使えない。
    @MainActor
    static func of(_ settings: Settings, surface: SurfaceDataModel) -> SurfaceChoice {
        if let type = settings.surfaceType {
            return surface.types.first { $0.type == type }?.installed != nil ? .type(type) : .none
        }
        return settings.showSurface && surface.installed(settings.surfaceDataset) ? .offline(settings.surfaceDataset) : .none
    }
}

/// 地表データの選択画面(`SurfaceDataView`)の一覧。方位盤の背景と眺望に描くものを、「表示する地表」で 1 つ選ぶ
/// (「表示しない」・森林と水域・地理院タイルの地図)。地図はダウンロードせず、選ぶとすぐ表示する。
/// 「オフラインデータ」では、森林と水域・眺望・地図を読み込めないときの表示に使うデータを、タイプ(「低精細」「標準」)で選び、
/// ダウンロード・更新・削除する。開発用のアプリは、取得済みの種類とカタログで取得できる種類も並べ、種類を直接選べる。
/// 「表示の設定」には、眺望の時間帯をいちばん上にして、陰影と眺望の設定を置く。
/// 眺望の設定と説明は、眺望に使う地形があるときだけ出す(`SurfaceDataModel.panoramaOffered`)。
struct SurfaceDataForm: View {
    @ObservedObject var surface: SurfaceDataModel
    let settings: Settings
    @State private var deleting: SurfaceDataset?
    @State private var deletingType: SurfaceType?
    /// 開発用のアプリの「個別のデータ」を開いている。この画面を開いているあいだだけ覚える。
    @State private var datasetsExpanded = false

    private var accelerationDescription: String? {
        switch (Features.surfaceGpu, surface.panoramaOffered) {
        case (true, true): return Strings.text("settings_hardware_acceleration_map_description")
        case (true, false): return Strings.text("settings_hardware_acceleration_map_only_description")
        case (false, true): return Strings.text("settings_hardware_acceleration_description")
        case (false, false): return nil
        }
    }

    /// 使うオフラインデータ。
    private var choice: SurfaceChoice { SurfaceChoice.of(settings, surface: surface) }

    /// 表示する地表。
    private var display: SurfaceDisplay { settings.surfaceSelection.display(surface.installedSurfaces) }

    /// 個別のデータのどれかを使っているか、ダウンロードしている。そのあいだは「個別のデータ」を閉じられないようにする。
    private var datasetInUse: Bool {
        if case .offline = choice { return true }
        return surface.updating != nil && surface.updatingType == nil
    }

    /// 取得済みか、カタログで取得できるタイプだけを並べる。
    private var types: [SurfaceTypeEntry] { surface.types.filter { $0.installed != nil || $0.available != nil } }

    var body: some View {
        // 確認や知らせは、節ではなく一覧全体に付ける。一覧は画面に入った節しか作らないので、節に付けると、その節が画面の外に
        // あるあいだは出せない。
        Form {
            Section {
            } header: {
                // 説明は見出しの太い字にせず、フッターと同じ小さな字で出す。
                Text(Strings.text(surface.panoramaOffered ? "surface_data_section_description" : "surface_data_section_description_2d"))
                    .font(.footnote)
                    .fontWeight(.regular)
                    .textCase(nil)
            }
            Section {
                ChoiceRow(label: Strings.text("surface_none"), selected: display == .none, enabled: surface.updating == nil) {
                    surface.chooseNone()
                }
                ChoiceRow(
                    label: Strings.text("surface_forest_water"),
                    description: Strings.text(surface.forestWaterReady ? "surface_forest_water_description" : "surface_forest_water_download"),
                    selected: display == .forestWater,
                    enabled: surface.forestWaterChoosable
                ) {
                    surface.chooseForestWater()
                }
                ForEach(OnlineSurface.allCases, id: \.self) { online in
                    ChoiceRow(label: online.label, selected: display == .online(online), enabled: surface.updating == nil) {
                        surface.chooseOnline(online)
                    }
                }
                Toggle(isOn: Binding(get: { settings.onlineSurfaceWifiOnly }, set: { surface.setOnlineSurfaceWifiOnly($0) })) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(Strings.text("online_surface_wifi_only"))
                        Text(Strings.text("online_surface_wifi_only_description")).font(.footnote).foregroundStyle(.secondary)
                    }
                }
            } header: {
                Text(Strings.text("surface_display_section_title"))
            } footer: {
                Text(Strings.text("online_surface_section_description"))
            }
            Section {
                ForEach(types, id: \.type) { entry in
                    SurfaceDataRow(
                        label: entry.type.label,
                        installed: entry.installedSummary,
                        available: entry.available,
                        experimental: entry.experimental,
                        updateFound: entry.updateFound,
                        selected: choice == .type(entry.type),
                        enabled: surface.updating == nil,
                        dataEnabled: !surface.dataLocked,
                        progress: surface.updating != nil && surface.updatingType == entry.type ? surface.progress : nil,
                        onChoose: { surface.chooseType(entry.type) },
                        onUpdate: { surface.offerTypeDownload(entry.type) },
                        onDelete: { deletingType = entry.type },
                        onCancel: { surface.cancelDownload() }
                    )
                }
                if surface.checking {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text(Strings.text("surface_data_checking")).foregroundStyle(.secondary)
                        Spacer()
                        Button(Strings.text("surface_data_cancel")) { surface.cancelCheck() }.buttonStyle(.borderless)
                    }
                } else if types.isEmpty && surface.entries.isEmpty {
                    Text(Strings.text(surface.checkIncomplete ? "surface_data_unchecked" : "surface_data_none")).foregroundStyle(.secondary)
                }
            } header: {
                // 開発用のビルドは試用版の地表データも選べるので、山データの試験版と同じ印を見出しに付ける。
                HStack(spacing: 8) {
                    Text(Strings.text("surface_offline_section_title"))
                    if Features.surfaceExperimentalBadge {
                        SurfaceBadge(text: Strings.text("peak_data_list_experimental")).textCase(nil)
                    }
                }
            } footer: {
                Text(Strings.text(surface.panoramaOffered ? "surface_offline_section_description" : "surface_offline_section_description_2d"))
            }
            if Features.surfaceDatasetList && !surface.entries.isEmpty {
                // 個別のデータは、使っているときかダウンロードしているときだけ開いて出し、それ以外は見出しだけにする(見出しで開け閉めできる)。
                Section {
                    if datasetsExpanded || datasetInUse {
                        ForEach(surface.entries, id: \.dataset) { entry in
                            SurfaceDataRow(
                                label: entry.dataset.label,
                                installed: SurfaceSetSummary(installed: [entry.installed].compactMap { $0 }),
                                available: entry.available.map {
                                    SurfaceSetSummary(sizeBytes: $0.sizeBytes, releaseDate: $0.releaseDate, experimental: $0.experimental)
                                },
                                experimental: entry.experimental,
                                updateFound: entry.updateFound,
                                selected: choice == .offline(entry.dataset),
                                enabled: surface.updating == nil,
                                dataEnabled: !surface.dataLocked,
                                progress: surface.updating == entry.dataset && surface.updatingType == nil ? surface.progress : nil,
                                onChoose: { surface.choose(entry.dataset) },
                                onUpdate: { surface.offerDownload(entry.dataset) },
                                onDelete: { deleting = entry.dataset },
                                onCancel: { surface.cancelDownload() }
                            )
                        }
                    }
                } header: {
                    // 使っているあいだは閉じられないので、ボタンにせず見出しの文字だけを出す(ボタンを押せなくすると色が薄くなるため)。
                    if datasetInUse {
                        Text(Strings.text("surface_datasets_section_title"))
                    } else {
                        Button {
                            datasetsExpanded.toggle()
                        } label: {
                            HStack {
                                Text(Strings.text("surface_datasets_section_title"))
                                Spacer()
                                Image(systemName: datasetsExpanded ? "chevron.up" : "chevron.down")
                            }
                            // 見出しの右側の空いたところを押しても開け閉めできるようにする。
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityHint(Strings.text(datasetsExpanded ? "surface_datasets_collapse" : "surface_datasets_expand"))
                    }
                } footer: {
                    Text(Strings.text("surface_datasets_section_description"))
                }
            }
            Section {
                if surface.panoramaOffered {
                    Choice(
                        title: Strings.text("settings_panorama_time"),
                        options: PanoramaTime.allCases,
                        selected: settings.panoramaTime,
                        label: { $0.label },
                        description: Strings.text("settings_panorama_time_description")
                    ) { surface.setPanoramaTime($0) }
                }
                Toggle(isOn: Binding(get: { settings.showHillshade }, set: { surface.setHillshade($0) })) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(Strings.text("settings_show_hillshade"))
                        Text(Strings.text("settings_show_hillshade_description")).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                if let description = accelerationDescription {
                    Toggle(isOn: Binding(get: { settings.hardwareAcceleration }, set: { surface.setHardwareAcceleration($0) })) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(Strings.text("settings_hardware_acceleration"))
                            Text(description).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
                if surface.panoramaOffered {
                    Choice(
                        title: Strings.text("settings_panorama_distance"),
                        options: TerrainPanorama.distanceChoicesKm,
                        selected: settings.panoramaDistanceKm,
                        label: { Strings.format("settings_panorama_distance_km", $0) },
                        description: Strings.text("settings_panorama_distance_description")
                    ) { surface.setPanoramaDistance($0) }
                }
            } header: {
                Text(Strings.text("surface_settings_section_title"))
            }
        }
        .onAppear {
            surface.open()
            if datasetInUse { datasetsExpanded = true }
        }
        // 使っているあいだは開いたことにしておき、タイプを選んだり削除したりして使うのをやめても、一覧が急に閉じないようにする。
        .onChange(of: datasetInUse) { inUse in
            if inUse { datasetsExpanded = true }
        }
        .alert(
            Strings.text("surface_data_offer_title"),
            isPresented: Binding(get: { surface.offer != nil }, set: { if !$0 { surface.answerOffer(download: false) } }),
            presenting: surface.offer
        ) { _ in
            Button(Strings.text("peak_data_offer_download")) { surface.answerOffer(download: true) }
            Button(Strings.text("peak_data_offer_later"), role: .cancel) { surface.answerOffer(download: false) }
        } message: { offer in
            Text(surfaceOfferMessage(offer))
        }
        .alert(
            Strings.text("surface_data_error_title"),
            isPresented: Binding(get: { surface.errorMessage != nil }, set: { if !$0 { surface.errorMessage = nil } })
        ) {
            Button(Strings.text("common_close"), role: .cancel) {}
        } message: {
            Text(surface.errorMessage ?? "")
        }
        .alert(
            deleting.map { Strings.format("surface_data_delete_title", $0.label) } ?? "",
            isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
            presenting: deleting
        ) { d in
            Button(Strings.text("peak_data_list_delete"), role: .destructive) { surface.delete(d) }
            Button(Strings.text("common_cancel"), role: .cancel) {}
        } message: { _ in
            Text(Strings.text("surface_data_delete_message"))
        }
        .alert(
            deletingType.map { Strings.format("surface_data_delete_title", $0.label) } ?? "",
            isPresented: Binding(get: { deletingType != nil }, set: { if !$0 { deletingType = nil } }),
            presenting: deletingType
        ) { t in
            Button(Strings.text("peak_data_list_delete"), role: .destructive) { surface.deleteType(t) }
            Button(Strings.text("common_cancel"), role: .cancel) {}
        } message: { _ in
            Text(Strings.text("surface_data_delete_message"))
        }
    }
}

/// 地表データをダウンロードするかを聞く文。タイプなら、地表と地形の大きさの合計と、新しい方のリリース日を出す。
/// データを作った日が版の文字列から読めなければ、大きさだけを出す。方位盤の 2D/3D の切り替えからも使う。
func surfaceOfferMessage(_ offer: SurfaceOffer) -> String {
    let label = offer.type?.label ?? offer.parts.first?.dataset.label ?? ""
    let detail = SurfaceSetSummary(downloads: offer.parts).map { summary in
        let size = byteSizeText(Int64(summary.sizeBytes))
        return summary.releaseDate.map { Strings.format("peak_data_offer_detail", $0, size) } ?? Strings.format("peak_data_offer_size", size)
    } ?? ""
    return Strings.format("surface_data_offer_message", label, detail)
}

/// タイプ・種類ごとの行。名前と印(試験版・選択中・更新あり)、リリース日と大きさ(タイプなら、地表と地形の新しい方の日付と大きさの合計)、ダウンロード中は進み具合を出す。
private struct SurfaceDataRow: View {
    let label: String
    let installed: SurfaceSetSummary?
    let available: SurfaceSetSummary?
    let experimental: Bool
    let updateFound: Bool
    let selected: Bool
    let enabled: Bool
    let dataEnabled: Bool
    let progress: Double?
    let onChoose: () -> Void
    let onUpdate: () -> Void
    let onDelete: () -> Void
    let onCancel: () -> Void

    private var inUse: Bool { selected && installed != nil }
    /// 取得済みなら選ぶと表示を切り替えるだけ、まだならダウンロードするので、データを変えられないあいだは選べないようにする。
    private var choosable: Bool { enabled && (installed != nil || dataEnabled) }

    var body: some View {
        HStack(spacing: 12) {
            Button(action: onChoose) {
                HStack(spacing: 12) {
                    Image(systemName: inUse ? "largecircle.fill.circle" : "circle")
                        .foregroundStyle(inUse ? Color.accentColor : Color.secondary)
                        .font(.title3)
                    VStack(alignment: .leading, spacing: 4) {
                        // ボタンの中は文字が強調色になるので、黒を指定する。
                        Text(label).foregroundStyle(Color.primary)
                        if !badges.isEmpty {
                            HStack(spacing: 6) {
                                ForEach(badges, id: \.self) { SurfaceBadge(text: $0) }
                            }
                        }
                        Text(summary).font(.subheadline).foregroundStyle(Color.secondary)
                        if let progress {
                            Text(Strings.format("surface_data_fetching", Int(progress * 100)))
                                .font(.subheadline)
                                .foregroundStyle(Color.secondary)
                            ProgressView(value: progress)
                        }
                    }
                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!choosable)
            .opacity(choosable || progress != nil ? 1 : 0.4)
            .accessibilityAddTraits(inUse ? .isSelected : [])
            if progress != nil {
                // ダウンロード中は、中止のボタンだけを出す。
                Button(Strings.text("surface_data_cancel"), action: onCancel).buttonStyle(.borderless)
            } else if installed != nil {
                VStack(alignment: .trailing, spacing: 8) {
                    if updateFound {
                        Button(Strings.text("surface_data_update"), action: onUpdate).buttonStyle(.borderless)
                    }
                    Button(Strings.text("peak_data_list_delete"), role: .destructive, action: onDelete).buttonStyle(.borderless)
                }
                .disabled(!dataEnabled)
            }
        }
    }

    /// 名前の下に出す印(試験版・選択中・更新あり)。
    private var badges: [String] {
        var texts: [String] = []
        if experimental { texts.append(Strings.text("peak_data_list_experimental")) }
        if inUse { texts.append(Strings.text("surface_selected")) }
        if updateFound { texts.append(Strings.text("peak_data_list_update_found")) }
        return texts
    }

    private var summary: String {
        guard let shown = installed ?? available else { return "" }
        let size = byteSizeText(Int64(shown.sizeBytes))
        if let release = shown.releaseDate { return Strings.format("surface_data_summary", release, size) }
        return Strings.format("peak_data_offer_size", size)
    }
}

/// 名前の下に出す小さな印。
private struct SurfaceBadge: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.caption2)
            .lineLimit(1)
            .fixedSize()
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(Color.accentColor.opacity(0.15), in: RoundedRectangle(cornerRadius: 4))
            .foregroundStyle(Color.primary)
    }
}

/// 名前(と短い説明)の選択肢の行。選んでいれば「選択中」の印を付ける。
private struct ChoiceRow: View {
    let label: String
    var description: String?
    let selected: Bool
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .foregroundStyle(selected ? Color.accentColor : Color.secondary)
                    .font(.title3)
                // ボタンの中は文字が強調色になるので、黒を指定する。
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 12) {
                        Text(label).foregroundStyle(Color.primary)
                        if selected { SurfaceBadge(text: Strings.text("surface_selected")) }
                    }
                    if let description {
                        Text(description).font(.footnote).foregroundStyle(Color.secondary)
                    }
                }
                Spacer()
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
