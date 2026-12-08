package gateway;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GatewayTest {
    @Test
    void passesTheLookOnToThePage() {
        assertEquals("/sandbox.html?look=classic", Gateway.withLook("/sandbox.html", "classic"));
        assertEquals("/?look=modern", Gateway.withLook("/", "modern"));
        assertEquals("/page.html?a=1&look=classic", Gateway.withLook("/page.html?a=1", "classic"));
    }

    @Test
    void ignoresMissingOrUnknownLooks() {
        assertEquals("/sandbox.html", Gateway.withLook("/sandbox.html", null));
        assertEquals("/sandbox.html", Gateway.withLook("/sandbox.html", "dark\\r\\nX: y"));
    }

    @Test
    void readsTheLookFromThePlayQuery() {
        assertEquals("classic", Gateway.queryParam("scenario=Demos%2FDigitalTwin.json&look=classic", "look"));
        assertEquals("PFM_SFV.json", Gateway.queryParam("look=classic&scenario=PFM_SFV.json", "scenario"));
    }

    @Test
    void sendsOnlyTheTwoPlayerGameToTheSharedSimulator() {
        String page = "/studio.html?view=strategic";
        assertTrue(Gateway.duoRoute("/studio.html", true, page));
        assertTrue(Gateway.duoRoute("/strattac/match", false, page));
        assertTrue(Gateway.duoRoute("/strattac/state", false, page));
        assertTrue(Gateway.duoRoute("/studio/panels/duo.js", false, page));
        // the launch page, other pages and anything that loads or resets a mission stay away from it
        assertFalse(Gateway.duoRoute("/", true, page));
        assertFalse(Gateway.duoRoute("/sandbox.html", true, page));
        assertFalse(Gateway.duoRoute("/mode/scenario", false, page));
        assertFalse(Gateway.duoRoute("/mode/scenario/start", false, page));
        assertFalse(Gateway.duoRoute("/reset", false, page));
        assertFalse(Gateway.duoRoute("/strattac/results", false, page));
    }

    @Test
    void theBusyPageOffersTheTwoPlayerGameWhenItIsRunning() {
        assertTrue(Gateway.busyPage("RelayRescue.json").contains("/play?scenario=RelayRescue.json"));
        assertFalse(Gateway.busyPage(null).contains("Relay Rescue"));
    }

    @Test
    void theSharedGameBannerHasNoClock() {
        String out = new String(Gateway.addBanner("<html><body>x</body></html>".getBytes(), -1));
        assertTrue(out.contains("nothing personal is recorded"));
        assertFalse(out.contains("mg-demo-left"));
    }
}
