"""Build an entirely synthetic, georeferenced QA grid for samples/walk.gpx using Pillow."""
from io import BytesIO
from math import pi, radians, asinh, tan, floor
from pathlib import Path
import sqlite3
import sys
from PIL import Image, ImageDraw

target = Path(sys.argv[1])
if target.exists():
    raise FileExistsError(target)
db = sqlite3.connect(target)
with db:
    db.execute("CREATE TABLE metadata(name text PRIMARY KEY, value text)")
    db.execute("""CREATE TABLE tiles(zoom_level integer,tile_column integer,tile_row integer,
        tile_data blob, PRIMARY KEY(zoom_level,tile_column,tile_row))""")
    db.executemany("INSERT INTO metadata VALUES(?,?)", [
        ("format", "png"), ("name", "验收网格 · 非真实地图"), ("type", "baselayer"),
        ("attribution", "TrailLite · 仅限演示"), ("scheme", "tms"),
        ("minzoom", "14"), ("maxzoom", "17"), ("version", "1.0")])
    for z in range(14, 18):
        n = 2**z
        center_x = floor((115.001 + 180) / 360 * n)
        center_y = floor((1 - asinh(tan(radians(30.001))) / pi) / 2 * n)
        for dx in (0, -1, 1):
            for dy in (0, -1, 1):
                x, y = center_x + dx, center_y + dy
                im = Image.new("RGB", (256, 256), "#e3f0e5" if (x+y)%2 else "#e2edea")
                pen = ImageDraw.Draw(im)
                for step in range(0, 256, 32):
                    pen.line((step,0,step,256), fill="#d2e4dd")
                    pen.line((0,step,256,step), fill="#d2e4dd")
                pen.text((6, 4), f"TEST GRID   {z}/{x}/{y}", fill="#537865")
                pen.text((6, 232), "NORTH  ^   /   DEMO ONLY", fill="#537865")
                stream = BytesIO()
                im.save(stream, format="PNG")
                db.execute("INSERT INTO tiles VALUES(?,?,?,?)", (z,x,n-1-y,stream.getvalue()))
assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
assert db.execute("SELECT count(*) FROM tiles").fetchone()[0] == 36
db.close()
