"""The height of what stands on the ground, roofs and treetops included, for make_world.py to measure buildings by.

In England the Environment Agency has flown the country with a laser and publishes the highest thing it hit in every
square metre: the LIDAR Composite First Return Digital Surface Model, 1 m, under the Open Government Licence v3. Its
service is asked once for each place, a square kilometre at a time, and the answer is kept in local-data/world/cache.

The service refuses whoever asks too much (HTTP 429), and some networks are refused always. Then, and outside England,
there is no survey: make_world.py falls back to what OpenStreetMap says of each building, and to guesses. A surface
model downloaded by hand, as a GeoTIFF in any projection, can be given instead (make_world.py --surface).
"""
import os
import time
import urllib.error
import urllib.parse
import urllib.request

import numpy as np

SERVICE = "https://environment.data.gov.uk/spatialdata/lidar-composite-digital-surface-model-first-return-dsm-1m/wcs"
COVERAGE = "df4e3ec3-315e-48aa-aaaf-b5ae74d7b2bb__Lidar_Composite_Elevation_FZ_DSM_1m"
CREDIT = "Building heights: LIDAR Composite First Return DSM 1m © Environment Agency copyright and/or database right 2022 (OGL v3)"
ENGLAND = (49.8, -6.5, 55.9, 1.9)   # south, west, north, east: nothing is asked for a place outside this box
TILE = 1000                         # metres of survey in one request
WAITS = (0, 10, 30)                 # seconds before each try of a request that is refused as one too many


class NoSurvey(Exception):
    """There is no survey to go by; the message says why."""


def to_grid(place, x, y, crs):
    """Metres from the centre of the place to coordinates of `crs`. The few kilometres of a place are nearly a plane in any
    projection, so the corners of a coarse net are worked out exactly and the rest lie between them."""
    from rasterio.warp import transform
    net = 33
    cols, rows = np.linspace(0, x.shape[1] - 1, net), np.linspace(0, x.shape[0] - 1, net)
    xs, ys = x[np.ix_(rows.round().astype(int), cols.round().astype(int))], y[np.ix_(rows.round().astype(int), cols.round().astype(int))]
    lng, lat = place.lng + xs / place.k, place.lat + ys / 111320.0
    e, n = transform("EPSG:4326", crs, lng.ravel().tolist(), lat.ravel().tolist())
    e, n = np.asarray(e).reshape(net, net), np.asarray(n).reshape(net, net)
    r, c = np.meshgrid(np.arange(x.shape[0]) * (net - 1) / (x.shape[0] - 1), np.arange(x.shape[1]) * (net - 1) / (x.shape[1] - 1), indexing="ij")
    i, j = np.minimum(r.astype(int), net - 2), np.minimum(c.astype(int), net - 2)
    fr, fc = r - i, c - j

    def between(a):
        return (a[i, j] * (1 - fc) + a[i, j + 1] * fc) * (1 - fr) + (a[i + 1, j] * (1 - fc) + a[i + 1, j + 1] * fc) * fr
    return between(e), between(n)


def sample(d, e, n, out):
    """Fills `out` with the surface of the open raster `d` at the points e, n that lie within it, taking the nearest
    cell: between a roof and the ground beside it there is nothing in between."""
    a = d.read(1).astype(float)
    if d.nodata is not None:
        a[a == d.nodata] = np.nan
    a[(a < -500) | (a > 9000)] = np.nan
    inv = ~d.transform
    col, row = inv.a * e + inv.b * n + inv.c, inv.d * e + inv.e * n + inv.f
    within = (col >= 0) & (col < d.width) & (row >= 0) & (row < d.height)
    out[within] = a[row[within].astype(int), col[within].astype(int)]


def from_file(path, place, x, y):
    """The surface at each point from a GeoTIFF, NaN where it has none."""
    import rasterio
    out = np.full(x.shape, np.nan)
    with rasterio.open(path) as d:
        if d.crs is None:
            raise NoSurvey("%s doesn't say which projection it is in" % path)
        e, n = to_grid(place, x, y, d.crs)
        sample(d, e, n, out)
    if not np.isfinite(out).any():
        raise NoSurvey("%s doesn't cover this place" % path)
    return out


def fetch(url):
    last = None
    for wait in WAITS:
        time.sleep(wait)
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "haris-place-maker/1.0"}), timeout=120) as r:
                data = r.read()
            if data[:2] not in (b"II", b"MM"):     # an error page instead of a TIFF
                raise NoSurvey("the survey's service answered with something else than a picture")
            return data
        except urllib.error.HTTPError as e:
            last = e
            if e.code != 429:
                break
        except urllib.error.URLError as e:
            last = e
            break
    if isinstance(last, urllib.error.HTTPError) and last.code == 429:
        raise NoSurvey("the survey's service says it is being asked too much (429); try again later, or from another network")
    raise NoSurvey("the survey's service didn't answer (%s)" % last)


def surface_heights(place, x, y, cache):
    """Metres above the sea of the highest thing at each point, NaN where nothing was measured. Raises NoSurvey."""
    path = os.path.join(cache, "surface-%.5f-%.5f-%d.npy" % (place.lat, place.lng, x.shape[0]))
    if os.path.exists(path):
        return np.load(path)
    south, west, north, east = ENGLAND
    if not (south < place.lat < north and west < place.lng < east):
        raise NoSurvey("the laser survey covers England only")
    import rasterio
    e, n = to_grid(place, x, y, "EPSG:27700")
    out = np.full(x.shape, np.nan)
    for e0 in range(int(e.min() // TILE) * TILE, int(e.max()) + 1, TILE):
        for n0 in range(int(n.min() // TILE) * TILE, int(n.max()) + 1, TILE):
            query = [("service", "WCS"), ("version", "2.0.1"), ("request", "GetCoverage"), ("coverageId", COVERAGE), ("format", "image/tiff"),
                     ("subset", "E(%d,%d)" % (e0, e0 + TILE)), ("subset", "N(%d,%d)" % (n0, n0 + TILE))]
            with rasterio.MemoryFile(fetch(SERVICE + "?" + urllib.parse.urlencode(query))) as m, m.open() as d:
                sample(d, e, n, out)
    if not np.isfinite(out).any():
        raise NoSurvey("the laser survey has nothing here")
    os.makedirs(cache, exist_ok=True)
    np.save(path, out)
    return out
