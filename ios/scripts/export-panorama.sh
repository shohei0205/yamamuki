#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The yamamuki Authors
# SPDX-License-Identifier: MIT

# 山頂から見た 3D の横画面プレビューを、一定の速さで回した 4K の動画に書き出す(紹介動画などに使う)。下部のバーは映らない。
# 書き出す機能は配布版にもふだんの開発版にも入っていないので、ビルド条件 PROMO_EXPORT を付けた素材用のアプリをここでビルドし、
# シミュレータの山むきに上書きで入れる(アプリのデータは残る)。前もって、開発版で山データと 3D の地形データをダウンロードしておく。
set -euo pipefail

usage() {
  cat <<'USAGE'
使い方: ios/scripts/export-panorama.sh [オプション] <一覧のファイル> <書き出すフォルダ>
  --sim <UDID か名前>   シミュレータ(既定: 起動中の 1 台)
  --fps <数>            毎秒のコマ数(既定: 60)
  --surface <地図>      地面に貼る地理院タイル(既定: 地表データの色で塗る)。gsi-photo(写真)・gsi-pale(淡色地図)・
                        gsi-std(標準地図)・gsi-hillshade(陰影起伏図)・gsi-relief(色別標高図)。
                        山ごとに数百枚のタイルを取るので、必要なときだけ使う

一覧は 1 行に 1 つ、次の項目を空白で区切る。順に 001-山名.mp4 のように書き出し、もうあるファイルは飛ばす。# で始まる行は読まない。
  山名  [始めの方位]  [秒数]  [回す角度]  [緯度,経度]  [日時]  [終わりの日時]
  - 省くと、方位 0・40 秒・360 度。角度が負なら左回り
  - 同じ名前の山が複数あるときは、緯度と経度で選ぶ。省くか - と書くと、タグの多い山・高い山を選ぶ
  - 日時を書くと、時間帯の色をその日時に合わせ、夜なら実際の恒星の位置を描く(月と惑星は描かない)。省くと、アプリの設定の時間帯と飾りの星
  - 終わりの日時も書くと、動画のあいだに時間を進めて星を動かす。色は始めの日時のまま。日時は日本時間で書く
  - 日時を書いたものは、ファイルの名前に始めの日時も入れる
例:
  槍ヶ岳  180  20
  駒ヶ岳  0    30  -360  35.7580,138.2366
  毛無山  110  30  0     35.4157,138.5437  2026-11-09T20:30  2026-11-10T00:00
USAGE
}

app=io.github.shohei0205.yamamuki
sim=booted fps=60 surface=
while [ $# -gt 0 ]; do
  case "$1" in
    --sim) sim=${2:?}; shift 2 ;;
    --fps) fps=${2:?}; shift 2 ;;
    --surface) surface=${2:?}; shift 2 ;;
    -h|--help) usage; exit ;;
    -*) usage >&2; exit 2 ;;
    *) break ;;
  esac
done
[ $# -eq 2 ] || { usage >&2; exit 2; }

# 書き出しには時間がかかるので、入力の間違いはビルドの前に知らせて止める。
# 地図の名前は、アプリの OnlineSurface と同じ。
case "$surface" in
  ''|gsi-photo|gsi-pale|gsi-std|gsi-hillshade|gsi-relief) ;;
  *) echo "--surface の地図の名前が違います: $surface" >&2; exit 2 ;;
esac
[[ $fps =~ ^[1-9][0-9]*$ ]] || { echo "--fps には 1 以上の整数を書いてください: $fps" >&2; exit 2; }
[ -r "$1" ] || { echo "一覧のファイルを読めません: $1" >&2; exit 2; }
mkdir -p "$2"
dir=$(cd "$2" && pwd)

jobs=$(mktemp)
trap 'rm -f "${jobs:?}"' EXIT
number=0 row=0 wrong=0
decimal='-?[0-9]+(\.[0-9]+)?'
moment='[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])T([01][0-9]|2[0-3]):[0-5][0-9]'
bad() { echo "一覧の $row 行目($name): $1" >&2; wrong=1; }
while read -r name heading seconds degrees at start end rest || [ -n "$name" ]; do
  row=$((row + 1))
  case "$name" in ''|'#'*) continue ;; esac
  [[ ${heading:-0} =~ ^$decimal$ ]] || bad "始めの方位が数値ではありません: $heading"
  [[ ${seconds:-40} =~ ^[0-9]+(\.[0-9]+)?$ && ${seconds:-40} =~ [1-9] ]] || bad "秒数が 0 より大きい数値ではありません: $seconds"
  [[ ${degrees:-360} =~ ^$decimal$ ]] || bad "回す角度が数値ではありません: $degrees"
  [ "$at" != - ] || at=''
  if [[ -n $at && ! $at =~ ^$decimal,$decimal$ ]]; then
    bad "緯度と経度は、間に空白を入れず「35.7580,138.2366」のように書いてください(日時だけを書くときは - にする): $at${start:+ $start}"
  elif [[ -n $start && ! $start =~ ^$moment$ ]]; then
    bad "日時は「2026-11-09T21:50」のように書いてください: $start"
  elif [[ -n $end && ! $end =~ ^$moment$ ]]; then
    bad "終わりの日時は「2026-11-09T21:50」のように書いてください: $end"
  elif [[ -n $end && ! $end > $start ]]; then
    bad "終わりの日時は、始めの日時より後にしてください: $start $end"
  elif [ -n "$rest" ]; then
    bad "項目が多すぎます: $rest"
  fi
  number=$((number + 1))
  file=$(printf '%03d-%s%s.mp4' "$number" "${name//\//_}" "${start:+-${start//[-:]/}}")
  [ ! -e "$dir/$file" ] || { echo "もうあるので飛ばします: $file"; continue; }
  lat='' lon=''
  [ -z "$at" ] || { lat=${at%,*}; lon=${at#*,}; }
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$file" "$name" "${heading:-0}" "${seconds:-40}" "${degrees:-360}" "$lat" "$lon" "$start" "$end" >> "$jobs"
done < "$1"
[ "$wrong" -eq 0 ] || exit 2
[ -s "$jobs" ] || { echo '書き出すものがありません。'; exit; }

root=$(cd "$(dirname "$0")/.." && pwd)
echo '素材用のアプリをビルドしています…'
(cd "$root" && xcodegen generate -q)
log=$root/build/promo.log
mkdir -p "$root/build"
xcodebuild build -project "$root/Yamamuki.xcodeproj" -scheme Yamamuki -configuration Debug \
  -destination 'generic/platform=iOS Simulator' -derivedDataPath "$root/build/promo" \
  ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" CODE_SIGNING_ALLOWED=NO \
  SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) PROMO_EXPORT' > "$log" 2>&1 ||
  { echo "ビルドに失敗しました。$log を見てください。" >&2; exit 1; }
xcrun simctl install "$sim" "$root/build/promo/Build/Products/Debug-iphonesimulator/Yamamuki.app"

# OS の出力が同じ行の前に混ざることがあるので、目印から先だけを出す。
# アプリは、書き終えるまで「書きかけ-」を付けた名前で書き、すべて終えると自分で終了する。
xcrun simctl launch --console-pty --terminate-running-process "$sim" "$app" \
  -panoramaExport "$jobs" -panoramaExportDir "$dir" -panoramaExportFps "$fps" \
  -panoramaExportStars "$root/scripts/stars/stars.csv" ${surface:+-panoramaExportSurface "$surface"} |
  grep --line-buffered -o '\[書き出し\].*' || true

failed=0
while IFS=$'\t' read -r file _; do
  [ -s "$dir/$file" ] || { echo "書き出せませんでした: $file" >&2; failed=1; }
done < "$jobs"
exit "$failed"
