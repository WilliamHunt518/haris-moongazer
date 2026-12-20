var MapTargetController = {
    revealDistance: 50,
    classifiedIds: [],
    overrideVisible: true,
    overrideShowPopups: true,
    /**
     * Binds all the methods to use the given context.
     *  This means the methods can be called just using MapAgentController.method() without
     *  having to worry about calling from the correct context.
     * @param context - Context to bind to.
     */
    bind: function (context) {
        this.bindEvents = _.bind(this.bindEvents, context);
        this.onTargetAdd = _.bind(this.onTargetAdd, context);
        this.updateTargetMarkerIcon = _.bind(this.updateTargetMarkerIcon, context);
        this.updateTargetMarkerVisibility = _.bind(this.updateTargetMarkerVisibility, context);
        this.checkForReveal = _.bind(this.checkForReveal, context);
        this.popupTargetFound = _.bind(this.popupTargetFound, context);
        this.updateTargetVisibility = _.bind(this.updateTargetVisibility, context);
        this.updateTargetPopupVisibility = _.bind(this.updateTargetPopupVisibility, context);
        this.getTargetAt = _.bind(this.getTargetAt, context);
        this.openScanWindow = _.bind(this.openScanWindow, context);
        this.clearReviewedTarget = _.bind(this.clearReviewedTarget, context);
        this.placeEmptyTargetMarker = _.bind(this.placeEmptyTargetMarker, context);
        this.placeEmptyTargetMarkerByPrio = _.bind(this.placeEmptyTargetMarkerByPrio, context);
        this.checkIcon = _.bind(this.checkIcon, context);
        this.openScoutPopup = _.bind(this.openScoutPopup, context);
        this.drawScoutImage = _.bind(this.drawScoutImage, context);
        this.openScanCard = _.bind(this.openScanCard, context);
        this.refreshScanCard = _.bind(this.refreshScanCard, context);
    },
    bindEvents: function () {
        this.state.targets.on("add", function (target) {
            MapTargetController.onTargetAdd(target);
        });

        this.state.targets.on("change:visible", function (target) {
            MapTargetController.updateTargetMarkerVisibility(target);
        });
        // Scouting: a drone classified this target on arrival, so mark it as the operator's own decisions are marked
        var mapView = this;
        this.state.targets.on("remove", function (target) {
            if (MapTargetController.scanCard && MapTargetController.scanCard.id === target.getId()) {
                var showing = $.contains(document, MapTargetController.scanCard.el[0]);
                MapTargetController.scanCard = null;
                if (showing) mapView.$el.gmap("closeInfoWindow");
            }
            // AAMAS demo: a drone classified the target whose popup is open, so close it
            if (MapTargetController.scoutPopupTarget && MapTargetController.scoutPopupTarget.getId() === target.getId()) {
                MapTargetController.scoutPopupTarget = null;
                mapView.$el.gmap("closeInfoWindow");
            }
            // Deferred: the state's other attributes (with the scouting results) are set after the targets update
            setTimeout(function () {
                var scouting = mapView.state.get("scouting");
                var result = scouting && scouting.results ? scouting.results[target.getId()] : null;
                var marker = mapView.$el.gmap("get", "markers")[target.getId()];
                if (result && result.by === "agent") {
                    MapTargetController.clearReviewedTarget(marker);
                    MapTargetController.placeEmptyTargetMarker(target.getPosition(), target.getId(), result.status);
                } else if (marker && marker.getMap() && marker.getVisible() !== false && !MapTargetController.classifiedIds.includes(target.getId())) {
                    // Someone else (another role sharing this sim, e.g. the analyst) classified it: a triaged
                    // casualty leaves a ground (rescue) task at its spot, a dismissed one leaves none
                    var pos = target.getPosition(), ground = null;
                    mapView.state.tasks.each(function (t) {
                        if (ground || t.getType() !== mapView.state.tasks.TASK_GROUND) return;
                        var p = t.getPosition && t.getPosition();
                        if (p && Math.abs(p.lat() - pos.lat()) < 1e-6 && Math.abs(p.lng() - pos.lng()) < 1e-6) ground = t;
                    });
                    MapTargetController.classifiedIds.push(target.getId());
                    MapTargetController.clearReviewedTarget(marker);
                    if (ground) MapTargetController.placeEmptyTargetMarkerByPrio(pos, target.getId(), ground.getPriority());
                    else MapTargetController.placeEmptyTargetMarker(pos, target.getId(), false);
                }
            }, 0);
        });
        // AAMAS demo: keep the open popup's image in step with its target's resolution
        this.state.targets.on("change:resolutionLevel", function (target) {
            if (MapTargetController.scoutPopupTarget && MapTargetController.scoutPopupTarget.getId() === target.getId())
                MapTargetController.drawScoutImage(target);
        });
        $('#lens_target_toggle').change(function () {
            MapTargetController.updateTargetVisibility($(this).is(":checked"));
        });
        $('#lens_target_popup_toggle').change(function () {
            MapTargetController.updateTargetPopupVisibility($(this).is(":checked"));
        });



    },
    onTargetAdd: function (target) {
        console.log('Target added ' + target.getId());
        var id = target.getId();
        this.$el.gmap("addMarker", {
            bounds: false, //Centre in map if real agent
            marker: MarkerWithLabel,
            draggable: false,
            labelContent: id,
            labelAnchor: new google.maps.Point(50, -18),
            labelClass: "labels",
            labelStyle: {opacity: 1.0},
            id: id,
            position: target.getPosition(),
            zIndex: 1
        });

        var marker = this.$el.gmap("get", "markers")[id];
        self = this;
        $(marker).click(function () {
            MapTargetController.openScanWindow(target, marker);
        })


        MapTargetController.updateTargetMarkerIcon(target);
        MapTargetController.updateTargetMarkerVisibility(target);
    },
    openScanWindow : function (target, marker) {
        if (this.state.get("scouting")) {
            MapTargetController.openScoutPopup(target, marker);
            return;
        }
        if (this.views.sensorViewer) {
            MapTargetController.openScanCard(target);
            return;
        }
        try {
            self = this;
            this.$el.gmap("openInfoWindow", {minWidth: 300}, null, function (iw) {
                var property = document.createElement("div");


                // NOTE: This is a clumsy way of doing this but I used two templates due to problems with selectively
                //  hiding buttons. In future this should be reworked properly -WH
                if (self.state.getDeepAllowed()) {
                    property.innerHTML = _.template($("#target_scan_edit_dp").html(), {});
                    google.maps.event.addListener(iw, 'domready', function () {
                        //Update task if values changed

                        $(property).on("click", "#scan_shallow_dp", function () {
                            //alert("Scanning shallow");
                            var newId = "(" + target.getId() + ")";
                            marker.setOptions({labelContent: newId});
                            MapTaskController.addShallowScanTask(target.getPosition());
                            MapTargetController.updateTargetMarkerIcon(target);
                            icon = self.icons.TargetShallowScan;
                            marker.setIcon(icon.Image)
                            self.$el.gmap("closeInfoWindow");

                        });
                        $(property).on("click", "#scan_deep_dp", function () {
                            var newId = "[" + target.getId() + "]";
                            marker.setOptions({labelContent: newId});
                            MapTaskController.addDeepScanTask(target.getPosition());
                            MapTargetController.updateTargetMarkerIcon(target);
                            icon = self.icons.TargetDeepScan;
                            marker.setIcon(icon.Image)
                            self.$el.gmap("closeInfoWindow");
                        });
                    });

                } else {
                    property.innerHTML = _.template($("#target_scan_edit").html(), {});
                        google.maps.event.addListener(iw, 'domready', function () {
                            //Update task if values changed

                            $(property).on("click", "#scan_shallow", function () {
                                //alert("Scanning shallow");
                                var newId = "(" + target.getId() + ")";
                                marker.setOptions({labelContent: newId});
                                MapTaskController.addShallowScanTask(target.getPosition());
                                MapTargetController.updateTargetMarkerIcon(target);
                                icon = self.icons.TargetShallowScan;
                                marker.setIcon(icon.Image)
                                self.$el.gmap("closeInfoWindow");
                            });
                        });
                    }
                iw.setContent(property);
                iw.setPosition(target.getPosition());

                self.views.clickedTarget = target;

                });

        } catch (e) {
            alert("Scan window error: " + e)
        }
    },
    /**
     * Modern look: clicking a target shows what the drone flagged, zoomed in, with a way to ask for a better scan and to
     * open it in View Scans. The classic look keeps its original popup (openScanWindow).
     */
    openScanCard: function (target) {
        var self = this, id = target.getId();
        this.$el.gmap("openInfoWindow", {minWidth: 260}, null, function (iw) {
            var el = $("<div class='sv-mapcard'><canvas width='520' height='300'></canvas><div class='sv-mapcard-text'></div>" +
                "<div class='sv-mapcard-actions'><button type='button' class='is-request'>Request better scan</button>" +
                "<button type='button' class='is-open'>View in panel</button></div></div>");
            el.find(".is-request").on("click", function () {
                MapImageController.requestDeep(id);
                MapTargetController.refreshScanCard();
            });
            el.find(".is-open").on("click", function () {
                MapTargetController.scanCard = null;
                self.$el.gmap("closeInfoWindow");
                self.views.sensorViewer.update();
                self.views.sensorViewer.select(id);
                MapController.swapMode(3, true);
            });
            google.maps.event.addListener(iw, "closeclick", function () { MapTargetController.scanCard = null; });
            MapTargetController.scanCard = {id: id, el: el, src: null};
            MapTargetController.refreshScanCard();
            iw.setContent(el[0]);
            iw.setPosition(target.getPosition());
            self.views.clickedTarget = target;
        });
    },
    /** Redraws the open card, if any: its image can be replaced by a sharper one while it is open. */
    refreshScanCard: function () {
        var card = MapTargetController.scanCard;
        if (!card) return;
        var src = (this.state.getStoredImages() || {})[card.id];
        var high = (this.state.getDeepScannedIds() || []).indexOf(card.id) >= 0;
        var waiting = !high && MapImageController.isDeepRequested(card.id);
        card.el.find("canvas").toggle(!!src);
        card.el.find(".is-open").toggle(!!src);
        card.el.find(".is-request").toggle(!!src && !high && !!this.state.getDeepAllowed())
            .prop("disabled", waiting).text(waiting ? "Better scan requested" : "Request better scan");
        if (!src) card.el.find(".sv-mapcard-text").text("No scan of this yet.");
        if (!src || src === card.src) return;
        card.src = src;
        var canvas = card.el.find("canvas")[0], img = new Image();
        img.onload = function () {
            App.SensorViewer.detectionsFor({id: card.id, src: src}).then(function (r) {
                if (card.src !== src) return;
                var dets = r.detections.slice().sort(function (a, b) { return (b.score || 0) - (a.score || 0); }), best = dets[0];
                var W = img.naturalWidth, H = img.naturalHeight;
                var c = App.SensorViewer.cropFor(best, W, H, canvas.width / canvas.height), k = canvas.width / c.w;
                var ctx = canvas.getContext("2d");
                ctx.clearRect(0, 0, canvas.width, canvas.height);
                ctx.drawImage(img, c.x, c.y, c.w, c.h, 0, 0, canvas.width, canvas.height);
                dets.forEach(function (d) {
                    ctx.lineWidth = 4;
                    ctx.strokeStyle = App.SensorViewer.colourFor(d.label);
                    ctx.strokeRect((d.box[0] * W - c.x) * k, (d.box[1] * H - c.y) * k, d.box[2] * W * k, d.box[3] * H * k);
                });
                var text = !best ? (r.meta ? "Nothing detected" : "") :
                    best.label + (best.score != null ? " " + Math.round(best.score * 100) + "%" : "") +
                    (dets.length > 1 ? ", and " + (dets.length - 1) + " more in this scan" : "");
                var note = _.some(dets, function (d) { return d.simulated; }) ? "Illustrative: simulated detection" : r.meta && r.meta.chip;
                card.el.find(".sv-mapcard-text").text(text).append(note ? $("<small></small>").text(note) : "");
            });
        };
        img.src = src;
    },
    /**
     * AAMAS 2023 demo (exp_ai_demo): clicking a target opens a popup on the map with its current image, which sharpens
     * live as a drone closes in, and Casualty / No Casualty buttons so the operator can decide before the drone arrives.
     */
    openScoutPopup: function (target, marker) {
        var self = this;
        if (MapTargetController.classifiedIds.includes(target.getId())) return;
        this.$el.gmap("openInfoWindow", {minWidth: 490}, null, function (iw) {
            var property = document.createElement("div");
            property.innerHTML = _.template($("#target_scout_popup").html(), {});
            google.maps.event.addListener(iw, 'domready', function () {
                MapTargetController.drawScoutImage(target);
            });
            google.maps.event.addListener(iw, 'closeclick', function () {
                MapTargetController.scoutPopupTarget = null;
            });
            $(property).on("click", "#decide_casualty, #decide_no_casualty", function () {
                var status = this.id === "decide_casualty";
                var id = target.getId();
                if (!MapTargetController.classifiedIds.includes(id)) {
                    MapTargetController.classifiedIds.push(id);
                    var ref = (self.state.getStoredImages() || {})[id];
                    if (ref) $.post("/review/classify", {ref: ref, status: status});
                }
                MapTargetController.clearReviewedTarget(marker);
                MapTargetController.placeEmptyTargetMarker(target.getPosition(), id, status);
                MapTargetController.scoutPopupTarget = null;
                self.$el.gmap("closeInfoWindow");
            });
            iw.setContent(property);
            iw.setPosition(target.getPosition());
            MapTargetController.scoutPopupTarget = target;
            self.views.clickedTarget = target;
        });
    },
    /** Draws the target's image blurred to its resolution level (the demo's level images were ~2/3 px of blur per level at 1920 px). */
    drawScoutImage: function (target) {
        var canvas = document.getElementById("scout_popup_canvas");
        if (!canvas) return;
        var ref = (this.state.getStoredImages() || {})[target.getId()];
        if (!ref) return;
        var level = target.get("resolutionLevel") || 0;
        var ctx = canvas.getContext("2d");
        var img = new Image();
        img.onload = function () {
            ctx.clearRect(0, 0, canvas.width, canvas.height);
            ctx.filter = level > 0 ? "blur(" + (level * 0.67 * canvas.width / 1920).toFixed(2) + "px)" : "none";
            ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
            ctx.filter = "none";
            ctx.lineWidth = 3;
            ctx.strokeRect(0, 0, canvas.width, canvas.height);
            $("#scout_popup_level").text(level === 0 ? "Full resolution" : "Resolution level " + level + " of 9: sharpens as a drone gets closer");
        };
        img.src = ref;
    },
    checkIcon : function (targetId) {
        if (MapTargetController.classifiedIds.includes(targetId)) {
            var marker = this.$el.gmap("get", "markers")[targetId];
            if (marker) {
                alert("PROBLEM. REMOVE HERE")
            }
        }

    },
    updateTargetMarkerIcon: function (target) {
        var marker = this.$el.gmap("get", "markers")[target.getId()];
        var icon;
        try {
            switch (target.getType()) {
                case this.state.targets.HUMAN:
                    icon = this.icons.TargetHuman;
                    break;
                case this.state.targets.ADJUSTABLE:
                    icon = this.icons.TargetUnknown;
                    break;
                case this.state.targets.ADJ_DEEP_SCAN:
                    icon = this.icons.TargetDeepScan;
                    break;
                case this.state.targets.ADJ_SHALLOW_SCAN:
                    icon = this.icons.TargetShallowScan;
                    break;
                case this.state.targets.ADJ_DISMISSED:
                    icon = this.icons.TargetDismissed;
                    break;
                case this.state.targets.ADJ_FOUND:
                    icon = this.icons.TargetFound;
                    break;
                default:
                    console.log("No icon found for target type " + target.getType());
            }
        } catch (e) {
           alert("eee + " + e)
        }
        if (icon) {
            marker.setIcon(icon.Image);
            marker.setPosition(target.getPosition());
        }
    },
    updateTargetVisibility: function(setting) {
        //alert("pressed, OV was: " + MapTargetController.overrideVisible + " and is now being changed to " + setting)
        MapTargetController.overrideVisible = setting;
        this.state.targets.each(function (target) {
            //alert("updating: " + target.getId() + " and TIV = " + target.isVisible + " and OV = " + MapTargetController.overrideVisible);
            MapTargetController.updateTargetMarkerVisibility(target)
        });
    },

    updateTargetPopupVisibility: function(setting) {
        //alert("pressed, OV was: " + MapTargetController.overrideVisible + " and is now being changed to " + setting)
        MapTargetController.overrideShowPopups = setting;
    },
    updateTargetMarkerVisibility: function (target) {
        //alert("entering, OV = " + MapTargetController.overrideVisible);
        var marker = this.$el.gmap("get", "markers")[target.getId()];
        //  NOTE: If we also want to suppress the popup in the corner, we will need an extra variable here I think
        //        This is because it re-pushes the popup when we re-enable visibility. It may need to only popup on the first time it's used
        if (!marker.getVisible() && target.isVisible() && MapTargetController.overrideShowPopups)
            MapTargetController.popupTargetFound(target);

        //alert("Final step, tgt = " + target.getId() + " and TIV = " + target.isVisible + " and OV = " + MapTargetController.overrideVisible)
        marker.setVisible(target.isVisible() && MapTargetController.overrideVisible);
        //marker.setVisible(target.isVisible());
    },
    checkForReveal: function (agent) {
        // Only check for this reveal if it's not a programmed agent (it shouldn't report yet)
        if (agent.getType() !== "programmed" && agent.getType() !== "groundAgent") {
            this.state.targets.each(function (target) {
                if (!target.isVisible()) {
                    var dist = google.maps.geometry.spherical.computeDistanceBetween(agent.getPosition(), target.getPosition());
                    if (dist < MapTargetController.revealDistance) {
                        $.post("/targets/reveal/" + target.getId());
                    }
                }
            });
        }
    },
    getTargetAt : function (position) {
        var ret = null;
        this.state.targets.each(function (target) {
            var dist = google.maps.geometry.spherical.computeDistanceBetween(position, target.getPosition());
            if (dist === 0) {  // might need to use an epsilon error to cover rounding
                ret = target;
            }
        });
        return ret;
    },
    popupTargetFound: function (target) {
        var self = this;
        var uid = target.getId() + "_found";
        var content = _.template($("#popup_left_right").html(), {
            left_content: "A target has been found",
            right_content: "View",
            uid: uid
        });

        spop({
            template: content,
            style: 'default'
        });

        $("#" + uid).on('click', function () {
            self.map.panTo(target.getPosition());
            self.map.setZoom(19);
        });
    },
    clearReviewedTarget: function (marker) {
        if (marker) {
            marker.setMap(null);
            marker = null;
            delete marker;
        }
    },
    placeEmptyTargetMarker: function (position, targetId, real) {
        try {
            var icon;
            var label;
            if (real) {
                icon = this.icons.TargetHuman;
                label = "CASUALTY"
            } else {
                icon = this.icons.TargetDismissed;
                label = "NO CASUALTY"
            }

            var thisId = targetId + "_done";
            console.log('EmptyMarker added ' + thisId);
            this.$el.gmap("addMarker", {
                bounds: false, //Centre in map if real agent
                marker: MarkerWithLabel,
                draggable: false,
                labelContent: label,
                labelAnchor: new google.maps.Point(50, -18),
                labelClass: "labels",
                labelStyle: {opacity: 0.6},
                id: thisId,
                position: position,
                zIndex: 1,
                opacity: 0.6,
            });

            var marker = this.$el.gmap("get", "markers")[thisId];
            marker.setIcon(icon.Image);
        } catch (e) {
            alert("Placing empty marker error " + e);
        }
    },
    placeEmptyTargetMarkerByPrio: function (position, targetId, prio) {
        try {
            var icon;
            var label;
            if (prio === 3) {
                icon = this.icons.TargetDeepScan;
                label = "HIGH PRIO"
            } else if (prio === 2) {
                icon = this.icons.TargetDeepScan;
                label = "MEDIUM PRIO"
            } else if (prio === 1) {
                icon = this.icons.TargetDeepScan;
                label = "LOW PRIO"
            }

            var thisId = targetId + "_done";
            console.log('EmptyMarker added ' + thisId);
            this.$el.gmap("addMarker", {
                bounds: false, //Centre in map if real agent
                marker: MarkerWithLabel,
                draggable: false,
                labelContent: label,
                labelAnchor: new google.maps.Point(50, -18),
                labelClass: "labels",
                labelStyle: {opacity: 0.6},
                id: thisId,
                position: position,
                zIndex: 1,
                opacity: 0.6,
            });

            var marker = this.$el.gmap("get", "markers")[thisId];
            marker.setIcon(icon.Image);
        } catch (e) {
            alert(e);
        }

    }
};
