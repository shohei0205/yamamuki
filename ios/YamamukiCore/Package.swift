// swift-tools-version:5.9
// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

import PackageDescription

// iOS に依存しない山データのロジック(Android 版の core/ に相当)。`swift test` で単体テストできる。
let package = Package(
    name: "YamamukiCore",
    platforms: [.iOS(.v15), .macOS(.v13)],
    products: [
        .library(name: "YamamukiCore", targets: ["YamamukiCore"]),
    ],
    targets: [
        // 地形データ(gsi-terrain)の Zstandard の展開に使う、zstd 1.5.7 の展開部分(BSD ライセンス、LICENSE を参照)。
        // build/single_file_libs/combine.py で 1 つのファイルにまとめたもの。中身は書き換えない。
        .target(name: "CZstd", exclude: ["LICENSE"]),
        .target(name: "YamamukiCore", dependencies: ["CZstd"], resources: [.copy("Resources/peak-land.txt"), .copy("Resources/gsi-coverage.geojson")]),
        .testTarget(name: "YamamukiCoreTests", dependencies: ["YamamukiCore"]),
    ]
)
