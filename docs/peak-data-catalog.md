# 山データのカタログと差し替え

- カタログと manifest のコピーは `site/data/` にある。
  - `catalog.json`(カタログ): データの種類(`datasets` の `osm-peaks`・`gsi-peaks`)ごとに、`stable` と `dev` が指す manifest の URL と SHA-256 を書く。`osm-peaks` の `stable` は必須で、ほかは省略できる。アプリは `stable`(開発用のビルドは `dev` も)のある種類を選択画面に出す。
  - `osm-peaks/current.json`(参照先ファイル): 0.6.0・0.7.0 が読んでいた。2026-11 に廃止し、`{"schemaVersion": 999}` だけにした（#174）。0.6.0・0.7.0 は知らない版として「アプリを更新してください」と出す（取り込み済みの山データは残る）。もう書き換えない。
  - `<データの種類>/manifests/<タグ>.json`: yamamuki-data の Release の `manifest.json` を書き換えずにコピーしたもの。差し替えるたびに 1 つ増やし、一度置いたファイルは上書きも削除もしない（前の版に戻すとき、そのまま使えるようにするため）。データ本体は yamamuki-data の Release のものを使う。
- カタログは手で書き換えず、Actions の「山データの差し替え PR を作る」を main で手動で動かして、差し替えの PR を作る（実行できるのは書き込み権限のある人だけ）。
  - 「データの種類」で `osm-peaks` か `gsi-peaks` を選ぶ。
  - 「行う操作」で「dev: 開発用アプリで試す山データを選ぶ」「stable: 配布用アプリで使う山データを選ぶ」「remove-dev: 開発用アプリも配布用と同じ山データに戻す（gsi-peaks では dev を外す）」のいずれかを選ぶ。内部ではそれぞれ `dev`・`stable`・`remove-dev` として処理する。
  - 山データを選ぶ操作では Release のタグを指定する。`dev` ではタグを必ず書く（空欄ならエラー）。試用版（Pre-release）は採用しなかったものも区別なく残るので、最新を選ぶと使わない版を選ぶおそれがあるため。`stable` は空欄なら、その種類の最新の正式版（Pre-release でも下書きでもない Release）を使う。最新の正式版は yamamuki-data の Release の一覧をすべて読んで、選んだ種類のタグ（`osm-peaks-`・`gsi-peaks-`）から選ぶ。`stable` には正式版の Release（タグ `osm-peaks-…`・`gsi-peaks-…` で、Pre-release でないもの）だけを置ける。`osm-peaks` の `stable` は manifest の版 5 か 6 にする（版 6 は 0.8.0 から読める。版 5 しか読めない 0.6.0・0.7.0 のサポートは 2026-11 に終えた）。`osm-peaks` の開発用は形式の版を問わない（アプリが読めるかは CI の `SitePeakDataTest` で確かめる）。`gsi-peaks` は版 6 以降だけを置ける。manifest の `fileName` が種類と合わない（`osm-peaks` なら `osm-peaks.json.gz` でない）ものは置けない。
  - 「同じ山データに戻す」操作では `dev` の指定だけを外し、既存の `stable` を使う。Release のタグは使わない。`dev` の指定がなければ PR は作らない。
  - 配布用の山データを選ぶときに「開発用アプリも配布用と同じ山データに戻す」にチェックすると、配布用の更新と同時に `dev` の指定も外す。
  - PR は GitHub App のトークンで作る（標準のトークンで作った PR では CI が動かないため）。App の ID と鍵は、main だけが使える環境 `data-swap` の変数 `APP_ID` とシークレット `APP_PRIVATE_KEY` に置いている。
  - PR の CI「山データの確認」がカタログの形、`current.json` が廃止したときの中身のままか、コピーが Release と同じか、`manifests/` が追加だけか、`osm-peaks` のデータ本体の大きさと SHA-256、`osm-peaks` の `stable` の件数が 5% より多く減っていないかを確かめる。`gsi-peaks` は manifest までを確かめ、データ本体は取らない。件数が減るのを確かめたうえで通すときは、PR にラベル「山データの件数減を確認済み」を付ける。
  - core の単体テスト（`SitePeakDataTest`）が、カタログの `osm-peaks`・`gsi-peaks` の指す manifest をアプリの読み込み処理で読めるかを確かめる。
  - マージ後は Pages の公開のあとに、公開中のカタログ・`current.json`・manifest が git と同じかを確かめる。公開中のカタログから manifest とデータ本体(`gsi-peaks` は manifest まで)をたどれるかと、公開中の `current.json` が廃止したときの中身のままかは、「山データの見張り」で毎日確かめ、失敗したら Issue で知らせる。
  - 確認の処理は `.github/scripts/peak_data.py` にある。

## 新しいデータを試してから配布版に入れる

yamamuki-data は 2026-11 から、生成した版を下書き（Draft）→ 試用公開（Pre-release）→ 正式公開の順に進める（yamamuki-data#97）。タグ（`osm-peaks-<版>`・`gsi-peaks-<版>`）・添付ファイル・`downloadUrl` は最後まで変わらない。`-dev-` の付くタグはもう作らない。公開した Release は、採用しなかった試用版も Pre-release のまま残る。

1. yamamuki-data で下書きを作り、「共通：Draft-release を試用公開」で試用公開する。
2. 「山データの差し替え PR を作る」を、操作 `dev`、タグに試用版の `osm-peaks-<版>`（国土地理院の山データは `gsi-peaks-<版>`）を書いて実行し、できた PR をマージする。
3. 開発用のビルド（Android の debug、iOS の Debug）で確かめる。
4. 問題がなければ、yamamuki-data で「共通：Pre-release を正式公開」を実行する。
5. 「山データの差し替え PR を作る」を、操作 `stable`、同じタグで実行する（必要なら「開発用アプリも配布用と同じ山データに戻す」にチェックする）。manifest のコピーは 2 と同じファイルを使う。
6. 問題があったときは 4 以降を行わない（試用版は Pre-release のまま残る）。カタログの `dev` は、別の版に向け直すか、操作 `remove-dev` で外す。

## 地表データ

方位盤の背景に使う地表データ（森林・水域・陰影の画像タイルを収めた SQLite）も、同じカタログに入れる。

- カタログの種類は配布ファイルごとに分ける（今は `esa-worldcover-z9`・`z10`・`z11`・`z12`）。yamamuki-data は 1 つの Release（タグ `esa-worldcover-<版>`）に、収録ズームの違う SQLite と、それぞれの manifest（`esa-worldcover-z9.manifest.json` など）を添付する。
- manifest のコピーは `site/data/<種類>/manifests/<Release のタグ>.json`（例: `esa-worldcover-z9`）に、書き換えずに置く。カタログの `manifestUrl` はこのコピーを指す。
- 地表データのタグには開発版の印が無い。試用版は Pre-release で見分け、`dev` には Pre-release も置ける。`stable` には正式版（Pre-release でない Release）だけを置ける。
- 「山データの差し替え PR を作る」ワークフローは山データだけを扱う。地表データは、コピーを置いてカタログの行を手で書き換える PR を作る。`manifestSha256` はコピーの SHA-256（`shasum -a 256`）。
- PR の CI「山データの確認」は、manifest がアプリの読める形か（版 6、`yamamuki-sqlite`、`fileName` が種類と合う、地表のデータセットが 1 つ）、コピーが Release と同じか、データ本体（地表は約 17〜409 MB、地形は約 8〜211 MB）の大きさと SHA-256、`stable` が Pre-release でないかを確かめる。「山データの見張り」は manifest までを確かめ、データ本体は取らない。
- 地表データを読むのは、地表の機能を入れた版のアプリだけ。それより前の版のアプリは、カタログの知らない種類を読み飛ばす。

## 地形データ

国土地理院の標高から作った地形データ（3D の眺望に使う。[地形データ](terrain-data.md)）も、地表データと同じ決まりでカタログに入れる。

- カタログの種類は `gsi-terrain-z9`・`z10`・`z11`・`z12`・`z13`。yamamuki-data の Release（タグ `gsi-terrain-<版>`）に添付された SQLite と manifest（`gsi-terrain-z9.manifest.json` など）を使う。
- manifest のコピーの置き場所、Pre-release の扱い、手で書き換える PR、CI の確認は地表データと同じ。違うのは、manifest の `datasets` に地形のデータセット（`kind` が `terrain`）が 1 つあることを確かめる点だけ。
- 2026-12-18 から、正式版 `gsi-terrain-20261211T112641Z-48773067234-1` の 5 構成を `dev` に置いている（それまでは Pre-release `gsi-terrain-20261204T232102Z-47445993359-1`）。`stable` には置いていない。
- 開発用のアプリは `dev` から地形データを取り、3D の眺望に使う。配布用のアプリは `stable` を読むので、`stable` に置くまで取らない。眺望を入れる前の版のアプリは、カタログの知らない種類として読み飛ばす。

## 地表データのタイプ

地表データの選択画面で選ぶオフラインデータ（方位盤の背景の地表。あとで 3D の眺望の地形も組にする）を、「低精細」「標準」などのタイプで選べるようにするため、カタログの最上位に `surfaceTypes` を置く（読むのは 1.1.0 からのアプリ。アプリでの使い方は[地表データ](surface-data.md)）。タイプが指すデータを、アプリを更新せずにカタログだけで変えられるようにするのがねらい。地表データ以外のオフラインデータをタイプで選ばせるときは、そのデータの名前を付けた別の項目を最上位に足す。

- タイプは `low`（低精細）と `standard`（標準）。表示名はアプリの文字列リソースに置き、カタログには書かない。
- `low`・`standard` の両方を置く。タイプごとに `stable`（必須）と `dev`（省略可）を置き、それぞれに「役割 → `datasets` のキー」を書く。manifest の URL と SHA-256 は `datasets` の側にだけ書く。
  - 役割は使い道で決める。`surface` は方位盤の背景（地表データ）で、`stable`・`dev` とも必ず書く。`terrain` は 3D の眺望（地形データ）で、`surface` に付け足す。1.1.0 は `surface` だけを読み、知らないタイプ・役割は読み飛ばす。眺望を入れた版のアプリは `terrain` も読み、役割と中身の合わない種類（`terrain` が地表の種類を指すなど）は読み飛ばす。
  - タイプが指す種類は、1.1.0 のアプリが名前を知らない新しいキーでもよい（キーからファイル名 `<キー>.sqlite3` と manifest の置き場所を決める）。
  - `stable` は両方のタイプとも `surface` だけで、`low` が `esa-worldcover-z9`、`standard` が `esa-worldcover-z10` を指す（配布用の 1.0.0 が直接読む種類と同じ）。`dev` は、`stable` と違う組み合わせを開発用のアプリで試すときだけ置く（無ければ開発用のアプリも `stable` を読む）。`terrain` は `dev` だけに書き（`low` が `gsi-terrain-z9`、`standard` が `gsi-terrain-z11`。開発用のアプリの眺望で使う）、配布版の `stable` には十分に試してから入れる。1.1.0 のアプリは `terrain` を読み飛ばすので、`dev` に書いても動きは変わらない。
- 1.0.0 は `surfaceTypes` を読まず、`datasets` の地表の種類を直接読む（配布用の 1.0.0 は `esa-worldcover-z9`・`z10`、開発用は `z11`・`z12` も）。そのため次を守る。
  - カタログの `schemaVersion` は 1 のままにする（上げると 1.0.0 は山データも読めなくなる）。
  - `esa-worldcover-z9`・`z10` の `stable` は消さない（配布用の 1.0.0 が取り直せなくなる）。1.0.0 が読める形（manifest 版 6、コンテナ版 1、地表の形式の版 1）のデータだけを置く。1.0.0 が読めない形のデータは新しい種類として `datasets` に入れ、タイプだけをそちらに向ける。
  - `esa-worldcover-z9`・`z10` の `stable` は、タイルの中身が変わったときだけ差し替える。版の文字列や収録範囲などの付帯情報だけが変わった Release で差し替えると、1.0.0 の利用者に同じ中身を取り直させてしまう。
    - 例外として、端末でファイルを開けない不具合を直した Release は、タイルの中身が同じでも差し替える。2026-12 に、古い OS（Android 13 以前、iOS 15.0〜15.3）の SQLite で開けなかった 11-12 の版（STRICT テーブルを使っていた）を、開ける 12-11 の版 `esa-worldcover-20261211T113108Z-48773139790-1` に差し替えた（Issue #252）。今のデータを問題なく使えている利用者にも、z9 で約 17 MB、z10 で約 42 MB の更新が出る。
- `surfaceTypes` は手で書き換える PR で変える。「山データの差し替え PR を作る」はカタログを書き直すが、`surfaceTypes` はそのまま残す。
- PR の CI「山データの確認」は、タイプが `low`・`standard` の両方だけか、各タイプに `stable` があるか、`stable`・`dev` に `surface` があるか、チャンネルが `stable`・`dev` だけか、役割が `surface`・`terrain` だけか、指す種類が `datasets` にあって役割に合う種類（`surface` は地表、`terrain` は地形）か、タイプの `stable` が指す種類に `datasets` の `stable` があるか（タイプの `dev` は `datasets` の `dev` か `stable`）を確かめる。
