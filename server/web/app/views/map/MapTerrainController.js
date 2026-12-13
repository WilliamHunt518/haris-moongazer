/**
 * "Roads and water" map layer: draws the scenario's terrain file (roads, tracks, buildings, water; made at prep time
 * by tools/terrain/make_terrain.py) and the routes the ground vehicles and boats have planned over it. Shown with the
 * "terrain" UI option. The OpenStreetMap attribution is shown whenever the layer is.
 */
var MapTerrainController = {
    layer: null,
    loadedFile: null,
    routes: {},
    attribution: null,
    visible: false,
    STYLES: {
        road: {strokeColor: "#ff8f00", strokeWeight: 2.5, strokeOpacity: 0.9},
        track: {strokeColor: "#8d6e63", strokeWeight: 1.5, strokeOpacity: 0.9},
        building: {fillColor: "#616161", fillOpacity: 0.35, strokeColor: "#424242", strokeWeight: 0.5, strokeOpacity: 0.6},
        water: {fillColor: "#1e88e5", fillOpacity: 0.45, strokeColor: "#1565c0", strokeWeight: 1, strokeOpacity: 0.8},
        waterway: {strokeColor: "#1e88e5", strokeWeight: 6, strokeOpacity: 0.6},
        cliff: {strokeColor: "#4e342e", strokeWeight: 4, strokeOpacity: 0.9}
    },
    ROUTE_COLOURS: {GROUND: "#7b1fa2", WATER: "#d81b60"},

    bind: function (context) {
        this.bindEvents = _.bind(this.bindEvents, context);
        this.sync = _.bind(this.sync, context);
        this.drawRoutes = _.bind(this.drawRoutes, context);
    },
    bindEvents: function () {
        var self = this;
        $('#terrain_overlay_toggle').change(function () {
            MapController.toggleUIOption("terrain", $(this).is(":checked"));
        });
        this.state.on("change:terrainFile change:uiOptions", function () {
            MapTerrainController.sync();
        });
    },
    /** Loads the terrain file when the scenario changes and shows or hides the layer. */
    sync: function () {
        var file = this.state.get("terrainFile") || null;
        var on = !!file && MapController.isEnabledUIOption("terrain");
        if (typeof google === "undefined" || !this.map) return;
        var T = MapTerrainController;
        if (file !== T.loadedFile) {
            if (T.layer) T.layer.setMap(null);
            T.layer = null;
            T.loadedFile = file;
            if (file) {
                T.layer = new google.maps.Data();
                T.layer.setStyle(function (f) {
                    var s = T.STYLES[f.getProperty("class")] || {visible: false};
                    var style = _.extend({clickable: false, zIndex: 1}, s);
                    if (f.getProperty("class") === "waterway" && f.getProperty("width")) {
                        style.strokeWeight = Math.max(3, Math.min(14, f.getProperty("width") / 3));
                    }
                    return style;
                });
                T.layer.loadGeoJson(file);
            }
        }
        if (T.layer) T.layer.setMap(on ? this.map : null);
        T.visible = on;
        if (!T.attribution) {
            T.attribution = document.createElement("div");
            T.attribution.style.cssText = "background:rgba(255,255,255,.8);font:11px Roboto,Arial,sans-serif;" +
                "padding:1px 6px;margin:0 2px 2px 0;color:#333;display:none";
            this.map.controls[google.maps.ControlPosition.BOTTOM_RIGHT].push(T.attribution);
        }
        T.attribution.textContent = this.state.get("terrainAttribution") || "Map data © OpenStreetMap contributors";
        T.attribution.style.display = on ? "block" : "none";
        if (!on) MapTerrainController.drawRoutes();
    },
    /** Draws the planned route of each ground vehicle and boat while the layer is on. */
    drawRoutes: function () {
        if (typeof google === "undefined" || !this.map) return;
        var T = MapTerrainController;
        var seen = {};
        var self = this;
        if (T.visible) {
            this.state.agents.forEach(function (agent) {
                var mode = agent.get("movement");
                if (mode !== "GROUND" && mode !== "WATER") return;
                var route = agent.getRoute() || [];
                if (!route.length || !agent.isVisible()) return;
                var path = [agent.getPosition()];
                route.forEach(function (c) {
                    path.push(new google.maps.LatLng(c.latitude, c.longitude));
                });
                var line = T.routes[agent.getId()];
                if (!line) {
                    line = T.routes[agent.getId()] = new google.maps.Polyline({
                        clickable: false, strokeColor: T.ROUTE_COLOURS[mode], strokeOpacity: 0.9, strokeWeight: 4,
                        zIndex: 3, map: self.map
                    });
                }
                line.setPath(path);
                line.setMap(self.map);
                seen[agent.getId()] = true;
            });
        }
        _.each(T.routes, function (line, id) {
            if (!seen[id]) line.setMap(null);
        });
    }
};
