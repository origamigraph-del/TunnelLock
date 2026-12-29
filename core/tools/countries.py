"""Makes core/src/main/resources/app/tunnellock/core/geo/countries.bin, the country outlines that
Countries.kt reads, from Natural Earth's 1:50m countries (public domain).

usage: countries.py <ne_50m_admin_0_countries.geojson> <countries.bin>
source: https://github.com/nvkelso/natural-earth-vector (geojson/ne_50m_admin_0_countries.geojson)

Format, per ring: two letters of the country code, the number of points, then the points as
differences from the one before (longitude, latitude) in hundredths of a degree. Numbers are
varints, the differences zigzag-coded. Rings of one country follow each other.
"""
import json
import sys

# Places without a code of their own: the code phones and servers use there. None: left out.
NO_CODE = {"N. Cyprus": "CY", "Somaliland": "SO", "Siachen Glacier": None}


def varint(n):
    out = bytearray()
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)
    return bytes(out)


def zigzag(n):
    return varint(n * 2 if n >= 0 else -n * 2 - 1)


countries = {}
for feature in json.load(open(sys.argv[1]))["features"]:
    p, g = feature["properties"], feature["geometry"]
    code = p["ISO_A2_EH"] if len(p["ISO_A2_EH"]) == 2 else NO_CODE[p["NAME"]]
    if code is None:
        continue
    polygons = [g["coordinates"]] if g["type"] == "Polygon" else g["coordinates"]
    countries.setdefault(code, []).extend(ring for polygon in polygons for ring in polygon)

out = bytearray()
for code in sorted(countries):
    for ring in countries[code]:
        points = []
        for lon, lat, *_ in ring:
            q = (round(lon * 100), round(lat * 100))
            if not points or points[-1] != q:
                points.append(q)
        if len(points) < 4:
            continue
        out += code.encode() + varint(len(points))
        x = y = 0
        for lon, lat in points:
            out += zigzag(lon - x) + zigzag(lat - y)
            x, y = lon, lat
open(sys.argv[2], "wb").write(out)
print(len(countries), "countries,", len(out), "bytes")
