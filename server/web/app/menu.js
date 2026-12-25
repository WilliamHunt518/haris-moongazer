/**
 * HARIS Moongazer launch page: showcase tiles (from showcase/showcase.json), sandbox, and a searchable list of all
 * scenario files.
 *
 * Each tile offers "Play it yourself" (launch the scenario) and "Watch an example" (a recorded run of the selected
 * variant, from replays/index.json; hidden when there is no recording).
 *
 * Online demo (window.MG_DEMO, set by the GitHub Pages build): there is no server, so Play opens the scenario on the
 * live demo server instead, Watch plays the recording here, and the parts that need a live server are hidden.
 * On a public server, Watch opens the recording on the Pages demo so a visitor doesn't hold a simulator while watching.
 */
var MG_LIVE_DEMO = "https://haris-moongazer.fly.dev/";
var MG_PAGES_DEMO = "https://williamhunt518.github.io/haris-moongazer/app/";

function menuInit() {
    var demo = !!window.MG_DEMO;
    var recordings = {};  // scenario file -> replay id
    var localHost = /^(localhost|127\.0\.0\.1|\[::1\]|)$/.test(window.location.hostname);
    var watchUrl = function (fileName) {
        var id = recordings[fileName];
        if (!id) return null;
        var page = "sandbox.html?replay=" + encodeURIComponent(id);
        return (demo || localHost) ? page : MG_PAGES_DEMO + page;
    };
    var playUrl = function (fileName) {
        return MG_LIVE_DEMO + "play?scenario=" + encodeURIComponent(fileName);
    };
    var showError = function (msg) {
        var el = $("#loadScenarioErrorText");
        el.text(msg).fadeIn(200);
        setTimeout(function () { el.fadeOut(300); }, 3500);
    };

    // One launch per page: a second click (or a click on another tile) while one is loading is ignored,
    // otherwise the later scenario silently replaces the first on the server.
    var launching = false;
    var launchScenario = function (fileName, button) {
        if (demo) {
            window.location = playUrl(fileName);
            return;
        }
        if (launching) return;
        launching = true;
        if (button) button.prop("disabled", true).text("Loading…");
        // Reset first: loading a scenario on top of another one fails on the server.
        // Then set the engine tick rate for the chosen look (classic keeps the original 5 Hz).
        $.post('/reset').always(function () {
            setLookTiming().always(function () {
                $.post('/mode/scenario', {'file-name': fileName}, function () {
                    // A scenario can name its own page (the strategic/tactical study opens HARIS Studio)
                    $.getJSON('/mode/page').done(function (r) {
                        window.location = (r && r.page) || "sandbox.html";
                    }).fail(function () {
                        window.location = "sandbox.html";
                    });
                }).fail(function () {
                    launching = false;
                    if (button) button.prop("disabled", false).text(button.data("label") || "Launch");
                    showError("Unable to load " + fileName + ".");
                });
            });
        });
    };

    var setLookTiming = function () {
        return $.post('/mode/timing', {speed: 1, tickRate: window.MG_LOOK_TICK_RATE || 10});
    };

    // ------ Look switch (modern / classic) ------
    var showLook = function () {
        $(".mg-look button").each(function () {
            $(this).attr("aria-pressed", String($(this).data("look") === window.MG_LOOK));
        });
    };
    $(".mg-look button").on("click", function () {
        window.MG_LOOK = $(this).data("look");
        window.MG_LOOK_TICK_RATE = window.MG_LOOK === "classic" ? 5 : 10;
        try { window.localStorage.setItem("mg-look", window.MG_LOOK); } catch (e) { /* not remembered */ }
        document.documentElement.setAttribute("data-look", window.MG_LOOK);
        showLook();
    });
    showLook();

    var esc = function (s) { return $("<div>").text(s == null ? "" : String(s)).html(); };

    // ------ Showcase tiles ------
    var renderTile = function (t) {
        var years = (t.papers || []).map(function (p) { return p.year; });
        var year = years.length ? Math.max.apply(null, years) : "";
        var papers = (t.papers || []).map(function (p) {
            return "<li>" + esc(p.cite) + " · <em>" + esc(p.venue) + "</em>, " + esc(p.year) + "</li>";
        }).join("");
        var variants = (t.variants || []).map(function (v, i) {
            // "needs": a file under web/ that must exist (data kept out of the repository); hidden until it is found
            return '<button class="mg-chip" type="button" data-file="' + esc(v.file) + '" aria-pressed="' + (v.file === t.file) + '"' +
                (v.needs ? ' data-needs="' + esc(v.needs) + '" hidden' : '') + '>' + esc(v.label) + '</button>';
        }).join("");

        var tile = $(
            '<article class="mg-tile" id="tile_' + esc(t.id) + '">' +
            '  <div class="mg-tile-media" role="button" tabindex="-1" aria-hidden="true">' +
            '    <img src="' + esc(t.image) + '" alt="" loading="lazy">' +
            (year ? '<span class="mg-year">' + esc(year) + '</span>' : '') +
            '  </div>' +
            '  <div class="mg-tile-body">' +
            '    <p class="mg-eyebrow">Showcasing</p>' +
            '    <h2>' + esc(t.title) + '</h2>' +
            '    <p class="mg-showcasing">' + esc(t.showcasing) + '</p>' +
            '    <p class="mg-desc">' + esc(t.description) + '</p>' +
            (variants ? '<div class="mg-variants" role="group" aria-label="Variant">' + variants + '</div>' : '') +
            (papers ? '<ul class="mg-papers">' + papers + '</ul>' : '') +
            (t.note ? '<p class="mg-note">' + esc(t.note) + '</p>' : '') +
            '  </div>' +
            '  <div class="mg-tile-foot">' +
            '    <span class="mg-file" title="Scenario file">' + esc(t.file) + '</span>' +
            '    <span class="mg-tile-actions">' +
            '      <button class="mg-btn mg-btn-primary mg-play" type="button" data-label="Play it yourself">Play it yourself</button>' +
            '      <a class="mg-btn mg-btn-secondary mg-watch" hidden>Watch an example</a>' +
            '    </span>' +
            '  </div>' +
            '</article>');

        var selected = t.file;
        var button = tile.find(".mg-play");
        var watch = tile.find(".mg-watch");
        var showWatch = function () {
            var url = watchUrl(selected);
            watch.prop("hidden", !url);
            if (url) watch.attr("href", url);
        };
        tile.on("mg:recordings", showWatch);
        showWatch();
        tile.find(".mg-chip").on("click", function () {
            selected = $(this).data("file");
            tile.find(".mg-chip").attr("aria-pressed", "false");
            $(this).attr("aria-pressed", "true");
            tile.find(".mg-file").text(selected);
            showWatch();
        });
        tile.find(".mg-chip[data-needs]").each(function () {
            var chip = $(this);
            $.ajax({url: chip.data("needs"), dataType: "text", cache: false}).done(function () { chip.prop("hidden", false); });
        });
        button.on("click", function () { launchScenario(selected, button); });
        tile.find(".mg-tile-media").on("click", function () { launchScenario(selected, button); });
        return tile;
    };

    $.getJSON("replays/index.json", function (data) {
        (data.replays || []).forEach(function (r) { recordings[r.file] = r.id; });
        $(".mg-tile").trigger("mg:recordings");
    });

    $.getJSON("showcase/showcase.json", function (data) {
        var sandbox = $("#sandboxTile");
        (data.tiles || []).forEach(function (t) { sandbox.before(renderTile(t)); });
        $(document).trigger("mg:tiles");
    }).fail(function () {
        showError("Unable to load the showcase list.");
    });

    // ------ Sandbox ------
    $("#sandboxMedia").on('click', function () { $("#buttonSandboxMode").click(); });
    $("#buttonSandboxMode").on('click', function () {
        if (launching) return;
        launching = true;
        setLookTiming().always(function () {
            $.post('/mode/sandbox', function () {
                window.location = "sandbox.html";
            }).fail(function () { launching = false; showError("Unable to open the sandbox."); });
        });
    });

    // ------ In-progress banner ------
    $("#buttonResumeOperation").on('click', function () {
        $.getJSON("/mission").always(function (m) {
            window.location = m && m.active === true ? "deploy.html" : "sandbox.html";
        });
    });
    $("#buttonAbortOperation").on('click', function () {
        $.post('/reset', function () {
            $("#inProgressBanner").prop("hidden", true);
        });
    });

    // ------ All scenarios ------
    var modal = $("#loadScenarioDiv");
    var list = $("#scenarioList");
    var search = $("#scenarioSearch");
    var startButton = $("#buttonStartScenario");
    var selectedFile = null;

    $("#buttonLoadScenario").on('click', function () {
        modal.prop("hidden", false);
        search.val("").trigger("input").focus();
    });
    var closeModal = function () {
        modal.prop("hidden", true);
        list.children().removeClass("selected");
        selectedFile = null;
        startButton.prop("disabled", true);
    };
    $("#buttonCancelLoadScenario").on('click', closeModal);
    modal.on('click', function (e) { if (e.target === modal[0]) closeModal(); });
    $(document).on('keydown', function (e) { if (e.key === "Escape" && !modal.prop("hidden")) closeModal(); });

    search.on('input', function () {
        var q = search.val().toLowerCase();
        list.children().each(function () {
            $(this).toggle($(this).text().toLowerCase().indexOf(q) !== -1);
        });
    });
    startButton.on('click', function () {
        if (selectedFile) launchScenario(selectedFile, startButton);
    });

    if (demo) {
        $("#sandboxTile, .mg-more, #inProgressBanner").prop("hidden", true);
        $("#demoNote").prop("hidden", false);
        return;
    }
    // The Drones page only works on the computer that HARIS runs on
    $("#realDrones").prop("hidden", ["localhost", "127.0.0.1"].indexOf(location.hostname) < 0);
    // Deployment mode (deploy.html): carry on with the mission that is running, or start an empty one
    $("#deployBand").prop("hidden", ["localhost", "127.0.0.1"].indexOf(location.hostname) < 0);
    $("#placesBand").prop("hidden", ["localhost", "127.0.0.1"].indexOf(location.hostname) < 0);
    $("#buttonDeploy").on("click", function () {
        var open = function () { window.location = "deploy.html"; };
        $.getJSON("/mission").done(function (m) {
            if (m && m.active) return open();
            $.ajax({url: "/mission/start", type: "POST", contentType: "application/json", data: "{}", headers: {"X-HARIS-Mission": "1"}})
                .done(open).fail(function (x) { showError((x.responseJSON && x.responseJSON.error) || "Unable to start deployment mode."); });
        }).fail(function () { showError("Unable to start deployment mode."); });
    });

    $.get("/mode/scenario-list", {}, function (data) {
        var items = [];
        for (var i in data) items.push(data[i]);
        items.sort(function (a, b) { return String(a.gameId).localeCompare(String(b.gameId)); });
        items.forEach(function (s) {
            var li = $("<li>").append($("<span>").text(s.gameId)).append($("<small>").text(s.fileName));
            li.on('click', function () {
                list.children().removeClass("selected");
                li.addClass("selected");
                selectedFile = s.fileName;
                startButton.prop("disabled", false);
            });
            li.on('dblclick', function () { launchScenario(s.fileName, startButton); });
            list.append(li);
        });
    }).fail(function () {
        showError("Unable to get the scenario list.");
    });

    $.get("/mode/in-progress", {}, function (data) {
        // No reset here when nothing is running: every launch resets first, and a reset sent from page load
        // could land after a quick click's scenario load and wipe it.
        if (String(data) === 'true') {
            $("#inProgressBanner").prop("hidden", false);
        }
    }).fail(function () {
        showError("Unable to connect to the server.");
    });
}
