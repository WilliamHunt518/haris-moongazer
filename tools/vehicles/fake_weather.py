"""Pretend weather, for rehearsing the weather warnings on the Mission page. Python 3 with Pillow (pip install pillow).

    python tools/vehicles/fake_weather.py calm          (or: gusty, building, shower, rain, nowind, noradar)
    then start HARIS with JAVA_OPTS=-Dharis.weather=http://localhost:8099

It answers like Open-Meteo and RainViewer do, with made-up numbers. The page marks it as pretend weather. Type another
scene's name and press Enter to change the weather while HARIS runs: HARIS sees new wind within 15 minutes and new rain
within 10 (radar pictures come every 10 minutes), or at once after moving the hub about 1 km (rain) or 10 km (wind). Restarting HARIS is quickest.

calm: light wind, dry. gusty: over the limit now. building: over the limit next hour. shower: rain closing in from the
west. rain: rain here. nowind: the forecast fails. noradar: the radar fails.
"""
import io, json, math, re, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse
from PIL import Image, ImageDraw

PORT = 8099
SCENES = ("calm", "gusty", "building", "shower", "rain", "nowind", "noradar")
scene = sys.argv[1] if len(sys.argv) > 1 else "calm"
where = [52.1, 1.2]             # moves to wherever the forecast is asked for
TILE, KM = 512, 40075.017
# (km across, colour): RainViewer's "Universal Blue", from light at the edge to heavy in the middle
RINGS = ((1.0, (206, 192, 135, 150)), (0.85, (0, 163, 224, 255)), (0.6, (0, 119, 170, 255)), (0.35, (0, 85, 136, 255)), (0.18, (255, 170, 0, 255)))


def hourly():
    top = int(time.time()) // 3600 * 3600
    n = [top + 3600 * (i - 3) for i in range(48)]
    gust, rain = [], []
    for i in range(48):
        ahead = i - 4           # 0 is the hour that is running: values are stamped with the end of their hour
        g = 10 + 3 * math.sin(i / 3)
        if scene == "gusty": g += 14
        if scene == "building": g = 12 if ahead <= 0 else min(27, 21 + 2 * ahead)
        gust.append(round(g, 1))
        rain.append(1.2 if scene == "rain" and ahead <= 1 else 0.6 if scene == "shower" and ahead in (1, 2) else 0.0)
    return {"hourly_units": {"wind_gusts_10m": "mp/h"}, "hourly": {"time": n, "wind_speed_10m": [round(g * 0.6, 1) for g in gust],
            "wind_gusts_10m": gust, "wind_direction_10m": [250 + i % 30 for i in range(48)], "precipitation": rain}}


def frames():
    last = int(time.time()) // 600 * 600
    return [last - 600 * i for i in range(12, -1, -1)]


def picture(t, z, x, y):
    im = Image.new("RGBA", (TILE, TILE))
    if scene not in ("shower", "rain"): return im
    lat, lng = where
    n = TILE * 2 ** z
    s = math.sin(math.radians(lat))
    cx, cy = (lng + 180) / 360 * n - x * TILE, (0.5 - math.log((1 + s) / (1 - s)) / (4 * math.pi)) * n - y * TILE
    px = n / (KM * math.cos(math.radians(lat)))                 # pixels to a km
    ago = (frames()[-1] - t) / 60
    d = ImageDraw.Draw(im)
    for east, south, across in ((-34, 4, 16), (-46, -14, 11), (-52, 20, 13), (-70, 0, 20)):
        if scene == "rain": east += 30
        ex, ey = cx + (east - 0.55 * ago) * px, cy + south * px     # 33 km/h from the west
        for share, colour in RINGS:
            r = across * share * px
            d.ellipse((ex - r, ey - r * 0.8, ex + r, ey + r * 0.8), fill=colour)
    return im


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/v1/forecast":
            if scene == "nowind": return self.answer(503, b"", "text/plain")
            q = parse_qs(u.query)
            where[:] = float(q["latitude"][0]), float(q["longitude"][0])
            return self.answer(200, json.dumps(hourly()).encode(), "application/json")
        if u.path.endswith("/meta.json"):
            return self.answer(200, json.dumps({"last_run_initialisation_time": int(time.time()) // 3600 * 3600 - 5 * 3600}).encode(), "application/json")
        if scene == "noradar": return self.answer(503, b"", "text/plain")
        if u.path == "/public/weather-maps.json":
            return self.answer(200, json.dumps({"host": f"http://localhost:{PORT}", "radar": {"past": [{"time": t, "path": f"/v2/radar/{t}"} for t in frames()]}}).encode(), "application/json")
        m = re.fullmatch(r"/v2/(coverage|radar)/(\d+)/512/(\d+)/(\d+)/(\d+)/[\d_/]+\.png", u.path)
        if not m: return self.answer(404, b"", "text/plain")
        im = Image.new("RGBA", (TILE, TILE)) if m[1] == "coverage" else picture(*map(int, m.groups()[1:]))
        out = io.BytesIO()
        im.save(out, "PNG")
        self.answer(200, out.getvalue(), "image/png")

    def answer(self, status, body, kind):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


if scene not in SCENES: sys.exit("Choose one of: " + ", ".join(SCENES))
server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()
print(f"Pretend weather on http://localhost:{PORT}: {scene}. Another of {', '.join(SCENES)} changes it; Ctrl+C stops.", flush=True)
try:
    for line in sys.stdin:
        if line.strip() in SCENES:
            scene = line.strip()
            print("Now:", scene, flush=True)
    threading.Event().wait()
except KeyboardInterrupt:
    pass
