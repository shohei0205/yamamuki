// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if PROMO_EXPORT
import SwiftUI
import UIKit
import YamamukiCore

/// 3D の地形の上をドローンのように飛ぶ動画を、撮り方のプラン(`DronePlan`)から書き出す仕組み。
/// `PanoramaExport` と同じく動画の素材を作るときだけ使い、配布版にもふだんの開発版にも入れない。
/// `ios/scripts/export-drone.sh` が、次の起動時の引数を付けて起動する。
/// - `-droneExport <一覧>`: 1 行に 1 つ、`ファイル名・プランのファイル` をタブで区切ったもの
/// - `-droneExportDir <フォルダ>`・`-droneExportFps <毎秒のコマ数>`
/// - `-droneExportStills <秒,秒,…>`: 動画の代わりに、その時刻のコマだけを PNG で書き出す。無ければ動画にする
/// - `-panoramaExportSurface <地図>`: `PanoramaExport` と同じ
@available(iOS 16, *)
@MainActor enum DroneExport {
    private static func argument(_ key: String) -> String? { UserDefaults.standard.string(forKey: key) }
    static var isRequested: Bool { argument("droneExport") != nil }
    private static var started = false

    /// 地面に近づいてよい高さ(m)。これより低いと、粗い地形の中に入ったように見える。
    private static let clearanceM = 15.0

    static func run(_ model: DialModel) async {
        guard !started, let list = argument("droneExport"), let dir = argument("droneExportDir") else { return }
        started = true
        let folder = URL(fileURLWithPath: dir)
        let fps = max(1, UserDefaults.standard.integer(forKey: "droneExportFps"))
        let stills = argument("droneExportStills").map { $0.split(separator: ",").compactMap { Double($0) } }
        let lines = ((try? String(contentsOfFile: list, encoding: .utf8)) ?? "").split(separator: "\n").map { $0.components(separatedBy: "\t") }
        for (i, fields) in lines.enumerated() where fields.count == 2 {
            PanoramaExport.log("\(i + 1)/\(lines.count): \(fields[0])")
            do {
                let plan = try DronePlan(json: Data(contentsOf: URL(fileURLWithPath: fields[1])))
                try await export(plan, file: fields[0], to: folder, fps: fps, stills: stills, model: model)
            } catch {
                PanoramaExport.log("\(fields[0]) を書き出せませんでした: \(error)") // 文言チェック対象外
            }
        }
        exit(0)
    }

    /// 山の札を付ける地点。
    private struct Peak {
        let mountain: Mountain
        let summit: SIMD3<Double>
        let reliefM: Double
    }

    private static func export(_ plan: DronePlan, file: String, to folder: URL, fps: Int, stills: [Double]?, model: DialModel) async throws {
        let (terrainData, coverData) = try await datasets(model.surface)
        let scenery = try Scenery(terrain: terrainData, cover: coverData)
        // 山名の場所は、山データの位置のまわりのいちばん高い所にする。
        var spots: [DronePlan.Place: DroneFlight.Spot] = [:]
        for place in plan.places {
            switch place {
            case .named(let name):
                let m = try await model.exportMountain(named: name, near: nil)
                spots[place] = try scenery.summit(latitude: m.latitude, longitude: m.longitude)
                PanoramaExport.log("  \(name): \(m.latitude),\(m.longitude) \(Int(spots[place]!.groundM)) m")
            case .point(let lat, let lon, _):
                spots[place] = DroneFlight.Spot(latitude: lat, longitude: lon, groundM: try scenery.groundM(latitude: lat, longitude: lon))
            }
        }
        let flight = try DroneFlight(plan, spots: spots)
        let origin = (lat: flight.latitude, lon: flight.longitude)
        let surface = PanoramaExport.surface
        let map = surface.map {
            PanoramaMap(client: model.onlineSurfaceClient, surface: $0, lat: origin.lat, lon: origin.lon, flightKm: flight.halfKm,
                        reachKm: DroneTerrain.reachKm + flight.halfKm)
        }
        defer { map?.cancel() }
        let began = Date()
        let (terrain, cover) = try await Task.detached { try scenery.build(origin, halfKm: flight.halfKm) }.value
        PanoramaExport.log("  地形を用意しました(\(Int(Date().timeIntervalSince(began))) 秒)") // 文言チェック対象外
        try check(flight, terrain)
        let loaded = await map?.loaded()
        if surface != nil, loaded?.complete != true {
            throw PanoramaExport.Failure(description: "地面に貼る地図をすべては取れませんでした") // 文言チェック対象外
        }

        let mountains = await model.exportMountains()
        let peaks: [Peak] = await Task.detached {
            let reach = (DroneTerrain.reachKm + flight.halfKm) * 1000
            return mountains.compactMap { m in
                let p = DroneFlight.local(m.latitude, m.longitude, from: origin)
                guard hypot(p.x, p.y) < reach else { return nil }
                let summit = terrain.summit(east: p.x, north: p.y)
                return Peak(mountain: m, summit: summit, reliefM: terrain.reliefM(summit))
            }
        }.value
        let size = PanoramaExport.size
        let tone = PanoramaTone.of(plan.time)
        let renderer = try DroneRenderer(terrain: terrain, cover: cover, texture: loaded?.texture, tone: tone,
                                         width: Int(size.width * PanoramaExport.scale), height: Int(size.height * PanoramaExport.scale))
        let maxPeaks = plan.maxPeaks ?? model.settings.maxPeaks
        let credit = PanoramaExport.Credit(surface: surface, withCover: cover != nil, peaks: model.dataset.attribution)

        /// 時刻 `time` のコマ。札は前のコマからの続きで出し入れする。
        func frame(_ time: Double, _ tracker: DroneLabels) throws -> some View {
            let camera = flight.camera(at: time)
            let ground = try renderer.render(camera)
            let labels = layout(peaks, terrain: terrain, camera: camera, tracker: tracker, time: time, maxPeaks: maxPeaks, dark: tone.dark,
                                textScale: model.settings.textScale)
            // 緯度経度と標高は、読み取れるよう、毎秒 10 回だけ変える。
            let shown = flight.camera(at: (time * 10 + 1e-6).rounded(.down) / 10)
            let at = GeoMath.destination(origin.lat, origin.lon, distanceKm: hypot(shown.east, shown.north) / 1000,
                                         bearingDeg: atan2(shown.east, shown.north) * 180 / .pi)
            return DroneFrameView(ground: ground, labels: labels, camera: camera, dark: tone.dark, textScale: model.settings.textScale,
                                  latitude: at.lat, longitude: at.lon, altitudeM: shown.altitudeM, credit: credit)
        }

        if let stills {
            for time in stills {
                let renderer = ImageRenderer(content: try frame(time, DroneLabels())
                    .frame(width: size.width, height: size.height).clipped().environment(\.colorScheme, .light))
                renderer.scale = PanoramaExport.scale
                guard let png = renderer.uiImage?.pngData() else { throw PanoramaExport.Failure(description: "画像を作れません") } // 文言チェック対象外
                let name = (file as NSString).deletingPathExtension + String(format: "-%06.2f.png", time)
                try png.write(to: folder.appendingPathComponent(name))
                PanoramaExport.log("  書き出しました: \(name)") // 文言チェック対象外
            }
            return
        }
        // 途中でやめた動画と見分けられるよう、書き終えてから名前を変える。
        let part = folder.appendingPathComponent("書きかけ-" + file) // 文言チェック対象外
        let movie = try PanoramaExport.Movie(url: part, fps: fps)
        let tracker = DroneLabels()
        let count = Int((flight.seconds * Double(fps)).rounded())
        let start = Date()
        for i in 0..<count {
            try await movie.append(try frame(Double(i) / Double(fps), tracker))
            if (i + 1) % (fps * 5) == 0 {
                PanoramaExport.log("  \(i + 1)/\(count) コマ(1 コマ \(Int(Date().timeIntervalSince(start) * 1000) / (i + 1)) ミリ秒)") // 文言チェック対象外
            }
        }
        try await movie.finish()
        try FileManager.default.moveItem(at: part, to: folder.appendingPathComponent(file))
        PanoramaExport.log("  書き出しました: \(file)") // 文言チェック対象外
    }

    /// 地面にぶつかるプランは、書き出す前に知らせる。
    private static func check(_ flight: DroneFlight, _ terrain: DroneTerrain) throws {
        var worst: (time: Double, margin: Double, ground: Double)?
        for i in 0...Int(flight.seconds * 10) {
            let time = Double(i) / 10, c = flight.camera(at: time)
            // カメラのまわりの斜面にも触れないよう、少し離れた所も調べる。
            let ground = [(0.0, 0.0), (15, 0), (-15, 0), (0, 15), (0, -15)].map { terrain.groundM(east: c.east + $0.0, north: c.north + $0.1) }.max()!
            let margin = c.altitudeM - ground
            if margin < worst?.margin ?? clearanceM { worst = (time, margin, ground) }
        }
        guard let worst else { return }
        let time = String(format: "%.1f", worst.time)
        throw PanoramaExport.Failure(description: "\(time) 秒で地面に近すぎます(地面の標高 \(Int(worst.ground)) m、カメラとの差 \(Int(worst.margin)) m)。高さを上げてください") // 文言チェック対象外
    }

    /// ダウンロード済みのうち、いちばん細かい地形データと地表データ。
    private static func datasets(_ surface: SurfaceDataModel) async throws
        -> (terrain: (file: URL, id: String), cover: (file: URL, id: String)?) {
        func finest(_ kind: SurfaceKind) -> (file: URL, id: String)? {
            // 種類の並びは粗い順。
            guard let d = SurfaceDataset.allCases.last(where: { $0.kind == kind && surface.installedData[$0] != nil }) else { return nil }
            PanoramaExport.log("  \(d.id)")
            return (surface.databaseFile(d), surface.installedData[d]!.datasetId)
        }
        // 起動した直後は、まだ一覧を読み終えていない。
        for _ in 0..<20 where surface.installedData.isEmpty { try await Task.sleep(nanoseconds: 500_000_000) }
        guard let terrain = finest(.terrain) else {
            throw PanoramaExport.Failure(description: "地形データがありません。開発版でダウンロードしてください") // 文言チェック対象外
        }
        return (terrain, finest(.surface))
    }

    /// 端末に置いた地形・地表データから、`DroneTerrain` を作る。
    private final class Scenery: @unchecked Sendable {
        private let source: TerrainTileSource
        private let cover: SurfaceTileSource?
        private let meshes = TerrainSurfaceCache()

        init(terrain: (file: URL, id: String), cover: (file: URL, id: String)?) throws {
            source = try TerrainTileSource(file: terrain.file, datasetId: terrain.id)
            self.cover = cover.flatMap { SurfaceTileSource(file: $0.file, datasetId: $0.id) }
        }

        func groundM(latitude: Double, longitude: Double) throws -> Double {
            TerrainPanorama.surfaceM(try source.elevation().elevationM(lat: latitude, lon: longitude) ?? .nan)
        }

        /// 山データの位置のまわり 80m で、いちばん高い所。
        func summit(latitude: Double, longitude: Double) throws -> DroneFlight.Spot {
            let elevation = try source.elevation()
            var best = DroneFlight.Spot(latitude: latitude, longitude: longitude, groundM: try groundM(latitude: latitude, longitude: longitude))
            for i in 0..<32 {
                let at = GeoMath.destination(latitude, longitude, distanceKm: i < 16 ? 0.04 : 0.08, bearingDeg: Double(i) * 22.5)
                if let z = try elevation.elevationM(lat: at.lat, lon: at.lon), z > best.groundM {
                    best = DroneFlight.Spot(latitude: at.lat, longitude: at.lon, groundM: z)
                }
            }
            return best
        }

        func build(_ origin: (lat: Double, lon: Double), halfKm: Double) throws -> (DroneTerrain, PanoramaCover?) {
            let rings = DroneTerrain.rings(halfKm: halfKm)
            var heights: [[Float]] = [], samples: [PanoramaCover.Samples] = []
            for ring in rings {
                let points = TerrainPanorama.ringPoints(lat: origin.lat, lon: origin.lon, ring: ring)
                guard let level = TerrainPanorama.ringLevel(source.levels, ring: ring, lat: origin.lat) else {
                    throw PanoramaExport.Failure(description: "地形データに使える段がありません") // 文言チェック対象外
                }
                heights.append(try sample(points, ring.samples, level))
                if let cover, let level = PanoramaCover.level(cover.levels, ring: ring, lat: origin.lat) {
                    samples.append(PanoramaCover.sample(points, level: level, levels: cover.levels) { cover.tile($0, level: $1, hillshade: false) })
                }
            }
            let ground = samples.count == rings.count
                ? PanoramaCover(rings: rings, forest: samples.map(\.forest), water: samples.map(\.water), gaps: samples.map(\.gaps)) : nil
            return (DroneTerrain(rings: rings, heights: heights), ground)
        }

        /// 行のまとまりごとに並行に、標高を求める。
        private func sample(_ points: [Double], _ n: Int, _ level: TerrainLevel) throws -> [Float] {
            var out = [Float](repeating: .nan, count: n * n)
            let lock = NSLock()
            var failure: Error?
            let rows = 16
            guard let store = source.store else { return out }
            out.withUnsafeMutableBufferPointer { buffer in
                let out = buffer
                DispatchQueue.concurrentPerform(iterations: (n + rows - 1) / rows) { block in
                    let elevation = TerrainElevation(store: store, level: level, shared: meshes)
                    for i in (block * rows * n)..<(min(n, (block + 1) * rows) * n) {
                        do {
                            if let h = try elevation.elevationM(lat: points[i * 2], lon: points[i * 2 + 1]) { out[i] = Float(h) }
                        } catch {
                            lock.lock()
                            failure = failure ?? error
                            lock.unlock()
                            return
                        }
                    }
                }
            }
            if let failure { throw failure }
            return out
        }
    }

    /// 札 1 枚。
    struct Label {
        let text: PanoramaLabelPen.Text
        let peak: CGPoint
        let box: CGRect
        let alpha: Double
    }

    /// 札を重ねない所。上部の方位目盛りと、左下の地点の札。
    private static let covered: [PanoramaLabels.Area] = {
        let width = Double(PanoramaExport.size.width), height = Double(PanoramaExport.size.height)
        return [PanoramaLabels.Area(left: width * 0.25, top: 0, right: width * 0.75, bottom: 34),
                PanoramaLabels.Area(left: width / 2 - 36, top: 0, right: width / 2 + 36, bottom: 48),
                PanoramaLabels.Area(left: 0, top: height - 90, right: 190, bottom: height)]
    }()

    /// 見えている山の札の位置を決める。
    private static func layout(
        _ peaks: [Peak], terrain: DroneTerrain, camera: DroneCamera, tracker: DroneLabels, time: Double, maxPeaks: Int, dark: Bool,
        textScale: Double
    ) -> [Label] {
        let width = Double(PanoramaExport.size.width), height = Double(PanoramaExport.size.height)
        guard maxPeaks > 0 else { return [] }
        typealias Near = (peak: Peak, x: Double, y: Double, priority: Double)
        let near: [Near] = peaks.compactMap { p in
            let v = camera.relative(east: p.summit.x, north: p.summit.y, altitudeM: p.summit.z)
            guard let at = camera.project(east: p.summit.x, north: p.summit.y, altitudeM: p.summit.z, width: width, height: height),
                  at.x > -80, at.x < width + 80, at.y > -40, at.y < height + 40 else { return nil }
            let distance = (v * v).sum().squareRoot()
            // 眺望(`PanoramaPeak.priority`)と同じく、山として見えている大きさが大きいほど、タグが多いほど先に出す。
            let apparent = atan2(p.reliefM, distance) * 180 / .pi
            return (p, at.x, at.y, apparent + TerrainPanorama.tagBonusDeg * Double(p.mountain.tagCount))
        }
        // 見えるかを調べるのは時間がかかるので、出す順の先の山だけにする。描いている札は、急に消えないよう必ず残す。
        let first = near.sorted { $0.priority > $1.priority }.enumerated()
            .filter { $0.offset < 200 || tracker.isDrawn($0.element.peak.mountain.id) }.map(\.element)
        let pen = PanoramaLabelPen(dark: dark, textScale: textScale)
        let texts = first.map { pen.text($0.peak.mountain.name, tagged: !$0.peak.mountain.displayTags.isEmpty) }
        let rowHeight = pen.rowHeight
        let candidates = zip(first, texts).map { p, text in
            // 稜線すれすれの遠くの山で点滅しないよう、出している札は、少し深く隠れるまで残す。
            DroneLabels.Candidate(id: p.peak.mountain.id, x: p.x, y: p.y, width: Double(pen.boxWidth(text)),
                                  height: Double(pen.boxHeight(text, rowHeight: rowHeight)), priority: p.priority,
                                  visible: terrain.isVisible(p.peak.summit, from: camera,
                                                             slack: tracker.isShown(p.peak.mountain.id) ? 0.005 : 0.0015))
        }
        return tracker.update(time: time, candidates: candidates, width: width, height: height, maxCount: maxPeaks, avoid: covered).map { s in
            let c = candidates[s.index]
            return Label(text: texts[s.index], peak: CGPoint(x: c.x, y: c.y),
                         box: CGRect(x: c.x - c.width / 2, y: s.bottom - c.height, width: c.width, height: c.height), alpha: s.alpha)
        }
    }
}

/// 空撮の 1 コマ。地形の絵に、山名の札・方位目盛り・地点の札・出典を重ねる。
@available(iOS 16, *)
private struct DroneFrameView: View {
    let ground: CGImage
    let labels: [DroneExport.Label]
    let camera: DroneCamera
    let dark: Bool
    let textScale: Double
    let latitude: Double
    let longitude: Double
    let altitudeM: Double
    let credit: PanoramaExport.Credit

    private static let margin: CGFloat = 8
    /// 方位目盛りの幅が画面の幅に占める割合と、描く倍率。360° の動画と同じ。
    private static let tapeShare: CGFloat = 0.5
    private static let tapeZoom: CGFloat = 0.55

    var body: some View {
        ZStack {
            Image(decorative: ground, scale: PanoramaExport.scale)
            Canvas { context, size in
                let pen = PanoramaLabelPen(dark: dark, textScale: textScale)
                var lines = context
                var boxes = Path()
                for label in labels { boxes.addPath(Path(roundedRect: label.box, cornerRadius: 4)) }
                if !labels.isEmpty { lines.clip(to: boxes, options: .inverse) }
                for label in labels { pen.drawPointer(lines, to: label.peak, box: label.box, alpha: label.alpha) }
                for label in labels { pen.draw(context, label.text, box: label.box, alpha: label.alpha) }
                drawTape(context, size: size)
            }
            HStack(alignment: .bottom) {
                PositionCaption(latitude: latitude, longitude: longitude, elevationM: altitudeM,
                                fractionDigits: 4, textScale: CGFloat(textScale))
                Spacer()
                credit
            }
            .padding(Self.margin)
            .frame(maxHeight: .infinity, alignment: .bottom)
        }
    }

    private func drawTape(_ context: GraphicsContext, size: CGSize) {
        var tape = context
        let height = CGFloat(DialGeometry.tapeHeight), zoom = Self.tapeZoom
        let tapeSize = CGSize(width: size.width * Self.tapeShare / zoom, height: size.height / zoom)
        tape.translateBy(x: size.width * (1 - Self.tapeShare) / 2, y: Self.margin)
        tape.scaleBy(x: zoom, y: zoom)
        drawHeadingTape(tape, size: tapeSize, tapeHeight: height, headingDeg: camera.headingDeg,
                        spanDeg: camera.fovDeg * Double(Self.tapeShare), dark: dark)
        drawHeadingReadout(tape, size: tapeSize, tapeHeight: height, headingDeg: camera.headingDeg, altitudeM: nil,
                           fontSize: CGFloat(15 * textScale), panelOpacity: 0.5, dark: dark)
    }
}
#endif
