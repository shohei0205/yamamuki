# 地形データ（試作）

yamamuki-data が作っている全国の地形データ（gsi-terrain）を読み、方位盤の背景に標高の色と陰影を描く試作です。開発用のビルドだけで選べます。

## データ

- 国土地理院の標高タイル（DEM10B）を加工して作ったデータで、地表データと同じ SQLite の入れ物（`yamamuki-sqlite` 版1、manifest は版6）に入っています。
- データセットの種類（`datasets.kind`）は `terrain`、形式の版は 1 です。タイルは `terrain_levels` と `terrain_tiles` の表にあり、符号化方式は `natural-controls-v1` です。
- 形式の仕様は yamamuki-data の `terrain/formats/sqlite.md` にあります。
- 2026-12-08 時点では Pre-release の `gsi-terrain-20261204T232102Z-47445993359-1`（z9〜z13 の 5 構成、7.25〜201 MiB）を試作の基準にしています。カタログ（`site/data/catalog.json`）には `gsi-terrain-z9`〜`z13` の `dev` だけを入れています（#251）。
- この版から、制御点の本体を Zstandard で圧縮したタイル（本体の種類 `NQZ1`・`NDZ1`）と、勾配を使う補間（`slopeMode` が `local-hermite-v1`）が加わりました。z10 の構成（gsi-terrain-z10）では、z6〜z10 の 1,147 枚のうち 804 枚が圧縮されています。

## 読み方

1. タイルの BLOB（NTS1）の見出しを読み、親タイルをたどります。親は粗いズームのタイルで、深さは 2 まで、1 枚に使うタイルは自身を含め 16 枚までです。
2. 制御点（位置と標高の整数）を戻し、見出しの点数と SHA-256 と合うかを確かめます。本体が `NQZ1`・`NDZ1` のときは、先に Zstandard の 1 フレームを展開し、見出しに書かれたブロックの大きさ（128・512・1024・4096）で整数の列を戻します。フレームが本体の終わりでちょうど終わらないもの、展開後の長さが見出しと違うもの、座標が 0〜641200267 の外にあるものはエラーにします。
3. 戻した点から、任意の位置の標高を出します。レベルの `slopeMode` が無いときは Sibson の自然近傍補間、`local-hermite-v1` のときは、Sibson の重みに各点の勾配を加えた補間（Hermite 型）を使います。勾配は、ボロノイ領域が隣り合う点から、距離の 2 乗の逆数を重みにした最小二乗で求め、山頂や谷底のように周りがすべて高い（低い）点では 0 にします。

core の `TerrainData`（Android は `TerrainData.kt`、iOS は `TerrainData.swift`）が 1 と 2 を、`TerrainSurface` が 3 を、`TerrainElevation` が緯度経度からの標高の取り出しを受け持ちます。

3 の補間は、yamamuki-data の参照実装（`terrain/common/src/natural_surface.rs`）と同じ手順で計算します。

- タイルを読んだときに、制御点の Delaunay 三角形分割と、各三角形の外接円を作っておきます。三角形分割は Delaunator（ISC ライセンス）の手順を core に移したもの（`TerrainDelaunay`）です。
- 1 か所の標高は、その位置を含む三角形を隣へ歩いて探し、外接円がその位置を含む三角形の頂点を自然近傍として、ボロノイ領域の面積から重みを出します。勾配に使う隣も三角形分割の辺から取ります。
- 点の凸包の外は標高なし、凸包の辺の上は辺の両端から直線で求めます。
- PC の JVM（1 スレッド）では、z9 で一辺 128 km の範囲の 129 × 129 点が、タイルの準備を含めて 0.1〜0.3 秒でした（2026-12-08 計測。以前の近い点を半径を広げながら集める方法では約 8 秒）。

SQLite からタイルを読むのはアプリ側の `TerrainTileSource`（Android は `data/TerrainTileSource.kt`、iOS は `TerrainTileSource.swift`）です。SQLite を読み取り専用で開き、次を確かめてから使います。読めないものは推測で読まずにエラーにします。

- 入れ物が山むきの SQLite（`PRAGMA application_id` が「YMDB」、`user_version` が 1）であること。
- `datasets` に、ID が `gsi-terrain-japan`、種類が `terrain`、形式の版が 1 のデータセットがあること。
- `terrain_levels` の各レベルの設定（`settings_json`）が、符号化方式 `natural-controls-v1`、補間 `sibson`、座標の刻み 0.0625 m、標高の刻み 0.125 m であること。`slopeMode` は無いか `local-hermite-v1`、`errorReference` は無いか `raw-dem`・`smoothed-dem` であること。同じズームのレベルが重ならないこと。
- 読んだタイルの行の `encoding` が `natural-controls-v1` であること。

## 方位盤への表示

- 地表データの選択画面の「オフラインデータ」に、地形の 5 構成を「地形（z9）」〜「地形（z13）」として並べます（開発用のビルドだけ。`Features.SURFACE_DATASETS` / `Features.surfaceDatasets`）。core では地表データの種類（`SurfaceDataset`）の 1 つで、データの中身（`SurfaceKind`）が `terrain` です。
- ダウンロード・更新・削除・保存先は地表データと同じです。manifest は `datasets` の `kind` が `terrain` のデータセットを 1 つ持つものを読み、受け取った SQLite は `terrain_levels` の段の数で確かめます。
- 方位盤に貼る画像の範囲と作り直し方は地表データと同じです（北が上の一辺 1280 画素の画像を、向きに合わせて回して貼る）。画像は core の `TerrainRaster` が作ります。
  - 画像に格子の点を置き、その点の標高だけを補間で求めます。画素ごとに求めると重いためです。アプリは行のまとまりに分け、4 つまで並行に計算します。
  - 格子の間隔は、ダウンロードした構成に入っている最も細かい段の制御点の間隔（タイルの幅のおよそ 1/64）に合わせ、一辺 129〜513 点にします（`TerrainRaster.plan`）。標準の表示範囲（画像の一辺 64 km）では、地形（z12）以上で 513 点（約 125 m おき）、地形（z11）で 257 点、地形（z10）以下で 129 点前後です（緯度 35° のとき）。以前は 129 点に固定していたので、細かい構成でも 500 m おきにしか標高を求めず、ぼやけて見えていました。
  - 使うズームは、制御点の間隔が格子の間隔より細かい段のうち最も粗い段です。
  - PC の JVM（1 スレッド）では、513 × 513 点（z12）が約 0.7 秒でした（2026-12-08 計測）。
  - 画素の標高と明るさは、周りの 4 点から直線で求めます。色は標高の段彩（core の `TerrainPalette.DIAL`。0 m の淡い緑から、1,000〜2,000 m の淡い茶を経て、3,000 m を超えると白に近づく）です。
  - 選択画面の「陰影を表示」がオンなら、北西（方位 315°、高さ 45°）から光を当てた陰影で明るさを変えます。高さは 2 倍に強調します。
  - 標高が 0 m 以下か、求められない場所（海・データの外）は透明にし、方位盤の地面をそのまま見せます。
- 地形を表示しているあいだは、右下の出典に「地理院タイルを加工」を添えます。

## Zstandard の展開に使うライブラリ

- Android は zstd-jni（`com.github.luben:zstd-jni`、BSD-2-Clause）を使います。core の単体テストでは JVM 用の jar を、アプリでは Android 用の aar を使います。Java だけで書かれたライブラリ（aircompressor）は、新しい版が JDK 25 向けで、古い版は `sun.misc.Unsafe` に頼っていて Android で確かめられないため使っていません。
- iOS は zstd 1.5.7 の展開部分だけを 1 つの C ファイルにまとめたもの（`ios/YamamukiCore/Sources/CZstd/`、BSD）を同梱しています。zstd の `build/single_file_libs/combine.py` に `-x legacy/zstd_legacy.h` を付けて作りました。

## 精度

次の数値は 2026-11-28 に旧 Draft（版 20261118T102140Z、Sibson 補間）で測ったものです。

各レベルの許容誤差は元の DEM に対して z9 で ±156.25 m、z12 で ±37.5 m です。「日本の主な山岳標高」の 1,059 山で、山頂の位置の補間値を公表標高と比べると、z12 では差の中央値が 10 m、最大が 42 m でした（低めに出ます）。
