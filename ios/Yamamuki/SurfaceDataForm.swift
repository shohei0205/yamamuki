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

/// 地表データの選択画面で選んでいるもの。
enum SurfaceChoice: Equatable {
    /// 表示しない。
    case none
    /// オフラインデータ(yamamuki-data の地表データ)のタイプ。
    case type(SurfaceType)
    /// オフラインデータの種類を直接選んだもの(開発用のアプリだけ)。
    case offline(SurfaceDataset)
    /// オンラインデータ(地理院タイル)。
    case online(OnlineSurface)

    /// 設定から、選んでいるものを決める。取得していない地表データは「表示しない」とする(方位盤にも描かない)。
    @MainActor
    static func of(_ settings: Settings, surface: SurfaceDataModel) -> SurfaceChoice {
        guard settings.showSurface else { return .none }
        if let online = settings.onlineSurface { return .online(online) }
        if let type = settings.surfaceType {
            return surface.types.first { $0.type == type }?.installed != nil ? .type(type) : .none
        }
        return surface.installed(settings.surfaceDataset) ? .offline(settings.surfaceDataset) : .none
    }
}

/// 地表データの選択画面(`SurfaceDataView`)の一覧。方位盤の背景に描くものを、「表示しない」、オフラインデータ
/// (yamamuki-data の地表データ)、オンラインデータ(地理院タイル)から 1 つ選ぶ。
/// オフラインデータはタイプ(「低精細」「標準」)を並べ、選ぶとそのタイプを表示する(取得していなければダウンロードするかを
/// 聞く)。取得済みのタイプは更新と削除ができ、陰影を重ねるかもここで切り替える。開発用のアプリは、取得済みの種類と
/// カタログで取得できる種類も並べ、種類を直接選べる。
/// オンラインデータはダウンロードせず、選ぶとすぐ表示する。
struct SurfaceDataForm: View {
    @ObservedObject var surface: SurfaceDataModel
    let settings: Settings
    @State private var deleting: SurfaceDataset?
    @State private var deletingType: SurfaceType?
    /// 開発用のアプリの「個別のデータ」を開いている。この画面を開いているあいだだけ覚える。
    @State private var datasetsExpanded = false

    private var choice: SurfaceChoice { SurfaceChoice.of(settings, surface: surface) }

    /// 選んでいるタイプの行。カタログでそのタイプに地形があるときだけ(眺望のスイッチを出す)。
    private var panoramaType: SurfaceTypeEntry? {
        guard case .type(let t) = choice else { return nil }
        return surface.types.first { $0.type == t && $0.terrainOffered }
    }

    /// ダウンロードするかを聞くときの名前。タイプの地形なら「低精細・地形」のように出す。
    private func offerLabel(_ offer: SurfaceOffer) -> String {
        guard let t = offer.type else { return offer.dataset.label }
        return offer.terrain ? Strings.format("surface_type_terrain", t.label) : t.label
    }

    /// 眺望のスイッチの説明。地形をまだ取得していなければ、ダウンロードする大きさも出す。
    private func panoramaDescription(_ entry: SurfaceTypeEntry) -> String {
        if entry.terrainInstalled == nil, let available = entry.terrainAvailable {
            return Strings.format("settings_show_panorama_download", byteSizeText(Int64(available.sizeBytes)))
        }
        return Strings.text("settings_show_panorama_description")
    }

    /// 個別のデータのどれかを使っているか、ダウンロードしている。そのあいだは「個別のデータ」を閉じられないようにする。
    private var datasetInUse: Bool {
        if case .offline = choice { return true }
        return surface.updating != nil && surface.updatingType == nil
    }

    /// 取得済みか、カタログで取得できるタイプだけを並べる。
    private var types: [SurfaceTypeEntry] { surface.types.filter { $0.installed != nil || $0.available != nil } }

    var body: some View {
        // 確認や知らせは、節ではなく一覧全体に付ける。一覧は画面に入った節しか作らないので、節に付けると、その節が画面の外に
        // あるあいだ(小さい画面でオンラインデータの節が下に隠れているときなど)は出せない。
        Form {
            Section {
                ChoiceRow(label: Strings.text("surface_none"), selected: choice == .none, enabled: surface.updating == nil) {
                    surface.chooseNone()
                }
            } header: {
                // 説明は見出しの太い字にせず、フッターと同じ小さな字で出す。
                Text(Strings.text("surface_data_section_description"))
                    .font(.footnote)
                    .fontWeight(.regular)
                    .textCase(nil)
            }
            Section {
                ForEach(types, id: \.type) { entry in
                    SurfaceDataRow(
                        label: entry.type.label,
                        installed: entry.installed,
                        available: entry.available,
                        experimental: entry.experimental,
                        updateFound: entry.updateFound,
                        selected: choice == .type(entry.type),
                        enabled: surface.updating == nil,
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
                    }
                } else if types.isEmpty && surface.entries.isEmpty {
                    Text(Strings.text("surface_data_none")).foregroundStyle(.secondary)
                }
                Toggle(isOn: Binding(get: { settings.showHillshade }, set: { surface.setHillshade($0) })) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(Strings.text("settings_show_hillshade"))
                        Text(Strings.text("settings_show_hillshade_description")).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                // 選んでいるタイプに、カタログで地形(terrain の役割)があれば、その地形で眺望(3D)を出すスイッチを出す(試作)。
                if let entry = panoramaType {
                    Toggle(isOn: Binding(
                        get: { settings.showPanorama && entry.terrainInstalled != nil },
                        set: { surface.setPanorama($0) }
                    )) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(Strings.text("settings_show_panorama"))
                            Text(panoramaDescription(entry)).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    .disabled(surface.updating != nil)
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
                Text(Strings.text("surface_offline_section_description"))
            }
            if Features.surfaceDatasetList && !surface.entries.isEmpty {
                // 個別のデータは、使っているときかダウンロードしているときだけ開いて出し、それ以外は見出しだけにする(見出しで開け閉めできる)。
                Section {
                    if datasetsExpanded || datasetInUse {
                        ForEach(surface.entries, id: \.dataset) { entry in
                            SurfaceDataRow(
                                label: entry.dataset.label,
                                installed: entry.installed,
                                available: entry.available,
                                experimental: entry.experimental,
                                updateFound: entry.updateFound,
                                selected: choice == .offline(entry.dataset),
                                enabled: surface.updating == nil,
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
                ForEach(OnlineSurface.allCases, id: \.self) { online in
                    ChoiceRow(label: online.label, selected: choice == .online(online), enabled: surface.updating == nil) {
                        surface.chooseOnline(online)
                    }
                }
            } header: {
                Text(Strings.text("online_surface_section_title"))
            } footer: {
                Text(Strings.text("online_surface_section_description"))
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
            Text(Strings.format("surface_data_offer_message", offerLabel(offer), offerDetail(offer.manifest)))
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

    /// データを作った日が版の文字列から読めなければ、大きさだけを出す。
    private func offerDetail(_ manifest: SurfaceManifest) -> String {
        let size = byteSizeText(Int64(manifest.sizeBytes))
        if let date = manifest.releaseDate { return Strings.format("peak_data_offer_detail", date, size) }
        return Strings.format("peak_data_offer_size", size)
    }
}

/// タイプ・種類ごとの行。名前と印(試験版・使用中・更新あり)、リリース日・取得日・大きさ、ダウンロード中は進み具合を出す。
private struct SurfaceDataRow: View {
    let label: String
    let installed: InstalledSurfaceData?
    let available: SurfaceManifest?
    let experimental: Bool
    let updateFound: Bool
    let selected: Bool
    let enabled: Bool
    let progress: Double?
    let onChoose: () -> Void
    let onUpdate: () -> Void
    let onDelete: () -> Void
    let onCancel: () -> Void

    private var inUse: Bool { selected && installed != nil }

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
            .disabled(!enabled)
            .opacity(enabled || progress != nil ? 1 : 0.4)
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
                .disabled(!enabled)
            }
        }
    }

    /// 名前の下に出す印(試験版・使用中・更新あり)。
    private var badges: [String] {
        var texts: [String] = []
        if experimental { texts.append(Strings.text("peak_data_list_experimental")) }
        if inUse { texts.append(Strings.text("peak_data_list_in_use")) }
        if updateFound { texts.append(Strings.text("peak_data_list_update_found")) }
        return texts
    }

    private var summary: String {
        if let installed {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "ja_JP")
            formatter.dateFormat = "yyyy/MM/dd"
            let date = formatter.string(from: installed.installedAt)
            let size = byteSizeText(Int64(installed.sizeBytes))
            if let release = installed.releaseDate { return Strings.format("surface_data_summary_installed", release, date, size) }
            return Strings.format("surface_data_summary_installed_no_release", date, size)
        }
        if let available {
            let size = byteSizeText(Int64(available.sizeBytes))
            if let release = available.releaseDate { return Strings.format("surface_data_summary_available", release, size) }
            return Strings.format("peak_data_offer_size", size)
        }
        return ""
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

/// 名前だけの選択肢の行。選んでいれば「使用中」の印を付ける。
private struct ChoiceRow: View {
    let label: String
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
                Text(label).foregroundStyle(Color.primary)
                if selected { SurfaceBadge(text: Strings.text("peak_data_list_in_use")) }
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
