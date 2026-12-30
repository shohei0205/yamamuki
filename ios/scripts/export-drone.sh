#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The yamamuki Authors
# SPDX-License-Identifier: MIT

# 3D の地形の上をドローンのように飛ぶ 4K の動画を、撮り方のプラン(JSON)から書き出す。プランの書き方は docs/drone-video.md を参照。
# export-panorama.sh と同じく、書き出す機能は素材用のアプリだけに入れ、シミュレータの山むきに上書きで入れる(アプリのデータは残る)。
# 前もって、開発版で山データと地形データをダウンロードしておく。
set -euo pipefail

usage() {
  cat <<'USAGE'
使い方: ios/scripts/export-drone.sh [オプション] <プラン.json>... <書き出すフォルダ>
  --sim <UDID か名前>   シミュレータ(既定: 起動中の 1 台)
  --fps <数>            毎秒のコマ数(既定: 60)
  --stills <秒,秒,…>    動画の代わりに、その時刻のコマだけを PNG で書き出す。小数第 2 位まで。プランを確かめるときに使う
  --surface <地図>      地面に貼る地理院タイル(既定: 地表データの色で塗る)。gsi-photo(写真)・gsi-pale(淡色地図)・
                        gsi-std(標準地図)・gsi-hillshade(陰影起伏図)・gsi-relief(色別標高図)。
                        1 本ごとに千枚近いタイルを取るので、必要なときだけ使う

プランのファイルの名前で「槍ヶ岳.mp4」のように書き出す。もうある動画は飛ばす。
USAGE
}

app=io.github.shohei0205.yamamuki
sim=booted fps=60 stills='' surface=''
while [ $# -gt 0 ]; do
  case "$1" in
    --sim) sim=${2:?}; shift 2 ;;
    --fps) fps=${2:?}; shift 2 ;;
    --stills) stills=${2:?}; shift 2 ;;
    --surface) surface=${2:?}; shift 2 ;;
    -h|--help) usage; exit ;;
    -*) usage >&2; exit 2 ;;
    *) break ;;
  esac
done
[ $# -ge 2 ] || { usage >&2; exit 2; }

case "$surface" in
  ''|gsi-photo|gsi-pale|gsi-std|gsi-hillshade|gsi-relief) ;;
  *) echo "--surface の地図の名前が違います: $surface" >&2; exit 2 ;;
esac
[[ $fps =~ ^[1-9][0-9]*$ ]] || { echo "--fps には 1 以上の整数を書いてください: $fps" >&2; exit 2; }
[[ -z $stills || $stills =~ ^[0-9]+(\.[0-9]{1,2})?(,[0-9]+(\.[0-9]{1,2})?)*$ ]] ||
  { echo "--stills には秒数を小数第 2 位までで、コンマで区切って書いてください: $stills" >&2; exit 2; }
out=${!#}
mkdir -p "$out"
dir=$(cd "$out" && pwd)

jobs=$(mktemp)
trap 'rm -f "${jobs:?}"' EXIT
while [ $# -gt 1 ]; do
  [ -f "$1" ] && [ -r "$1" ] || { echo "プランのファイルを読めません: $1" >&2; exit 2; }
  file=$(basename "$1" .json).mp4
  if [ -z "$stills" ] && [ -e "$dir/$file" ]; then
    echo "もうあるので飛ばします: $file"
  else
    printf '%s\t%s\n' "$file" "$(cd "$(dirname "$1")" && pwd)/$(basename "$1")" >> "$jobs"
  fi
  shift
done
[ -s "$jobs" ] || { echo '書き出すものがありません。'; exit; }

root=$(cd "$(dirname "$0")/.." && pwd)
"$root/scripts/install-promo-app.sh" "$sim"

# OS の出力が同じ行の前に混ざることがあるので、目印から先だけを出す。アプリは、すべて終えると自分で終了する。
result=$(mktemp)
trap 'rm -f "${jobs:?}" "${result:?}"' EXIT
xcrun simctl launch --console-pty --terminate-running-process "$sim" "$app" \
  -droneExport "$jobs" -droneExportDir "$dir" -droneExportFps "$fps" \
  ${stills:+-droneExportStills "$stills"} ${surface:+-panoramaExportSurface "$surface"} |
  grep --line-buffered -o '\[書き出し\].*' | tee "$result" || true

# 1 本ごとに「書き出しました」が 1 つ、コマだけのときは時刻の数だけ出る。
each=1
[ -z "$stills" ] || each=$(tr ',' '\n' <<< "$stills" | wc -l)
[ "$(grep -c '書き出しました: ' "$result")" -eq $(($(wc -l < "$jobs") * each)) ] ||
  { echo '書き出せなかったものがあります。' >&2; exit 1; }
