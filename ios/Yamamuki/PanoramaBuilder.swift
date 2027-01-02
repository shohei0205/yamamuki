// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import Foundation
import os
import YamamukiCore

/// 地形データ(gsi-terrain)の SQLite から、視点の眺望の画像を作る。SQLite は最初に作るときに開く。
/// 視点の周りの格子の標高を計算し(`TerrainPanorama.ringPoints`)、列ごとに見上げる角度をたどって描く。
/// どちらも重いので、画面を描くスレッドとは別のところで、行・列のまとまりごとに並行に計算する。Android 版の PanoramaBuilder と同じ。
/// 地表データ(`surfaceFile`・`surfaceDatasetId`)があれば、格子の点の森林と水域の濃さも読み(`PanoramaCover`)、地面を塗り分ける。
actor PanoramaBuilder {
    private let file: URL
    private let datasetId: String
    private let coverReader: CoverReader?
    private var source: TerrainTileSource?
    private typealias RingData = (points: [Double], heights: [Float])
    private var geometry: PanoramaSequence?
    /// 同じ地点では全段、近くで作り直すときには外側の粗い段だけ、前にその場で求めた標高と地表の濃さを使う
    /// (`PanoramaRingShift`)。写したものは入れない(写すたびにぼやけるため)。Android と同じ。
    private var ringSources: [PanoramaRing: RingSource] = [:]
    private var tiles = PanoramaTileCache()

    private var initialTerrain: (lat: Double, lon: Double, height: Double)?
    private var lastPreview: (key: PanoramaPreviewKey, image: PanoramaImage)?

    /// 眺望の格子の段を、その場で計算したときの視点と標高、地表の濃さ(読んでいれば)。
    private struct RingSource {
        let lat: Double
        let lon: Double
        let heights: [Float]
        var cover: PanoramaCover.Samples?
    }

    /// 眺望の画像を分ける幅(画素)。
    static let chunkWidth = 1024
    /// 格子の標高を並行に計算する数の上限。
    private static let maxWorkers = 4
    private static let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "PanoramaBuilder")

    init(file: URL, datasetId: String, surfaceFile: URL? = nil, surfaceDatasetId: String? = nil) {
        self.file = file
        self.datasetId = datasetId
        if let surfaceFile, let surfaceDatasetId {
            coverReader = CoverReader(file: surfaceFile, datasetId: surfaceDatasetId)
        } else {
            coverReader = nil
        }
    }

    /// 緯度 `lat`・経度 `lon` の眺望を作る。目の高さは、地面の標高 `groundM`(山頂から見るときはその標高)に人の背丈を足す。
    /// `groundM` が nil なら地形と GPS の標高から地面の高さを決める。地形データが無い(眺望の届く範囲に無い)・使えるレベルが無い・
    /// タイルを読めない・取り消されたら nil。`progress` には進み具合(0〜1)を、計算しているスレッドから渡す。
    /// 本番の格子が全段そろってから下書きを描く。
    /// `distanceKm` km より遠くは描かない
    /// (短いほど早く作れる。`TerrainPanorama.ringsFor(distanceKm:)`)。
    func buildPreview(
        lat: Double, lon: Double, groundM: Double?, gps: GpsAltitude?,
        distanceKm: Int = TerrainPanorama.defaultDistanceKm, progress: @escaping @Sendable (Double) -> Void
    ) async -> PanoramaImage? {
        // 並行に計算しているスレッドからも取り消しが分かるよう、旗に移す(Android は行ごとに ensureActive する)。
        let stop = StopFlag()
        return await withTaskCancellationHandler {
            await self.buildNow(lat: lat, lon: lon, groundM: groundM, gps: gps, distanceKm: distanceKm,
                                stop: stop, progress: progress)
        } onCancel: {
            stop.set()
        }
    }

    private static func sampleRing(
        lat: Double, lon: Double, ring: PanoramaRing, level: TerrainLevel, store: TerrainControlStore,
        meshes: TerrainSurfaceCache, workers: Int, stop: StopFlag, rowDone: @Sendable () -> Void
    ) -> RingData? {
        let n = ring.samples
        var points = [Double](repeating: 0, count: n * n * 2)
        var out = [Float](repeating: .nan, count: n * n)
        // 最初は離れた行を担当し、同じタイルの準備を待つ時間を減らす。以降は空いた処理に配る。
        let nextBlock = ProgressCounter()
        let blockRows = workers == 1 ? n : 16
        let blocks = (n + blockRows - 1) / blockRows
        let perWorker = (blocks + workers - 1) / workers
        points.withUnsafeMutableBufferPointer { pointBuffer in
            out.withUnsafeMutableBufferPointer { buffer in
                let points = pointBuffer
                let out = buffer
                DispatchQueue.concurrentPerform(iterations: workers) { _ in
                    let elevation = TerrainElevation(store: store, level: level, shared: meshes)
                    while !stop.isSet {
                        let index = nextBlock.increment() - 1
                        if index >= perWorker * workers { break }
                        let from = (index % workers * perWorker + index / workers) * blockRows
                        if from >= n { continue }
                        let until = min(n, from + blockRows)
                        TerrainPanorama.ringPoints(lat: lat, lon: lon, ring: ring, into: points, fromRow: from, untilRow: until)
                        for b in from..<until {
                            // 取り消されたか、ほかのスレッドがタイルを読めなかったら、残りの行を計算しない。
                            if stop.isSet { return }
                            for a in 0..<n {
                                let i = b * n + a
                                do {
                                    if let h = try elevation.elevationM(lat: points[i * 2], lon: points[i * 2 + 1]) { out[i] = Float(h) }
                                } catch {
                                    // 壊れたタイルは読み直しても読めないので、最初のエラーで打ち切って失敗にする(Android と同じ)。
                                    Self.logger.error("地形のタイルを読めません: \(String(describing: error), privacy: .public)")
                                    stop.set()
                                    return
                                }
                            }
                            rowDone()
                        }
                    }
                }
            }
        }
        return stop.isSet ? nil : (points, out)
    }

    private func buildNow(
        lat: Double, lon: Double, groundM: Double?, gps: GpsAltitude?, distanceKm: Int, stop: StopFlag,
        progress: @escaping @Sendable (Double) -> Void
    ) async -> PanoramaImage? {
        if source == nil { source = try? TerrainTileSource(file: file, datasetId: datasetId) }
        guard let source, let store = source.store else { return nil }
        let meshes = TerrainSurfaceCache()
        let key = PanoramaPreviewKey(lat: lat, lon: lon, groundM: groundM, distanceKm: distanceKm, gps: gps)
        if let cached = lastPreview, cached.key == key, !stop.isSet {
            return cached.image
        }
        lastPreview = nil
        tiles.clear()
        let rings = TerrainPanorama.ringsFor(distanceKm: distanceKm)
        var levels: [TerrainLevel] = []
        for ring in rings {
            guard let level = TerrainPanorama.ringLevel(source.levels, ring: ring, lat: lat) else { return nil }
            levels.append(level)
        }
        let workers = min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers)
        // 進み具合は、格子の行に 8 割を割り当て、残りを下書きの描画と表示に使う。
        let totalRows = Double(rings.reduce(0) { $0 + $1.samples })
        let counter = ProgressCounter()
        var heights: [[Float]] = []
        // 段ができたら、次の段の標高と並行して地表を読む。地表の読み込み同士は直列にする。
        var covers: [Task<CoverSample?, Never>] = []
        defer { for task in covers { task.cancel() } }
        func startCover(_ ring: PanoramaRing, _ points: [Double], _ shift: PanoramaRingShift?) {
            guard let coverReader else { return }
            let from = ringSources[ring]
            covers.append(Task.detached(priority: .userInitiated) {
                await coverReader.read(lat: lat, ring: ring, points: points, shift: shift, from: from, stop: stop)
            })
        }
        // 同じ地点は足もとを調整する前の格子をそのまま使う。視点の高さは毎回反映する。
        func exact(_ ring: PanoramaRing) -> RingSource? {
            guard let from = ringSources[ring], from.lat == lat, from.lon == lon else { return nil }
            return from
        }
        let cached = rings.map { exact($0) }
        let shifts = rings.enumerated().map { k, ring -> PanoramaRingShift? in
            guard cached[k] == nil, let from = ringSources[ring] else { return nil }
            return PanoramaRingShift.of(ring, fromLat: from.lat, fromLon: from.lon, toLat: lat, toLon: lon)
        }
        // 段の数が並列数の上限に収まるときは、全段を並行して計算する。
        var sampling: [Int: Task<RingData?, Never>] = [:]
        if rings.count <= workers {
            for k in rings.indices where cached[k] == nil && shifts[k] == nil {
                let ring = rings[k]
                let level = levels[k]
                sampling[k] = Task.detached(priority: .userInitiated) {
                    Self.sampleRing(lat: lat, lon: lon, ring: ring, level: level, store: store,
                                    meshes: meshes, workers: 1, stop: stop) {
                        progress(0.8 * Double(counter.increment()) / totalRows)
                    }
                }
            }
        }
        defer { for task in sampling.values { task.cancel() } }
        for (k, ring) in rings.enumerated() {
            if stop.isSet { return nil }
            let n = ring.samples
            if let from = cached[k] {
                heights.append(from.heights)
                if let cachedCover = from.cover {
                    covers.append(Task { (cachedCover, false) })
                } else if coverReader != nil {
                    startCover(ring, TerrainPanorama.ringPoints(lat: lat, lon: lon, ring: ring), nil)
                }
                progress(0.8 * Double(counter.add(n)) / totalRows)
                continue
            }
            let points: [Double]
            // 外側の粗い段は、前に近くで計算していれば写して使い回し、前の格子の外になる点だけ計算する。
            if let from = ringSources[ring], let shift = shifts[k] {
                points = TerrainPanorama.ringPoints(lat: lat, lon: lon, ring: ring)
                var out = shift.heights(from.heights)
                let elevation = TerrainElevation(store: store, level: levels[k], shared: meshes)
                for (j, i) in shift.missing.enumerated() {
                    if j % n == 0 && stop.isSet { return nil }
                    do {
                        if let h = try elevation.elevationM(lat: points[i * 2], lon: points[i * 2 + 1]) { out[i] = Float(h) }
                    } catch {
                        Self.logger.error("地形のタイルを読めません: \(String(describing: error), privacy: .public)")
                        return nil
                    }
                }
                progress(0.8 * Double(counter.add(n)) / totalRows)
                heights.append(out)
                startCover(ring, points, shift)
                continue
            }
            let result: RingData?
            if let task = sampling[k] {
                result = await task.value
            } else {
                result = Self.sampleRing(lat: lat, lon: lon, ring: ring, level: levels[k], store: store,
                                         meshes: meshes, workers: workers, stop: stop) {
                    progress(0.8 * Double(counter.increment()) / totalRows)
                }
            }
            guard let (coordinates, out) = result, !stop.isSet else { return nil }
            points = coordinates
            ringSources[ring] = RingSource(lat: lat, lon: lon, heights: out)
            heights.append(out)
            startCover(ring, points, nil)
        }
        if stop.isSet { return nil }
        let measured = PanoramaGrid(rings: rings, heights: heights, limitKm: Double(distanceKm))
        // 眺望の届く範囲に地形データが無ければ(遠い沖、海外など)、作れなかったことにする。
        guard TerrainPanorama.hasTerrain(measured) else { return nil }
        // 同じ地点では、地形の解像度が変わっても最初の視点を保つ。
        let terrainM: Double
        if let initialTerrain, initialTerrain.lat == lat, initialTerrain.lon == lon {
            terrainM = initialTerrain.height
        } else {
            terrainM = measured.heightAt(0, 0)
            initialTerrain = (lat, lon, terrainM)
        }
        let eyeM = TerrainPanorama.eyeAltitude(groundM, terrainM: TerrainPanorama.observerGroundM(terrainM: terrainM, gps: gps))
        // 足もとの地形が景色を遮らないように下げる。描画・稜線の目安・山の見え方のどれも、下げた同じ格子を使う。
        let grid = PanoramaFoot.lowered(measured, eyeM: eyeM)
        // 稜線の見上げる角度は、地平線の位置の目安と、急な斜面の山頂が切れないような画像の上端に使う。
        // 方位を分担し、結果は北から時計回りの順に戻す。
        var sections = [[Double]](repeating: [], count: workers)
        sections.withUnsafeMutableBufferPointer { buffer in
            let parts = buffer
            DispatchQueue.concurrentPerform(iterations: workers) { worker in
                parts[worker] = TerrainPanorama.skylineAngles(grid, eyeM: eyeM, fromDeg: 360 * worker / workers,
                                                             untilDeg: 360 * (worker + 1) / workers)
            }
        }
        let skyline = sections.flatMap { $0 }
        if stop.isSet { return nil }
        // 山頂から見下ろす足もとの斜面や、下げた地面の縁が切れないよう、画像の下端を広げる。
        let view = TerrainPanorama.fitView(skyline, base: TerrainPanorama.previewView,
                                           lowestDeg: TerrainPanorama.footBottomDeg(measured: measured, lowered: grid, eyeM: eyeM))
        var samples: [PanoramaCover.Samples] = []
        for (k, task) in covers.enumerated() {
            guard let sample = await task.value, !stop.isSet else { break }
            samples.append(sample.data)
            let ring = rings[k]
            if sample.fresh, var from = ringSources[ring], from.lat == lat, from.lon == lon {
                from.cover = sample.data
                ringSources[ring] = from
            }
        }
        if stop.isSet { return nil }
        let cover = samples.count == rings.count
            ? PanoramaCover(rings: rings, forest: samples.map { $0.forest }, water: samples.map { $0.water },
                            gaps: samples.map { $0.gaps }) : nil
        guard let image = render(grid: grid, eyeM: eyeM, view: view, lat: lat, lon: lon, cover: cover,
                                 skylineDeg: TerrainPanorama.skylineDeg(skyline), highestDeg: skyline.max() ?? .nan,
                                 preview: true, loadedMap: nil, stop: stop, progress: progress) else { return nil }
        if coverReader == nil || cover != nil, rings.allSatisfy({ exact($0) != nil }) {
            lastPreview = (key, image)
        }
        return image
    }

    /// 下書きと同じ地形と視点で、地図と画像の細かさだけを切り替える。
    func buildFull(using draft: PanoramaImage, map: PanoramaMap?) async -> PanoramaImage? {
        let stop = StopFlag()
        return await withTaskCancellationHandler {
            let loadedMap = await map?.loaded()
            guard !stop.isSet else { return nil }
            return self.render(grid: draft.grid, eyeM: draft.eyeM, view: TerrainPanorama.fullView(draft.view),
                               lat: draft.latitude, lon: draft.longitude, cover: draft.cover, skylineDeg: draft.skylineDeg,
                               highestDeg: draft.highestDeg, preview: false, loadedMap: loadedMap, stop: stop,
                               progress: { _ in })
        } onCancel: {
            stop.set()
        }
    }

    private func render(
        grid: PanoramaGrid, eyeM: Double, view: PanoramaView, lat: Double, lon: Double, cover: PanoramaCover?,
        skylineDeg: Double, highestDeg: Double, preview: Bool, loadedMap: PanoramaMap.Loaded?, stop: StopFlag,
        progress: @escaping @Sendable (Double) -> Void
    ) -> PanoramaImage? {
        let width = view.width
        let height = view.height
        let lines = preview ? nil : PanoramaSequence.Lines(view)
        var pixels: [UInt32]
        if let lines {
            guard let data = drawTerrain(grid: grid, eyeM: eyeM, view: view, cover: cover, texture: loadedMap?.texture,
                                         stop: stop, lines: lines) else { return nil }
            pixels = data
        } else {
            guard let data = drawPreview(grid: grid, eyeM: eyeM, view: view, cover: cover, stop: stop,
                                         progress: { progress(TerrainPanorama.previewDrawProgress($0)) }) else { return nil }
            pixels = data
        }
        if loadedMap != nil { TerrainPanorama.fadeFoot(&pixels, view: view) }
        if stop.isSet { return nil }
        var chunks: [CGImage] = []
        for x in stride(from: 0, to: width, by: Self.chunkWidth) {
            let w = min(Self.chunkWidth, width - x)
            var part = [UInt32](repeating: 0, count: w * height)
            for y in 0..<height {
                for a in 0..<w { part[y * w + a] = pixels[y * width + x + a] }
            }
            guard let image = Self.makeImage(part, width: w, height: height) else { return nil }
            chunks.append(image)
        }
        let image = PanoramaImage(chunks: chunks, view: view, grid: grid, eyeM: eyeM, latitude: lat, longitude: lon,
                             skylineDeg: skylineDeg, highestDeg: highestDeg, footColor: TerrainPanorama.footColor(pixels, view: view),
                             cover: cover, texture: loadedMap?.texture, preview: preview,
                             mapOnly: loadedMap?.complete == true, map: loadedMap?.surface,
                             strokes: lines.map { PanoramaStrokes($0, loadedMap?.texture) })
        return image
    }

    /// 生成中は次の描画要求を受け付け、同じ画像が表示されているときだけ完成した帯を残す。
    func prefetch(_ panorama: PanoramaImage, target: PanoramaView) async {
        func needed() -> Bool {
            !Task.isCancelled && tiles.needs(panorama, target: target)
        }
        guard needed(), let sequence = matchingSequence(grid: panorama.grid, eyeM: panorama.eyeM, cover: panorama.cover,
                                                       texture: panorama.texture) else { return }
        let (area, first) = PanoramaDetail.padded(target, base: panorama.view)
        let base = panorama.view
        let foot = panorama.footColor
        let lines = PanoramaSequence.Lines(area)
        let worker = Task.detached(priority: .background) { () -> [UInt32]? in
            guard var pixels = sequence.prefetch(area, lines: lines), !Task.isCancelled else { return nil }
            if sequence.texture != nil { TerrainPanorama.fadeFoot(&pixels, view: area, base: base, foot: foot) }
            return pixels
        }
        let pixels = await withTaskCancellationHandler(operation: { await worker.value }, onCancel: { worker.cancel() })
        guard let pixels, needed(), geometry === sequence else { return }
        tiles.save(view: target, pixels: pixels, first: first, lines: lines)
    }

    /// 眺望 `panorama` のうち `view` の範囲だけを、眺望を作ったときの格子から細かく描き直す(`PanoramaDetail`)。
    /// 取り消されたら nil。
    func renderDetail(_ panorama: PanoramaImage, view: PanoramaView, previous: PanoramaDetailImage? = nil) async -> PanoramaDetailImage? {
        let stop = StopFlag()
        return await withTaskCancellationHandler {
            tiles.select(panorama)
            let change = previous.flatMap { PanoramaDetail.update(old: $0.view, next: view) }
            let lines = PanoramaSequence.Lines(view)
            if let update = change, let old = previous?.strokes {
                lines.copy(old.lines, update.oldX, update.oldY, update.newX, update.newY, update.copyWidth, update.copyHeight)
            }
            func render(_ target: PanoramaView, _ dx: Int = 0, _ dy: Int = 0) -> ([UInt32], Int)? {
                if let part = tiles.read(target, lines: lines, dx: dx, dy: dy, cancelled: { stop.isSet }) { return part }
                if stop.isSet { return nil }
                let (area, firstRow) = PanoramaDetail.padded(target, base: panorama.view)
                let added = PanoramaSequence.Lines(area)
                guard var part = drawTerrain(grid: panorama.grid, eyeM: panorama.eyeM, view: area, cover: panorama.cover, texture: panorama.texture,
                                      stop: stop, lines: added) else { return nil }
                lines.copy(added, 0, firstRow, dx, dy, target.width, target.height)
                if panorama.texture != nil {
                    TerrainPanorama.fadeFoot(&part, view: area, base: panorama.view, foot: panorama.footColor)
                }
                if stop.isSet { return nil }
                tiles.save(view: target, pixels: part, first: firstRow, lines: added)
                return (part, firstRow)
            }
            // CGImage と同じデータを参照し、重なる部分はそのまま写す。
            let data: Data
            if let previous, let update = change {
                var joined = Data(count: view.width * view.height * 4)
                joined.withUnsafeMutableBytes { (out: UnsafeMutableRawBufferPointer) in
                    previous.data.withUnsafeBytes { (old: UnsafeRawBufferPointer) in
                        for y in 0..<update.copyHeight {
                            let dest = ((update.newY + y) * view.width + update.newX) * 4
                            let src = ((update.oldY + y) * previous.view.width + update.oldX) * 4
                            out.baseAddress!.advanced(by: dest).copyMemory(from: old.baseAddress!.advanced(by: src),
                                                                        byteCount: update.copyWidth * 4)
                        }
                    }
                }
                for strip in update.strips {
                    let target = strip.view
                    guard let (part, firstRow) = render(target, strip.x, strip.y) else { return nil }
                    joined.withUnsafeMutableBytes { (out: UnsafeMutableRawBufferPointer) in
                        part.withUnsafeBytes { pixels in
                            for y in 0..<target.height {
                                let dest = ((strip.y + y) * view.width + strip.x) * 4
                                let src = (firstRow + y) * target.width * 4
                                out.baseAddress!.advanced(by: dest).copyMemory(from: pixels.baseAddress!.advanced(by: src),
                                                                            byteCount: target.width * 4)
                            }
                        }
                    }
                }
                data = joined
            } else {
                guard let (part, firstRow) = render(view) else { return nil }
                data = part.withUnsafeBufferPointer {
                    Data(bytes: $0.baseAddress!.advanced(by: firstRow * view.width), count: view.width * view.height * 4)
                }
            }
            return Self.makeImage(data, width: view.width, height: view.height).map { PanoramaDetailImage(image: $0, data: data, view: view, strokes: PanoramaStrokes(lines, panorama.texture)) }
        } onCancel: {
            stop.set()
        }
    }

    /// 下書きは列ごとに地形を直接たどり、描き終えた列数を進捗に反映する。
    private func drawPreview(
        grid: PanoramaGrid, eyeM: Double, view: PanoramaView, cover: PanoramaCover?, stop: StopFlag,
        progress: @escaping @Sendable (Double) -> Void
    ) -> [UInt32]? {
        if stop.isSet { return nil }
        let width = view.width
        let height = view.height
        var pixels = [UInt32](repeating: 0, count: width * height)
        let started = Date()
        let workers = min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers)
        // 山や空の割合で列ごとの負荷が違うので、描き終えた処理から次の範囲を引き取る。
        let batch = 96
        let next = ProgressCounter()
        let rendered = ProgressCounter()
        pixels.withUnsafeMutableBufferPointer { buffer in
            let out = buffer
            DispatchQueue.concurrentPerform(iterations: workers) { _ in
                while !stop.isSet {
                    let from = next.add(batch) - batch
                    if from >= width { break }
                    let until = min(width, from + batch)
                    TerrainPanorama.render(grid, eyeM: eyeM, view: view, palette: .view, into: out,
                                           fromX: from, untilX: until, cover: cover, texture: nil)
                    progress(Double(rendered.add(until - from)) / Double(width))
                }
            }
        }
        let elapsedMs = Int(Date().timeIntervalSince(started) * 1000)
        Self.logger.debug("下書きを描きました: \(width)×\(height) 画素、\(elapsedMs) ms")
        return stop.isSet ? nil : pixels
    }

    private func matchingSequence(
        grid: PanoramaGrid, eyeM: Double, cover: PanoramaCover?, texture: PanoramaTexture?
    ) -> PanoramaSequence? {
        guard let geometry, geometry.grid === grid, geometry.eyeM == eyeM,
              geometry.cover === cover, geometry.texture?.id == texture?.id else { return nil }
        return geometry
    }

    /// 本番と拡大画像は同じ描画データを使い、地形と稜線を分けて描く。
    private func drawTerrain(
        grid: PanoramaGrid, eyeM: Double, view: PanoramaView, cover: PanoramaCover?, texture: PanoramaTexture?,
        stop: StopFlag, lines: PanoramaSequence.Lines
    ) -> [UInt32]? {
        if stop.isSet { return nil }
        let sequence = matchingSequence(grid: grid, eyeM: eyeM, cover: cover, texture: texture)
            ?? PanoramaSequence.prepared(grid: grid, eyeM: eyeM, cover: cover, texture: texture)
        geometry = sequence
        // 広い眺望は帯に分け、全周の描画用配列を一度に持たない。
        let bandWidth = 1200
        let width = view.width
        if width <= bandWidth { return drawBand(sequence, view: view, lines: lines, offset: 0, stop: stop) }
        let height = view.height
        var pixels = [UInt32](repeating: 0, count: width * height)
        for x in stride(from: 0, to: width, by: bandWidth) {
            let count = min(bandWidth, width - x)
            let part = PanoramaView(degPerPx: view.degPerPx, topDeg: view.topDeg, bottomDeg: view.bottomDeg,
                                    leftDeg: view.leftDeg + Double(x) * view.degPerPx, spanDeg: Double(count) * view.degPerPx)
            guard let data = drawBand(sequence, view: part, lines: lines, offset: x, stop: stop) else { return nil }
            for y in 0..<height {
                let start = y * width + x
                pixels.replaceSubrange(start..<(start + count), with: data[(y * count)..<((y + 1) * count)])
            }
        }
        return pixels
    }

    private func drawBand(
        _ sequence: PanoramaSequence, view: PanoramaView, lines: PanoramaSequence.Lines, offset: Int, stop: StopFlag
    ) -> [UInt32]? {
        if stop.isSet { return nil }
        let width = view.width
        let n = min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers)
        let frame = sequence.colors(view, workers: n)
        if stop.isSet { return nil }
        var pixels = [UInt32](repeating: 0, count: width * view.height)
        pixels.withUnsafeMutableBufferPointer { buffer in
            let out = buffer
            DispatchQueue.concurrentPerform(iterations: n) { i in
                lines.terrain(frame, out, from: width * i / n, until: width * (i + 1) / n, offset: offset)
            }
        }
        return pixels
    }

    private typealias CoverSample = (data: PanoramaCover.Samples, fresh: Bool)

    /// SQLite の接続をこのアクターだけで使う。
    private actor CoverReader {
        let file: URL
        let datasetId: String
        var source: SurfaceTileSource?

        init(file: URL, datasetId: String) {
            self.file = file
            self.datasetId = datasetId
        }

        func read(lat: Double, ring: PanoramaRing, points: [Double], shift: PanoramaRingShift?, from: RingSource?,
                  stop: StopFlag) -> CoverSample? {
            if Task.isCancelled || stop.isSet { return nil }
            if source == nil { source = SurfaceTileSource(file: file, datasetId: datasetId) }
            guard let surfaceSource = source else { return nil }
            guard let level = PanoramaCover.level(surfaceSource.levels, ring: ring, lat: lat) else { return nil }
            func read(_ points: [Double]) -> PanoramaCover.Samples {
                PanoramaCover.sample(points, level: level, levels: surfaceSource.levels) {
                    surfaceSource.tile($0, level: $1, hillshade: false)
                }
            }
            // 標高を前の計算から写した段は、地表も前に読んだ濃さを写し、前の格子の外になる点だけ読む。
            if let shift, let old = from?.cover {
                var f = shift.bytes(old.forest)
                var w = shift.bytes(old.water)
                var g = shift.bytes(old.gaps)
                var sub: [Double] = []
                sub.reserveCapacity(shift.missing.count * 2)
                for i in shift.missing {
                    sub.append(points[i * 2])
                    sub.append(points[i * 2 + 1])
                }
                let fetched = read(sub)
                for (j, i) in shift.missing.enumerated() {
                    f[i] = fetched.forest[j]
                    w[i] = fetched.water[j]
                    g[i] = fetched.gaps[j]
                }
                return ((f, w, g), false)
            }
            let sampled = read(points)
            return (sampled, shift == nil)
        }
    }

    /// 0xAARRGGBB の画素を CGImage にする。空との境は半透明で、RGB には透明度を掛けていない。
    private static func makeImage(_ pixels: [UInt32], width: Int, height: Int) -> CGImage? {
        makeImage(pixels.withUnsafeBufferPointer { Data(buffer: $0) }, width: width, height: height)
    }

    private static func makeImage(_ data: Data, width: Int, height: Int) -> CGImage? {
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        // 0xAARRGGBB を下位のバイトから並べると、青・緑・赤・透明度の順になる。
        let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.first.rawValue
        return CGImage(
            width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGBitmapInfo(rawValue: bitmapInfo),
            provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent
        )
    }
}

/// 眺望を作るのをやめる旗。取り消されたときと、タイルを読めなかったときに立てる。
private final class StopFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var stopped = false

    var isSet: Bool {
        lock.lock()
        defer { lock.unlock() }
        return stopped
    }

    func set() {
        lock.lock()
        stopped = true
        lock.unlock()
    }
}

private final class ProgressCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0

    func increment() -> Int { add(1) }

    func add(_ value: Int) -> Int {
        lock.lock()
        defer { lock.unlock() }
        count += value
        return count
    }
}
