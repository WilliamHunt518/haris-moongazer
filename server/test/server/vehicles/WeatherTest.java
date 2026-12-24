package server.vehicles;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tool.GsonUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** The weather warnings against a stand-in for the two services. Above all: missing or old data is never "good". */
class WeatherTest {

    private static final double LAT = 50.9294, LNG = -1.4080;
    private static final long HOUR = 1_798_131_600L;      // on the hour
    private static final int RAIN = 0xff0077aa, HEAVY = 0xffffaa00, DRIZZLE = 0x96cec087;

    @TempDir
    File folder;
    private HttpServer server;
    private Weather weather;
    private long now = HOUR + 1200;

    // what the stand-in answers
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private boolean forecastUp = true, radarUp = true, covered = true;
    private String unit = "mp/h";
    private double gustNow = 10, gustNext = 10;
    private Double rainNow = 0.0, rainNext = 0.0;
    private long radarTime = HOUR + 600;
    private double kmWest = -1, closing = 0;              // where the rain's near edge is now, and km closer each 10 minutes
    private int colour = RAIN;

    @BeforeAll
    static void gson() {
        GsonUtils.create();
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", x -> {
            String path = x.getRequestURI().getPath();
            asked.add(x.getRequestURI().toString());
            byte[] b = path.startsWith("/v1") || path.startsWith("/data") ? (forecastUp ? forecast(path) : null) : radarUp ? radar(path) : null;
            x.sendResponseHeaders(b == null ? 503 : 200, b == null ? -1 : b.length);
            if (b != null) x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        weather = new Weather(base(), () -> now, folder);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String base() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    private byte[] forecast(String path) {
        if (path.startsWith("/data")) return ("{\"last_run_initialisation_time\":" + (HOUR - 5 * 3600) + "}").getBytes(StandardCharsets.UTF_8);
        // stamped with the end of the hour
        return String.format(Locale.ROOT, "{\"hourly_units\":{\"wind_gusts_10m\":\"%s\"},\"hourly\":{\"time\":[%d,%d,%d],\"wind_speed_10m\":[5,6,7],\"wind_gusts_10m\":[50,%f,%f],"
                + "\"wind_direction_10m\":[270,270,270],\"precipitation\":[9,%s,%s]}}", unit, HOUR, HOUR + 3600, HOUR + 7200, gustNow, gustNext, rainNow, rainNext).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] radar(String path) throws IOException {
        if (path.endsWith("weather-maps.json")) {
            StringBuilder s = new StringBuilder("{\"host\":\"" + base() + "\",\"radar\":{\"past\":[");
            for (int i = 3; i >= 0; i--) s.append("{\"time\":").append(radarTime - 600 * i).append(",\"path\":\"/v2/radar/").append(radarTime - 600 * i).append("\"}").append(i > 0 ? "," : "");
            return s.append("]}}").toString().getBytes(StandardCharsets.UTF_8);
        }
        String[] p = path.split("/");                     // "", v2, radar, time, 512, z, x, y, ...
        BufferedImage im = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        if (p[2].equals("coverage")) {
            if (!covered) for (int y = 0; y < 512; y++) for (int x = 0; x < 512; x++) im.setRGB(x, y, 0xff000000);
        } else if (kmWest >= 0) {
            double[] at = RainRadar.pixel(LAT, LNG);
            double edge = at[0] - (kmWest + closing * (radarTime - Long.parseLong(p[3])) / 600) / RainRadar.kmPerPixel(LAT);
            int left = Integer.parseInt(p[6]) * 512, top = Integer.parseInt(p[7]) * 512;
            for (int y = 0; y < 512; y++)
                for (int x = 0; x < 512; x++) if (left + x <= edge && Math.abs(top + y - at[1]) < 20) im.setRGB(x, y, colour);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(im, "png", out);
        return out.toByteArray();
    }

    private Map<String, Object> fetched() {
        weather.fetchForecast(Weather.rounded(LAT), Weather.rounded(LNG));
        weather.fetchRadar(LAT, LNG);
        return weather.describe(LAT, LNG);
    }

    @SuppressWarnings("unchecked")
    private static List<String> kinds(Map<String, Object> view) {
        return ((List<Map<String, Object>>) view.get("warnings")).stream().map(w -> w.get("kind") + " " + w.get("level")).toList();
    }

    @SuppressWarnings("unchecked")
    private static String text(Map<String, Object> view) {
        return String.valueOf(((List<Map<String, Object>>) view.get("warnings")).get(0).get("text"));
    }

    @Test
    void calmAndDryIsGood() {
        Map<String, Object> v = fetched();
        assertEquals("good", v.get("level"));
        assertEquals(List.of(), kinds(v));
        assertNull(v.get("missing"));
        // the 50 mph and 9 mm of the hour before are not this hour's
    }

    @Test
    void nothingFetchedIsNotGood() {
        assertEquals("unknown", weather.describe(LAT, LNG).get("level"));
        assertEquals("No weather data", weather.describe(LAT, LNG).get("missing"));
    }

    @Test
    void eitherHalfMissingIsNotGood() {
        radarUp = false;
        Map<String, Object> v = fetched();
        assertEquals("unknown", v.get("level"));
        assertEquals("No rain radar", v.get("missing"));
        gustNow = 30;
        weather.fetchForecast(Weather.rounded(LAT), Weather.rounded(LNG));
        assertEquals("warn", weather.describe(LAT, LNG).get("level"), "a warning is kept though the radar is missing");
    }

    @Test
    void noForecastIsNotGood() {
        forecastUp = false;
        Map<String, Object> v = fetched();
        assertEquals("unknown", v.get("level"));
        assertEquals("No wind forecast", v.get("missing"));
    }

    @Test
    void oldDataIsNotGoodAndKeepsItsAge() {
        assertEquals("good", fetched().get("level"));
        long then = now;
        forecastUp = radarUp = false;
        now += Weather.RADAR_OLD;
        assertEquals("No rain radar", fetched().get("missing"));
        now = then + Weather.FORECAST_OLD + 60;
        Map<String, Object> v = fetched();
        assertEquals("No weather data", v.get("missing"));
        assertEquals(then, ((Map<?, ?>) v.get("forecast")).get("fetched"));
        assertEquals(List.of(), ((Map<?, ?>) v.get("forecast")).get("hours"));
        assertTrue(String.valueOf(((Map<?, ?>) v.get("forecast")).get("error")).contains("503"));
    }

    @Test
    void anotherPlaceIsNotKnownYet() {
        fetched();
        assertEquals("No weather data", weather.describe(LAT + 1, LNG).get("missing"));
    }

    @Test
    void noRadarReachesHere() {
        covered = false;
        assertEquals("No rain radar", fetched().get("missing"));
    }

    @Test
    void aMissingNumberIsNotCalm() {
        rainNow = null;
        assertEquals("No wind forecast", fetched().get("missing"));
    }

    @Test
    void anotherUnitIsRefused() {
        unit = "km/h";
        assertEquals("No wind forecast", fetched().get("missing"));
    }

    @Test
    void gustsAgainstTheLimits() throws Exception {
        gustNow = 24;
        assertEquals(List.of("gust-now warn"), kinds(fetched()));
        assertEquals("Gusts 24 mph this hour, above your limit of 20", text(fetched()));
        gustNow = 20.4;                                   // shown as 20, so judged as 20
        assertEquals(List.of("gust-some careful"), kinds(fetched()));
        gustNow = 12;
        gustNext = 25;
        assertEquals(List.of("gust-next careful"), kinds(fetched()));

        weather.setLimits(Map.of("gustGood", 20.0, "gustMax", 30.0));
        assertEquals(List.of(), kinds(fetched()));
        assertArrayEquals(new double[]{20, 30}, new Weather(base(), () -> now, folder).limits(), "kept on this computer");
        assertThrows(VehicleGateway.Refused.class, () -> weather.setLimits(Map.of("gustGood", 30.0, "gustMax", 20.0)));
        assertThrows(VehicleGateway.Refused.class, () -> weather.setLimits(Map.of()));
    }

    @Test
    void forecastRain() {
        rainNow = 1.0;
        assertEquals(List.of("rain-now warn"), kinds(fetched()));
        rainNow = 0.0;
        rainNext = 0.3;
        assertEquals(List.of("rain-next careful"), kinds(fetched()));
    }

    @Test
    void rainOnTheRadar() {
        kmWest = 8;
        assertEquals(List.of("radar-near careful"), kinds(fetched()));
        assertTrue(text(fetched()).startsWith("Rain 8 km to the west"), text(fetched()));
    }

    @Test
    void rainHere() {
        kmWest = 1;
        colour = HEAVY;
        assertEquals(List.of("radar-here warn"), kinds(fetched()));
        assertTrue(text(fetched()).startsWith("Heavy rain here now"));
    }

    @Test
    void rainComing() {
        kmWest = 20;
        closing = 5;                                      // 30 km/h: 18 km more to go in 36 minutes
        assertEquals(List.of("radar-coming careful"), kinds(fetched()));
        assertTrue(text(fetched()).contains("roughly 35 min"), text(fetched()));
    }

    @Test
    void farOffOrGoingAwayOrDrizzleIsQuiet() {
        kmWest = 30;
        assertEquals("good", fetched().get("level"));
        kmWest = 5;
        colour = DRIZZLE;
        radarTime += 600;
        now += 600;
        assertEquals("good", fetched().get("level"));
        colour = RAIN;
        kmWest = 20;
        closing = -4;
        radarTime += 600;
        now += 600;
        assertEquals("good", fetched().get("level"));
    }

    @Test
    void theExactSpotIsNotSent() {
        fetched();
        for (String url : asked) assertFalse(url.contains("50.92") || url.contains("1.40"), url);
        assertTrue(asked.stream().anyMatch(u -> u.contains("latitude=50.9&longitude=-1.4&")), asked.toString());
    }

    @Test
    void strengths() {
        // RainViewer's own table: 14, 15, 16, 34, 35, 47 and 55 dBZ
        int[] colours = {0xbeded097, 0xff88ddee, 0xff6cd1eb, 0xff004768, 0xffffee00, 0xffe62800, 0xffffaaff}, wanted = {1, 2, 2, 2, 3, 3, 3};
        for (int i = 0; i < colours.length; i++) assertEquals(wanted[i], RainRadar.strength(colours[i]), Integer.toHexString(colours[i]));
        assertEquals(0, RainRadar.strength(0));
    }

    @Test
    void picturesOnlyFromTheList() {
        fetched();
        assertNotNull(weather.picture(radarTime, 7, 63, 42));
        assertNull(weather.picture(radarTime + 1, 7, 63, 42));
        assertNull(weather.picture(radarTime, 8, 63, 42));
        assertNull(weather.picture(radarTime, 3, 8, 0));
    }
}
