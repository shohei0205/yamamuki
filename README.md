# <img src="docs/images/app-icon.png" width="40" alt="" align="top"> 山むき

スマホを向けた方向に見える山を、山名付きで表示する Android / iOS アプリ。山をタップすると標高などの詳細が見られる。

- Android 版: Kotlin + Jetpack Compose
- iOS 版: Swift + SwiftUI（Android 版とほぼ同じ機能）
- 山データは OpenStreetMap のデータから作った全国の山頂データを [yamamuki-data](https://github.com/shohei0205/yamamuki-data) から取得し、端末内に保存してオフラインでも使えるようにする

| ヘディングアップモード | 手動位置モード |
|---|---|
| <img src="docs/images/heading-up-kamikochi.png" width="270" alt="上高地から北へ向けた方位盤。槍ヶ岳・中岳・北穂高岳・奥穂高岳などが並ぶ"> | <img src="docs/images/manual-okuhotaka.png" width="270" alt="奥穂高岳の山頂を中心にした地図。槍ヶ岳・常念岳・焼岳などが周りに並ぶ"> |

2D の手動位置モードから 3D に切り替えても、2D に戻ると、地図は元の位置と向きで表示される。山頂を選んでいる場合は、2D に戻るたびにその山頂を画面中央に表示する。地図の向きと縮尺は変わらない。

2D の方位盤と 3D の眺望では、拡大・縮小の限界を超えて指を動かすと、表示が少し伸び縮みし、指を離すと元に戻る。2D では、縮小の限界を超えてから画面が戻るまで、山名を出す山と「ほか 3 山」などにまとめる山を変えない。3D では、拡大・縮小の限界を超えてから画面が元に戻るまで、山名の札を並べ直さず、同じ段のまま山頂に合わせて動かす。3D を拡大して上下に動かしたときも、端で同じように跳ね返る。

3D の手動モードから 2D に切り替えると、見ていた範囲を琥珀色の扇形で示す。扇形は眺望の視点から、切り替え直前の画面に山頂が見えていた最も遠い山まで伸びる。山名を省略した山も含める。見える山がないときは、設定の「眺望の距離」を使う。向きと幅は 3D で見ていた方角と視野角に合わせる。視点から離れるほど色が薄くなる。地図を操作しても、2D に戻ってから 1 秒後に薄くなり始め、2 秒かけて消える。

3D に切り替えると、描画距離に応じたすべての範囲で標高の計算が終わってから下書きを表示する。下書きと本番で同じ地形と視点を使い、画像が切り替わるときに山の形が変わるのを防ぐ。下書きが表示されたら「眺望を作成しています」を消し、右下の進捗リングを 100 % にする。そこで停止ボタンは通常のボタンに戻り、本番の描画はそのまま続く。下書きも本番も、地形の描画には CPU を使う。

3D の眺望で別の山に切り替えると、前の地点の山名が消える。新しい地点では、正面に見える山の名前から先に表示する。向きを変えたとき、富士山と白山岳のように山頂がほぼ重なって見える場合は、タグのある山の名前を出すために、ほかの山名の位置を早めに調整する。

3D の眺望を同じ地点・標高・描画距離で更新するときは、直前の下書きをメモリから読み出して先に表示する。地形や地表のデータを変えたときは下書きも描き直す。Android の下書きは最初に向いていた方向を最も細かく描くため、更新時に方位が変わっていれば描き直す。本番の眺望では、遠くの尾根ほど線を薄くする。稜線の位置と濃さを地形画像と分けて記録し、地形画像の縦 2 画素分の太さで重ねる。拡大画像を読み込んでいる間は、完成後と同じ太さで、引き伸ばした地形の境目に稜線を合わせる。Android では描いた線を画像ごとに最大 8 MiB まで残し、スクロール中に再利用する。地形の格子点ごとに陰影と陸地の色を計算しておき、拡大や先読みでも使う。オンライン地図では陰影だけを保存し、地図が欠けた部分や半透明の部分だけ、描くときに地表の色を求める。これとは別に、方位ごとに見える斜面と地表の色を合わせて 24 MiB を目安に記録する。上下に動かすときは重なる部分の色を再利用する。拡大率が変わったときは方位が合う斜面の記録を使い、色を求め直す。拡大中は描いた範囲を最大 16 MiB まで残し、拡大直後は左右の画面外を、移動後は進行方向の地形をバックグラウンドで先読みする。

2D の手動位置モードで地図を回しながら拡大・縮小すると、倍率の限界に達しても、指の中点を軸に回転を続けられる。限界付近から回し始めたときは、指の間隔が少し変わっても縮尺を保つ。最大まで拡大してさらに指を広げても、距離の輪と帯の間隔は 1 km のまま変わらない。

バネが戻る途中で触れると、その位置から操作を続けられる。3D で上下の端を越えて引いたままピンチを始めると、景色が元の高さに戻りながら拡大・縮小する。

3D の眺望では、端末内の地表データに抜けがあると、同じ場所の粗いタイルを探します。どの縮尺にもタイルがない区画は、2D の方位盤と同じクリーム色を下地にして、地形の陰影と距離に応じたかすみを加えます。

2D から 3D に切り替えても、直前の 2D 地図の画像は残ります。2D に戻ると、その画像をすぐに表示します。

2D のオンライン地図は、移動や回転、拡大・縮小に合わせてタイルを 1 枚ずつ直接描きます。スクロール中は同じ縮尺のタイルだけを使い、未取得の区画は届いた順に表示します。拡大・縮小で地図の縮尺が切り替わるときは、次の縮尺のタイルがそろうまで今の地図を伸縮して表示し、画面全体を一度に切り替えます。右下の出典は、上段に地図と地表、下段に山データを表示します。読み込み中に水域の下地が見えたときは地図と地表の出典を 1 行にまとめ、圏外で森林と水域に切り替わったときは上段に地表の出典だけを表示します。端末の文字サイズで収まらない行は、行の高さを保ったまま文字を縦横同じ比率で縮めます。縦画面では 2D と 3D を切り替えてもボタンと双眼鏡の位置を保ちます。

端末に保存した地表データでは、地図を動かしている間も移動先の詳細画像を読み込み、広域画像に重ねます。操作が止まると、元のタイルから画面の解像度に合わせて描き直します。大きく移動したときは広域画像の解像度を下げ、移動先のタイルを先読みします。「陰影を表示」がオンのときは、地図を拡大しても尾根や谷がぼやけにくいよう、明るさの変化が小さい方向に沿って陰影を補間します。

地図や航空写真を拡大したときにつなぎ目が目立たないよう、タイルの端では隣のタイルの色も使って補間します。取得済みの画像を使うため、通信量は増えません。

## 構成

- `android/` Android 版の Gradle プロジェクト。Android Studio ではこのフォルダを開く。
- `android/core/` Android に依存しないデータ取得ロジック（配布データの取得・検証・取り込み、距離と方位の計算、キャッシュの読み書き、地表・地形データの読み取りと 3D の眺望の計算）。単体でテストできる。
- `android/app/` Android アプリ。Room によるキャッシュ実装、設定、画面。
- `ios/YamamukiCore/` iOS に依存しないロジックの Swift パッケージ。`android/core/` を Swift に移植したもので、単体でテストできる。キャッシュはタイルごとの JSON ファイル（`FileMountainCache`）に保存する。
- `ios/Yamamuki/` iOS アプリ。方位盤の描画（`DialCanvasView`）、画面（`DialView`）、設定（`SettingsView`）、現在地と方位の取得（`LocationService`）。画面の文言は `Localizable.xcstrings` にまとめ、Android の `android/app/src/main/res/values/strings.xml` と同じキー名にしている。
- `ios/YamamukiUITests/` iOS アプリの UI テスト（XCUITest）。アプリを起動して方位盤と設定の画面を開き、画面を撮る。
- `ios/project.yml` Xcode プロジェクトの設定（[XcodeGen](https://github.com/yonaskolb/XcodeGen) 用）。`ios/Yamamuki.xcodeproj` はここから生成し、git には入れない。
- `docs/` アプリの詳しい仕様（下の「詳しい仕様」）と、開発中に分かったことの記録。README の画像も置く。
- `site/` GitHub Pages で公開するページ（プライバシーポリシー `site/privacy/index.html` → https://shohei0205.github.io/yamamuki/privacy/ ）と、アプリが読む山データ・地表データのカタログと参照先ファイル（`site/data/`）。main に入ると `.github/workflows/pages.yml` で公開する（Settings → Pages の Source は「GitHub Actions」）。

## 開発環境

### Android 版

| 必要なもの | バージョン |
|---|---|
| JDK | 17 以上（21 で動作確認） |
| Android SDK Platform | 37.1（`compileSdk`）、36（`targetSdk`） |
| Android SDK Build-Tools | 36.0.0（`buildToolsVersion` で固定） |
| Gradle | 8.14.3（`gradlew` が自動でダウンロードする） |
| 実行する端末 | Android 8.0 (API 26) 以上。現在地の標高表示は Android 14 以上 |

- Android SDK の場所は、環境変数 `ANDROID_HOME` か、`android/local.properties`（git 管理外）で指定する。
  ```properties
  sdk.dir=C\:\\Users\\<ユーザー名>\\AppData\\Local\\Android\\Sdk
  ```
- SDK のライセンスに未同意だとビルドが止まる。`sdkmanager --licenses` で同意しておく。
- Visual Studio に付属する SDK（`C:\Program Files (x86)\Android\android-sdk`）は書き込みできないため、ビルドのたびに「Probably the SDK is read-only」と出るが、ビルドには影響しない。足りないパッケージを Gradle が自動で入れられないので、必要なものは管理者権限の `sdkmanager` で入れる。

### iOS 版

| 必要なもの | バージョン |
|---|---|
| Mac + Xcode | Xcode 26 以上（CI は 26.6、手元は 27.2 で動作確認） |
| XcodeGen | `brew install xcodegen` で入れる |
| 実行する端末 | iOS 15 以上の iPhone（縦向き固定。眺望の横画面プレビューだけ横向き） |

- iOS アプリのビルドと iPhone への転送には Mac が必要。Mac が無くても、ビルドが通るかは GitHub Actions の「iOS」（`.github/workflows/ios.yml`）をブランチを選んで手動で動かすと確認できる（PR では自動で動かない）。
- シミュレーターでも起動できるが、方位センサーが無いので方位盤は回らない。現在地はシミュレーターのメニュー（Features > Location）で指定する。

## ビルドと実行

### Android 版

Gradle のコマンドは `android/` で実行する。

```bash
cd android

# core の単体テスト
./gradlew -p core test

# デバッグ用 APK のビルド（android/app/build/outputs/apk/debug/app-debug.apk）
./gradlew :app:assembleDebug

# アプリの単体テスト（DB の移行など。Robolectric で動かす）
./gradlew :app:testDebugUnitTest

# USB でつないだ端末にインストール
./gradlew :app:installDebug
```

- 端末側で「開発者向けオプション」の「USB デバッグ」を有効にし、つないだときに出る「USB デバッグを許可しますか？」で許可する。
- つながっているかは `adb devices` で確認する（`device` と出れば OK、`unauthorized` なら端末で許可する）。PowerShell で adb をフルパスで実行するときは、先頭に `&` を付ける。
  ```powershell
  & "C:\Program Files (x86)\Android\android-sdk\platform-tools\adb.exe" devices
  ```
- 山データの取得に失敗したときは、原因を logcat にタグ `DialViewModel` で出している。
- 開発版はアプリ ID が `io.github.shohei0205.yamamuki.debug`、名前が「山むき(開発版)」になり、配布版と同じ端末に並べて入れられる。
- 広告(AdMob)の SDK は配布版(release)にだけ入る。開発版でも試すときは `-Pads=all`、どちらにも入れないときは `-Pads=none` を付ける([docs/ads.md](docs/ads.md) を参照)。
- 配布版(release)は R8 で使わないコードとリソースを削って小さくする。規則は `android/app/proguard-rules.pro` に書く。難読化の対応表(`android/app/build/outputs/mapping/release/mapping.txt`)は AAB に入るので、Play Console のクラッシュの記録も元のクラス名で読める。

### iOS 版

```bash
cd ios

# core の単体テスト
(cd YamamukiCore && swift test)

# Xcode プロジェクトを生成して開く（project.yml を変えたら生成し直す）
xcodegen generate
open Yamamuki.xcodeproj
```

- Xcode で `Yamamuki` ターゲットの「Signing & Capabilities」の Team に自分の Apple ID を選ぶ。無料の Apple ID でも、自分の iPhone に 7 日間有効な開発用署名で入れられる（期限が切れたら Xcode から入れ直す）。
- iPhone を USB でつなぎ、Xcode 上部の実行先に選んで Run（⌘R）する。初回は iPhone の「設定 > プライバシーとセキュリティ > デベロッパモード」をオンにし、「設定 > 一般 > VPN とデバイス管理」で開発元を信頼する。
- コマンドラインでビルドだけ確認するときは、CI と同じ次のコマンドを使う。UI テストのコードも一緒にビルドする。
  ```bash
  xcodebuild build-for-testing -project Yamamuki.xcodeproj -scheme Yamamuki \
    -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO
  ```
- UI テストは Xcode で ⌘U、またはコマンドラインで次のように動かす。実機でもシミュレータでも動く。
  ```bash
  # シミュレータ
  xcodebuild test -project Yamamuki.xcodeproj -scheme Yamamuki \
    -destination 'platform=iOS Simulator,name=<シミュレータ名>' CODE_SIGNING_ALLOWED=NO
  # 実機（UDID は xcrun devicectl list devices で調べる。Team ID は Xcode の Settings > Accounts で見る）
  xcodebuild test -project Yamamuki.xcodeproj -scheme Yamamuki \
    -destination 'id=<UDID>' -allowProvisioningUpdates DEVELOPMENT_TEAM=<Team ID>
  ```
  - 初回起動の山データのダウンロードの確認には「あとで」で答え(テストのたびにデータ本体を取らないため)、位置情報の許可には「使用中は許可」で答える。実機では端末に入っている山むきの設定をそのまま使う。
  - テストで撮った画面はテスト結果に残り、Xcode の Report ナビゲータで見られる。
  - テストが終わると、テストした端末で山むきを起動し直す（スキームのテスト後の処理）。
- シミュレータにはコンパスが無く、方位盤に「方位を確認しています…」が出たままになる。ストア用のスクリーンショットを撮るときは、Debug でビルドしたアプリを起動時の引数 `-fixedHeading <方位角>` で起動すると、方位をその値(真北から時計回りの度)に固定できる。Release では効かない。
  ```bash
  xcrun simctl location <シミュレータ名> set 36.238,137.972   # 現在地(例: 松本市)
  xcrun simctl launch <シミュレータ名> io.github.shohei0205.yamamuki -fixedHeading 290
  ```
- 山頂から見た 3D の横画面プレビューを、一定の速さで回した 4K（3840×2160、既定は毎秒 60 コマ）の動画に書き出せる。紹介動画などに使う。開発版のアプリをシミュレータに入れ、山データと 3D の地形データをダウンロードしてから、リポジトリ直下で次のスクリプトを動かす。画面を録画するのではなく、アプリが 1 コマずつ描いて書き出すので、コマが飛ばず、下部のバーやカメラの切り欠きも映らない。上部の方位目盛りと出典は、アプリの横画面よりさらに小さく描く。
  ```bash
  ios/scripts/export-panorama.sh 一覧.txt 書き出すフォルダ
  ```
  - 書き出す機能は、配布版にもふだんの開発版にも入れない。スクリプトがビルド条件 `PROMO_EXPORT` を付けた素材用のアプリをビルドし、シミュレータの山むきに上書きで入れる（ダウンロードしたデータは残る）。終わったら、ふだんの開発版を入れ直す。CI ではビルドしないので、眺望の画面のコードを変えたら、スクリプトを一度動かして書き出せるかを確かめる。
  - 一覧には 1 行に 1 つ、`山名 始めの方位 秒数 回す角度 緯度,経度 日時 終わりの日時` を書く（山名のほかは省ける）。山ごとに `001-山名.mp4` のように書き出し、もうあるファイルは飛ばすので、途中でやめても続きから書き出せる。詳しくは `--help` で見られる。
  - 一覧の行の最後に日時（日本時間、例: `2026-11-09T21:50`）を足すと、時間帯の色をその日時に合わせ、夜なら実際の恒星の位置を描く。続けて終わりの日時も書くと、時間を進めて星を動かす。緯度と経度を省くときは、その欄に `-` を書く。
    ```text
    毛無山  110  30  0  35.4157,138.5437  2026-11-09T20:30  2026-11-10T00:00
    ```
    - 月と惑星は描かない。実際の空と大きく違わないよう、新月に近く、明るい惑星が画面に入らない日時を選ぶ。空と山の色は、時間を進めても始めの日時のまま。
    - 星表は `ios/scripts/stars/stars.csv`（[d3-celestial](https://github.com/ofrohn/d3-celestial) のデータから作った 6.5 等までの恒星、BSD 3-Clause）。スクリプトが渡し、アプリには入れない。
  - `--surface gsi-photo` を付けると、地面に地理院タイルの写真を貼る。写真は画面より細かく（一辺 2,048 画素の画像で）貼り、出典も写真用に変える。1 か所で数百枚のタイルを取るので、必要な山だけに使う。
- 3D の地形の上をドローンのように飛ぶ動画も、同じ仕組みで `ios/scripts/export-drone.sh` から書き出せる。山頂のまわりを回り込む、稜線に沿って飛ぶといった撮り方を JSON のプランで決める。書き方は [空撮の動画の書き出し](docs/drone-video.md) を参照。
- 広告(AdMob)は Release だけで出す。Debug で試すときは、ビルド設定 `ADS_ENABLED` を `YES` にする([docs/ads.md](docs/ads.md) を参照)。
- 利用状況の計測(Firebase)も Release だけで行う。設定ファイル `ios/Yamamuki/GoogleService-Info.plist` はリポジトリに入れず、無いときは計測しない([docs/analytics.md](docs/analytics.md) を参照)。
- 山データの取得に失敗したときは、原因を Xcode のコンソール（または Mac の「コンソール」アプリ）にカテゴリ `DialModel` で出している。

## 詳しい仕様

アプリの詳しい仕様は [docs/](docs/) に分けて書いている。

| ページ | 中身 |
|---|---|
| [Android 版と iOS 版の違い](docs/platform-differences.md) | 画面の表示や方位の求め方、キャッシュの保存先などの違い |
| [方位盤の画面](docs/dial-screen.md) | 山のアイコンと山名の描き方、表示する山の選び方、ヘディングアップと手動位置モードの操作 |
| [山の検索と検索位置モード](docs/search.md) | 山名の検索、選んだ山頂から見た方位盤 |
| [山データの取得](docs/peak-data.md) | 山データのダウンロード、更新の確認、読める形式、山データの種類の選択 |
| [山データのカタログと差し替え](docs/peak-data-catalog.md) | `site/data/` のカタログと参照先ファイル、差し替え PR の作り方と CI の確認 |
| [地表データ](docs/surface-data.md) | 方位盤の背景と 3D の眺望に使う地表データ・地図のダウンロード、選択、保存 |
| [地形データ（試作）](docs/terrain-data.md) | 3D の眺望に使う地形データの読み方、標高の補間、同じ地点での格子の再利用と親タイルのキャッシュ、眺望と山名の札の作り方、拡大中に画像を再利用する条件 |
| [空撮の動画の書き出し](docs/drone-video.md) | 3D の地形の上を飛ぶ動画（素材用）のプランの書き方と描き方 |
| [設定](docs/settings.md) | 設定項目と既定値 |
| [キャッシュの仕組みと通信量](docs/cache.md) | タイル単位のキャッシュ、自動バックアップ、通信量の目安 |
| [広告](docs/ads.md) | 配布版のヘッダーのバナー広告（AdMob）、広告を入れるビルドと広告の ID の渡し方 |
| [利用状況の計測（iOS 版）](docs/analytics.md) | 初回起動を Google 広告のコンバージョンに使う Firebase の計測、設定ファイルの置き場所 |
| [データの出典とライセンスの画面](docs/credits-screen.md) | 山データの出典の出し方 |
| [山データの取得で分かったこと](docs/peak-data-notes.md) | Overpass API から取得していたころの記録 |

## ライセンス

ソースコードは [MIT License](LICENSE) で公開する。著作権者の「The yamamuki Authors」は [AUTHORS.md](AUTHORS.md) に載せた開発者を指す。ソースコードの各ファイルの先頭には、著作権とライセンスを [SPDX](https://spdx.dev/) の形式（`SPDX-FileCopyrightText` と `SPDX-License-Identifier`）で書いている。

アプリ名「山むき」とアプリアイコン（`android/app/src/main/res/drawable/ic_launcher_*.xml`、`ios/Yamamuki/Assets.xcassets/AppIcon.appiconset/`、`docs/images/app-icon.png`）は MIT License の対象外とする。コードを使って別のアプリを配布するときは、別の名前とアイコンを使う。利用者が公式のアプリと取り違えないようにするため。

アプリが表示する山データは、OpenStreetMap のもの（既定）と国土地理院のものから選ぶ。コードとは別に、OpenStreetMap のものは [ODbL](https://opendatacommons.org/licenses/odbl/)、国土地理院のものは [公共データ利用規約（PDL 1.0）](https://www.gsi.go.jp/kikakuchousei/kikakuchousei40182.html) の条件で利用している。方位盤の右下には、使っている種類の短い表示（「© OpenStreetMap contributors」か「出典：国土地理院」）を出す。

山データ © OpenStreetMap contributors (ODbL)

山データ 出典：国土地理院 (PDL 1.0)
