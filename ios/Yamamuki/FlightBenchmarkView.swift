// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

#if DEBUG
import MetalKit
import os
import SwiftUI
import YamamukiCore

private let logger = Logger(subsystem: "io.github.shohei0205.yamamuki", category: "benchmark")

/// 飛行ベンチマーク。眺望の画像(`PanoramaImage`)を作ったときの格子と地表・地図を GPU に渡し、地点のまわりを回り込む飛行
/// (`BenchmarkFlight`)を毎コマ描いて、かかった時間を測る。Android の BenchmarkRenderer と同じ。
@MainActor final class FlightBenchmark: NSObject, ObservableObject, MTKViewDelegate {
    /// 1 秒ごとの計測。
    struct Snapshot {
        let meter: FrameMeter.Snapshot
        let system: SystemMeter.Load
        let width, height, triangles: Int
        let seconds: Double
        let lap: Int
        /// 出している山名の数と、その計算にかかった 1 コマの時間(ミリ秒)。
        let labels: Int
        let labelMs: Double
    }

    /// 計測の集計。GPU の完了は別のスレッドで届く。
    private final class Meter: @unchecked Sendable {
        private let lock = NSLock()
        private var meter = FrameMeter()
        func update<T>(_ body: (inout FrameMeter) -> T) -> T {
            lock.lock()
            defer { lock.unlock() }
            return body(&meter)
        }
    }

    private struct Prepared: @unchecked Sendable {
        let renderer: DroneRenderer
        let terrain: DroneTerrain
        let flight: BenchmarkFlight
    }

    private struct FoundPeaks: @unchecked Sendable { let peaks: DronePeaks }

    @Published private(set) var snapshot: Snapshot?
    @Published private(set) var failed = false
    /// 地形の用意ができたら、描く GPU。
    @Published private(set) var device: MTLDevice?

    private let image: PanoramaImage
    private let headingDeg: Double
    private let tone: PanoramaTone
    private let mountains: [Mountain]
    private let maxPeaks: Int
    private let textScale: Double
    private var labels: BenchmarkLabels?
    /// 札を重ねない、計測欄・閉じるボタン・出典の、画面での位置。
    private var covered: [String: PanoramaLabels.Area] = [:]
    private var labelSeconds = 0.0, labelFrames = 0, labelCount = 0
    private var prepared: Prepared?
    private let meter = Meter()
    private let system = SystemMeter()
    private var last: CFTimeInterval?
    private var seconds = 0.0
    private var pilot = BenchmarkPilot()
    /// スワイプ中の指の横の位置。
    private var dragX: Double?
    private var reportedAt = 0.0

    /// 山名を `mountains` から `maxPeaks` 件まで、文字の大きさ `textScale` で出す。
    init(image: PanoramaImage, headingDeg: Double, tone: PanoramaTone, mountains: [Mountain], maxPeaks: Int, textScale: Double) {
        self.mountains = mountains
        self.maxPeaks = maxPeaks
        self.textScale = textScale
        self.image = image
        self.headingDeg = headingDeg
        self.tone = tone
    }

    func prepare() async {
        guard prepared == nil, !failed else { return }
        let grid = image.grid, cover = image.cover, source = image.texture, heading = headingDeg, tone = tone
        do {
            let made = try await Task.detached(priority: .userInitiated) {
                let terrain = DroneTerrain(grid)
                // 上空からは足もとの細かい地図は要らないので、広い方から 4 枚だけ使う。Android と同じ。
                let texture = source.map {
                    PanoramaTexture(layers: Array($0.layers.suffix(4)), shadeStrength: $0.shadeStrength, ridgeShade: $0.ridgeShade)
                }
                return Prepared(
                    renderer: try DroneRenderer(terrain: terrain, cover: cover, texture: texture, tone: tone, oversample: 1),
                    terrain: terrain, flight: BenchmarkFlight(headingDeg: heading) { terrain.groundM(east: $0, north: $1) })
            }.value
            prepared = made
            device = made.renderer.device
            // 山頂を調べるのに時間がかかるので、飛行を始めてから山名を足す。
            let mountains = mountains, latitude = image.latitude, longitude = image.longitude
            let found = await Task.detached(priority: .userInitiated) {
                FoundPeaks(peaks: DronePeaks(mountains, terrain: made.terrain, latitude: latitude, longitude: longitude))
            }.value
            labels = BenchmarkLabels(peaks: found.peaks, dark: tone.dark, textScale: textScale, maxCount: maxPeaks)
        } catch {
            fail(error)
        }
    }

    private func fail(_ error: Error) {
        logger.error("飛行ベンチマークを描けません: \(String(describing: error))")
        failed = true
    }

    /// 左右のスワイプで、指が横の位置 `x` へ動いた。`size` は画面の大きさ。
    func drag(to x: Double, in size: CGSize) {
        pilot.drag(fraction: (x - (dragX ?? x)) / size.width, aspect: size.width / size.height)
        dragX = x
    }

    /// 指を離した。`remaining` は、そのまま滑ると進む距離。
    func release(remaining: Double, in size: CGSize) {
        dragX = nil
        pilot.release(fractionPerSecond: remaining / BenchmarkPilot.glideSeconds / size.width, aspect: size.width / size.height)
    }

    /// 途中で取り消されたスワイプの位置を、次に持ち越さない。
    func endDrag() { dragX = nil }

    func toggle() { pilot.toggle() }

    /// `key` の部品の画面での位置を覚え、山名の札を重ねないようにする。
    func cover(_ key: String, _ frame: CGRect) {
        covered[key] = PanoramaLabels.Area(left: frame.minX, top: frame.minY, right: frame.maxX, bottom: frame.maxY)
    }

    func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {}

    func draw(in view: MTKView) {
        guard let prepared, !failed else { return }
        let began = CACurrentMediaTime()
        let interval = last.map { began - $0 } ?? 0
        last = began
        // 裏に回っていたあいだは進めない。
        if interval <= 1 {
            seconds += interval
            pilot.advance(interval)
        }
        let size = view.drawableSize
        guard size.width >= 1, size.height >= 1 else { return }
        let renderer = prepared.renderer
        do {
            try renderer.resize(width: Int(size.width), height: Int(size.height))
            let camera = prepared.flight.camera(at: pilot.time, aspect: size.width / size.height, turnDeg: pilot.turnDeg)
            let commands = try renderer.makeCommands()
            try renderer.drawScene(camera, commands)
            var sprites: [DroneRenderer.Sprite] = []
            if let labels {
                let started = CACurrentMediaTime()
                sprites = try labels.sprites(camera, size: view.bounds.size, scale: size.width / view.bounds.width, time: seconds,
                                             avoid: Array(covered.values), renderer: renderer)
                labelSeconds += CACurrentMediaTime() - started
                labelFrames += 1
                labelCount = sprites.count / 3
            }
            // 画面が空くのを待つ時間は、CPU の仕事に数えない。
            let waiting = CACurrentMediaTime()
            guard let drawable = view.currentDrawable else { return }
            let waited = CACurrentMediaTime() - waiting
            try renderer.finish(camera, commands, to: drawable.texture, sprites: sprites)
            commands.present(drawable)
            commands.addCompletedHandler { [meter] in
                let ms = ($0.gpuEndTime - $0.gpuStartTime) * 1000
                meter.update { $0.addGpu(ms: ms) }
            }
            commands.commit()
            let cpuMs = (CACurrentMediaTime() - began - waited) * 1000
            meter.update { $0.add(interval: interval, cpuMs: cpuMs) }
        } catch {
            fail(error)
            return
        }
        if seconds - reportedAt >= 1 {
            reportedAt = seconds
            if let value = meter.update({ $0.take() }) {
                snapshot = Snapshot(meter: value, system: system.read(), width: renderer.width, height: renderer.height,
                                    triangles: renderer.triangles, seconds: seconds,
                                    lap: Int(pilot.time / BenchmarkFlight.seconds) + 1,
                                    labels: labelCount, labelMs: labelSeconds * 1000 / Double(max(1, labelFrames)))
                (labelSeconds, labelFrames) = (0, 0)
            }
        }
    }
}

/// アプリ全体の負荷を測る。
final class SystemMeter {
    /// `cpuPercent` は 1 コアを使い切って 100%。`thermal` は発熱の文言。
    struct Load {
        let cpuPercent, memoryMB: Int
        let thermal: String
    }

    private var cpu = SystemMeter.cpuSeconds()
    private var wall = CACurrentMediaTime()

    func read() -> Load {
        let cpu = Self.cpuSeconds(), wall = CACurrentMediaTime()
        defer { (self.cpu, self.wall) = (cpu, wall) }
        return Load(cpuPercent: Int(((cpu - self.cpu) / max(0.001, wall - self.wall) * 100).rounded()), memoryMB: Self.memoryMB(),
                    thermal: Self.thermalText())
    }

    private static func cpuSeconds() -> Double {
        var usage = rusage()
        getrusage(RUSAGE_SELF, &usage)
        func seconds(_ t: timeval) -> Double { Double(t.tv_sec) + Double(t.tv_usec) / 1e6 }
        return seconds(usage.ru_utime) + seconds(usage.ru_stime)
    }

    /// Xcode のメモリの表示と同じ値(phys_footprint)。
    private static func memoryMB() -> Int {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) }
        }
        return result == KERN_SUCCESS ? Int(info.phys_footprint / (1024 * 1024)) : 0
    }

    private static func thermalText() -> String {
        switch ProcessInfo.processInfo.thermalState {
        case .nominal: return Strings.text("benchmark_thermal_normal")
        case .fair: return Strings.text("benchmark_thermal_light")
        case .serious: return Strings.text("benchmark_thermal_high")
        default: return Strings.text("benchmark_thermal_critical")
        }
    }
}

/// 飛行ベンチマークの画面。閉じるまで飛行を繰り返し、性能を重ねて出す。左右のスワイプで地点のまわりを回り、タップで飛行を止める・続ける。
/// `attribution` は、描いているデータの出典。
struct FlightBenchmarkView: View {
    @ObservedObject var benchmark: FlightBenchmark
    /// スワイプ中か。途中で取り消されても false に戻る。
    @GestureState private var dragging = false
    let attribution: String
    let onClose: () -> Void

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let device = benchmark.device, !benchmark.failed {
                GeometryReader { proxy in
                    BenchmarkMetalView(device: device, benchmark: benchmark)
                        .contentShape(Rectangle())
                        .onTapGesture { benchmark.toggle() }
                        .gesture(
                            DragGesture(minimumDistance: 10)
                                .updating($dragging) { _, state, _ in state = true }
                                .onChanged { benchmark.drag(to: $0.location.x, in: proxy.size) }
                                .onEnded {
                                    benchmark.release(remaining: $0.predictedEndTranslation.width - $0.translation.width, in: proxy.size)
                                })
                }
                .ignoresSafeArea()
                .onChange(of: dragging) { if !$0 { benchmark.endDrag() } }
            }
            if benchmark.failed || benchmark.snapshot == nil {
                Text(Strings.text(benchmark.failed ? "benchmark_unavailable" : "benchmark_preparing"))
                    .foregroundStyle(.white)
                    .modifier(BenchmarkPanelStyle())
            }
            VStack {
                HStack(alignment: .top) {
                    if let snapshot = benchmark.snapshot, !benchmark.failed { panel(snapshot).background(cover("panel")) }
                    Spacer(minLength: 8)
                    Button(action: onClose) { BenchmarkButtonLabel(systemImage: "xmark", color: Color(white: 0.37)) }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Strings.text("common_close"))
                        .accessibilityIdentifier("benchmarkClose")
                        .background(cover("close"))
                }
                Spacer()
                HStack {
                    Spacer()
                    Text(attribution).font(.caption2.weight(.medium)).foregroundStyle(.white).shadow(color: .black, radius: 2)
                        .multilineTextAlignment(.trailing)
                        .background(cover("credit"))
                }
            }
            .padding(8)
        }
        .task { await benchmark.prepare() }
    }

    /// 部品の位置を `benchmark` に伝える、見えない背景。
    private func cover(_ key: String) -> some View {
        GeometryReader { proxy in
            let frame = proxy.frame(in: .global)
            Color.clear.onAppear { benchmark.cover(key, frame) }.onChange(of: frame) { benchmark.cover(key, $0) }
        }
    }

    private func panel(_ s: FlightBenchmark.Snapshot) -> some View {
        let m = s.meter
        let gpu = m.gpuMs.flatMap { ms in m.gpuPercent.map { Strings.format("benchmark_load_value", ms, Int($0.rounded())) } }
        let rows = [
            (Strings.text("benchmark_fps"), Strings.format("benchmark_fps_value", m.fps, m.averageFps, m.lowFps)),
            (Strings.text("benchmark_frame"), Strings.format("benchmark_frame_value", m.frameMs, m.worstMs)),
            (Strings.text("benchmark_gpu"), gpu ?? Strings.text("benchmark_unmeasured")),
            (Strings.text("benchmark_cpu"), Strings.format("benchmark_load_value", m.cpuMs, s.system.cpuPercent)),
            (Strings.text("benchmark_labels"), Strings.format("benchmark_labels_value", s.labels, s.labelMs)),
            (Strings.text("benchmark_memory"), Strings.format("benchmark_memory_value", s.system.memoryMB)),
            (Strings.text("benchmark_thermal"), s.system.thermal),
            (Strings.text("benchmark_size"), Strings.format("benchmark_size_value", s.width, s.height, s.triangles / 10_000)),
            (Strings.text("benchmark_elapsed"),
             Strings.format("benchmark_elapsed_value", Int(s.seconds), s.lap)),
        ]
        return VStack(alignment: .leading, spacing: 2) {
            ForEach(rows, id: \.0) { label, value in
                HStack(spacing: 6) {
                    Text(label).foregroundStyle(.white.opacity(0.7)).frame(width: 40, alignment: .leading)
                    Text(value).foregroundStyle(.white)
                }
            }
        }
        // 数字が変わっても幅が揺れないよう、数字の幅をそろえる。
        .font(.system(size: 12).monospacedDigit())
        .modifier(BenchmarkPanelStyle())
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("benchmarkPanel")
    }
}

/// 飛行ベンチマークを始める・閉じるボタンの見た目。ほかの丸いボタンより小さくする。
struct BenchmarkButtonLabel: View {
    let systemImage: String
    let color: Color

    var body: some View {
        Image(systemName: systemImage)
            .font(.system(size: 20, weight: .medium))
            .foregroundStyle(color)
            .frame(width: 44, height: 44)
            .background(Circle().fill(Color.white))
            .shadow(color: .black.opacity(0.2), radius: 4, y: 2)
    }
}

private struct BenchmarkPanelStyle: ViewModifier {
    func body(content: Content) -> some View {
        content.padding(.horizontal, 10).padding(.vertical, 6)
            .background(RoundedRectangle(cornerRadius: 8).fill(Color.black.opacity(0.55)))
    }
}

private struct BenchmarkMetalView: UIViewRepresentable {
    let device: MTLDevice
    let benchmark: FlightBenchmark

    func makeUIView(context: Context) -> MTKView {
        let view = MTKView(frame: .zero, device: device)
        view.colorPixelFormat = .bgra8Unorm
        view.preferredFramesPerSecond = UIScreen.main.maximumFramesPerSecond
        view.delegate = benchmark
        return view
    }

    func updateUIView(_ view: MTKView, context: Context) {}
}
#endif
