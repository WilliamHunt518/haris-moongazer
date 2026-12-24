package server.vehicles;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

/**
 * Reads rain off the RainViewer radar pictures (https://www.rainviewer.com/api/weather-maps-api.html): how far the
 * nearest rain is from a point, which way, and whether it is getting closer.
 *
 * <p>The pictures are map tiles in one colour scheme, "Universal Blue", at zoom 7 at the most: about 400 m to a pixel
 * in England. Strength is read back from the colour: from 15 dBZ up (steady light rain) a pixel is solid, from 10 dBZ
 * (drizzle, or an echo that never reaches the ground) it is part transparent, and from 35 dBZ (heavy) it is yellow or
 * red. Radar misses fine drizzle and sees things that aren't rain, so all of this is a hint, not a measurement.
 */
final class RainRadar {

    static final int ZOOM = 7, TILE = 512;
    static final double REACH_KM = 60;                    // how far round the point is looked at
    static final double HERE_KM = 2;                      // rain nearer than this counts as rain here
    static final double SOON_MIN = 45;                    // an arrival further off than this isn't worth a guess
    private static final int DRIZZLE = 0x96, SOLID = 0xfe;
    private static final int CLUSTER = 4;                 // wet pixels in a 3 x 3 block before it counts: single ones are noise

    /** The nearest rain in one picture; km is null when there is none within {@link #REACH_KM}. */
    record Nearest(long time, Double km, double bearing, boolean heavy) { }

    /** One map tile at {@link #ZOOM}. */
    record TileId(int x, int y) { }

    interface Tiles {
        /** The picture of this tile, or null when it couldn't be fetched. */
        BufferedImage get(TileId id) throws IOException;
    }

    private RainRadar() {
    }

    static BufferedImage decode(byte[] png) throws IOException {
        BufferedImage i = ImageIO.read(new ByteArrayInputStream(png));
        if (i == null || i.getWidth() != TILE || i.getHeight() != TILE) throw new IOException("the radar sent something that isn't a radar picture");
        return i;
    }

    /** World pixels at {@link #ZOOM}, x to the east and y to the south. */
    static double[] pixel(double lat, double lng) {
        double n = (double) TILE * (1 << ZOOM), s = Math.sin(Math.toRadians(lat));
        return new double[]{(lng + 180) / 360 * n, (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n};
    }

    static double kmPerPixel(double lat) {
        return 40075.017 * Math.cos(Math.toRadians(lat)) / ((double) TILE * (1 << ZOOM));
    }

    static int strength(int argb) {
        int a = argb >>> 24;
        if (a < DRIZZLE) return 0;
        if (a < SOLID) return 1;                          // drizzle, or not reaching the ground
        int red = argb >> 16 & 0xff, blue = argb & 0xff;
        return red >= 0x5d && !(blue >= 0xe0 && red < 0xff) ? 3 : 2;      // the light blues of 15 dBZ also have some red in them
    }

    private static TileId tileOf(int px, int py) {
        int n = 1 << ZOOM;
        return new TileId(Math.floorMod(Math.floorDiv(px, TILE), n), Math.floorDiv(py, TILE));
    }

    /** Looks for the rain nearest to the point in one picture. Fails, rather than saying "dry", when a tile is missing. */
    static Nearest nearest(Tiles tiles, long time, double lat, double lng) throws IOException {
        double[] p = pixel(lat, lng);
        double km = kmPerPixel(lat);
        int r = (int) Math.ceil(REACH_KM / km), cx = (int) Math.floor(p[0]), cy = (int) Math.floor(p[1]), n = 2 * r + 3;
        int[][] s = new int[n][n];
        TileId last = null;
        BufferedImage picture = null;
        for (int j = 0; j < n; j++)
            for (int i = 0; i < n; i++) {
                int px = cx - r - 1 + i, py = cy - r - 1 + j;
                if (py < 0 || py >= TILE << ZOOM) continue;
                TileId id = tileOf(px, py);
                if (!id.equals(last)) {
                    picture = tiles.get(id);
                    if (picture == null) throw new IOException("part of the radar picture is missing");
                    last = id;
                }
                s[j][i] = strength(picture.getRGB(Math.floorMod(px, TILE), Math.floorMod(py, TILE)));
            }
        double best = Double.MAX_VALUE, bx = 0, by = 0;
        for (int j = 1; j < n - 1; j++)
            for (int i = 1; i < n - 1; i++) {
                if (s[j][i] < 2) continue;
                double dx = cx - r - 1 + i + 0.5 - p[0], dy = cy - r - 1 + j + 0.5 - p[1], d = Math.hypot(dx, dy) * km;
                if (d >= best || d > REACH_KM) continue;
                int wet = 0;
                for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++) if (s[j + a][i + b] >= 2) wet++;
                if (wet < CLUSTER) continue;
                best = d;
                bx = dx;
                by = dy;
            }
        if (best == Double.MAX_VALUE) return new Nearest(time, null, 0, false);
        // heavy: any red or yellow within 5 km of that nearest edge
        boolean heavy = false;
        int hx = (int) Math.floor(bx + p[0]) - (cx - r - 1), hy = (int) Math.floor(by + p[1]) - (cy - r - 1), h = (int) Math.ceil(5 / km);
        for (int j = Math.max(0, hy - h); j < Math.min(n, hy + h + 1); j++)
            for (int i = Math.max(0, hx - h); i < Math.min(n, hx + h + 1); i++) heavy |= s[j][i] == 3;
        return new Nearest(time, Math.round(best * 10) / 10.0, (Math.toDegrees(Math.atan2(bx, -by)) + 360) % 360, heavy);
    }

    /**
     * Rough minutes until the nearest rain arrives, from how fast it has closed in over the last half hour (newest
     * picture first), or null when it isn't clearly coming. It takes the edge to keep its speed and to be aimed here.
     */
    static Double minutesAway(List<Nearest> newestFirst) {
        if (newestFirst.size() < 3) return null;
        Nearest now = newestFirst.get(0);
        if (now.km == null || now.km <= HERE_KM) return null;
        Nearest then = null;
        for (Nearest f : newestFirst) if (now.time - f.time >= 15 * 60 && now.time - f.time <= 35 * 60 && f.km != null) then = f;
        Nearest between = newestFirst.get(1);
        if (then == null || between.km == null || between.km < now.km || then.km < between.km) return null;       // not steadily closer
        double kmPerMinute = (then.km - now.km) / ((now.time - then.time) / 60.0);
        if (kmPerMinute < 0.1) return null;               // 6 km/h
        double minutes = (now.km - HERE_KM) / kmPerMinute;
        return minutes <= SOON_MIN ? minutes : null;
    }

    /** The coverage picture is clear where a radar reaches and black where none does. */
    static boolean covered(BufferedImage mask, double lat, double lng) {
        double[] p = pixel(lat, lng);
        return mask.getRGB(Math.floorMod((int) Math.floor(p[0]), TILE), Math.floorMod((int) Math.floor(p[1]), TILE)) >>> 24 < 0x20;
    }

    static TileId tileAt(double lat, double lng) {
        double[] p = pixel(lat, lng);
        return tileOf((int) Math.floor(p[0]), (int) Math.floor(p[1]));
    }

    static String compass(double degrees) {
        String[] names = {"north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"};
        return names[(int) Math.round((degrees % 360 + 360) % 360 / 45) % 8];
    }
}
