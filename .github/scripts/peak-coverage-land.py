# SPDX-FileCopyrightText: 2026 The yamamuki Authors
# SPDX-License-Identifier: MIT

"""Natural Earth 5.1.2 の ne_10m_admin_0_countries.geojson から日本周辺の配信対象外の陸地を抽出する。
https://github.com/nvkelso/natural-earth-vector/blob/v5.1.2/geojson/ne_10m_admin_0_countries.geojson
使い方: python peak-coverage-land.py 入力.geojson > peak-land.txt (Pillow が必要)
"""

import json
import sys
from pathlib import Path

from PIL import Image, ImageDraw

# 0.02 度単位。南から北へ、各行に緯度番号と陸地の経度番号の区間（終端を含まない）を並べる。
scale = 50
mask = Image.new("1", (75 * scale, 50 * scale))
draw = ImageDraw.Draw(mask)
for feature in json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))["features"]:
    code = feature["properties"]["ADM0_A3"]
    if code == "JPN":
        continue
    geometry = feature["geometry"]
    polygons = geometry["coordinates"]
    if geometry["type"] == "Polygon":
        polygons = [polygons]
    for polygon in polygons:
        xs, ys = zip(*polygon[0])
        if max(xs) < 100 or min(xs) > 175 or max(ys) < 10 or min(ys) > 60:
            continue
        # 山データの配信対象に含まれる北方四島は除く。
        if code == "RUS" and min(xs) > 145 and max(xs) < 149 and min(ys) > 43 and max(ys) < 46:
            continue
        for i, ring in enumerate(polygon):
            draw.polygon([((x - 100) * scale, (y - 10) * scale) for x, y in ring], fill=int(i == 0))

for y in range(mask.height):
    row = [y + 10 * scale]
    land = False
    for x in range(mask.width + 1):
        value = x < mask.width and mask.getpixel((x, y))
        if value != land:
            row.append(x + 100 * scale)
            land = value
    if len(row) > 1:
        print(*row)
