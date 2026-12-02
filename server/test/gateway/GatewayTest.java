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
}
