# 地形データ（試作）

yamamuki-data が作っている全国の地形データ（gsi-terrain）を、アプリの core で読めるようにした試作です。アプリの画面からはまだ使っていません。

## データ

- 国土地理院の標高タイル（DEM10B）を加工して作ったデータで、地表データと同じ SQLite の入れ物（`yamamuki-sqlite` 版1、manifest は版6）に入っています。
- データセットの種類（`datasets.kind`）は `terrain`、形式の版は 1 です。タイルは `terrain_levels` と `terrain_tiles` の表にあり、符号化方式は `natural-controls-v1` です。
- 形式の仕様は yamamuki-data の `terrain/formats/sqlite.md`（`codex/terrain-data` ブランチ）にあります。
- 2026-11-28 時点では、レビュー用の Draft Release（版 20261118T102140Z、z9〜z13 の 5 構成）だけがあり、カタログ（`site/data/catalog.json`）には入れていません。

## 読み方

1. タイルの BLOB（NTS1）の見出しを読み、親タイルをたどります。親は粗いズームのタイルで、深さは 2 まで、1 枚に使うタイルは自身を含め 16 枚までです。
2. 制御点（位置と標高の整数）を戻し、見出しの点数と SHA-256 と合うかを確かめます。
3. 戻した点から、Sibson の自然近傍補間で任意の位置の標高を出します。

core の `TerrainData`（Android は `TerrainData.kt`、iOS は `TerrainData.swift`）が 1 と 2 を、`TerrainSurface` が 3 を、`TerrainElevation` が緯度経度からの標高の取り出しを受け持ちます。

SQLite からタイルを読むのはアプリ側の `TerrainTileSource`（Android は `data/TerrainTileSource.kt`、iOS は `TerrainTileSource.swift`）です。SQLite を読み取り専用で開き、次を確かめてから使います。読めないものは推測で読まずにエラーにします。

- 入れ物が山むきの SQLite（`PRAGMA application_id` が「YMDB」、`user_version` が 1）であること。
- `datasets` に、ID が `gsi-terrain-japan`、種類が `terrain`、形式の版が 1 のデータセットがあること。
- `terrain_levels` の各レベルの設定（`settings_json`）が、符号化方式 `natural-controls-v1`、補間 `sibson`、座標の刻み 0.0625 m、標高の刻み 0.125 m であること。同じズームのレベルが重ならないこと。
- 読んだタイルの行の `encoding` が `natural-controls-v1` であること。

端末への保存（ダウンロード）と、画面での使い道はまだ決めていません。

## 精度

各レベルの許容誤差は元の DEM に対して z9 で ±156.25 m、z12 で ±37.5 m です。「日本の主な山岳標高」の 1,059 山で、山頂の位置の補間値を公表標高と比べると、z12 では差の中央値が 10 m、最大が 42 m でした（低めに出ます）。
