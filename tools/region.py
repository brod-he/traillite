"""Build the embedded regional overview. Supply the directory from docs/NOTICE.md."""
from io import BytesIO
import json
from math import asinh, radians, tan, pi
from pathlib import Path
import struct
import sys

from PIL import Image, ImageDraw

base = Path(sys.argv[1])
out = Path("app/src/main/res/raw")
side = 512
# z7 slippy tile bounds covering the region, without administrative boundaries.
left, top, right, bottom = 88, 40, 114, 61
image = Image.new("RGB", ((right-left)*side, (bottom-top)*side), "#bfdee6")
draw = ImageDraw.Draw(image)


def project(coord):
    lon, lat = coord[:2]
    x = (lon+180)/360
    y = (1-asinh(tan(radians(max(-85, min(85, lat)))))/pi)/2
    return (x*128-left)*side, (y*128-top)*side


def features(name):
    for f in json.loads((base/(name+".json")).read_text())["features"]:
        if not f["geometry"]:
            continue
        west, south, east, north = f.get("bbox", (-180, -90, 180, 90))
        if west < 141 and east > 67 and north > 8 and south < 56:
            yield f


for name in ("land", "lakes"):
    for f in features(name):
        geo = f["geometry"]
        areas = geo["coordinates"]
        for area in areas if geo["type"] == "MultiPolygon" else [areas]:
            for index, ring in enumerate(area):
                land = (name == "land") == (index == 0)
                draw.polygon(list(map(project, ring)), "#e6eddc" if land else "#bfdee6")

for name in ("rivers_lake_centerlines", "roads"):
    lines = []
    for f in features(name):
        geo = f["geometry"]
        if name == "roads" and f["properties"]["featurecla"] != "Road":
            continue
        for line in geo["coordinates"] if geo["type"] == "MultiLineString" else [geo["coordinates"]]:
            lines.append((f["properties"].get("type") == "Major Highway", list(map(project, line))))
    if name == "roads":
        for major, line in sorted(lines):
            draw.line(line, "#e0ae62" if major else "#ffffff", width=3 if major else 2)
    else:
        for _, line in lines:
            draw.line(line, "#93c6d5", width=2)

with (out/"regional.bin").open("wb") as file:
    file.write(struct.pack(">4i", left, top, right, bottom))
    for y in range(image.height//side):
        for x in range(image.width//side):
            tile = image.crop((x*side,y*side,(x+1)*side,(y+1)*side))
            buf = BytesIO()
            tile.save(buf, "WEBP", lossless=True, method=3)
            file.write(struct.pack(">i", buf.tell()))
            file.write(buf.getvalue())

towns = sorted(features("populated_places"), key=lambda f: -f["properties"]["POP_MAX"])
with (out/"regional_places.tsv").open("w") as file:
    for f in towns:
        x, y = project(f["geometry"]["coordinates"])
        title = f["properties"]["NAME_ZH"]
        if title and len(title) <= 9:
            file.write(f"{(x/side+left)/128:.7f}\t{(y/side+top)/128:.7f}\t{title}\n")
