# Android 版と iOS 版の違い

画面の構成、設定項目、キャッシュの仕組み、通信量は同じ。端末の機能に合わせて次の点が違う。

| 項目 | Android 版 | iOS 版 |
|---|---|---|
| 2D の ESA 地表データ（GPU 使用時） | Android 10 以降で描画結果を保持し、山名と同じ Canvas で移動する。Android 9 以前は CPU で描く | Metal で画面に直接描く |
| 方位 | 回転ベクトルセンサーから計算し、偏角を足して真北に直す | Core Motion の端末の姿勢から計算し、Core Location の heading から求めた偏角を足して真北に直す。姿勢が使えないときは heading をそのまま使う |
| 方位の精度の判定 | 地磁気センサー（無い端末は回転ベクトル）が知らせる精度の段階（「低い」「当てにならない」で低いとする） | heading の誤差の見積もり（30° を超えるか無効なら低いとする） |
| 現在地の標高 | GPS の楕円体高を Android 14 以降のジオイドモデルで海抜に直す | Core Location の altitude（海抜）をそのまま使う |
| キャッシュ | Room（SQLite）。山データの種類は同じテーブルの種類の列で分ける | タイルごとの JSON ファイル（アプリの Application Support 内）。山データの種類ごとにフォルダを分ける |
| キャッシュの自動バックアップ | 含めない（古い版の DB が戻って起動できなくなるのを防ぐ） | iOS の既定のまま（版を持つ DB ではないので戻っても読める） |
| 位置と方位の精度 | 位置の更新を頼む間隔（省電力 30 秒・標準 10 秒・高精度 5 秒）と方位センサーの値を受け取る間隔（100・60・20 ミリ秒）を変える | 位置の精度（100m・10m・最高）と、方位が届く変化の大きさ（2°・1°・1°）、端末の姿勢を受け取る間隔（省電力 0.1 秒、ほかは 1/30 秒）を変える |
| 設定の保存 | SharedPreferences | UserDefaults |
| 地表データの読み出し | Android の SQLite（`SQLiteDatabase`）で読み、タイルの画像は `BitmapFactory` で復号する。地理院タイルは、ディスクのキャッシュを持たない Ktor（OkHttp）で取る | SQLite3 の C の API で読み、タイルの画像は ImageIO で復号する。取り込み済みの記録は UserDefaults。地理院タイルは、ディスクにもメモリにも通信の仕組みのキャッシュを持たない通信（`URLSessionConfiguration.ephemeral`）で取る |
| 地形データの展開（Zstandard） | zstd-jni（Android 用のネイティブライブラリが入った aar）で展開する | Zstandard の展開部分の C のソースを 1 ファイルにまとめて同梱（`ios/YamamukiCore/Sources/CZstd`）して展開する |
| 出典の画面の「ライブラリ」 | zstd-jni・Zstandard・Delaunator | Zstandard・Delaunator（zstd-jni を使わないため） |
| 眺望を GPU で描く仕組み | OpenGL ES 3.1 のコンピュートシェーダー（EGL の画面外の面で動かす。シェーダーは core の `PanoramaGpuShader`） | Metal のコンピュートシェーダー（core の `PanoramaGpuRenderer`。Mac の `swift test` で CPU と描き比べる） |
| 山の詳細 | ダイアログ | 下から出るシート |
| 広告の SDK | 配布版(release)のビルドにだけ入れる | 常にリンクし、広告を出すのは Release だけ(Swift Package は構成ごとに外せないため) |
| 利用状況の計測 | 入れない（インストールは Play Console と Google 広告のリンクで数える） | 配布版だけ Firebase で初回起動を数える（App Store はインストールを Google に知らせないため。[analytics.md](analytics.md)） |
| 位置情報を断ったとき | 許可を求め直す | 設定アプリを開くボタンを出す（iOS はアプリから再度聞けない） |
| おおよその位置だけのとき | 「正確な位置情報を許可」で正確な位置の許可を求め直す。2 回断られたあとは端末の設定のアプリの画面を開く（Android は許可の画面を出さなくなるため） | 同じボタンで、アプリを使っている間だけ正確な位置を求める（`requestTemporaryFullAccuracyAuthorization`）。断られたあとのボタンでは設定アプリを開く（起動し直すと、また許可の画面から求める）。ずっとオンにするには設定アプリで「正確な位置情報」をオンにしてもらう |
