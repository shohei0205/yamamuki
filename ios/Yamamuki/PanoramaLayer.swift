// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import CoreGraphics
import CoreText
import os
import SwiftUI
import UIKit
import YamamukiCore

/// 視点から見た 360° の眺望の画像。端末の GPU が一度に扱える幅を超えないよう、横に `PanoramaBuilder.chunkWidth` 画素ずつに分けて持つ。
/// 山が見えるかを確かめるため、作るのに使った格子(`grid`)と目の高さ(`eyeM`)、視点の位置も残す。
struct PanoramaImage {
    let tileOwner = UUID()
    let chunks: [CGImage]
    let view: PanoramaView
    let grid: PanoramaGrid
    let eyeM: Double
    let latitude: Double
    let longitude: Double
    /// 稜線の見上げる角度の目安(`TerrainPanorama.skylineDeg`)。画面の地平線の高さを決めるのに使う。
    let skylineDeg: Double
    /// 最も高い稜線を見上げる角度(°)。拡大中に見上げられる範囲を決めるのに使う。地形が無ければ NaN。
    let highestDeg: Double
    /// 画像のいちばん下の行の平均の色(`TerrainPanorama.footColor`)。画像より下の足もとを塗るのに使う。
    let footColor: UInt32
    /// 地面の塗り分けと、貼った地図。拡大したときに細かく描き直す(`PanoramaBuilder.renderDetail`)のに使う。
    let cover: PanoramaCover?
    let texture: PanoramaTexture?
    /// 本番の眺望ができるまで先に見せる、粗い下書きか。
    var preview = false
    /// 地面をすべて通信して取った地図(`PanoramaMap`)で描けたか。地表データの色が見えないので、出典も地図だけにする。
    var mapOnly = false
    /// 地面に貼った地図の種類。貼っていなければ nil。
    var map: OnlineSurface?
    var strokes: PanoramaStrokes?
}

/// 拡大したときに、画面に見えている範囲(`view`)だけを細かく描き直した画像。360° の画像(`PanoramaImage`)に重ねる。
struct PanoramaDetailImage {
    let image: CGImage
    let data: Data
    let view: PanoramaView
    var strokes: PanoramaStrokes?
}

/// 地形画像の 2 行分の太さで線を重ねる。
struct PanoramaStrokes {
    let lines: PanoramaSequence.Lines
    let opacity: Double
    private let paths: [[Int: Path]]

    init(_ source: PanoramaSequence.Lines, _ texture: PanoramaTexture?) {
        lines = source
        opacity = 1 - (texture?.ridgeShade ?? PanoramaPalette.view.ridgeShade)
        let joined = source.joinedRidges()
        func side(_ x: Int, _ row: Int) -> CGFloat {
            var closest = row
            var distance = 65
            if x >= 0 && x < source.width {
                for item in joined[x] {
                    let other = item >> 6
                    guard abs(other - row) < distance else { continue }
                    closest = other
                    distance = abs(other - row)
                }
            }
            return CGFloat(row + closest) / 128
        }
        paths = stride(from: 0, to: source.width, by: 128).map { first in
            var groups: [Int: Path] = [:]
            for x in first..<min(first + 128, source.width) {
                for item in joined[x] {
                    let row = item >> 6
                    let level = item & 63
                    groups[level, default: Path()].move(to: CGPoint(x: CGFloat(x), y: side(x - 1, row)))
                    groups[level, default: Path()].addLine(to: CGPoint(x: CGFloat(x) + 0.5, y: CGFloat(row) / 64))
                    groups[level, default: Path()].addLine(to: CGPoint(x: CGFloat(x + 1), y: side(x + 1, row)))
                }
            }
            return groups
        }
    }

    func draw(_ context: GraphicsContext, _ rect: CGRect, _ width: CGFloat, _ thickness: CGFloat) {
        let sx = rect.width / CGFloat(lines.width)
        let sy = rect.height / CGFloat(lines.height)
        guard sx > 0 && sy > 0 else { return }
        var layer = context
        layer.clip(to: Path(rect))
        // 詳細画像を待つ間は、引き伸ばした地形の境目に線の中心を寄せる。
        let lift = min(thickness / 2, max(0, sy - thickness / 2))
        layer.translateBy(x: rect.minX, y: rect.minY + thickness / 2 - lift)
        layer.scaleBy(x: sx, y: sy)
        for (index, groups) in paths.enumerated() {
            let left = rect.minX + CGFloat(index * 128) * sx
            if left > width || left + 128 * sx < 0 { continue }
            for (level, path) in groups {
                layer.stroke(path, with: .color(.black.opacity(opacity * Double(level) / 45)), lineWidth: thickness / sy)
            }
        }
    }
}

/// 地形データ(gsi-terrain)の SQLite から、視点の眺望の画像を作る。SQLite は最初に作るときに開く。
/// 視点の周りの格子の標高を計算し(`TerrainPanorama.ringPoints`)、列ごとに見上げる角度をたどって描く。
/// どちらも重いので、画面を描くスレッドとは別のところで、行・列のまとまりごとに並行に計算する。Android 版の PanoramaBuilder と同じ。
/// 地表データ(`surfaceFile`・`surfaceDatasetId`)があれば、格子の点の森林と水域の濃さも読み(`PanoramaCover`)、地面を塗り分ける。
actor PanoramaBuilder {
    private let file: URL
    private let datasetId: String
    private let coverReader: CoverReader?
    private var source: TerrainTileSource?
    /// 地形タイルの補間の準備(三角形分割など)。下書きと本番・並行に計算する処理・段のあいだで共有し、
    /// 作り終えたら `finish()` で捨てる(眺望を出しているあいだ、メモリに残さない)。
    private var meshes: TerrainSurfaceCache?
    // 下書きと本番は別々に呼ばれる。下書きを描く間に本番の最も近い段を先に計算する。
    private typealias RingData = (points: [Double], heights: [Float])
    private var pending: (lat: Double, lon: Double, ring: PanoramaRing, task: Task<RingData?, Never>)?
    /// 眺望を GPU で描く準備。最初に GPU で描くときに作る。使えない・描けなかったら、それからは CPU で描く。
    private var gpuRenderer: PanoramaGpuRenderer?
    private var gpuUnavailable = false
    private var preparingGpu: Task<PanoramaGpuRenderer?, Never>?
    private var geometry: PanoramaSequence?
    private weak var gpuGrid: PanoramaGrid?
    private var gpuInput: PanoramaGpuInput?
    /// 同じ地点では全段、近くで作り直すときには外側の粗い段だけ、前にその場で求めた標高と地表の濃さを使う
    /// (`PanoramaRingShift`)。写したものは入れない(写すたびにぼやけるため)。Android と同じ。
    private var ringSources: [PanoramaRing: RingSource] = [:]
    private struct Tile {
        let view: PanoramaView
        let pixels: [UInt32]
        let first: Int
        let lines: PanoramaSequence.Lines
    }
    private var tiles: [Tile] = []
    private var tileOwner: UUID?
    private var tileGpu = false

    private func saveTile(_ tile: Tile) {
        guard tile.pixels.count <= PanoramaDetail.tilePixels else { return }
        var size = tiles.reduce(tile.pixels.count) { $0 + $1.pixels.count }
        while tiles.count >= 64 || size > PanoramaDetail.tilePixels { size -= tiles.removeLast().pixels.count }
        tiles.insert(tile, at: 0)
    }

    private var initialTerrain: (lat: Double, lon: Double, height: Double)?
    private var lastPreview: (key: PanoramaPreviewKey, image: PanoramaImage)?

    /// 眺望の格子の段を、その場で計算したときの視点と標高、地表の濃さ(読んでいれば)。
    private struct RingSource {
        let lat: Double
        let lon: Double
        let heights: [Float]
        var forest: [UInt8]?
        var water: [UInt8]?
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
    /// `groundM` が nil なら格子の地面の高さを使う。地形データが無い(視点のまわりに無い)・使えるレベルが無い・
    /// タイルを読めない・取り消されたら nil。`progress` には進み具合(0〜1)を、計算しているスレッドから渡す。
    /// `preview` なら、先に見せる粗い下書き(`TerrainPanorama.previewRingsFor(_:)`・`previewView`)を作る。
    /// `gpu` なら、下書きを GPU で描く(使えなければ CPU で描く)。`distanceKm` km より遠くは描かない
    /// (短いほど早く作れる。`TerrainPanorama.ringsFor(distanceKm:)`)。
    /// `map` があれば、地面にその地図を貼る。取れなければ(圏外など)、地表データの色で描く。
    func build(
        lat: Double, lon: Double, groundM: Double?, preview: Bool = false, gpu: Bool = false,
        distanceKm: Int = TerrainPanorama.defaultDistanceKm, map: PanoramaMap? = nil, progress: @escaping @Sendable (Double) -> Void
    ) async -> PanoramaImage? {
        // 並行に計算しているスレッドからも取り消しが分かるよう、旗に移す(Android は行ごとに ensureActive する)。
        let stop = StopFlag()
        return await withTaskCancellationHandler {
            await self.buildNow(lat: lat, lon: lon, groundM: groundM, preview: preview, gpu: gpu, distanceKm: distanceKm, map: map,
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
        lat: Double, lon: Double, groundM: Double?, preview: Bool, gpu: Bool, distanceKm: Int, map: PanoramaMap?, stop: StopFlag,
        progress: @escaping @Sendable (Double) -> Void
    ) async -> PanoramaImage? {
        if source == nil { source = try? TerrainTileSource(file: file, datasetId: datasetId) }
        guard let source, let store = source.store else { return nil }
        // 下書きから作り始めるときは、前の場所の準備を捨てて作り直す。
        if preview || meshes == nil {
            pending?.task.cancel()
            pending = nil
            meshes = TerrainSurfaceCache()
        }
        gpuInput = nil
        guard let meshes else { return nil }
        let key = PanoramaPreviewKey(lat: lat, lon: lon, groundM: groundM, distanceKm: distanceKm, gpu: gpu)
        if preview {
            if map == nil, let cached = lastPreview, cached.key == key, !stop.isSet {
                progress(1)
                return cached.image
            }
            lastPreview = nil
            if gpu && !gpuUnavailable && gpuRenderer == nil && preparingGpu == nil {
                preparingGpu = Task.detached(priority: .userInitiated) { PanoramaGpuRenderer.make() }
            }
        }
        tiles.removeAll()
        let full = TerrainPanorama.ringsFor(distanceKm: distanceKm)
        let rings = preview ? TerrainPanorama.previewRingsFor(full) : full
        var levels: [TerrainLevel] = []
        for ring in rings {
            guard let level = TerrainPanorama.ringLevel(source.levels, ring: ring, lat: lat) else { return nil }
            levels.append(level)
        }
        let workers = min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers)
        // 進み具合は、格子の行を 8 割、描く列を 2 割とみなす。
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
        // 下書きは全段、本番は最初の段ができた後に残りの段を分担する。
        var sampling: [Int: Task<RingData?, Never>] = [:]
        func startRings(from first: Int) {
            guard rings.count - first <= workers else { return }
            for k in first..<rings.count where cached[k] == nil && shifts[k] == nil {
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
        if preview { startRings(from: 0) }
        defer { for task in sampling.values { task.cancel() } }
        for (k, ring) in rings.enumerated() {
            if stop.isSet { return nil }
            if !preview && k == 1 { startRings(from: 1) }
            let n = ring.samples
            if let from = cached[k] {
                heights.append(from.heights)
                if let forest = from.forest, let water = from.water {
                    covers.append(Task { (forest, water, false) })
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
            } else if k == 0, let ready = pending, ready.lat == lat, ready.lon == lon, ready.ring == ring {
                pending = nil
                result = await withTaskCancellationHandler {
                    await ready.task.value
                } onCancel: {
                    ready.task.cancel()
                }
                progress(0.8 * Double(counter.add(n)) / totalRows)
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
        let measured = PanoramaGrid(rings: rings, heights: heights)
        // 視点のまわりに地形データが無ければ(海外、収録の無い島など)、作れなかったことにする。
        guard TerrainPanorama.hasTerrain(measured) else { return nil }
        // 同じ地点では、地形の解像度が変わっても最初の視点を保つ。
        let terrainM: Double
        if let initialTerrain, initialTerrain.lat == lat, initialTerrain.lon == lon {
            terrainM = initialTerrain.height
        } else {
            terrainM = measured.heightAt(0, 0)
            initialTerrain = (lat, lon, terrainM)
        }
        let eyeM = TerrainPanorama.eyeAltitude(groundM, terrainM: terrainM)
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
        let view = TerrainPanorama.fitView(skyline, base: preview ? TerrainPanorama.previewView : PanoramaView(),
                                           lowestDeg: TerrainPanorama.footBottomDeg(measured: measured, lowered: grid, eyeM: eyeM))
        var samples: [CoverSample] = []
        for (k, task) in covers.enumerated() {
            guard let sample = await task.value, !stop.isSet else { break }
            samples.append(sample)
            let ring = rings[k]
            if sample.fresh, var from = ringSources[ring], from.lat == lat, from.lon == lon {
                from.forest = sample.forest
                from.water = sample.water
                ringSources[ring] = from
            }
        }
        if stop.isSet { return nil }
        let cover = samples.count == rings.count
            ? PanoramaCover(rings: rings, forest: samples.map { $0.forest }, water: samples.map { $0.water }) : nil
        let loadedMap = await map?.loaded()
        if stop.isSet { return nil }
        if preview, let ring = full.first, exact(ring) == nil, let level = TerrainPanorama.ringLevel(source.levels, ring: ring, lat: lat) {
            // 下書きの描画と重なる最初の段は、CPU で描くときは 1 つの処理に任せる。
            let task = Task.detached(priority: .userInitiated) {
                let cancelled = StopFlag()
                return await withTaskCancellationHandler {
                    Self.sampleRing(lat: lat, lon: lon, ring: ring, level: level, store: store,
                                    meshes: meshes, workers: gpu ? min(2, workers) : 1, stop: cancelled, rowDone: {})
                } onCancel: {
                    cancelled.set()
                }
            }
            pending = (lat, lon, ring, task)
        }
        let width = view.width
        let height = view.height
        if preview && gpu, let task = preparingGpu {
            let renderer = await task.value
            if preparingGpu == task {
                preparingGpu = nil
                setRenderer(renderer)
            }
            if stop.isSet { return nil }
        }
        let lines = preview ? nil : PanoramaSequence.Lines(view)
        guard var pixels = draw(grid: grid, eyeM: eyeM, view: view, cover: cover, texture: loadedMap?.texture, gpu: gpu, stop: stop,
                                prepare: !preview, lines: lines, progress: progress) else { return nil }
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
                             skylineDeg: TerrainPanorama.skylineDeg(skyline), highestDeg: skyline.max() ?? .nan, footColor: TerrainPanorama.footColor(pixels, view: view),
                             cover: cover, texture: loadedMap?.texture, preview: preview,
                             mapOnly: loadedMap?.complete == true, map: loadedMap?.surface,
                             strokes: lines.map { PanoramaStrokes($0, loadedMap?.texture) })
        // 移動に合わせて補間した格子や、地表を読み込めなかった画像は次回作り直す。
        if preview, map == nil, coverReader == nil || cover != nil, !gpu || gpuInput != nil,
           rings.allSatisfy({ exact($0) != nil }) {
            lastPreview = (key, image)
        }
        return image
    }

    /// 生成中は次の描画要求を受け付け、同じ画像が表示されているときだけ完成した帯を残す。
    func prefetch(_ panorama: PanoramaImage, target: PanoramaView, gpu: Bool) async {
        func needed() -> Bool {
            tileOwner == panorama.tileOwner && tileGpu == gpu && !Task.isCancelled &&
                !tiles.contains { PanoramaDetail.tileOffset($0.view, target: target) != nil }
        }
        guard needed(), let sequence = geometry, sequence.grid === panorama.grid, sequence.eyeM == panorama.eyeM,
              sequence.cover === panorama.cover, sequence.texture?.id == panorama.texture?.id else { return }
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
        saveTile(Tile(view: target, pixels: pixels, first: first, lines: lines))
    }

    /// 眺望 `panorama` のうち `view` の範囲だけを、眺望を作ったときの格子から細かく描き直す(`PanoramaDetail`)。
    /// 取り消されたら nil。
    func renderDetail(_ panorama: PanoramaImage, view: PanoramaView, gpu: Bool, previous: PanoramaDetailImage? = nil) async -> PanoramaDetailImage? {
        let stop = StopFlag()
        return await withTaskCancellationHandler {
            if tileOwner != panorama.tileOwner || tileGpu != gpu {
                tiles.removeAll()
                tileOwner = panorama.tileOwner
                tileGpu = gpu
            }
            let change = previous.flatMap { PanoramaDetail.update(old: $0.view, next: view, gpu: gpu) }
            let lines = PanoramaSequence.Lines(view)
            if let update = change, let old = previous?.strokes {
                lines.copy(old.lines, update.oldX, update.oldY, update.newX, update.newY, update.copyWidth, update.copyHeight)
            }
            func render(_ target: PanoramaView, _ dx: Int = 0, _ dy: Int = 0) -> ([UInt32], Int)? {
                if previous == nil || change != nil || !gpu {
                    for tile in tiles {
                        guard let (x, y) = PanoramaDetail.tileOffset(tile.view, target: target) else { continue }
                        lines.copy(tile.lines, x, tile.first + y, dx, dy, target.width, target.height)
                        if tile.view.width == target.width { return (tile.pixels, tile.first + y) }
                        var part: [UInt32] = []
                        part.reserveCapacity(target.width * target.height)
                        for row in 0..<target.height {
                            if stop.isSet { return nil }
                            let start = (tile.first + y + row) * tile.view.width + x
                            part.append(contentsOf: tile.pixels[start..<(start + target.width)])
                        }
                        return (part, 0)
                    }
                }
                let (area, firstRow) = PanoramaDetail.padded(target, base: panorama.view)
                let added = PanoramaSequence.Lines(area)
                guard var part = draw(grid: panorama.grid, eyeM: panorama.eyeM, view: area, cover: panorama.cover, texture: panorama.texture,
                                      gpu: gpu, stop: stop, prepare: true, lines: added) else { return nil }
                lines.copy(added, 0, firstRow, dx, dy, target.width, target.height)
                if panorama.texture != nil {
                    TerrainPanorama.fadeFoot(&part, view: area, base: panorama.view, foot: panorama.footColor)
                }
                if stop.isSet { return nil }
                saveTile(Tile(view: target, pixels: part, first: firstRow, lines: added))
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

    /// `view` の範囲の画像(0xAARRGGBB)を描く。`gpu` が有効でも、稜線を分けるときは CPU で描く。取り消されたら nil。
    private func draw(
        grid: PanoramaGrid, eyeM: Double, view: PanoramaView, cover: PanoramaCover?, texture: PanoramaTexture?, gpu: Bool, stop: StopFlag,
        prepare: Bool = false, lines: PanoramaSequence.Lines? = nil, lineOffset: Int = 0,
        progress: @escaping @Sendable (Double) -> Void = { _ in }
    ) -> [UInt32]? {
        if stop.isSet { return nil }
        let width = view.width
        let height = view.height
        var pixels = [UInt32](repeating: 0, count: width * height)
        let started = Date()
        // 広い眺望は帯に分け、転送用の区間を一度に持ちすぎないようにする。
        if prepare && width > 1200 {
            for x in stride(from: 0, to: width, by: 1200) {
                let count = min(1200, width - x)
                let part = PanoramaView(degPerPx: view.degPerPx, topDeg: view.topDeg, bottomDeg: view.bottomDeg,
                                        leftDeg: view.leftDeg + Double(x) * view.degPerPx, spanDeg: Double(count) * view.degPerPx)
                guard let data = draw(grid: grid, eyeM: eyeM, view: part, cover: cover, texture: texture,
                                      gpu: gpu, stop: stop, prepare: true, lines: lines, lineOffset: x) else { return nil }
                for y in 0..<height {
                    let start = y * width + x
                    pixels.replaceSubrange(start..<(start + count), with: data[(y * count)..<((y + 1) * count)])
                }
                progress(0.8 + 0.2 * Double(x + count) / Double(width))
            }
            return pixels
        }
        let frame: PanoramaSequence.Colors?
        if prepare {
            if geometry?.grid !== grid || geometry?.eyeM != eyeM || geometry?.cover !== cover || geometry?.texture?.id != texture?.id {
                geometry = PanoramaSequence.prepared(grid: grid, eyeM: eyeM, cover: cover, texture: texture)
            }
            frame = geometry?.colors(view, workers: min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers))
        } else {
            frame = nil
        }
        if stop.isSet { return nil }
        if let frame, let lines {
            let n = min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers)
            pixels.withUnsafeMutableBufferPointer { buffer in
                let out = buffer
                DispatchQueue.concurrentPerform(iterations: n) { i in
                    lines.terrain(frame, out, from: width * i / n, until: width * (i + 1) / n, offset: lineOffset)
                }
            }
            progress(1)
            return pixels
        }
        var onGpu = false
        if gpu, let renderer = gpuRendererIfAvailable() {
            let input: PanoramaGpuInput
            if let frame {
                input = PanoramaGpuInput(view: view, ridgeShade: frame.shade)
            } else if gpuGrid === grid, let gpuInput {
                input = gpuInput.changingView(view)
            } else {
                input = PanoramaGpuInput(grid: grid, eyeM: eyeM, view: view, palette: .view, cover: cover, texture: texture)
            }
            gpuGrid = frame == nil ? grid : nil
            gpuInput = input
            let workers = min(max(ProcessInfo.processInfo.activeProcessorCount, 1), Self.maxWorkers)
            onGpu = pixels.withUnsafeMutableBufferPointer { renderer.render(input, into: $0, frame: frame, workers: workers) }
            if !onGpu {
                Self.logger.error("GPU で眺望を描けないので、CPU で描きます")
                gpuInput = nil
                gpuUnavailable = true
            }
        }
        if onGpu {
            progress(1)
        } else {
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
                        if let frame {
                            frame.draw(out, from: from, until: until)
                        } else {
                            TerrainPanorama.render(grid, eyeM: eyeM, view: view, palette: .view, into: out,
                                                   fromX: from, untilX: until, cover: cover, texture: texture)
                        }
                        progress(0.8 + 0.2 * Double(rendered.add(until - from)) / Double(width))
                    }
                }
            }
        }
        let elapsedMs = Int(Date().timeIntervalSince(started) * 1000)
        Self.logger.debug("眺望を\(onGpu ? "GPU" : "CPU", privacy: .public)で描きました: \(width)×\(height) 画素、\(elapsedMs) ms")
        return stop.isSet ? nil : pixels
    }

    /// GPU で描く準備。初めて呼ばれたときに作る。使えなければ nil。
    private func gpuRendererIfAvailable() -> PanoramaGpuRenderer? {
        if gpuUnavailable { return nil }
        if gpuRenderer == nil { setRenderer(PanoramaGpuRenderer.make()) }
        return gpuRenderer
    }

    private func setRenderer(_ renderer: PanoramaGpuRenderer?) {
        gpuRenderer = renderer
        if let gpuRenderer {
            Self.logger.info("GPU で眺望を描きます: \(gpuRenderer.deviceName, privacy: .public)")
        } else {
            Self.logger.error("GPU を使えないので、眺望は CPU で描きます")
            gpuUnavailable = true
        }
    }

    /// 作り終えた(本番まで作った・途中でやめた)ら呼ぶ。補間の準備を捨てる。
    func finish() {
        pending?.task.cancel()
        pending = nil
        meshes = nil
    }

    private typealias CoverSample = (forest: [UInt8], water: [UInt8], fresh: Bool)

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
            func read(_ points: [Double]) -> (forest: [UInt8], water: [UInt8]) {
                PanoramaCover.sample(points, level: level) { surfaceSource.tile($0, level: level, hillshade: false) }
            }
            // 標高を前の計算から写した段は、地表も前に読んだ濃さを写し、前の格子の外になる点だけ読む。
            if let shift, let from, let oldForest = from.forest, let oldWater = from.water {
                var f = shift.bytes(oldForest)
                var w = shift.bytes(oldWater)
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
                }
                return (f, w, false)
            }
            let sampled = read(points)
            return (sampled.forest, sampled.water, shift == nil)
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

/// 眺望の画像と、見えている山を持つ。入ったとき・視点が変わったとき・「更新」を押したときに作り直す。
@MainActor
final class PanoramaModel: ObservableObject {
    /// 眺望の画像。作るまでは nil(作り直している間は前の画像を残す)。
    @Published private(set) var image: PanoramaImage? {
        didSet { clearDetail() }
    }
    /// 拡大しているときに、`image` に重ねる細かい画像。拡大していなければ nil。
    @Published private(set) var detail: PanoramaDetailImage?
    /// 細かく描き直したい範囲。描いているあいだに拡大をやめたら nil になり、できた画像を使わない。
    private var detailRequest: (view: PanoramaView, gpu: Bool)?
    private var detailTask: Task<Void, Never>?
    private var prefetchTask: Task<Void, Never>?
    /// 作っている途中の進み具合(0〜1)。作っていなければ nil。
    @Published private(set) var progress: Double?
    /// この場所の地形データが無く、眺望を作れなかった。
    @Published private(set) var failed = false
    /// 眺望で見えている山(出す順)。
    @Published private(set) var visible: [PanoramaPeak] = []
    /// 画像を作り直すたびに変わる番号。見えている山を選び直すきっかけにする。
    @Published private(set) var imageId = 0
    /// 地表データ(森林・水域)で地面を塗り分けている。出典に地表データも添える。地面がすべて地図(地理院タイル)になったら、
    /// 地表データの色は見えないので添えない。
    var withSurface: Bool { surfaceUsed && image?.mapOnly != true }
    /// 地面を塗り分ける地表データがある。
    @Published private var surfaceUsed = false

    /// 眺望を作るのに要る、今の画面の状態。
    struct Request: Equatable {
        /// 地形データのファイルと、SQLite の中のデータセットの ID、版。眺望を出さないときは nil。
        var file: URL?
        var datasetId: String?
        var version: String?
        /// 地面を森林・水域で塗り分ける地表データのファイルと、データセットの ID、版。無ければ nil(標高だけで塗る)。
        var surfaceFile: URL?
        var surfaceDatasetId: String?
        var surfaceVersion: String?
        /// 視点。検索した山から見るときはその山頂。
        var latitude: Double?
        var longitude: Double?
        /// 山頂から見るときの標高。
        var groundM: Double?
        /// 検索した山の ID。山が変わったら作り直す。
        var viewpointId: String?
        /// 「更新」を押した回数。押すたびに作り直す。
        var refresh = 0
        /// 下書きを GPU で描く(設定のハードウェアアクセラレーション)。変えても作り直さず、次に作るときから使う。
        var gpu = false
        /// 眺望を描く最も遠い距離(km、設定の「眺望の距離」)。変えたら作り直す。
        var distanceKm = TerrainPanorama.defaultDistanceKm
        /// 地面に貼る、通信して取る地図。無ければ nil(地表データの色で塗る)。変えたら作り直す。
        var online: OnlineSurface?

        /// 作り直すきっかけ。歩いて位置が変わっただけでは作り直さないよう、位置そのものは入れない。
        fileprivate var trigger: [String?] {
            [file?.path, datasetId, version, surfaceFile?.path, surfaceDatasetId, surfaceVersion, viewpointId, String(refresh),
             latitude == nil ? nil : "located", String(distanceKm), online?.id]
        }

        /// きっかけが同じなら同じとみなす(位置が変わるたびに、作っている途中の眺望を取り消さない)。
        static func == (a: Request, b: Request) -> Bool { a.trigger == b.trigger }
    }

    private var builder: PanoramaBuilder?
    private var builderKey: [String?] = []
    private var lastTrigger: [String?] = []
    private var generation = 0
    /// 作っている途中の眺望(下書きか本番)。右下のボタンで取り消すのに使う。
    private var buildTask: Task<PanoramaImage?, Never>?
    /// 右下のボタンで、作るのをやめた。
    private var userCancelled = false
    /// 最後に作り終えた眺望と、そのときの地形・地表データ、検索した山、「更新」の回数。
    /// 2D と 3D を行き来したとき、近くなら作り直さずに使う。
    private var cached: (key: [String?], viewpointId: String?, refresh: Int, distanceKm: Int, online: OnlineSurface?, image: PanoramaImage)?
    /// 前の眺望をそのまま使う、視点のずれの上限(m)。Android と同じ。
    private static let reuseM = 30.0
    private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "PanoramaLayer")

    /// 作っている眺望を取り消す(時間のかかる端末向け)。下書きができていればそれで確定し、まだなら何も描かない
    /// (前の場所の眺望を残さない)。「更新」を押すまで作り直さない。Android と同じ。
    func cancel() {
        guard progress != nil, let buildTask else { return }
        userCancelled = true
        buildTask.cancel()
    }

    /// `body` で眺望を作る。`cancel()` か呼び出し元のタスクの取り消しで途中でやめる(やめたら nil)。
    private func run(_ body: @escaping @MainActor () async -> PanoramaImage?) async -> PanoramaImage? {
        let work = Task { @MainActor in await body() }
        buildTask = work
        defer { buildTask = nil }
        return await withTaskCancellationHandler {
            await work.value
        } onCancel: {
            work.cancel()
        }
    }

    /// 画面の状態が変わるたびに呼ぶ。作り直すきっかけが変わったときだけ作る。呼び出し元のタスクが取り消されたらやめる。
    /// - Parameter onlineClient: 通信して取る地図のタイルを取るもの。
    func update(_ request: Request, onlineClient: OnlineSurfaceClient) async {
        let key = [request.file?.path, request.datasetId, request.version, request.surfaceFile?.path, request.surfaceDatasetId,
                   request.surfaceVersion]
        if key != builderKey {
            builderKey = key
            image = nil
            imageId += 1
            visible = []
            failed = false
            lastTrigger = []
            surfaceUsed = request.file != nil && request.surfaceFile != nil
            if let file = request.file, let datasetId = request.datasetId {
                builder = PanoramaBuilder(file: file, datasetId: datasetId, surfaceFile: request.surfaceFile,
                                          surfaceDatasetId: request.surfaceDatasetId)
            } else {
                builder = nil
            }
        }
        guard let builder, let lat = request.latitude, let lon = request.longitude, request.trigger != lastTrigger else { return }
        lastTrigger = request.trigger
        // 2D から戻ったときなど、同じデータ・同じ山で「更新」も押しておらず、前に作った地点から 30m 以内なら、
        // 前の眺望をそのまま出す。
        if let cached, cached.key == key, cached.viewpointId == request.viewpointId, cached.refresh == request.refresh,
           cached.distanceKm == request.distanceKm, cached.online == request.online,
           GeoMath.distanceKm(cached.image.latitude, cached.image.longitude, lat, lon) * 1000 <= Self.reuseM {
            generation += 1
            progress = nil
            image = cached.image
            imageId += 1
            failed = false
            return
        }
        generation += 1
        let current = generation
        userCancelled = false
        var previewShown = false
        progress = 0
        // 時間のかかる端末でも早めに見られるよう、粗い下書きを先に作って出し、本番ができたら差し替える。
        // 進み具合は、下書きに 15 % を当てる(PC で測った計算時間の比の目安)。Android と同じ。
        let previewShare = 0.15
        // 下書きは地図を待たずに地表データの色で描き、そのあいだに本番の地面に貼る地図を取る。
        let map = request.online.map { online in
            PanoramaMap(client: onlineClient, surface: online, lat: lat, lon: lon,
                        reachKm: TerrainPanorama.ringsFor(distanceKm: request.distanceKm).map(\.halfKm).max() ?? 0)
        }
        defer { map?.cancel() }
        var built = await run {
            await builder.build(lat: lat, lon: lon, groundM: request.groundM, preview: true, gpu: request.gpu,
                                distanceKm: request.distanceKm) { value in
                Task { @MainActor [weak self] in
                    if self?.generation == current, let now = self?.progress { self?.progress = max(now, previewShare * value) }
                }
            }
        }
        guard current == generation else { return }
        if let preview = built, !Task.isCancelled, !userCancelled {
            image = preview
            imageId += 1
            failed = false
            previewShown = true
            built = await run {
                await builder.build(lat: lat, lon: lon, groundM: request.groundM, gpu: request.gpu,
                                    distanceKm: request.distanceKm, map: map) { value in
                    Task { @MainActor [weak self] in
                        if self?.generation == current, let now = self?.progress {
                            self?.progress = max(now, previewShare + (1 - previewShare) * value)
                        }
                    }
                }
            }
            guard current == generation else { return }
        }
        // 補間の準備は、眺望を出しているあいだメモリに残さない。
        await builder.finish()
        progress = nil
        if userCancelled {
            // 右下のボタンで取り消したときは、下書きができていればそれで確定し、まだなら何も描かない。
            userCancelled = false
            if !previewShown {
                image = nil
                imageId += 1
            }
            failed = false
            return
        }
        if Task.isCancelled {
            // 途中でやめたときは、次に呼ばれたときに作り直す。
            lastTrigger = []
            return
        }
        if let built {
            image = built
            imageId += 1
            failed = false
            cached = (key, request.viewpointId, request.refresh, request.distanceKm, request.online, built)
        } else if previewShown {
            // 下書きを出したあとに本番だけ作れなかったとき(細かい段のタイルが無いなど)は、下書きを残し、
            // 「地形データがありません」は出さない。Android と同じ。
            logger.warning("本番の眺望を作れなかったので、下書きを残します")
            failed = false
        } else {
            logger.warning("眺望を作れませんでした")
            failed = true
        }
    }

    private func clearDetail() {
        detailRequest = nil
        detailTask?.cancel()
        detailTask = nil
        prefetchTask?.cancel()
        prefetchTask = nil
        if detail != nil { detail = nil }
    }

    /// 描画中は取り消さず、完了するたびに最新の範囲だけを読み直す。
    func updateDetail(_ view: PanoramaView?, gpu: Bool) {
        guard let view, let image, let builder else {
            clearDetail()
            return
        }
        detailRequest = (view, gpu)
        prefetchTask?.cancel()
        prefetchTask = nil
        guard detailTask == nil, detail?.view != view else { return }
        detailTask = Task {
            // 取り消した場合は clearDetail がすでに片付けている。次の眺望の処理には触れない。
            defer { if !Task.isCancelled { detailTask = nil } }
            while !Task.isCancelled, let request = detailRequest, request.view != detail?.view {
                let old = detail?.view
                guard let built = await builder.renderDetail(image, view: request.view, gpu: request.gpu, previous: detail),
                      !Task.isCancelled else { return }
                detail = built
                guard detailRequest?.view == request.view else { continue }
                let targets = PanoramaDetail.prefetch(image.view, old: old, current: request.view)
                guard !targets.isEmpty else { continue }
                prefetchTask = Task {
                    for target in targets {
                        if Task.isCancelled { return }
                        await builder.prefetch(image, target: target, gpu: request.gpu)
                    }
                }
            }
        }
    }

    #if PROMO_EXPORT
    /// 方位 `center` のまわり `spanDeg` を、360° の画像の `factor` 倍の細かさで描く。動画に書き出すとき(`PanoramaExport`)に使う。
    func exportDetail(center: Double, spanDeg: Double, factor: Int, gpu: Bool) async -> PanoramaDetailImage? {
        guard let image, let builder else { return nil }
        // 360° の画像と画素の境をそろえる(`PanoramaDetail.view` と同じ)。
        func snap(_ deg: Double) -> Double { (deg / image.view.degPerPx).rounded() * image.view.degPerPx }
        let view = PanoramaView(degPerPx: image.view.degPerPx / Double(factor), topDeg: image.view.topDeg, bottomDeg: image.view.bottomDeg,
                                leftDeg: Heading.normalize(snap(center - spanDeg / 2)), spanDeg: min(snap(spanDeg), 360))
        return await builder.renderDetail(image, view: view, gpu: gpu)
    }
    #endif

    /// 画像を作った場所から見て、地形に隠れていない山を選び直す。
    func updateVisible(_ mountains: [Mountain]) async {
        guard let image else {
            visible = []
            return
        }
        // 画面を描くスレッドとは別のところで計算する。山の一覧が変わって呼び直されたら、前の計算を途中でやめる。
        let task = Task.detached(priority: .userInitiated) {
            let seen = mountains.map { $0.seen(fromLatitude: image.latitude, longitude: image.longitude) }
                .filter { $0.distanceKm <= min(TerrainPanorama.maxDistanceKm, image.grid.reachKm) }
            // 足もとのすぐ近くの山(谷川岳のオキノ耳から 0.3 km のトマノ耳など)も、画像の範囲に入れば札を付ける。
            return TerrainPanorama.visiblePeaks(image.grid, eyeM: image.eyeM, peaks: seen, view: image.view) { Task.isCancelled }
        }
        let result = await withTaskCancellationHandler {
            await task.value
        } onCancel: {
            task.cancel()
        }
        if !Task.isCancelled { visible = result }
    }
}

/// 眺望の上に重ねる部品の置き方。Android の PanoramaChrome と同じ。
struct PanoramaChrome {
    /// 最上部に空の色の帯を敷くか。
    let skyBand: Bool
    /// 方位目盛りの幅が画面の幅に占める割合。中央に置く。
    let tapeShare: CGFloat
    /// 方位と標高の札の上端。方位目盛りはそのすぐ上に置く。
    let readoutTop: CGFloat
    /// 山名の札を置ける上端。
    let labelTop: CGFloat
    /// 画面の下端から、左右の下の丸いボタンの列の上端までの高さ。横画面プレビューには無いので nil。
    let buttonsHeight: CGFloat?
    /// 画面下端の余白(ホームバーなど)や下部の部品の分だけ、山名の札の下限を上げる高さ。
    var insetBottom: CGFloat = 0
    /// 方位目盛りと、方位と標高の札を描く倍率。縦画面では 1 のまま使い、横画面プレビューと動画の書き出し(`PanoramaExport`)では小さくする。
    var tapeZoom: CGFloat = 1
    /// 稜線の目安を置く高さ(`PanoramaScreen.horizonY`)。
    var skylineRatio = PanoramaScreen.skylineRatio

    /// 方位目盛りの下端から、方位と標高の札までの間(`drawHeadingReadout` が空ける)。
    static let readoutGap: CGFloat = 4

    /// 縦画面。ヘッダーの下に方位目盛り、その下に札を出す。`buttonsHeight` は、画面の下端から左右の下のボタンの列の上端までの高さ。
    static func portrait(buttonsHeight: CGFloat) -> PanoramaChrome {
        PanoramaChrome(
            skyBand: true, tapeShare: 1, readoutTop: CGFloat(DialGeometry.headerHeight + DialGeometry.tapeHeight) + readoutGap,
            labelTop: CGFloat(DialGeometry.chartTop), buttonsHeight: buttonsHeight)
    }
}

/// 眺望の山名の札の、前に描いたときからの続きの状態。描くたびに書き換えるが、画面を作り直すきっかけにはしない。
@MainActor
final class PanoramaLabelState {
    /// 山名のまわりの、タップを受ける幅。文字だけの小さな札でも押しやすいように広めにとる。
    private static let touch = 12.0

    let tracker = PanoramaLabelTracker()
    /// 最後に描いた札のうち、タップを受けるもの(出す順)。
    fileprivate(set) var hits: [(box: CGRect, mountain: Mountain)] = []

    /// 札の少し外側までを含めて、`point` にある札の山を探す。
    func mountain(at point: CGPoint) -> Mountain? {
        let boxes = hits.map {
            PanoramaLabels.Area(left: Double($0.box.minX), top: Double($0.box.minY), right: Double($0.box.maxX), bottom: Double($0.box.maxY))
        }
        return PanoramaLabels.nearest(boxes, x: Double(point.x), y: Double(point.y), reach: Self.touch).map { hits[$0].mountain }
    }
}

/// 眺望の画像を、端末の向き `headingDeg` が画面の中央に来るように描き、見えている山に山名の札を付ける。
/// 画面の幅に入る方位の幅は `fovDeg`。縦は `verticalScale` 倍に強調し、地平線は稜線の目安が
/// 画面の中ほどに来る高さに置く。札は `PanoramaLabelTracker` で出し入れをなめらかにし、半分より濃く見えているものだけ
/// タップできる(`onMountainTap`)。札の外をタップすると `onBackgroundTap` を呼ぶ。
/// 上部にはヘディングアップの方位盤と同じ方位目盛りと、方位と標高(`altitudeM`。分からなければ出さない)の札を出す。
/// 目盛りの幅は `fovDeg` に合わせ、目盛りの方位と眺望の方位をそろえる。これらの置き方は `chrome` で決める(横画面プレビューでは
/// 目盛りを画面の中央に狭めて出す)。Android 版の PanoramaScene と同じ。
struct PanoramaSceneView: View {
    let image: PanoramaImage?
    /// 時間帯ごとの空と山肌の見た目。画像の空は透明なので後ろに空を描き、地面には色を重ねる(画像は作り直さない)。
    let tone: PanoramaTone
    /// `image` に重ねる、拡大して見えている範囲の細かい画像。
    let detail: PanoramaDetailImage?
    /// `image` を作り直すたびに変わる番号。
    let imageId: Int
    let visible: [PanoramaPeak]
    let headingDeg: Double
    let fovDeg: Double
    /// 拡大中に、景色を上下にずらす角度(`PanoramaAim.tiltDeg`)。
    var tiltDeg = 0.0
    /// ピンチするまでと比べた倍率(`PanoramaFrame.zoom`)。大きいほど、画面の中央に近い山の名前を先に出す(`PanoramaFocus`)。
    var zoom = 1.0
    let verticalScale: Double
    let altitudeM: Double?
    let maxPeaks: Int
    let textScale: Double
    let chrome: PanoramaChrome
    /// 一本指で横と縦に動かした量。一度ピンチしたら、全部の指を離すまで呼ばない(Android と同じ)。
    let onSwipe: (Double, Double) -> Void
    /// ピンチの、直前からの倍率と、二本指の中点の前と今の位置(この View の左上が原点)。方位の幅が変わったかを返す(限界に当たっていれば false)。
    let onZoom: (Double, CGPoint, CGPoint) -> Bool
    /// 拡大して見えている範囲を細かく描き直す。拡大していなければ nil で呼ぶ。
    let onDetail: (PanoramaView?) -> Void
    let onMountainTap: (Mountain) -> Void
    /// 最初の指が触れたとき(true)と、すべての指が離れたとき(false)に呼ぶ。
    var onTouch: (Bool) -> Void = { _ in }
    let fling: FlingRunner
    /// 手動モードか。方位モードではスワイプで向きを変えないので、その慣性も付けない(拡縮には付ける)。
    let canFling: () -> Bool
    /// 山名の札の外をタップしたとき。
    var onBackgroundTap: () -> Void = {}
    /// 指の操作を受け取るか。動画に書き出すとき(`PanoramaExport`)は受け取らない。
    var interactive = true

    /// 札の状態。動画の書き出しのように 1 コマずつ描くときは、同じものを渡し続け、`labelTimeMs` にそのコマの時刻を渡す。
    var labelState: PanoramaLabelState
    /// 札の濃さを決める時刻(ミリ秒)。nil なら端末の時計を使い、変わっている途中は画面の更新ごとに描き直す。
    var labelTimeMs: Double?

    @Environment(\.displayScale) private var displayScale
    /// 札の濃さや位置が変わっている途中か。
    @State private var labelsAnimating = false

    /// 細かく描き直すきっかけ。
    private struct DetailKey: Equatable {
        let imageId: Int
        let view: PanoramaView?
    }

    /// 山名の文字・線と、その縁取りの色。夜は、明るい文字を紺で縁取る。
    private var labelText: Color { tone.dark ? Color(hex: 0xF2F5FA) : Color(hex: 0x2E3A40) }
    private var labelHalo: Color { tone.dark ? Color(hex: 0x0B1533) : .white }
    private static let leader: CGFloat = 10
    /// 札を出し始める、画面の横の端からの距離。端を行き来して点滅しないようにする。
    private static let labelEdgeMargin = 8.0
    /// 山頂が画面の横の端からこれだけ外に出るまで、消えかけの札を描く。
    private static let labelOutside = 80.0
    /// 眺望の画像の下端から、足もとを一様な色に変えるまでの高さ。
    private static let footFade: CGFloat = 48
    /// 山名の文字のまわりの余白。文字の縁取りが収まる幅にする。
    private static let padX: CGFloat = 3
    private static let padY: CGFloat = 1
    /// 山名の文字の縁取りの太さ。
    private static let halo: CGFloat = 1.6
    private static let tagMark = Color(hex: 0xE08A00)
    /// タグの印の幅と、山名との間。どちらも文字の行の高さに対する比。
    private static let tagMarkWidth: CGFloat = 0.65
    private static let tagMarkGap: CGFloat = 0.12

    var body: some View {
        GeometryReader { geometry in
            let size = geometry.size
            TimelineView(.animation(paused: labelTimeMs != nil || !labelsAnimating)) { _ in
                // 止まっているあいだの `TimelineView` の時刻は進まないので、描くときの時計を読む。
                let labels = layout(size, nowMs: labelTimeMs ?? CACurrentMediaTime() * 1000)
                Canvas { context, size in
                    draw(&context, size: size, labels: labels)
                }
                .clipped() // 拡大してもステータスバーの裏に地形を描かない。
                .onChange(of: image != nil && labelState.tracker.animating) { labelsAnimating = $0 }
                .onAppear { labelsAnimating = image != nil && labelState.tracker.animating }
            }
            .overlay {
                if interactive {
                    DialTouchSurface(
                        originBottom: DialGeometry.originBottom,
                        fling: fling,
                        canFling: canFling,
                        pansVertically: { zoom > 1 },
                        onPan: { dx, dy, _ in onSwipe(dx, dy) },
                        onTransform: { scale, _, from, to, _ in
                            // 中点は、画面の下端から `originBottom` 上の中央を原点にして届く。
                            func point(_ p: PlanOffset) -> CGPoint {
                                CGPoint(x: size.width / 2 + p.x, y: size.height - DialGeometry.originBottom + p.y)
                            }
                            return onZoom(scale, point(from), point(to))
                        },
                        onTouch: onTouch
                    ) { point in
                        if let mountain = labelState.mountain(at: point) {
                            onMountainTap(mountain)
                        } else {
                            onBackgroundTap()
                        }
                    }
                }
            }
            .onAppear { onDetail(detailView(size)) }
            .onChange(of: DetailKey(imageId: imageId, view: detailView(size))) { onDetail($0.view) }
            .onDisappear { onDetail(nil) }
        }
    }

    /// 今の向きと拡大に合わせて細かく描く範囲。拡大していない・粗い下書きのときは nil。
    private func detailView(_ size: CGSize) -> PanoramaView? {
        guard let image, !image.preview else { return nil }
        let s = screen(size)
        let scale = Double(displayScale)
        let pixels = PanoramaScreen(widthPx: s.widthPx * scale, headingDeg: s.headingDeg, pxPerDeg: s.pxPerDeg * scale,
                                    horizonY: s.horizonY * scale, verticalScale: s.verticalScale)
        return PanoramaDetail.view(base: image.view, screen: pixels, heightPx: Double(size.height) * scale, current: detail?.view)
    }

    /// 札 1 枚。
    private struct Label {
        let mountain: Mountain
        let text: LabelText
        let peak: CGPoint
        let box: CGRect
        /// 山頂へ線を引き、点を描くか(`PanoramaLabels.Placed.pointer`)。
        let pointer: Bool
        let alpha: Double
    }

    /// 札の山名と、その大きさ。
    private struct LabelText {
        let line: CTLine
        let tagged: Bool
        let width: CGFloat
        let height: CGFloat
        let ascent: CGFloat
        /// タグの印のために、山名の左に空ける幅。
        let markSpace: CGFloat
    }

    /// 山名の文字を測る。タグ(「日本百名山」など)のある山は、少し大きい太字にする。
    private func labelText(_ name: String, tagged: Bool) -> LabelText {
        let font = UIFont.systemFont(ofSize: (tagged ? 14 : 13) * textScale, weight: tagged ? .bold : .medium)
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: name, attributes: [
            .font: font,
            // 縁と文字を別の色で描けるよう、色は描くときに決める。
            NSAttributedString.Key(kCTForegroundColorFromContextAttributeName as String): true,
        ]))
        var ascent: CGFloat = 0, descent: CGFloat = 0
        let width = CGFloat(CTLineGetTypographicBounds(line, &ascent, &descent, nil))
        let height = ascent + descent
        return LabelText(line: line, tagged: tagged, width: width, height: height, ascent: ascent,
                         markSpace: tagged ? height * (Self.tagMarkWidth + Self.tagMarkGap) : 0)
    }

    private func screen(_ size: CGSize) -> PanoramaScreen {
        // 描画だけは、バネで一時的に広がったり狭まったりする幅をそのまま使う。
        let pxPerDeg = Double(size.width) / fovDeg
        let horizonY = baseHorizonY(size, pxPerDeg: pxPerDeg) + tiltDeg * pxPerDeg * verticalScale
        return PanoramaScreen(widthPx: Double(size.width), headingDeg: headingDeg, pxPerDeg: pxPerDeg, horizonY: horizonY,
                              verticalScale: verticalScale)
    }

    /// 景色を上下にずらす前の、地平線の高さ(画素)。
    private func baseHorizonY(_ size: CGSize, pxPerDeg: Double) -> Double {
        PanoramaScreen.horizonY(heightPx: Double(size.height), verticalPxPerDeg: pxPerDeg * verticalScale,
                                skylineDeg: image?.skylineDeg ?? .nan, skylineRatio: chrome.skylineRatio)
    }

    /// 画面に入る山の札を、出す順に測って並べる。
    private func layout(_ size: CGSize, nowMs: Double) -> [Label] {
        guard image != nil, size.width > 0 else {
            labelState.hits = []
            return []
        }
        let screen = screen(size)
        // 画面の端から出た札が消えきるまでは、少し外の山も渡す。
        let half = screen.fovDeg / 2 + max(5, Self.labelOutside / screen.pxPerDeg)
        let near = visible.filter { abs(Heading.delta(headingDeg, $0.peak.bearingDeg)) < half }
        // 拡大中は、画面の中央に近い山ほど先にする。
        let halfWidth = Double(size.width) / 2
        let shown = PanoramaFocus.order(near.map { p in
            PanoramaFocus.Peak(
                priority: p.priority,
                distance: hypot(screen.x(p.peak.bearingDeg) - halfWidth, screen.y(p.angleDeg) - Double(size.height) / 2) / halfWidth,
                shown: labelState.tracker.isShown(p.peak.mountain.id))
        }, zoom: zoom).map { near[$0] }
        let texts = shown.map { labelText($0.peak.mountain.name, tagged: !$0.peak.mountain.displayTags.isEmpty) }
        // 札の高さは、タグの有無によらず背の高い方(タグのある山)にそろえる。ばらばらだと、重ねるときにわずかに足りず段が余分に空く。
        let rowHeight = labelText("山", tagged: true).height // 高さを測るだけ。文言チェック対象外
        let candidates = zip(shown, texts).map { (p, text) in
            PanoramaLabels.Candidate(
                x: screen.x(p.peak.bearingDeg),
                bottom: screen.y(p.angleDeg) - Double(Self.leader),
                width: Double(text.width + text.markSpace + Self.padX * 2),
                height: Double(max(text.height, rowHeight) + Self.padY * 2),
                peakY: screen.y(p.angleDeg)
            )
        }
        // 札は上の方位の目盛りと、左右の丸いボタンに重ねない。
        let buttonAreas = chrome.buttonsHeight.map { height -> [PanoramaLabels.Area] in
            let top = Double(size.height - height), side = Double(DialView.mapButtonMargin + DialView.mapButtonSize)
            return [
                PanoramaLabels.Area(left: 0, top: top, right: side, bottom: Double(size.height)),
                PanoramaLabels.Area(left: Double(size.width) - side, top: top, right: Double(size.width), bottom: Double(size.height)),
            ]
        } ?? []
        let placedLabels = labelState.tracker.update(
            nowMs: nowMs, ids: shown.map(\.peak.mountain.id), candidates: candidates, widthPx: Double(size.width), maxCount: maxPeaks,
            // 上下に動かしただけでは並べ直さない(向きを変えたときと同じ)よう、ずらす前の地平線の高さを使う。
            layoutKey: [screen.pxPerDeg, baseHorizonY(size, pxPerDeg: screen.pxPerDeg), Double(size.width), Double(size.height), textScale],
            edgeMargin: Self.labelEdgeMargin,
            minTop: Double(chrome.labelTop), maxBottom: Double(size.height - chrome.insetBottom) - DialGeometry.originBottom,
            avoid: buttonAreas,
            // 縦画面の最上部は不透明な帯に隠れる。
            // 見下ろしているときは、方位目盛りの裏に入った遠くの山の札を、目盛りの下に並べない(見たい手前の景色を隠すため)。
            visibleTop: tiltDeg < 0 ? Double(chrome.labelTop) : chrome.skyBand ? DialGeometry.headerHeight : 0
        )
        let labels = placedLabels.map { placed in
            let c = candidates[placed.index]
            let p = shown[placed.index]
            return Label(
                mountain: p.peak.mountain,
                text: texts[placed.index],
                peak: CGPoint(x: c.x, y: c.peakY),
                box: CGRect(x: c.x - c.width / 2, y: placed.bottom - c.height, width: c.width, height: c.height),
                pointer: placed.pointer,
                alpha: placed.alpha
            )
        }
        // 消えかけの札はタップを受けない。
        labelState.hits = zip(placedLabels, labels).filter { $0.0.tappable }.map { ($0.1.box, $0.1.mountain) }
        return labels
    }

    private func draw(_ context: inout GraphicsContext, size: CGSize, labels: [Label]) {
        let view = image?.view ?? PanoramaView()
        drawSky(context, size: size)
        defer {
            if chrome.skyBand { drawSkyBand(context, size: size) }
            drawTape(context, size: size)
        }
        guard let image else { return }
        let screen = screen(size)
        let ridgeWidth = PanoramaDetail.ridgeWidth(base: view, requested: detailView(size), screen: screen, displayScale: Double(displayScale))
        let scale = screen.pxPerDeg * view.degPerPx
        let top = CGFloat(screen.y(view.topDeg)).rounded()
        let bottom = CGFloat(screen.y(view.bottomDeg)).rounded()
        let fullWidth = 360 * screen.pxPerDeg
        let detailArea = detail.map { d -> CGRect in
            let left = screen.x(d.view.leftDeg + d.view.spanDeg / 2) - d.view.spanDeg / 2 * screen.pxPerDeg
            let minX = left.rounded(), minY = screen.y(d.view.topDeg).rounded()
            return CGRect(x: minX, y: minY, width: (left + d.view.spanDeg * screen.pxPerDeg).rounded() - minX,
                          height: screen.y(d.view.bottomDeg).rounded() - minY)
        }
        func drawGround(_ context: inout GraphicsContext) {
            // 細かく描き直した画像の空も透明なので、重ねる所には粗い画像を描かない(粗い稜線が空に透けて見えるため)。
            var base = context
            if let detailArea { base.clip(to: Path(detailArea), options: .inverse) }
            var chunkStart = 0
            for chunk in image.chunks {
                let left0 = screen.x(Double(chunkStart) * view.degPerPx)
                let resolved = context.resolve(Image(decorative: chunk, scale: 1).resizable().interpolation(.low))
                for turn in -1...1 {
                    let left = left0 + Double(turn) * fullWidth
                    let right = left + Double(chunk.width) * scale
                    if right < 0 || left > Double(size.width) { continue }
                    let rect = CGRect(x: left, y: top, width: right - left, height: bottom - top)
                    base.draw(resolved, in: rect)
                    // 画像の下より下は、いちばん下の行を引き伸ばして足元の地面にする(その上に一様な色を重ねて縦縞を消す)。
                    if bottom < size.height, let row = chunk.cropping(to: CGRect(x: 0, y: chunk.height - 1, width: chunk.width, height: 1)) {
                        let floor = context.resolve(Image(decorative: row, scale: 1).resizable().interpolation(.low))
                        base.draw(floor, in: CGRect(x: left, y: bottom, width: right - left, height: size.height - bottom + 1))
                    }
                }
                chunkStart += chunk.width
            }
            if let strokes = image.strokes {
                for turn in -1...1 {
                    let left = screen.x(view.leftDeg) + Double(turn) * fullWidth
                    strokes.draw(base, CGRect(x: left, y: top, width: fullWidth, height: bottom - top), size.width, CGFloat(ridgeWidth))
                }
            }
            // 拡大しているときは、細かく描き直した範囲を重ねる。
            if let detail, let detailArea {
                context.draw(context.resolve(Image(decorative: detail.image, scale: 1).resizable().interpolation(.low)), in: detailArea)
                detail.strokes?.draw(context, detailArea, size.width, CGFloat(ridgeWidth))
            }
            // 画像の下端から `footFade` のあいだに、引き伸ばした行の色から足もとの一様な色へ変え、その下は一様な色で塗る。
            // 1 行を引き伸ばしたままだと、列ごとの色の違いが縦縞の壁に見えるため。Android と同じ。
            if bottom < size.height {
                let foot = Color(hex: image.footColor & 0xFFFFFF)
                let fadeEnd = bottom + Self.footFade
                context.fill(
                    Path(CGRect(x: 0, y: bottom, width: size.width, height: Self.footFade)),
                    with: .linearGradient(Gradient(colors: [foot.opacity(0), foot]),
                                          startPoint: CGPoint(x: 0, y: bottom), endPoint: CGPoint(x: 0, y: fadeEnd))
                )
                if fadeEnd < size.height {
                    context.fill(Path(CGRect(x: 0, y: fadeEnd, width: size.width, height: size.height - fadeEnd)), with: .color(foot))
                }
            }
        }
        if tone.groundTintAlpha == 0 {
            drawGround(&context)
        } else {
            // 地面だけに時間帯の色を重ねる。透明な空に色が付かないよう、別の層に描いてから重ねる。
            context.drawLayer { layer in
                drawGround(&layer)
                layer.blendMode = .sourceAtop
                layer.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(hex: tone.groundTint).opacity(tone.groundTintAlpha)))
            }
        }
        // 線と山頂の点は、山名より先にまとめて描く。山名には下地が無いので、山名に重なる部分は描かない。Android と同じ。
        var lines = context
        if !labels.isEmpty {
            var boxArea = Path()
            for label in labels { boxArea.addPath(Path(roundedRect: label.box, cornerRadius: 4)) }
            lines.clip(to: boxArea, options: .inverse)
        }
        // 大きく拡大していて札が山頂のすぐ下にあるときは、線も山頂の点も描かない。
        for label in labels where label.pointer {
            // 線は札の近い方の端まで引く(札が山頂より下にあるときは下へ)。
            var leader = Path()
            leader.move(to: label.peak)
            leader.addLine(to: CGPoint(x: label.peak.x, y: min(max(label.peak.y, label.box.minY), label.box.maxY)))
            lines.stroke(leader, with: .color(labelText.opacity(0.8 * label.alpha)), lineWidth: 1)
            lines.fill(Path(ellipseIn: CGRect(x: label.peak.x - 2.5, y: label.peak.y - 2.5, width: 5, height: 5)),
                       with: .color(labelText.opacity(0.8 * label.alpha)))
        }
        for label in labels {
            drawLabel(context, label)
        }
    }

    /// 山名の札 1 枚。景色を隠さないよう下地は敷かず、空でも山肌でも読めるように文字を白く縁取る。
    /// タグのある山は、色だけに頼らず見分けられるよう、山名の左に金色の三角の印を付ける(文字も太字にしてある)。
    private func drawLabel(_ context: GraphicsContext, _ label: Label) {
        let text = label.text
        let left = label.box.minX + Self.padX
        if text.tagged {
            let width = text.height * Self.tagMarkWidth
            let half = width * 0.43
            var mark = Path()
            mark.move(to: CGPoint(x: left, y: label.box.midY + half))
            mark.addLine(to: CGPoint(x: left + width / 2, y: label.box.midY - half))
            mark.addLine(to: CGPoint(x: left + width, y: label.box.midY + half))
            mark.closeSubpath()
            context.stroke(mark, with: .color(labelHalo.opacity(label.alpha)), style: StrokeStyle(lineWidth: Self.halo * 2, lineJoin: .round))
            context.fill(mark, with: .color(Self.tagMark.opacity(label.alpha)))
        }
        // SwiftUI の Text は縁取れないので、Core Text で縁と文字を順に描く。
        context.withCGContext { cg in
            cg.setAlpha(label.alpha)
            // 画面は下向きが正、文字は上向きが正なので、文字だけ上下を返す。
            cg.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
            let origin = CGPoint(x: left + text.markSpace, y: label.box.midY - text.height / 2 + text.ascent)
            cg.setLineWidth(Self.halo * 2)
            cg.setLineJoin(.round)
            cg.setStrokeColor(UIColor(labelHalo).cgColor)
            cg.setTextDrawingMode(.stroke)
            cg.textPosition = origin
            CTLineDraw(text.line, cg)
            cg.setFillColor(UIColor(labelText).cgColor)
            cg.setTextDrawingMode(.fill)
            cg.textPosition = origin
            CTLineDraw(text.line, cg)
        }
    }

    /// 画像の後ろの空を描く。夜は星も散らす。Android の drawSky と同じ。
    private func drawSky(_ context: GraphicsContext, size: CGSize) {
        let screen = screen(size)
        guard let low = tone.skyStops.first, let high = tone.skyStops.last else { return }
        let span = high.elevationDeg - low.elevationDeg
        let stops = tone.skyStops.reversed().map {
            Gradient.Stop(color: Color(hex: $0.rgb), location: CGFloat((high.elevationDeg - $0.elevationDeg) / span))
        }
        context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
            Gradient(stops: stops), startPoint: CGPoint(x: 0, y: screen.y(high.elevationDeg)), endPoint: CGPoint(x: 0, y: screen.y(low.elevationDeg))))
        guard tone.dark else { return }
        for star in PanoramaStars.all {
            let y = screen.y(star.elevationDeg)
            guard y >= 0, y <= Double(size.height) else { continue }
            let x = screen.x(star.bearingDeg)
            guard x >= 0, x <= Double(size.width) else { continue }
            context.fill(Path(ellipseIn: CGRect(x: x - star.radius, y: y - star.radius, width: star.radius * 2, height: star.radius * 2)),
                         with: .color(.white.opacity(star.alpha)))
        }
    }

    /// 縦画面の最上部、方位盤のヘッダーと同じ高さに敷く、空の色だけの不透明な帯。配布版ではこの上に広告を出し、眺望は帯の下から見せる。
    /// ステータスバーの裏の色から、帯のすぐ下に見える空の色へなだらかにつなぎ、境目を目立たせない。Android の drawSkyBand と同じ。
    private func drawSkyBand(_ context: GraphicsContext, size: CGSize) {
        let height = CGFloat(DialGeometry.headerHeight)
        let screen = screen(size)
        let belowDeg = (screen.horizonY - Double(height)) / (screen.pxPerDeg * screen.verticalScale)
        let below = Color(hex: tone.sky(belowDeg) & 0xFFFFFF)
        context.fill(Path(CGRect(x: 0, y: 0, width: size.width, height: height)),
                     with: .linearGradient(Gradient(colors: [Color(hex: tone.bandTop), below]), startPoint: .zero, endPoint: CGPoint(x: 0, y: height)))
    }

    /// `chrome` の位置に、方位目盛りと、方位と標高の札を描く(ヘディングアップの方位盤と同じ見た目)。
    /// 目盛りの幅が画面より狭いときも、目盛りの方位の真下にその方位の景色が来る。
    private func drawTape(_ context: GraphicsContext, size: CGSize) {
        var tape = context
        let tapeHeight = CGFloat(DialGeometry.tapeHeight)
        let zoom = chrome.tapeZoom
        let tapeSize = CGSize(width: size.width * chrome.tapeShare / zoom, height: size.height / zoom)
        tape.translateBy(x: size.width * (1 - chrome.tapeShare) / 2, y: chrome.readoutTop - (PanoramaChrome.readoutGap + tapeHeight) * zoom)
        tape.scaleBy(x: zoom, y: zoom)
        drawHeadingTape(tape, size: tapeSize, tapeHeight: tapeHeight, headingDeg: headingDeg,
                        spanDeg: screen(size).fovDeg * Double(chrome.tapeShare), dark: tone.dark)
        drawHeadingReadout(tape, size: tapeSize, tapeHeight: tapeHeight, headingDeg: headingDeg, altitudeM: altitudeM,
                           fontSize: CGFloat(15 * textScale), panelOpacity: 0.5, dark: tone.dark)
    }
}

/// 方位盤の状態(設定・地形データ・視点・「更新」の回数)を見て、眺望を作り直させる。画面には何も描かない。
/// 地形データを選んでいるかを `DialModel.setPanorama` にも伝え、手動位置モードをやめさせ、山を見える遠さまで読ませる。
struct PanoramaDriver: View {
    @ObservedObject var model: DialModel
    @ObservedObject var surface: SurfaceDataModel
    @ObservedObject var panorama: PanoramaModel
    let refresh: Int

    /// 見えている山を選び直すきっかけ。画像か山の一覧が変わったとき。
    private struct VisibleKey: Equatable {
        let imageId: Int
        let mountains: [Mountain]
    }

    var body: some View {
        Color.clear
            .allowsHitTesting(false)
            .task(id: active) { model.setPanorama(active) }
            .task(id: request) { await panorama.update(request, onlineClient: model.onlineSurfaceClient) }
            .task(id: VisibleKey(imageId: panorama.imageId, mountains: model.mountains.map(\.mountain))) {
                await panorama.updateVisible(model.mountains.map(\.mountain))
            }
    }

    /// 眺望に使う地形データを取得済み。
    private var active: Bool { request.file != nil }

    /// 眺望に使う地形データ。選んでいるタイプで「眺望（3D）」をオンにしていればそのタイプの地形(カタログの terrain の
    /// 役割)、開発用のアプリで地形データ(gsi-terrain)を直接選んでいればその種類。
    private var dataset: SurfaceDataset? {
        let settings = model.settings
        guard settings.showSurface else { return nil }
        if let type = settings.surfaceType {
            return settings.showPanorama ? surface.types.first { $0.type == type }?.terrain : nil
        }
        return settings.surfaceDataset.kind == .terrain ? settings.surfaceDataset : nil
    }

    /// 眺望の地面を森林・水域で塗り分ける地表データ。タイプを選んでいればそのタイプの地表、地形を直接選んでいれば
    /// 取得済みのタイプの地表(細かい方)。無ければ標高だけで塗る。
    private var coverDataset: SurfaceDataset? {
        guard dataset != nil else { return nil }
        let current: SurfaceDataset?
        if let type = model.settings.surfaceType {
            current = surface.types.first { $0.type == type }?.current
        } else {
            current = surface.types.last { $0.current != nil }?.current
        }
        return current?.kind == .surface ? current : nil
    }

    private var request: PanoramaModel.Request {
        let dataset = self.dataset
        let installed = dataset.flatMap { surface.installedData[$0] }
        let cover = coverDataset
        let coverInstalled = cover.flatMap { surface.installedData[$0] }
        let observer = model.observer
        return PanoramaModel.Request(
            file: dataset.flatMap { d in installed.map { _ in surface.databaseFile(d) } },
            datasetId: installed?.datasetId,
            version: installed?.version,
            surfaceFile: cover.flatMap { d in coverInstalled.map { _ in surface.databaseFile(d) } },
            surfaceDatasetId: coverInstalled?.datasetId,
            surfaceVersion: coverInstalled?.version,
            latitude: observer?.latitude,
            longitude: observer?.longitude,
            groundM: model.viewpoint?.elevationM,
            viewpointId: model.viewpoint?.id,
            refresh: refresh,
            gpu: model.settings.hardwareAcceleration,
            distanceKm: model.settings.panoramaDistanceKm,
            online: model.settings.onlineSurface
        )
    }
}
