"""Render the low-zoom geographic overview from Natural Earth 1:50m GeoJSON.
Usage: python tools/overview.py INPUT_DIRECTORY, with Pillow installed.
Data source and input filenames are listed in docs/NOTICE.md.
"""
from pathlib import Path
import json
import math
import sys
from PIL import Image, ImageDraw

base = Path(sys.argv[1])
size = 4096
ocean, earth, water = "#b9dfe5", "#e0ead3", "#9dcdd8"
image = Image.new("RGB", (size, size), ocean)
draw = ImageDraw.Draw(image)


def project(coord):
    lon, lat = coord[:2]
    rad = math.radians(max(-85.05112878, min(85.05112878, lat)))
    return ((lon + 180) / 360 * size, (1 - math.asinh(math.tan(rad)) / math.pi) * size / 2)


for key in ("land", "rivers_lake_centerlines", "lakes"):
    for feature in json.loads((base / (key + ".json")).read_text())["features"]:
        geom = feature["geometry"]
        coords = geom["coordinates"]
        if geom["type"] == "MultiLineString":
            for line in coords:
                draw.line(list(map(project, line)), water, width=2)
            continue
        for polygon in coords if geom["type"] == "MultiPolygon" else [coords]:
            for i, ring in enumerate(polygon):
                fill = earth if (key == "land") != bool(i) else ocean
                draw.polygon(list(map(project, ring)), fill, outline="#86bdba")
image.resize((2048, 2048), Image.Resampling.LANCZOS).save(
    "app/src/main/res/drawable-nodpi/overview.webp", lossless=True)

# Retain only the coordinates and short names needed for decluttered overview labels.
towns = json.loads((base / "cities.json").read_text())["features"]
towns.sort(key=lambda row: row["properties"]["POP_MAX"], reverse=True)
with open("app/src/main/res/raw/places.tsv", "w") as out:
    for town in towns:
        label = town["properties"]["NAME_ZH"]
        if label and len(label) <= 6:
            x, y = project(town["geometry"]["coordinates"])
            out.write(f"{x / size:.7f}\t{y / size:.7f}\t{label}\n")
