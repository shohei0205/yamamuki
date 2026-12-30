#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The yamamuki Authors
# SPDX-License-Identifier: MIT

# 動画を書き出す機能(ビルド条件 PROMO_EXPORT)を入れた素材用のアプリをビルドし、シミュレータの山むきに上書きで入れる。
# export-panorama.sh と export-drone.sh から呼ぶ。
# 使い方: ios/scripts/install-promo-app.sh <シミュレータの UDID か名前>
set -euo pipefail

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
xcrun simctl install "${1:?}" "$root/build/promo/Build/Products/Debug-iphonesimulator/Yamamuki.app"
