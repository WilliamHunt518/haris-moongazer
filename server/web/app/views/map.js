_.provide("App.Views.Map");
_.provide("App.Views.SubMap");

var labels = [];
var agentRoutes = {};
var count = 3;
var ros = null;
var connected = false;
var api = new $.provStoreApi({username: 'atomicorchid', key: '' /* ProvStore upload is disabled; key removed */});
var ps = PostService();

var suppressedLenses = {agent: true,
                        target: true,
                        hazard: true,
                        allocation: true,
                        task: true,
                        battery: true,
}


App.Views.Map = Backbone.View.extend({
    ModeEnum: {
        PAN: 'pan',
        ADD_WAYPOINT_TASK: 'add_waypoint_task',
        ADD_MONITOR_TASK: 'add_monitor_task',
        ADD_PATROL_TASK: 'add_patrol_task',
        ADD_REGION_TASK: 'add_region_task',
        ADD_AGENT: 'add_agent'
    },
    MarkerColourEnum: {
        RED: {'h': 0, 's': 1, 'l': 1, 'name':'red'},
        BLUE: {'h': 240, 's': 3, 'l': 0.8, 'name':'blue'},
        GREEN: {'h': 120, 's': 1, 'l': 1, 'name':'green'},
        ORANGE: {'h': 39, 's': 0.8, 'l': 1.2, 'name':'orange'}
    },
    initialize: function (options) {
        var self = this;

        this.state = options.state;
        this.views = options.views;
        MapController.bind(this);
        MapAgentController.bind(this);
        MapTaskHeatmapController.bind(this);
        MapAgentHeatmapController.bind(this);
        MapTeamTaskHeatmapController.bind(this);
        MapTeamHeatmapController.bind(this);
        MapLensController.bind(this);
        HeatmapUI.bind(this);
        MapTaskController.bind(this);
        MapHazardController.bind(this);
        MapTerrainController.bind(this);
        MapTargetController.bind(this);
        MapImageController.bind(this);

        // The MapTypeId is the default setting (ROADMAP and SATELLITE are the standard two)
        // The _Control variables enable and disable buttons for the user to change this

        var myStyles =[
            {
                featureType: "poi",
                elementType: "labels",
                stylers: [
                    { visibility: "off" }
                ]
            }
        ];

        this.mapOptions = {
            zoom: 15,
            //center: new google.maps.LatLng(50.939025, -1.461583),
            center: new google.maps.LatLng(50.939025, -1.521583),
            mapTypeId: google.maps.MapTypeId.ROADMAP,
            styles: myStyles,
            zoomControl: true,
            zoomControlOptions: {
                position: google.maps.ControlPosition.RIGHT_BOTTOM,
            },

            overviewMapControl: true,
            overviewMapControlOptions: {
                position: google.maps.ControlPosition.RIGHT_TOP,
            },

            streetViewControl: false,
            mapTypeControl: true,
            mapTypeControlOptions: {
                position: google.maps.ControlPosition.RIGHT_TOP,
            },

            scaleControl: true,

            rotateControl: true,
            rotateControlOptions: {
                position: google.maps.ControlPosition.RIGHT_TOP,
            },
            scrollwheel: true,
            styles: [
                {
                    featureType: "all",
                    elementType: "labels",
                    stylers: [
                        { visibility: "off" }
                    ]
                }
            ],
            disableDoubleClickZoom: false,
            disableDefaultUI: true,


            fullscreenControl: true


        };
        $.extend(this.wOptions, options.mapOptions || {});

        this.icons = {
            UAV: $.loadIcon("icons/used/uav.png", "icons/plane.shadow.png", 30, 30),
            UAVManual: $.loadIcon("icons/used/uav_manual.png", "icons/plane.shadow.png", 30, 30),
            UAVWithPack: $.loadIcon("icons/used/uav_with_pack.png", "icons/plane.shadow.png", 30, 30),
            UAVSelected: $.loadIcon("icons/used/uav_selected.png", "icons/plane.shadow.png", 30, 30),
            UAVTimedOut: $.loadIcon("icons/used/uav_timedout.png", "icons/plane.shadow.png", 30, 30),
            UAVMini: $.loadIcon("icons/used/uav_timedout_mini.png", "icons/plane.shadow.png", 30, 30),
            // Colour-coded drones for the degradation study (agent marker "UAV-<colour>")
            "UAV-blue": $.loadIcon("icons/used/uav-blue.png", "icons/plane.shadow.png", 30, 30),
            "UAV-cyan": $.loadIcon("icons/used/uav-cyan.png", "icons/plane.shadow.png", 30, 30),
            "UAV-green": $.loadIcon("icons/used/uav-green.png", "icons/plane.shadow.png", 30, 30),
            "UAV-orange": $.loadIcon("icons/used/uav-orange.png", "icons/plane.shadow.png", 30, 30),
            "UAV-pink": $.loadIcon("icons/used/uav-pink.png", "icons/plane.shadow.png", 30, 30),
            "UAV-purple": $.loadIcon("icons/used/uav-purple.png", "icons/plane.shadow.png", 30, 30),
            "UAV-red": $.loadIcon("icons/used/uav-red.png", "icons/plane.shadow.png", 30, 30),
            "UAV-yellow": $.loadIcon("icons/used/uav-yellow.png", "icons/plane.shadow.png", 30, 30),
            Marker: $.loadIcon("icons/used/marker.png", "icons/msmarker.shadow.png", 10, 34),
            MarkerMonitor: $.loadIcon("icons/used/marker_monitor.png", "icons/msmarker.shadow.png", 10, 34),
            TargetHuman: $.loadIcon("icons/used/man.png", "icons/man.shadow.png", 30, 30),

            TargetUnknown: $.loadIcon("icons/question.png", "icons/man.shadow.png", 30, 30),
            TargetDeepScan: $.loadIcon("icons/rectangle_red.png", "icons/man.shadow.png", 30, 30),
            TargetShallowScan: $.loadIcon("icons/rectangle_green.png", "icons/man.shadow.png", 30, 30),
            TargetDismissed: $.loadIcon("icons/truck.png", "icons/man.shadow.png", 30, 30),
            TruckMarker: $.loadIcon("icons/truck.png", "icons/man.shadow.png", 30, 30),
            BoatMarker: $.loadIcon("icons/modern/boat.png", "icons/plane.shadow.png", 30, 30),
            TargetFound: $.loadIcon("icons/used/man.png", "icons/man.shadow.png", 30, 30),


            FLAG: $.loadIcon("icons/flag_up.png", "icons/man.shadow.png", 15, 15)
        };
        // Extra agent marker types a scenario can pick with "mkr". The classic look has no icons of its own
        // for these, so it draws them with the original ones.
        this.icons.UAVQuad = this.icons.UAV;
        this.icons.UAVFixedWing = this.icons.UAV;
        this.icons.UGV = this.icons.TruckMarker;
        if (window.MG_LOOK !== "classic") {
            // Modern look: top-down quadrotors (and a fixed wing, UGV and hub pad) from icons/modern/.
            // The classic look keeps the original icons above untouched.
            var modern = function (file) {
                return $.loadIcon("icons/modern/" + file + ".png", "icons/plane.shadow.png", 30, 30);
            };
            $.extend(this.icons, {
                UAV: modern("uav"),
                UAVQuad: modern("uav"),
                UAVManual: modern("uav_manual"),
                UAVWithPack: modern("uav_with_pack"),
                UAVSelected: modern("uav_selected"),
                UAVQuadSelected: modern("uav_selected"),
                UAVTimedOut: modern("uav_timedout"),
                UAVMini: modern("uav_mini"),
                UAVFixedWing: modern("fixedwing"),
                UAVFixedWingSelected: modern("fixedwing_selected"),
                TruckMarker: modern("ugv"),
                TruckMarkerSelected: modern("ugv_selected"),
                BoatMarker: modern("boat"),
                BoatMarkerSelected: modern("boat_selected"),
                UGV: modern("ugv"),
                UGVSelected: modern("ugv_selected"),
                FLAG: modern("hub")
            });
            ["blue", "cyan", "green", "orange", "pink", "purple", "red", "yellow"].forEach(function (c) {
                this.icons["UAV-" + c] = modern("uav-" + c);
            }, this);
        }

        this.first = true;

        this.render();
        MapController.bindEvents();
        MapAgentController.bindEvents();
        MapTaskHeatmapController.bindEvents();
        MapAgentHeatmapController.bindEvents();
        MapTaskController.bindEvents();
        MapHazardController.bindEvents();
        MapTerrainController.bindEvents();
        MapTargetController.bindEvents();
        MapImageController.bindEvents();

        setTimeout(function () {
            self.setupROS();
        }, 800);

    },
    render: function () {
        var self = this;

        setTimeout(function () {
            self.views.clickedAgent = "UAV-1";
            /* provenence document submit */
            if (self.state.getProvDoc() == null) {
                ps.initProv(api, 'uav_silver_commander', self.state.getGameId());
            }
        }, 800);

        this.$el.gmap(this.mapOptions);

        //Add components to gmap
        this.$el.gmap("addControl", "game_info", google.maps.ControlPosition.TOP_LEFT);
        this.$el.gmap("addControl", "gmap_menu", google.maps.ControlPosition.TOP_CENTER);
        this.$el.gmap("addControl", "map_buttons_sub", google.maps.ControlPosition.RIGHT_TOP);

        this.map = this.$el.gmap("get", "map");

        this.tooltip = new LatLngTooltip({map: this.map});

        this.bind("refresh", function () {
            self.$el.gmap("refresh");
        });

        this.setupDrawing();
        this.setMode(this.ModeEnum.PAN);
        this.hideForGametype();
    },
    clearAll() {
        var self = this;
        try {
            self.clearUncertainties();
            self.clearPredictions();
            MapTargetController.classifiedIds.clear();
            MapImageController.reset();
            var markers = self.$el.gmap("get", "markers");
            for (var key in markers) {
                var marker = markers[key];
                if (marker) {
                    console.log("deleting: " + marker);
                    marker.setMap(null);
                    delete marker;
                }
            }
            var circles = self.$el.gmap("get", "overlays > Circle");
            for (var key in circles) {
                var circle = circles[key];
                if (circle) {
                    console.log("deleting: " + circle);
                    circle.setMap(null);
                    delete circle;
                }
            }
            var lines = self.$el.gmap("get", "overlays > Polyline", []);
            for (var key in lines) {
                var line = lines[key];
                if (line) {
                    console.log("deleting: " + line);
                    line.setMap(null);
                    delete line;
                }
            }

            console.log("all done ");
        } catch (e) {
            console.log("err : " + e);
        }
    },
    hideForGametype() {
        var type = this.state.getGameType();
        if (type === this.state.GAME_TYPE_SCENARIO)
            $("#sandbox_buttons_sub").hide();
    },
    setupROS: function () {
        var self = this;

        ros = new ROSLIB.Ros();

        // If there is an error on the backend, an 'error' emit will be emitted.
        ros.on('error', function (error) {
            console.log(error);
        });

        // Find out exactly when we made a connection.
        ros.on('connection', function () {
            console.log('Connection made!');
            self.connected = true;
        });

        ros.on('close', function () {
            console.log('Connection closed.');
            self.connected = false;
        });

        // Connect to a rosbridge WebSocket server only when one is given, e.g. sandbox.html?rosbridge=ws://host:9090
        // (the study-era real-drone link at ws://haymarket.ecs.soton.ac.uk:9090 is no longer reachable)
        var rosbridgeUrl = new URLSearchParams(window.location.search).get("rosbridge");
        if (rosbridgeUrl)
            ros.connect(rosbridgeUrl);

        this.state.agents.forEach(function (agent) {
            if (agent.attributes.route[0] != null) agentRoutes[agent.id] = agent.attributes.route[0];
            else agentRoutes[agent.id] = 0;
        });
    },
    setMode: function (newMode) {
        //mode_selected is used to change the style of each of the elements to show it is currently selected
        //only one should be selected at each time so unset them all then the code below will only set one.
        $("#pan_mode").removeClass("mode_selected");
        $("#add_agent_mode").removeClass("mode_selected");
        $("#add_waypoint_task_mode").removeClass("mode_selected");
        $("#add_monitor_task_mode").removeClass("mode_selected");
        $("#add_patrol_task_mode").removeClass("mode_selected");
        $("#add_region_task_mode").removeClass("mode_selected");
        //Deselect agent
        this.views.clickedAgent = null;
        var validMode = true;
        switch (newMode) {
            case this.ModeEnum.PAN:
                this.drawing.setDrawingMode(null);
                $("#pan_mode").addClass("mode_selected");
                break;
            case this.ModeEnum.ADD_AGENT:
                this.drawing.setDrawingMode(google.maps.drawing.OverlayType.MARKER);
                $("#add_agent_mode").addClass("mode_selected");
                break;
            case this.ModeEnum.ADD_WAYPOINT_TASK:
                this.drawing.setDrawingMode(google.maps.drawing.OverlayType.MARKER);
                $("#add_waypoint_task_mode").addClass("mode_selected");
                break;
            case this.ModeEnum.ADD_MONITOR_TASK:
                this.drawing.setDrawingMode(google.maps.drawing.OverlayType.MARKER);
                $("#add_monitor_task_mode").addClass("mode_selected");
                break;
            case this.ModeEnum.ADD_PATROL_TASK:
                this.drawing.setDrawingMode(google.maps.drawing.OverlayType.POLYLINE);
                $("#add_patrol_task_mode").addClass("mode_selected");
                break;
            case this.ModeEnum.ADD_REGION_TASK:
                this.drawing.setDrawingMode(google.maps.drawing.OverlayType.RECTANGLE);
                $("#add_region_task_mode").addClass("mode_selected");
                break;
            default:
                validMode = false
        }
        if (validMode)
            this.mapMode = newMode;
        else {
            console.log('Cannot set map view to mode ' + newMode);
            this.mapMode = this.ModeEnum.PAN;
            $("#pan_mode").addClass("mode_selected");
        }
    },
    setupDrawing: function () {
        this.drawing = new google.maps.drawing.DrawingManager({
            drawingControl: false,
            markerOptions: {
                draggable: true,
                raiseOnDrag: true
            },
            polylineOptions: {
                strokeOpacity: 0.8,
                strokeWeight: 5
            },
            map: this.map
        });

        this.polylineIcon = {
            icon: {
                scale: 4,
                path: google.maps.SymbolPath.FORWARD_OPEN_ARROW
            },
            offset: '100%'
        }
    },
    updateRoute: function (agent) {
        //this.updateTable();
        //var self = this;

        // if (this.connected) {
        //     this.state.agents.forEach(function (agent) {
        //         if (agent.attributes.route[0] != null &&
        //             (agentRoutes[agent.id].latitude != agent.attributes.route[0].latitude ||
        //                 agentRoutes[agent.id].longitude != agent.attributes.route[0].longitude)) {
        //             console.log("ROUTE CHANGED");
        //             agentRoutes[agent.id] = agent.attributes.route[0];
        //             self.updateROS(agent);
        //         }
        //     });
        // }
    },
    /**
     * Draws the predicted route of this agent as an arrow on the map
     * @param predDepth The maximum number of points of the route to draw
     */
    drawPredictedPath: function (predDepth){
        try {
            self = this;
            this.state.agents.forEach(function (agent) {
                var predId = agent.getId() + "_pred";
                var polyline = self.$el.gmap("get", "overlays > Polyline", [])[predId];
                var predPath = agent.getRoute();

                // This statement later catches the invisble agent case
                if (predPath.length !== 0 && agent.isVisible()){
                    var newPath = [];
                    newPath[0] = {lat: agent.getPosition().lat(), lng: agent.getPosition().lng()}
                    predPath.forEach(function (item, index) {
                        if (index < predDepth) {
                            newPath[index + 1] = {lat: item.latitude, lng: item.longitude}
                        }
                    });

                    if (polyline) {
                        // We found a path line we've already drawn, let's update it
                        polyline.setOptions({path: newPath})
                        polyline.setOptions({visible: true}) // In case it was hidden by the clearUncertainties() method
                    } else {
                        // Otherwise make a new one
                        self.$el.gmap("addShape", "Polyline", {
                            path: newPath,
                            id: predId,
                            icons: [self.polylineIcon],
                            strokeOpacity: 0.8,
                            strokeColor: '#a91f1f',
                            strokeWeight: 1,
                            zIndex: 2,
                            visible: true,
                        });

                    }
                } else {
                    if (polyline) {
                        // Hide the old line, as no route planned. It will be revealed again if it is updated
                        polyline.setOptions({visible: false});
                    }
                }
            });
        } catch (e) {
            alert("Prediction drawing error: " + e)
        }
    },
    /**
     * To clear the existing predictions from the UI
     */
    clearPredictions: function () {
        self = this
        this.state.agents.each(function (agent) {
            var predId = agent.getId() + "_pred";
            var polyline = self.$el.gmap("get", "overlays > Polyline", [])[predId];
            if (polyline) {
                polyline.setOptions({visible: false});
            }
        });
    },
    /**
     * Draws persistent markers on the map for reference
     */
    drawMarkers: function () {
        var self = this;
        var markers = this.state.getMarkers() || [];
        // Shape markers: "circle,lat,lng,radius", "textMarker,lat,lng,text" or "banner,background,textColour,text".
        // Ids start with MK- so that markers the server no longer lists (e.g. from the last episode) can be removed.
        var wanted = {};
        var bannerTexts = [];
        markers.forEach(function (m) {
            var parts = m.split(",");
            var shape = parts[0];
            if (shape === "circle") {
                var id = "MK-circle" + parts[1] + "," + parts[2] + "," + parts[3];
                wanted[id] = true;
                if (!self.$el.gmap("get", "overlays > Circle", [])[id]) {
                    self.$el.gmap("addShape", "Circle", {
                        id: id,
                        strokeColor: "#FF0000",
                        strokeOpacity: 0.8,
                        strokeWeight: 2,
                        center: new google.maps.LatLng(parseFloat(parts[1]), parseFloat(parts[2])),
                        radius: parseFloat(parts[3]),
                        clickable: false,
                        visible: true
                    });
                }
            } else if (shape === "textMarker") {
                var text = parts.slice(3).join(",");
                var tid = "MK-txt" + parts[1] + "," + parts[2] + "," + text;
                wanted[tid] = true;
                if (!self.$el.gmap("get", "markers", [])[tid]) {
                    self.$el.gmap("addMarker", {
                        bounds: false,
                        draggable: false,
                        clickable: false,
                        icon: {path: google.maps.SymbolPath.CIRCLE, scale: 0},
                        label: {text: text, color: "black", fontSize: "28px", fontWeight: "bold", className: "map-text-marker"},
                        id: tid,
                        position: new google.maps.LatLng(parseFloat(parts[1]), parseFloat(parts[2])),
                        zIndex: 3
                    });
                }
            } else if (shape === "banner") {
                bannerTexts.push({bg: parts[1], fg: parts[2], text: parts.slice(3).join(",")});
            }
        });

        var mapMarkers = self.$el.gmap("get", "markers", []);
        for (var mid in mapMarkers) {
            if (mid.indexOf("MK-") === 0 && !wanted[mid]) {
                mapMarkers[mid].setMap(null);
                delete mapMarkers[mid];
            }
        }
        var circles = self.$el.gmap("get", "overlays > Circle", []);
        for (var cid in circles) {
            if (cid.indexOf("MK-") === 0 && !wanted[cid]) {
                circles[cid].setMap(null);
                delete circles[cid];
            }
        }

        var container = $("#bannerContainer");
        var key = JSON.stringify(bannerTexts);
        if (container.data("key") !== key) {
            container.data("key", key).empty();
            bannerTexts.forEach(function (b) {
                $("<div class='map-banner'></div>").text(b.text).css({background: b.bg, color: b.fg}).appendTo(container);
            });
        }

        // The original tutorial's two fixed "casualties" labels, shown whenever its circle markers are on
        if (markers.some(function (m) { return m.indexOf("circle,") === 0; }) && !this.state.get("episode")) {
            if (!self.$el.gmap("get", "markers", [])["testMk1"]) {
                this.$el.gmap("addMarker", {
                    bounds: false,
                    draggable: false,
                    clickable: false,
                    labelContent: "search here",
                    labelClass: "labels",
                    labelStyle: {opacity: 1.0},
                    label: "There are casualties in this area!",
                    id: "testMk1",
                    position: new google.maps.LatLng(50.93007510846366, -1.412749970031315),
                    zIndex: 3,
                    visible: true
                });
            }
            if (!self.$el.gmap("get", "markers", [])["testMk2"]) {
                this.$el.gmap("addMarker", {
                    bounds: false,
                    draggable: false,
                    clickable: false,
                    label: "There are casualties in this area!",
                    labelAnchor: new google.maps.Point(50, -18),
                    id: "testMk2",
                    position: new google.maps.LatLng(50.93394037299629, -1.409213465112904),
                    zIndex: 3
                });
            }
        }
    },
    clearHandledTargetMarkers: function () {
        self = this;
        var completed = this.state.getHandledTargets();
        for (var i = 0; i < completed.length; i++) {
            var thisId = completed[i] + "_done"
            var marker = self.$el.gmap("get", "markers")[thisId];
            if (marker) {
                marker.setVisible(false)
                marker.setMap(null);
                delete marker;
            }
        }
        //marker.setVisible(false);
        /*
        for (var m = 0; m<markers.length; m++) {
            var target = markers[m];
            var thisCrd = target.getPosition();
            alert("m="+target+" thisCrd: " + target.getPosition())

            var crds = self.state.getCompletedCoords();
            for (var i = 0; i < crds.length; i++) {
                alert("Checking: " + thisCrd.lat() + " === " + crds[i][0] + " && " + thisCrd.lng() + " === " + crds[i][1])

                if (thisCrd.lat() === crds[i][0] && thisCrd.lng() === crds[i][1]) {
                    var thisId = target.id + "_done";
                    alert("removing " + thisId)
                    var marker = self.$el.gmap("get", "markers", [])[thisId];
                    marker.setVisible(false);

                }
            }
        }

         */

    },
    /**
     * Draws the predicted route of this ghost as an arrow on the map. Uses a black transparent line
     * @param predDepth The maximum number of points of the route to draw
     */
    drawPredictedGhostPath: function (predDepth){
        try {
            self = this;
            this.state.ghosts.forEach(function (agent) {
                var predId = agent.getId() + "_pred";
                var polyline = self.$el.gmap("get", "overlays > Polyline", [])[predId];
                var predPath = agent.getRoute();

                // This statement later catches the invisible agent case
                if (predPath.length !== 0 && agent.isVisible()){
                    var newPath = [];
                    newPath[0] = {lat: agent.getPosition().lat(), lng: agent.getPosition().lng()}
                    predPath.forEach(function (item, index) {
                        if (index < predDepth) {
                            newPath[index + 1] = {lat: item.latitude, lng: item.longitude}
                        }
                    });

                    if (polyline) {
                        // We found a path line we've already drawn, let's update it
                        polyline.setOptions({path: newPath})
                        polyline.setOptions({visible: true}) // In case it was hidden by the clearUncertainties() method
                    } else {
                        // Otherwise make a new one
                        self.$el.gmap("addShape", "Polyline", {
                            path: newPath,
                            id: predId,
                            icons: [self.polylineIcon],
                            strokeOpacity: 0.8,
                            strokeColor: 'rgba(19,18,18,0.78)',
                            strokeWeight: 0.7,
                            zIndex: 2,
                            visible: true,
                        });

                    }
                } else {
                    if (polyline) {
                        // Hide the old line, as no route planned. It will be revealed again if it is updated
                        polyline.setOptions({visible: false});
                    }
                }
            });
        } catch (e) {
            alert("Prediction drawing error: " + e)
        }
    },
    /***
     * A function to draw the circles for uncertainty.
     * Currently these are of a constant size (proof of concept)
     *      The "radius" value can be imported based on real values live if required, as this is called with each time step
     *      Colour or opacity could also be modulated
     */
    drawUncertainties: function (radius) {
        var self = this;
        this.state.agents.each(function (agent) {
            var agentId = agent.getId();
            var sigma = radius; // Uncertainty radius in metres
            var currentCircle = self.$el.gmap("get", "overlays > Circle", [])[agentId+"_unc"];

            if(currentCircle) {
                currentCircle.setOptions({center: agent.getPosition()});
                currentCircle.setOptions({visible: true});  // In case it was hidden by the clearUncertainties() method
            } else {
                self.$el.gmap("addShape", "Circle", {
                    id: agentId + "_unc",
                    strokeColor: "#FF0000",
                    strokeOpacity: 0.8,
                    strokeWeight: 0,
                    fillColor: "#0033ff",
                    fillOpacity: 0.4,
                    center: agent.getPosition(),
                    radius: sigma,
                });
            }
        })
    },
    /**
     * To clear the existing circles from the UI
     */
    clearUncertainties: function () {
        self = this
        this.state.agents.each(function (agent) {
            var agentId = agent.getId();
            var currentCircle = self.$el.gmap("get", "overlays > Circle", [])[agentId + "_unc"];
            if (currentCircle) {
                currentCircle.setOptions({visible: false});
            }
        });
    },
    /***
     * A function to draw the circles for communication range
     * Currently these are of a constant size (proof of concept)
     *      The "radius" value can be imported based on real values live if required, as this is called with each time step
     *      Colour or opacity could also be modulated
     */
    drawRanges: function (range) {
        var self = this;
        this.state.agents.each(function (agent) {
            var agentId = agent.getId();
            var currentCircle = self.$el.gmap("get", "overlays > Circle", [])[agentId+"_rng"];

            if (agent.isVisible()) {
                if (currentCircle) {
                    currentCircle.setOptions({center: agent.getPosition()});
                    currentCircle.setOptions({visible: true});  // In case it was hidden by the clearUncertainties() method
                } else {
                    self.$el.gmap("addShape", "Circle", {
                        id: agentId + "_rng",
                        strokeColor: "#FF0000",
                        strokeOpacity: 0.8,
                        strokeWeight: 0,
                        fillColor: "#0033ff",
                        fillOpacity: 0.2,
                        center: agent.getPosition(),
                        radius: range,
                    });
                }
            } else {
                if (currentCircle) {
                    currentCircle.setVisible(false);
                }
            }
        })
    },
    /**
     * To clear the existing circles from the UI
     */
    clearRanges: function () {
        self = this
        this.state.agents.each(function (agent) {
            var agentId = agent.getId();
            var currentCircle = self.$el.gmap("get", "overlays > Circle", [])[agentId + "_rng"];
            if (currentCircle) {
                currentCircle.setOptions({visible: false});
            }
        });
    },
    updateAllocationRendering: function () {
        if (this.state.get("episode")) return;  // Degradation study: the leader's far-off waypoint stays hidden
        // TODO fix (restore) the allocation renderings here
        if (MapController.isHeatmapMode() && !HeatmapUI.isDynamic()) {
            HeatmapUI.allocationChanged();
        } else if (MapController.isHeatmapMode()) {
            MapTaskController.heatmapTaskUpdateGeneric();
            MapAgentHeatmapController.updateHeatmapAllocationRendering()
        } else {
            var self = this;
            var mainAllocation = this.state.getAllocation();
            var tempAllocation = this.state.getTempAllocation();
            var droppedAllocation = this.state.getDroppedAllocation();

            //Set all task markers to red
            this.state.tasks.each(function (task) {
                MapTaskController.updateTaskRendering(task.getId(), self.MarkerColourEnum.RED);
            });

            this.state.agents.each(function (agent) {
                var agentId = agent.getId();
                var mainLineId = agentId + "main";
                var tempLineId = agentId + "temp";
                var droppedLineId = agentId + "dropped";

                //Draw or hide 'real' allocation.
                if (agentId in mainAllocation) {
                    if (self.state.getEditMode() === 1)
                        MapTaskController.updateTaskRendering(mainAllocation[agentId], self.MarkerColourEnum.GREEN);
                    if (!agent.isWorking())
                        self.drawAllocation(mainLineId, "green", agentId, mainAllocation[agentId]);
                    else
                        self.hidePolyline(mainLineId);
                } else
                    self.hidePolyline(mainLineId);

                //Draw or hide 'temp' allocation.
                if (self.state.getEditMode() === 2 && agentId in tempAllocation) {
                    MapTaskController.updateTaskRendering(tempAllocation[agentId], self.MarkerColourEnum.ORANGE);
                    if ((!agent.isWorking() || agent.getAllocatedTaskId() !== tempAllocation[agentId]))
                        self.drawAllocation(tempLineId, "orange", agentId, tempAllocation[agentId]);
                } else
                    self.hidePolyline(tempLineId);

                //Draw or hide 'dropped' allocation.
                if (self.state.getEditMode() === 2 && agentId in droppedAllocation)
                    self.drawAllocation(droppedLineId, "grey", agentId, droppedAllocation[agentId]);
                else
                    self.hidePolyline(droppedLineId);
            });

            //Colour task marker that is being hovered over when manually allocating
            if (MapAgentController.taskIdToAllocateManually)
                MapTaskController.updateTaskRendering(MapAgentController.taskIdToAllocateManually, this.MarkerColourEnum.BLUE);
        }
    },
    clearAllocationRendering: function () {
        // TODO not working
        var self = this;
        this.state.agents.each(function (agent) {
            var mainLineId = agent.id + "main";
            self.hidePolyline(mainLineId);
            var tempLineId = agent.id + "temp";
            self.hidePolyline(tempLineId);
            var droppedLineId = agent.id + "dropped";
            self.hidePolyline(droppedLineId);
        });
    },


        /***
         * This just finds out if the agent markers are visible, then flips that (toggles)
         * Currently this assumes all agent visibility is the same
         */
    /*
    toggleAgentVisible: function (){
        suppressedLenses.agent = !suppressedLenses.agent;
        self = this;
        this.state.agents.each(function (agent) {
            var agentMarker = self.$el.gmap("get", "markers")[agent.getId()];
            agentMarker.setOptions({visible: suppressedLenses.agent});
        });
    },

    toggleTargetVisible: function (){
        suppressedLenses.target = !suppressedLenses.target;

        // In theory this should set a property in the MapTargetController that overrides visibility  of targets
        MapTargetController.setOverrideVisible(suppressedLenses.target)

    },
    toggleHazardVisible: function (){
        suppressedLenses.hazard = !suppressedLenses.hazard;

        this.state.hazards.each(function (hazard) {
            var hazardMarker = self.$el.gmap("get", "markers")[hazard.getId()];
            hazardMarker.setOptions({visible: suppressedLenses.hazard})
        });
    },

     */
    /**
     * Where an allocation line starts: a fixed number of screen pixels from the agent towards its first waypoint.
     * (This used to be 50 m along the agent's heading, which was wrong while the agent was turning and at most
     * zoom levels.) Never more than half the first leg, so short legs still show.
     */
    ALLOCATION_LINE_GAP_PX: 20,
    allocationLineStart: function (from, towards) {
        var zoom = this.map && this.map.getZoom ? this.map.getZoom() : null;
        if (!towards || zoom == null) return from;
        var sph = google.maps.geometry.spherical;
        var leg = sph.computeDistanceBetween(from, towards);
        var metresPerPx = 156543.03392 * Math.cos(from.lat() * Math.PI / 180) / Math.pow(2, zoom);
        var gap = Math.min(this.ALLOCATION_LINE_GAP_PX * metresPerPx, leg / 2);
        if (!(gap > 0)) return from;
        return sph.computeOffset(from, gap, sph.computeHeading(from, towards));
    },
    drawAllocation: function (lineId, lineColour, agentId, taskId) {
        var self = this;
        var isTempLine = lineId.endsWith('temp');
        var agentMarker = this.$el.gmap("get", "markers")[agentId];
        var agent = this.state.agents.get(agentId);
        var polyline = this.$el.gmap("get", "overlays > Polyline", [])[lineId];


        var route = agent ? (isTempLine ? agent.getTempRoute() : agent.getRoute()) : null;
        // An allocation can exist before its route does (for example a high-res revisit allocated while another is
        // still running): hide the line until there is a route, instead of throwing and stopping the state updates
        if (!route || !route.length) {
            if (polyline) polyline.setMap(null);
            return;
        }
        var convertedRoute = route.map(function (c) {
            return new google.maps.LatLng(c.latitude, c.longitude);
        });
        // Start the line just outside the agent's icon, along its first leg, so it never draws over the agent
        var path = [this.allocationLineStart(agent.getPosition(), convertedRoute[0])].concat(convertedRoute);



        //Alter existing polyline if it exists
        if (polyline) {
            //Only render arrow on the end of the polyline if the last leg is long enough
            var dist = google.maps.geometry.spherical.computeDistanceBetween(path[path.length - 2], path[path.length - 1]);
            var relativeSize = 0.05;
            var bounds = this.map.getBounds();
            var center = this.map.getCenter();
            if (bounds && center) {
                var ne = bounds.getNorthEast();
                var radius = google.maps.geometry.spherical.computeDistanceBetween(center, ne);
            }
            if (dist < relativeSize * radius) {
                polyline.setOptions({icons: []});
            } else {
                polyline.setOptions({icons: [this.polylineIcon]});
            }

            //Show polyline if currently hidden.
            if (!polyline.getMap())
                polyline.setMap(this.map);

            //Update polyline path if path doesn't match. Add listeners here since the path object is overwritten.
            if (!_.doPathsMatch(polyline.getPath(), new google.maps.MVCArray(path))) {
                polyline.setOptions({path: path});
                google.maps.event.addListener(polyline.getPath(), 'insert_at', function (vertex) {
                    MapController.processWaypointChange(agentId, polyline, vertex, true);
                });
                google.maps.event.addListener(polyline.getPath(), 'set_at', function (vertex) {
                    MapController.processWaypointChange(agentId, polyline, vertex, false);
                });
                google.maps.event.addListener(polyline.getPath(), 'remove_at', function (vertex) {
                    MapController.processWaypointDelete(agentId, vertex);
                });
            }
        }
        //If arrow doesn't exist, create it
        else {
            this.$el.gmap("addShape", "Polyline", {
                id: lineId,
                editable: isTempLine,
                icons: [this.polylineIcon],
                strokeOpacity: 0.8,
                strokeColor: lineColour,
                strokeWeight: 5,
                zIndex: isTempLine ? 2 : 1
            });
            //Polyline right click listener for temp lines
            if (isTempLine) {
                polyline = this.$el.gmap("get", "overlays > Polyline", [])[lineId];
                google.maps.event.addListener(polyline, "rightclick", function (event) {
                    if (event.vertex === undefined || event.vertex === 0 || event.vertex === (polyline.getPath().length - 1)) {
                        self.$el.gmap("openInfoWindow", {minWidth: 300}, null, function (iw) {
                            var property = document.createElement("div");
                            property.innerHTML = _.template($("#allocation_edit").html(), {
                                agent_id: agentId,
                                task_id: taskId
                            });
                            iw.setContent(property);
                            iw.setPosition(event.latLng);

                            google.maps.event.addListener(iw, 'domready', function () {
                                $(property).on("click", "#allocation_edit_delete", function () {
                                    $.ajax({
                                        url: "/allocation/" + agentId,
                                        type: 'DELETE'
                                    });
                                    iw.close();
                                });
                            });
                        });
                    } else {
                        self.$el.gmap("openInfoWindow", {minWidth: 300}, null, function (iw) {
                            var property = document.createElement("div");
                            property.innerHTML = _.template($("#waypoint_remove").html(), {});
                            iw.setContent(property);
                            iw.setPosition(event.latLng);

                            $(property).on("click", "#waypoint_remove_button", function () {
                                polyline.getPath().removeAt(event.vertex);
                                iw.close();
                            });
                        });
                    }
                });
            }
        }
    },
    hidePolyline: function (lineId) {
        var polyline = this.$el.gmap("get", "overlays > Polyline", [])[lineId];
        if (polyline)
            polyline.setMap(null);
    },
    updateROS: function (agent) {
        var agentid = agent.id.split("-")[0] + agent.id.split("-")[1];

        // First, we create a Topic object with details of the topic's name and message type.
        var waypoints = new ROSLIB.Topic({
            ros: ros,
            name: '/' + agentid + '/orchid/instructions',
            // name : '/' + agentid + '/queue/instructions',
            messageType: 'mavros/InstructionList'
        });

        var pointList = [];

        for (var i = 0; i < agent.attributes.route.length; ++i) {
            pointList.push({
                type: 3,
                frame: 1,
                waitTime: 1,
                range: 2,
                latitude: agent.attributes.route[i].latitude,
                longitude: agent.attributes.route[i].longitude,
                altitude: agent.attributes.altitude
            });
        }

        if (pointList.length > 0) {
            console.log("MESSAGES CREATED");

            // Then we create the payload to be published. The object we pass in to ros.Message matches the
            // fields defined in the mavros/InstructionList.msg definition.
            var message = new ROSLIB.Message({
                inst: pointList
            });

            console.log(message);

            // And finally, publish
            waypoints.publish(message);
        }
    },
    updateTable: function () {
        var mainAllocation = this.state.getAllocation();
        var tempAllocation = this.state.getTempAllocation();
        var self = this;

        if (this.state.getEditMode() === 2) {
            var originalDist = 0;
            var originalTime = 0;
            var newDist = 0;
            var newTime = 0;
            this.state.agents.each(function (agent) {
                var agentId = agent.getId();
                var task, dist, time, endPoint;
                if (agentId in mainAllocation) {
                    task = self.state.tasks.get(mainAllocation[agentId]);
                    if (task && !agent.isWorking() && agent.getRoute().length > 0) {
                        endPoint = agent.getRoute()[agent.getRoute().length - 1];
                        dist = google.maps.geometry.spherical.computeDistanceBetween(agent.getPosition(), _.position(endPoint.latitude, endPoint.longitude));
                        time = dist / agent.getSpeed();
                        originalDist += dist;
                        if (time > originalTime)
                            originalTime = time;
                    }
                }
                if (agentId in tempAllocation) {
                    task = self.state.tasks.get(tempAllocation[agentId]);
                    if (task && !agent.isWorking() && agent.getTempRoute().length > 0) {
                        endPoint = agent.getTempRoute()[agent.getTempRoute().length - 1];
                        dist = google.maps.geometry.spherical.computeDistanceBetween(agent.getPosition(), _.position(endPoint.latitude, endPoint.longitude));
                        time = dist / agent.getSpeed();
                        newDist += dist;
                        if (time > newTime)
                            newTime = time;
                    }
                }
            });
            $("#total_dist_orig").html(parseFloat(originalDist / 1000).toFixed(2) + "km");
            $("#total_dist_new").html(parseFloat(newDist / 1000).toFixed(2) + "km");
            $("#flight_time_orig").html(_.convertToTime(originalTime, false));
            $("#flight_time_new").html(_.convertToTime(newTime, false));
        } else {
            var remainingDist = 0;
            var estimatedRemainingTime = 0;

            this.state.agents.each(function (agent) {
                var agentId = agent.getId();
                var task, dist, time;
                if (agentId in mainAllocation && !agent.isWorking()) {
                    task = self.state.tasks.get(mainAllocation[agentId]);
                    if (task) {
                        var endPoint = agent.getRoute()[agent.getRoute().length - 1];
                        if (endPoint) {
                            dist = google.maps.geometry.spherical.computeDistanceBetween(agent.getPosition(), _.position(endPoint.latitude, endPoint.longitude));
                            time = dist / agent.getSpeed();
                            remainingDist += dist;
                            if (time > estimatedRemainingTime)
                                estimatedRemainingTime = time;
                        }
                    }
                }
            });
            $("#remaining_dist").html(parseFloat(remainingDist / 1000).toFixed(2) + "km");
            $("#remaining_time").html(_.convertToTime(estimatedRemainingTime, false));
        }
    },
    updateClickedAgent: function (agent) {
        this.views.clickedAgent = agent != null ? agent.getId() : "";
        if (agent) {
            this.views.camera.trigger("update");
            this.views.control.trigger("update:agent", agent);
        }
    },
    /**
     * Swarm degradation study (scenario "episodes"): a fixed satellite view, a "drone disappeared" button (or Space),
     * and the end-of-episode questionnaire. Driven by state.episode from EpisodeController.
     */
    updateEpisodePanel: function () {
        var ep = this.state.get("episode");
        var panel = $("#episode_panel");
        var review = $("#episode_review");
        if (!ep || !this.state.isInProgress()) {
            panel.hide();
            review.hide();
            $("body").removeClass("episode-mode");
            this.episodeLayoutDone = false;
            return;
        }
        if (!this.episodeLayoutDone) {
            this.episodeLayoutDone = true;
            $("body").addClass("episode-mode");
            var centre = this.state.getGameCentre();
            this.map.setOptions({
                mapTypeId: google.maps.MapTypeId.SATELLITE, draggable: false, scrollwheel: false,
                disableDoubleClickZoom: true, zoomControl: false, keyboardShortcuts: false
            });
            this.map.setZoom(14);
            if (centre) this.map.setCenter(new google.maps.LatLng(centre.latitude, centre.longitude));
        }
        if (ep.phase === "review") {
            panel.hide();
            if (!review.is(":visible")) {
                var cq = $("#episode_colour_q");
                if (ep.askColour && ep.colours) {
                    cq.find(".episode_colours").html(ep.colours.map(function (c) {
                        var name = String(c).replace(/[^a-z]/gi, "");
                        return '<label class="episode_colour"><input type="radio" name="ep_colour" value="' + name + '">'
                            + '<span><i style="background:' + name + '"></i>' + name.charAt(0).toUpperCase() + name.slice(1) + '</span></label>';
                    }).join(""));
                    cq.show();
                } else cq.hide();
                review.find("input[type=radio]").prop("checked", false);
                $("#episode_review_submit").prop("disabled", true);
                review.show();
            }
        } else {
            review.hide();
            panel.toggle(ep.phase === "running");
            if (this.lastEpisodeIndex !== ep.index) {
                this.lastEpisodeIndex = ep.index;
                $("#episode_report").prop("disabled", false).text("Drone disappeared (Space)");
            }
        }
    },
    reportDegradation: function () {
        var ep = this.state.get("episode");
        if (!ep || ep.phase !== "running") return;
        $.post("/review/report/degradation", {status: true});
        $("#episode_report").prop("disabled", true).text("Reported");
    },
    /** Progressive-resolution scouting score (AAMAS 2023 demo), shown only when the scenario has scouting. */
    updateScoutPanel: function () {
        var s = this.state.get("scouting");
        var panel = $("#scout_score");
        if (!s || !this.state.isInProgress()) {
            panel.hide();
            return;
        }
        panel.show();
        $("#scout_found").html(s.correct + " correct of " + s.classified + " classified (" + s.total + " targets)");
        $("#scout_split").html("You: " + s.byOperator + " · Drones: " + s.byAgent);
        $("#scout_rate").html(s.perMinute + " per min · " + Math.round(s.accuracy * 100) + "% accurate");
        $("#scout_points").html(s.points);
        if (this.state.getTimeLimit() > 0) {
            $("#scout_time").html($.fromTime(Math.max(0, this.state.getTimeLimit() - this.state.getTime())));
        }
    },
    updateScorePanel: function () {
        var scoreInfo = this.state.getScoreInfo();
        var timeRem = $.fromTime((this.state.getTimeLimit() - this.state.getTime()));
        $("#score_timeLeft").html(timeRem);
        // $("#score_progress").html(parseFloat(scoreInfo["progress"]).toFixed(2) + "%");
        $("#score_progress").html('<div class="progress-bar" style="width: ' + parseFloat(scoreInfo["progress"]).toFixed(2) + '%; height: 18px; text-align: center; border-radius: 6px; background-color: #01386a; line-height: 18px; color: white; font-size: 0.95rem;">' + parseFloat(scoreInfo["progress"]).toFixed(2) + '%</div>');
        $("#score_upkeep").html(parseFloat(scoreInfo["upkeep"]).toFixed(2));
        $("#score_earned").html(parseFloat(scoreInfo["earned"]).toFixed(2));
        $("#score_score").html(parseFloat(scoreInfo["score"]).toFixed(2));

        // 20230815_2107h - Ayo Abioye (a.o.abioye@soton.ac.uk) added mission cost
        $("#mission_cost").html("£ " + parseFloat(scoreInfo["mission_cost"]).toFixed(2));
        var missionCost = parseFloat(scoreInfo["mission_cost"]);
        $("#mission_cost_background").css("background-color",
            missionCost > 2000 ? "#7E191B" : (missionCost > 1700 ? "#D79334" : "#228b22"));
        let marker_tooltip = scoreInfo["mission_cost"] * 100 / 2000;
        let marker_margin = marker_tooltip * 0.57;
        $("#mission_cost_progress_marker").html('<div class="tooltip" style="margin-left: ' + marker_margin + '%;"><span class="tooltiptext">' + parseInt(marker_tooltip) + '%</span></div>');

    },
    getIcon: function (num) {
        switch (num) {
            case -1:
                return "icons/redquestion5.png";
            case 0:
                return "icons/water.png";
            case 1:
                return "icons/infra.png";
            case 2:
                return "icons/medical.png";
            case 3:
                return "icons/crime.png";
            case 4:
                return "icons/invalid.png";
        }
    }
});

App.Views.SubMap = Backbone.View.extend({
    initialize: function (options) {
        this.mapOptions = {
            zoom: 19,
            scaleControl: false,
            mapTypeControl: false,
            disableDefaultUI: true,
            overviewMapControl: false,
            mapTypeId: google.maps.MapTypeId.ROADMAP
        };
        $.extend(this.mapOptions, options.mapOptions || {});

        this.icons = {
            UAV: window.MG_LOOK === "classic"
                ? $.loadIcon("icons/plane.png", "icons/plane.shadow.png", 16, 16)
                : $.loadIcon("icons/modern/uav.png", "icons/plane.shadow.png", 30, 30),
            Human: $.loadIcon("icons/man.png", "icons/man.shadow.png", 16, 16)
        };

        this.state = options.state;
        this.views = options.views;

        this.render();
        this.bindEvents();
    },
    render: function () {
        this.$el.gmap(this.mapOptions);
        this.map = this.$el.gmap("get", "map");


        var self = this;
        this.bind("refresh", function () {
            self.$el.gmap("refresh");

            if (!self.clickedRect) {
                self.clickedRect = new google.maps.Rectangle({
                    strokeOpacity: 0.9,
                    strokeWeight: 0.5,
                    map: self.map
                });
                self.bind("camera:bounds", function (sw, ne) {
                    self.clickedRect.setBounds(new google.maps.LatLngBounds(sw, ne));
                });
            }

            var markers = self.$el.gmap("get", "markers");
            for (var key in markers) {
                var marker = markers[key];
                if (key.match("^agent-")) {
                    if (key === self.views.clickedAgent) {
                        self.map.setCenter(marker.getPosition());
                        self.map.setZoom(19);
                        MapAgentController.updateAgentMarkerIcon(self.state.agents.get(marker.id));
                    } else {
                        marker.setIcon("icons/measle_blue.png");
                        marker.setShadow(null);
                    }
                }
                if (key.match("^task-")) {
                    var model = self.state.tasks.get(key);
                    if ($.inArray(self.views.clickedAgent, model.getAgents()) !== -1) {
                        marker.setIcon(null);
                    } else {
                        marker.setIcon("icons/measle_red.png");
                    }
                }
            }
        });

    },
    bindEvents: function () {
        var markers = this.$el.gmap("get", "markers");
        this.bindAgents(markers);
        this.bindTasks(markers);
    },
    bindAgents: function (markers) {
        var self = this;
        this.state.agents.on("add", function (model, collection, options) {
            var id = model.getId();
            if (id === self.views.clickedAgent) {
                self.$el.gmap("addMarker", {
                    id: id,
                    bounds: false,
                    position: model.getPosition(),
                    heading: model.getHeading(),
                    icon: self.icons.UAV.Image,
                    shadow: self.icons.UAV.Shadow
                });
                self.map.setCenter(model.getPosition());
                self.map.setZoom(19);
            } else {
                self.$el.gmap("addMarker", {
                    id: id,
                    bounds: false,
                    position: model.getPosition(),
                    heading: model.getHeading(),
                    icon: "icons/measle_blue.png"
                });
            }
        });
        this.state.agents.on("remove", function (model, collection, options) {
            var id = model.getId();
            if (markers[id]) {
                markers[id].setMap(null);
                markers[id] = null;
                delete markers[id];
            }
            model.destroy();
        });
        this.state.agents.on("change", function (model, options) {
            var id = model.getId();
            var marker = markers[id];
            if (id === self.views.clickedAgent) {
                self.map.setCenter(model.getPosition());
                self.map.setZoom(19);
                marker.setIcon(self.icons.UAV.Image);
                marker.setShadow(self.icons.UAV.Shadow);
            } else {
                marker.setIcon("icons/measle_blue.png");
                marker.setShadow(null);
            }
            marker.setPosition(model.getPosition());
        });

    },
    bindTasks: function (markers) {
        var self = this;
        this.state.tasks.on("add", function (model, collection, options) {
            var id = model.getId();
            if ($.inArray(self.views.clickedAgent, model.getAgents()) !== -1) {
                self.$el.gmap("addMarker", {
                    id: id,
                    position: model.getPosition()
                });
            } else {
                self.$el.gmap("addMarker", {
                    id: id,
                    position: model.getPosition(),
                    icon: "icons/measle_red.png"
                });
            }

            self.views.control.trigger("update:tasks");
        });
        this.state.tasks.on("remove", function (model, collection, options) {
            var id = model.getId();
            if (markers[id]) {
                markers[id].setMap(null);
                markers[id] = null;
                delete markers[id];
            }
            model.destroy();
            self.views.control.trigger("update:tasks");
        });
        this.state.tasks.on("change", function (model, options) {
            var id = model.getId();
            var marker = markers[id];
            if ($.inArray(self.views.clickedAgent, model.getAgents()) !== -1) {
                marker.setIcon(null);
            } else {
                marker.setIcon("icons/measle_red.png");
            }
            marker.setPosition(model.getPosition());
        });
    },

});

function rgb(r, g, b) {
    return "rgb(" + parseInt(r) + "," + parseInt(g) + "," + parseInt(b) + ")";
}
