"""Natural Earth (public domain) + GeoNames cities15000 (CC-BY 4.0) -> compact text asset for GPSTest Volo's offline 'what am I flying over'.

Lines:
  C|name|iso2            country, followed by its rings
  S|name                 sea/ocean, followed by its rings
  R|lat,lon;lat,lon;...  ring of the last C/S, coordinates in 1/100 degree (integers)
  P|name|country|region|pop|lat|lon   populated place, coordinates in 1/10000 degree
"""
import json, math, sys

src, out = sys.argv[1], sys.argv[2]
geonames = sys.argv[3] if len(sys.argv) > 3 else None  # cities15000.txt

# English exonyms GeoNames uses as main name -> Italian
IT_NAMES = {
    "Padua|IT": "Padova", "Turin|IT": "Torino", "Milan|IT": "Milano", "Florence|IT": "Firenze", "Venice|IT": "Venezia",
    "Naples|IT": "Napoli", "Rome|IT": "Roma", "Genoa|IT": "Genova", "Mantua|IT": "Mantova", "Leghorn|IT": "Livorno",
    "Syracuse|IT": "Siracusa", "Munich|DE": "Monaco di Baviera", "Cologne|DE": "Colonia", "Prague|CZ": "Praga",
    "Warsaw|PL": "Varsavia", "Lisbon|PT": "Lisbona", "London|GB": "Londra", "Paris|FR": "Parigi", "Brussels|BE": "Bruxelles",
    "Geneva|CH": "Ginevra", "Zurich|CH": "Zurigo", "Athens|GR": "Atene", "Moscow|RU": "Mosca", "Belgrade|RS": "Belgrado",
    "Bucharest|RO": "Bucarest", "Copenhagen|DK": "Copenaghen", "Stockholm|SE": "Stoccolma", "Seville|ES": "Siviglia",
    "Marseille|FR": "Marsiglia", "Nice|FR": "Nizza", "Vienna|AT": "Vienna", "Lyon|FR": "Lione", "Strasbourg|FR": "Strasburgo",
    "Toulouse|FR": "Tolosa", "Bordeaux|FR": "Bordeaux", "Barcelona|ES": "Barcellona", "Saragossa|ES": "Saragozza",
    "Zaragoza|ES": "Saragozza", "Hamburg|DE": "Amburgo", "Nuremberg|DE": "Norimberga", "Frankfurt am Main|DE": "Francoforte",
    "Dresden|DE": "Dresda", "Antwerp|BE": "Anversa", "The Hague|NL": "L'Aia", "Edinburgh|GB": "Edimburgo",
    "Dublin|IE": "Dublino", "Krakow|PL": "Cracovia", "Kraków|PL": "Cracovia", "Ljubljana|SI": "Lubiana", "Rijeka|HR": "Fiume",
    "Split|HR": "Spalato", "Zadar|HR": "Zara", "Pula|HR": "Pola", "Koper|SI": "Capodistria", "Dubrovnik|HR": "Ragusa (Dubrovnik)",
    "Istanbul|TR": "Istanbul", "Cairo|EG": "Il Cairo", "Algiers|DZ": "Algeri", "Tunis|TN": "Tunisi", "Tripoli|LY": "Tripoli",
    "Valletta|MT": "La Valletta", "Bratislava|SK": "Bratislava", "Bern|CH": "Berna", "Basel|CH": "Basilea",
    "Lucerne|CH": "Lucerna", "Innsbruck|AT": "Innsbruck", "Salzburg|AT": "Salisburgo", "Klagenfurt|AT": "Klagenfurt",
}


def rings(geom):
    polys = geom["coordinates"] if geom["type"] == "MultiPolygon" else [geom["coordinates"]]
    for poly in polys:
        for ring in poly[:1]:  # outer rings only: holes are rare and small at this scale
            pts, last = [], None
            for lon, lat in ring:
                q = (round(lat * 100), round(lon * 100))
                if q != last:
                    pts.append(q); last = q
            if len(pts) >= 4:
                yield pts

def clean(s):
    return (s or "").replace("|", "/").replace("\n", " ").strip()

lines = []
it_by_a3 = {}
it_by_iso2 = {}
for f in json.load(open(f"{src}/ne_50m_admin_0_countries.geojson"))["features"]:
    p = f["properties"]
    it_by_a3[p.get("ADM0_A3")] = clean(p.get('NAME_IT') or p['NAME'])
    for k in ("ISO_A2", "ISO_A2_EH"):
        if p.get(k) and p[k] != "-99":
            it_by_iso2.setdefault(p[k], clean(p.get('NAME_IT') or p['NAME']))
    lines.append(f"C|{clean(p.get('NAME_IT') or p['NAME'])}|{clean(p.get('ISO_A2'))}")
    for r in rings(f["geometry"]):
        lines.append("R|" + ";".join(f"{a},{b}" for a, b in r))
for f in json.load(open(f"{src}/ne_10m_geography_marine_polys.geojson"))["features"]:
    p = f["properties"]
    name = clean(p.get("name_it") or p.get("name"))
    if not name:
        continue
    lines.append(f"S|{name}")
    for r in rings(f["geometry"]):
        lines.append("R|" + ";".join(f"{a},{b}" for a, b in r))
ne_places = []
for f in json.load(open(f"{src}/ne_10m_populated_places.geojson"))["features"]:
    p = f["properties"]
    ne_places.append((p["LATITUDE"], p["LONGITUDE"], clean(p.get("NAME_IT") or p["NAME"]),
                      it_by_a3.get(p.get("ADM0_A3")) or clean(p.get("ADM0NAME")), clean(p.get("ADM1NAME")),
                      int(p.get("POP_MAX") or 0), clean(p.get("NAME"))))

def km(a, b, c, d):
    x = math.radians(d - b) * math.cos(math.radians((a + c) / 2)); y = math.radians(c - a)
    return 6371 * math.hypot(x, y)

n = 0
if geonames:
    # Natural Earth places by 1-degree cell, to borrow Italian names and regions for the same town
    grid = {}
    for q in ne_places:
        grid.setdefault((int(q[0] // 1), int(q[1] // 1)), []).append(q)
    for line in open(geonames, encoding="utf-8"):
        c = line.rstrip("\n").split("\t")
        if len(c) < 15 or c[6] != "P" or c[7] == "PPLX":  # PPLX = city district
            continue
        name, lat, lon, cc, pop = c[1], float(c[4]), float(c[5]), c[8], int(c[14] or 0)
        country = it_by_iso2.get(cc, cc)
        region = ""
        best = None
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                for q in grid.get((int(lat // 1) + dy, int(lon // 1) + dx), []):
                    d = km(lat, lon, q[0], q[1])
                    if d < 8 and q[3] == country and (best is None or d < best[0]):
                        best = (d, q)
        if best and name in (best[1][6], best[1][2]):
            name, region = best[1][2], best[1][4]
        name = IT_NAMES.get(f"{name}|{cc}", name)
        lines.append("P|%s|%s|%s|%d|%d|%d" % (clean(name), country, region, pop,
                                               round(lat * 10000), round(lon * 10000)))
        n += 1
else:
    for q in ne_places:
        lines.append("P|%s|%s|%s|%d|%d|%d" % (q[2], q[3], q[4], q[5], round(q[0] * 10000), round(q[1] * 10000)))
        n += 1
open(out, "w").write("\n".join(lines) + "\n")
print(len(lines), "lines,", n, "places")
