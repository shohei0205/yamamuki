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
  --surface <地図>      地面に貼る地理院タイル。gsi-photo(写真)・gsi-pale・gsi-std など(既定: 地表データの色で塗る)。
                        山ごとに数百枚のタイルを取るので、必要なときだけ使う

一覧は 1 行に 1 つ、次の項目を空白で区切る。順に 001-山名.mp4 のように書き出し、もうあるファイルは飛ばす。# で始まる行は読まない。
  山名  [始めの方位]  [秒数]  [回す角度]  [緯度,経度]
  - 省くと、方位 0・40 秒・360 度。角度が負なら左回り
  - 同じ名前の山が複数あるときは、緯度と経度で選ぶ。省くと、タグの多い山・高い山を選ぶ
例:
  槍ヶ岳  180  20
  駒ヶ岳  0    30  -360  35.7580,138.2366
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
mkdir -p "$2"
dir=$(cd "$2" && pwd)

jobs=$(mktemp)
trap 'rm -f "${jobs:?}"' EXIT
number=0
while read -r name heading seconds degrees at _ || [ -n "$name" ]; do
  case "$name" in ''|'#'*) continue ;; esac
  number=$((number + 1))
  file=$(printf '%03d-%s.mp4' "$number" "${name//\//_}")
  [ ! -e "$dir/$file" ] || { echo "もうあるので飛ばします: $file"; continue; }
  lat='' lon=''
  [ -z "$at" ] || { lat=${at%,*}; lon=${at#*,}; }
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$file" "$name" "${heading:-0}" "${seconds:-40}" "${degrees:-360}" "$lat" "$lon" >> "$jobs"
done < "$1"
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
  -panoramaExport "$jobs" -panoramaExportDir "$dir" -panoramaExportFps "$fps" ${surface:+-panoramaExportSurface "$surface"} |
  grep --line-buffered -o '\[書き出し\].*' || true

failed=0
while IFS=$'\t' read -r file _; do
  [ -s "$dir/$file" ] || { echo "書き出せませんでした: $file" >&2; failed=1; }
done < "$jobs"
exit "$failed"
