/*
 * Drones page (fleet.html): real drones that this computer knows. tools/vehicles/fleet.py does the work over USB and radio;
 * the page shows what it last reported (GET /fleet) and passes on what is pressed (POST /fleet/action).
 *
 * Plain script, no framework. A part of the page is redrawn only when what it shows has changed, so typing isn't interrupted.
 * See docs/real-vehicles.md.
 */
(function () {
    "use strict";

    var $ = function (id) { return document.getElementById(id); };
    var FIXES = {2: "2D position only", 3: "3D position", 4: "3D position (DGPS)", 5: "3D position (RTK float)", 6: "3D position (RTK)"};
    var drawn = {};

    /** el("p", {class: "x"}, "text", child...): all text goes in as text, because names come from people and drones. */
    function el(tag, attrs) {
        var e = document.createElement(tag);
        Object.keys(attrs || {}).forEach(function (k) {
            if (k === "onclick") e.addEventListener("click", attrs[k]);
            else if (attrs[k] === true) e.setAttribute(k, "");
            else if (attrs[k] !== false && attrs[k] != null) e.setAttribute(k, attrs[k]);
        });
        [].slice.call(arguments, 2).forEach(function add(c) {
            if (Array.isArray(c)) c.forEach(add);
            else if (c != null && c !== false) e.append(c);
        });
        return e;
    }

    function redraw(id, data, make) {
        var key = JSON.stringify(data);
        if (drawn[id] === key) return;
        drawn[id] = key;
        $(id).replaceChildren.apply($(id), [].concat(make(data)));
    }

    function banner(text, code) {
        redraw("fl-banner", [text, code], function () { return [text || "", code ? el("code", {}, code) : ""]; });
        $("fl-banner").hidden = !text;
    }

    // The press of "Show what these would change" that each card is answering: {card key: {set, seen}}
    var asked = {};

    function act(action, button) {
        if (button) button.disabled = true;
        if (action.key) {
            if (action.type === "own" && action.on !== false && action.keep !== true) asked[action.key] = {set: action.set, seen: false};
            else delete asked[action.key];
        }
        if (button && action.type === "own" && asked[action.key]) button.textContent = "Reading the drone, about 10 seconds...";
        return fetch("fleet/action", {
            method: "POST", headers: {"Content-Type": "application/json", "X-HARIS-Fleet": "1"}, body: JSON.stringify(action)
        }).then(function (r) {
            return r.json().then(function (j) { if (!r.ok) throw new Error(j.error); });
        }).catch(function (e) {
            banner("That didn't get through: " + e.message);
        }).then(function () {
            if (button) setTimeout(function () { button.disabled = false; }, 1500);
        });
    }

    function list(title, items) {
        return items && items.length ? [el("h4", {}, title), el("ul", {}, items.map(function (t) { return el("li", {}, t); }))] : [];
    }

    function changeTable(rows) {
        return el("div", {class: "fl-scroll"}, el("table", {},
            el("thead", {}, el("tr", {}, el("th", {}, "Setting"), el("th", {}, "Now"), el("th", {}, "Will be"))),
            el("tbody", {}, rows.map(function (c) {
                return el("tr", {}, el("td", {title: c.param}, c.what), el("td", {}, c.from), el("td", {}, c.to));
            }))));
    }

    /** A button that works only once "props are off" is ticked. */
    function approval(label, action) {
        var tick = el("input", {type: "checkbox"});
        var button = el("button", {type: "button", class: "main", disabled: true}, label);
        tick.addEventListener("change", function () { button.disabled = !tick.checked; });
        button.addEventListener("click", function () { act(Object.assign({propsOff: tick.checked}, action()), button); });
        return el("div", {class: "fl-actions"}, el("label", {}, tick, " The props are off"), button);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Plugged in by USB

    var STAGES = {
        busy: ["Working", ""], "new": ["New drone", "warn"], differs: ["Needs changes", "warn"], right: ["Set up", "ok"],
        restore: ["Load a backup", "warn"], calibrate: ["Calibrating", "warn"], problem: ["Stopped", "bad"]
    };

    var SENSORS = {
        compass: ["Compass", "Outdoors, well away from cars, metal and buildings, with the laptop at arm's length and nothing magnetic on you. " +
            "Leave the drone plugged in for a few minutes first, so that its GPS finds where it is. You then turn it every way up by hand, for about two minutes."],
        accelerometer: ["Motion sensor", "Indoors is fine. The page asks for six positions, one after another, and you press Next in each."]
    };

    var guides = [];
    fetch("guides/guides.json").then(function (r) { return r.json(); }).then(function (j) { guides = j.guides || []; drawn = {}; }).catch(function () {});

    function svg(tag, attrs) {
        var e = document.createElementNS("http://www.w3.org/2000/svg", tag);
        Object.keys(attrs || {}).forEach(function (k) { e.setAttribute(k, attrs[k]); });
        [].slice.call(arguments, 2).forEach(function (c) { e.append(c); });
        return e;
    }

    /** A quad X from above, as ArduCopter numbers and turns its motors (AP_MotorsMatrix, MOTOR_FRAME_TYPE_X). */
    var CORNER = {"front right": [170, 60], "front left": [50, 60], "rear right": [170, 170], "rear left": [50, 170]};

    function spins(motors, cw) {
        var m = motors.map(function (x, i) { return x[1] === cw ? (i + 1) + " (" + x[0] + ")" : null; }).filter(Boolean);
        return "Motors " + m.join(" and ") + " turn " + (cw ? "clockwise" : "anticlockwise");
    }

    /** A quad from above with a motor at each corner; motors is [[where, clockwise], ...] for motors 1 to 4, as the drone is set. */
    function quad(motors) {
        var g = svg("svg", {viewBox: "0 0 220 220", class: "fl-quad", role: "img", "aria-label":
            "The drone from above, front at the top. " + spins(motors, false) + ". " + spins(motors, true) + "."});
        g.append(svg("path", {d: "M50 60 L170 170 M170 60 L50 170", class: "arm"}), svg("rect", {x: 92, y: 92, width: 36, height: 46, rx: 5, class: "body"}),
            svg("path", {d: "M110 86 V22 M98 36 L110 20 L122 36", class: "front"}), svg("text", {x: 110, y: 14, class: "label"}, "FRONT"));
        motors.forEach(function (x, i) {
            var m = [CORNER[x[0]][0], CORNER[x[0]][1], String(i + 1), x[1]];
            // An arc with an arrowhead: clockwise as seen from above when m[3] is set
            var r = 24, a = m[3] ? "M" + (m[0] - r) + " " + m[1] + " A" + r + " " + r + " 0 1 1 " + m[0] + " " + (m[1] + r)
                : "M" + (m[0] + r) + " " + m[1] + " A" + r + " " + r + " 0 1 0 " + m[0] + " " + (m[1] + r);
            var tip = m[3] ? [m[0] + 9, m[1] + r - 6, m[0], m[1] + r, m[0] + 9, m[1] + r + 6] : [m[0] - 9, m[1] + r - 6, m[0], m[1] + r, m[0] - 9, m[1] + r + 6];
            g.append(svg("circle", {cx: m[0], cy: m[1], r: 13, class: m[3] ? "cw" : "ccw"}), svg("path", {d: a, class: "spin " + (m[3] ? "cw" : "ccw")}),
                svg("path", {d: "M" + tip[0] + " " + tip[1] + " L" + tip[2] + " " + tip[3] + " L" + tip[4] + " " + tip[5], class: "spin " + (m[3] ? "cw" : "ccw")}),
                svg("text", {x: m[0], y: m[1] + 5, class: "num"}, m[2]));
        });
        return g;
    }

    /** Which way is the front, and how the props turn: worth knowing before turning the drone about. */
    function orientation(c, ask) {
        var f = c.frame || {}, guide = guides.filter(function (x) { return x.id === c.guide; })[0];
        var pick = guides.length ? el("select", {}, el("option", {value: ""}, "No photo guide"),
            guides.map(function (x) { return el("option", {value: x.id, selected: x.id === c.guide}, x.name); })) : null;
        if (pick) pick.addEventListener("change", function () { act(ask("guide", {guide: pick.value})); });
        return el("div", {class: "fl-guide"},
            el("h4", {}, "Which way is the front?"),
            el("div", {class: "fl-guide-row"}, f.motors ? quad(f.motors) : null, el("div", {},
                el("p", {}, f.turned ? "This flight controller is set as mounted turned round (AHRS_ORIENTATION), so the arrow printed on it is not the front. Check which way is the front before you go on."
                    : "The front is where the arrow printed on the flight controller points."),
                f.motors ? el("ul", {},
                    el("li", {}, "This is what the drone is set to expect, not a check of how it is wired."),
                    el("li", {}, el("span", {class: "fl-key ccw"}), spins(f.motors, false) + ", seen from above."),
                    el("li", {}, el("span", {class: "fl-key cw"}), spins(f.motors, true) + "."),
                    el("li", {}, "Each prop must push air down when its motor turns that way: the higher edge of each blade leads. Go by the blade's shape, not by a letter printed on it. Check with the battery out."))
                    : el("p", {}, "This drone's frame isn't a quad X that I know, so I haven't drawn its motors. ArduPilot's motor order pages show it."),
                pick ? el("label", {class: "fl-small"}, "Type of drone ", pick) : null)),
            guide ? el("div", {class: "fl-guide-model"},
                el("ul", {}, (guide.notes || []).map(function (t) { return el("li", {}, t); })),
                (guide.photos || (guide.photo ? [{file: guide.photo, alt: guide.alt}] : [])).map(function (ph) {
                    return el("figure", {}, el("img", {src: "guides/" + ph.file, alt: ph.alt || "Photo of " + guide.name, loading: "lazy"}),
                        ph.caption ? el("figcaption", {class: "fl-small"}, ph.caption) : null);
                })) : null);
    }

    /** For someone who has done a check another way and takes it on themselves. Shown on the ready-to-fly list as checked by hand. */
    function byHand(ask, what, words) {
        var tick = el("input", {type: "checkbox"}), button = el("button", {type: "button", disabled: true}, "Count it as checked by hand");
        tick.addEventListener("change", function () { button.disabled = !tick.checked; });
        button.addEventListener("click", function () { act(ask("byHand", {what: what}), button); });
        return el("div", {class: "fl-actions fl-byhand"}, el("label", {}, tick, " " + words), button);
    }

    /** The remote against this drone: the person moves sticks and switches, HARIS only listens. */
    function remoteCheck(c, ask) {
        var r = c.remote, good = r.ok && r.current, body = [];
        if (r.when) {
            body.push(el("p", {class: good ? "fl-done" : "fl-trouble"}, el("strong", {}, good ? "Passed " : r.ok ? "Out of date " : "Not passed "),
                r.when + ". " + (r.ok && !r.current ? "The remote or mode settings have changed since, so do it again." : r.text || "")));
            if (r.findings && r.findings.length) body.push(list("To put right", r.findings));
            if (r.notes && r.notes.length) body.push(list("What I saw", r.notes));
        }
        body.push(el("p", {class: "fl-small"}, "Props off, battery in, remote on. The page asks for one stick or switch at a time and watches what the drone receives. It takes about two minutes, sends nothing to the drone, and never asks you to arm."),
            approval("Check the remote", function () { return ask("remoteCheck"); }));
        if (!good) body.push(byHand(ask, "remote", "I have checked the sticks, switches and lost-remote behaviour myself"));
        return el("details", {open: !!(r.findings && r.findings.length)}, el("summary", {}, "Remote check"), body);
    }

    /** One motor at a time, props off: the person presses, watches, and says which motor turned and which way. */
    function motorCheck(c, ask) {
        var m = c.motorCheck, last = c.motors || {}, under = m.step > 1 || m.spun || m.more, body = [];
        if (last.when) {
            body.push(el("p", {class: last.ok && last.current ? "fl-done" : "fl-trouble"}, el("strong", {}, last.ok && last.current ? "Passed " : last.ok ? "Out of date " : "Not passed "),
                last.when + ". " + (last.ok && !last.current ? "The motor settings have changed since, so do it again." : last.text)));
        }
        body.push(el("p", {class: "fl-small"}, "Take the props off and put the battery in: the motors don't run from the USB cable. Each press turns one motor gently for 2 seconds, and it stops by itself. Motors are tested in the order A to D. Keep hands and cables clear."));
        if (!m.spun) {
            body.push(el("h4", {}, "Motor " + m.letter + " (" + m.step + " of 4)"));
            if (m.more) body.push(el("p", {}, "Nothing turned, so this press uses a little more power (" + m.power + "%)."));
            body.push(approval("Turn motor " + m.letter, function () { return ask("motorSpin"); }));
        } else {
            var where = el("select", {}, el("option", {value: ""}, "Choose"), m.corners.map(function (x) { return el("option", {value: x}, "The " + x + " one"); }));
            var way = el("select", {}, el("option", {value: ""}, "Choose"), el("option", {value: "cw"}, "Clockwise"), el("option", {value: "ccw"}, "Anticlockwise"));
            var saw = el("button", {type: "button", class: "main", disabled: true, onclick: function () { act(ask("motorAnswer", {corner: where.value, cw: way.value === "cw"}), this); }}, "That's what I saw");
            var ready = function () { saw.disabled = !(where.value && way.value); };
            where.addEventListener("change", ready);
            way.addEventListener("change", ready);
            body.push(el("h4", {}, "Motor " + m.letter + " (" + m.step + " of 4): what did you see?"),
                el("div", {class: "fl-fields"}, el("label", {}, "Which motor turned? (front is where the arrow points)", where), el("label", {}, "Which way, seen from above?", way)),
                el("div", {class: "fl-actions"}, saw, el("button", {type: "button", onclick: function () { act(ask("motorAnswer", {none: true}), this); }}, "Nothing turned")),
                el("p", {class: "fl-small"}, "Not sure? Turn it again:"), approval("Turn motor " + m.letter + " again", function () { return ask("motorSpin"); }));
        }
        if (under) body.push(el("div", {class: "fl-actions"}, el("button", {type: "button", onclick: function () { act(ask("motorReset"), this); }}, "Start the check again")));
        if (!(last.ok && last.current)) body.push(byHand(ask, "motors", "I have checked each motor's place and direction myself"));
        return el("details", {open: under || (!!c.trouble && /motor/i.test(c.trouble))}, el("summary", {}, "Motor check"), body);
    }

    /** The drone's own log of its last flight, measured (flight_log.py): this flight beside the one before, and one next step. */
    // Starting values for tuning: chosen by prop size and battery cells. Choosing writes nothing; the changes then wait above
    function startingValues(c, ask) {
        var t = c.own["starting-values"], was = t.chosen || {};
        var props = el("select", {}, el("option", {value: ""}, "Choose"), t.sizes.map(function (z) { return el("option", {value: z.id, selected: z.id === was.props}, z.name); }));
        var cells = el("select", {}, el("option", {value: ""}, "Choose"), [1, 2, 3, 4, 5, 6, 8, 10, 12, 14].map(function (n) { return el("option", {value: n, selected: n === was.cells}, n + (n === 1 ? " cell" : " cells")); }));
        var halved = el("select", {}, ["No: keep ArduCopter's usual gains", "Yes: halve the roll and pitch gains", "Still shaking after that: halve them again", "And again: halve them a third time"].map(function (w, i) { return el("option", {value: i, selected: i === (was.halved || 0)}, w); }));
        var show = el("button", {type: "button", class: t.chosen ? "" : "main", disabled: !t.chosen, onclick: function () {
            act(ask("own", {set: "starting-values", props: props.value, cells: Number(cells.value), halved: Number(halved.value)}), this);
        }}, t.chosen ? "Show what changing to this would do" : "Show what these would change");
        var ready = function () { show.disabled = !(props.value && cells.value); };
        props.addEventListener("change", ready); cells.addEventListener("change", ready);
        var state = asks(t) ? whichIsRight(t, "starting-values", ask)
            : t.goingBack ? el("p", {class: "fl-trouble"}, "The starting values are coming off this drone. The changes above put back what it had before them. Tick the box there and press Write.")
            : !t.chosen ? el("p", {}, "None chosen for this drone yet.")
            : t.on ? el("p", {}, el("strong", {}, "On this drone: "), t.says + ".")
            : el("p", {}, el("strong", {}, "Chosen, not written yet: "), t.says + ". The changes are listed above and wait for you to press Write.");
        return el("details", {open: !!(t.goingBack || (t.chosen && !t.on && t.pending) || asks(t) || answering(c, "starting-values"))}, el("summary", {}, "Starting values for tuning"),
            el("p", {class: "fl-small"}, "A new drone flies on general-purpose values. ArduPilot's manual gives better ones to start from, by propeller size and battery. They are a place to start: the real tune comes from flights, read with “After a flight”."),
            state,
            el("div", {class: "fl-fields"}, el("label", {}, "Propellers", props), el("label", {}, "Battery", cells), el("label", {}, "Did it shake or wobble in a hover?", halved)),
            el("div", {class: "fl-actions"}, show,
                t.chosen && !t.goingBack ? el("button", {type: "button", onclick: function () { act(ask("own", {set: "starting-values", on: false}), this); }}, t.canPutBack ? "Take them off and put back what it had" : "Take them off its record") : null,
                t.chosen && !t.on && t.pending && !t.goingBack ? el("button", {type: "button", onclick: function () { act(ask("own", {set: "starting-values", keep: true}), this); }}, "Keep what the drone has now instead") : null),
            answer(c, t, "starting-values"),
            t.chosen && !t.on && t.pending && !t.goingBack ? el("p", {class: "fl-small"}, "“Keep what the drone has now” is for after a tune in the air, which changes the gains on purpose: it makes the drone's present values the agreed ones, and writes nothing.") : null,
            t.chosen && t.from ? el("p", {class: "fl-small"}, "These were on the drone before this page kept a record. What it had before comes from its backup “" + t.from + "”.") : null,
            t.on && !t.canPutBack ? el("p", {class: "fl-small"}, "HARIS has no record of what this drone had before these values, so taking them off changes nothing on the drone. Load a backup for that.") : null,
            el("p", {class: "fl-small"}, "Choosing writes nothing. The card shows what would change and waits for you to tick the box and press Write. After any change here, the next flight is a level hover at about 1.5 m for 30 seconds in calm air, in AltHold (mode switch in the middle)."));
    }

    /** The answer to "Show what these would change", right under the button that was pressed, and scrolled into view once. */
    function answer(c, t, name) {
        var a = asked[c.key], n = t.toWrite || 0, box;
        if (!a || a.set !== name) return null;
        if (c.trouble) box = el("p", {class: "fl-trouble", role: "status"}, el("strong", {}, "That didn't work "), c.trouble);
        else if (!t.chosen) return null;
        else if (t.on) box = el("p", {class: "fl-done", role: "status"}, el("strong", {}, "Already on the drone: nothing to write "),
            "HARIS has just read the drone and compared " + (t.count === 1 ? "the one value" : "all " + t.count + " values") + " with it. They match, so there is nothing for you to do here.");
        else box = el("p", {class: "fl-trouble", role: "status"}, el("strong", {}, n + (n === 1 ? " setting" : " settings") + " would change. Nothing is written yet "),
            "HARIS has just read the drone and compared. The changes are listed near the top of this card, with a box to tick and a Write button. ",
            el("button", {type: "button", onclick: function () {
                var table = this.closest(".fl-card").querySelector(".fl-scroll");
                if (table) table.scrollIntoView({behavior: "smooth", block: "center"});
            }}, "Show me the changes"));
        if (!a.seen) { a.seen = true; setTimeout(function () { box.scrollIntoView({behavior: "smooth", block: "center"}); }, 50); }
        return box;
    }
    function answering(c, name) { return !!(asked[c.key] && asked[c.key].set === name); }

    /** A set that was on this drone, and the drone has something else now. Someone changed it on purpose with another tool, or
     *  by mistake: HARIS can't know which, so it offers neither as a change to write and asks. */
    function whichIsRight(t, name, ask) {
        return el("div", {class: "fl-trouble", role: "status"},
            el("strong", {}, "The drone no longer has what was chosen here. Which is right? "),
            "Nothing will be written unless you choose the second button, and then only after you have seen the changes and pressed Write.",
            el("div", {class: "fl-scroll"}, el("table", {},
                el("thead", {}, el("tr", {}, el("th", {}, "Setting"), el("th", {}, "On the drone now"), el("th", {}, "Chosen here before"))),
                el("tbody", {}, t.differs.map(function (d) { return el("tr", {}, el("td", {}, d.what), el("td", {}, d.now), el("td", {}, d.kept)); })))),
            el("div", {class: "fl-actions"},
                el("button", {type: "button", class: "main", onclick: function () { act(ask("own", {set: name, keep: true}), this); }}, "The drone is right: keep what it has"),
                el("button", {type: "button", onclick: function () { act(ask("own", {set: name, again: true}), this); }}, "My earlier choice is right: show the changes")));
    }
    function asks(t) { return !!(t.chosen && !t.on && !t.pending && !t.goingBack && t.differs && t.differs.length); }

    // The words and the take-off button that every set of a drone's own has
    function ownState(t, name, what, ask) {
        if (asks(t)) return whichIsRight(t, name, ask);
        return t.goingBack ? el("p", {class: "fl-trouble"}, what + " coming off this drone. The changes above put back what it had before. Tick the box there and press Write.")
            : !t.chosen ? null
            : t.on ? el("p", {}, el("strong", {}, "On this drone: "), t.says + ".")
            : el("p", {}, el("strong", {}, "Chosen, not written yet: "), t.says + ". The changes are listed above and wait for you to press Write."
                + (t.more ? " The drone shows " + t.more + " more of these settings only once the first is on, so this takes a second press after it restarts." : ""));
    }
    function ownOff(t, name, ask) {
        return t.chosen && !t.goingBack ? el("button", {type: "button", onclick: function () { act(ask("own", {set: name, on: false}), this); }}, t.canPutBack ? "Take it off and put back what it had" : "Take it off its record") : null;
    }

    // Battery: capacity and cells of this drone's pack. Choosing writes nothing
    function battery(c, ask) {
        var t = c.own.battery, was = t.chosen || {};
        var capacity = el("input", {type: "number", min: 100, max: 50000, step: 50, value: was.capacity || "", placeholder: "for example 1000"});
        var cells = el("select", {}, el("option", {value: ""}, "Choose"), [1, 2, 3, 4, 5, 6, 8, 10, 12, 14].map(function (n) { return el("option", {value: n, selected: n === was.cells}, n + (n === 1 ? " cell" : " cells")); }));
        var low = el("input", {type: "number", min: 10, max: 30000, step: 10, value: was.low || "", placeholder: was.capacity ? String(Math.round(was.capacity * 0.35)) : "35% of the capacity"});
        capacity.addEventListener("input", function () { low.placeholder = Number(capacity.value) >= 100 ? String(Math.round(Number(capacity.value) * 0.35)) : "35% of the capacity"; });
        var critical = el("input", {type: "number", min: 10, max: 30000, step: 10, value: was.critical || "", placeholder: "as the drone has it"});
        var show = el("button", {type: "button", class: t.chosen ? "" : "main", disabled: !t.chosen, onclick: function () {
            act(ask("own", {set: "battery", capacity: Number(capacity.value), cells: Number(cells.value), low: Number(low.value) || null, critical: Number(critical.value) || null}), this);
        }}, "Show what these would change");
        var ready = function () { show.disabled = !(Number(capacity.value) >= 100 && cells.value); };
        capacity.addEventListener("input", ready); cells.addEventListener("change", ready);
        return el("details", {open: !!(t.goingBack || (t.chosen && !t.on && t.pending) || asks(t) || answering(c, "battery"))}, el("summary", {}, "Battery"),
            el("p", {class: "fl-small"}, "What counts as a low battery depends on the pack, so it is set for each drone: 3.6 V a cell is low, 3.5 V critical, it won't arm under 4.0 V a cell, and 35% of the capacity left also counts as low unless you type another figure. A low battery makes the drone land or come home by itself."),
            ownState(t, "battery", "The battery settings are", ask) || el("p", {}, "None chosen for this drone yet."),
            el("div", {class: "fl-fields"}, el("label", {}, "Capacity in mAh", capacity), el("label", {}, "Cells", cells), el("label", {}, "Low with this many mAh left", low), el("label", {}, "Critical with this many mAh left", critical)),
            el("div", {class: "fl-actions"}, show, ownOff(t, "battery", ask)),
            answer(c, t, "battery"),
            t.chosen && t.from ? el("p", {class: "fl-small"}, "These were on the drone before this page kept a record. What it had before comes from its backup “" + t.from + "”.") : null,
            el("p", {class: "fl-small"}, "Choosing writes nothing. The card shows what would change and waits for you to tick the box and press Write."));
    }

    // Noise filter: aimed at the motor noise measured in the newest flight log. Choosing writes nothing
    function noiseFilter(c, ask) {
        var t = c.own["noise-filter"], m = t.measured;
        return el("details", {open: !!(t.goingBack || (t.chosen && !t.on && t.pending) || asks(t) || answering(c, "noise-filter"))}, el("summary", {}, "Noise filter"),
            el("p", {class: "fl-small"}, "The motors shake the gyro at a pitch that rises with the throttle. A filter that follows the throttle takes that out, which is what lets the drone be tuned tighter later. It is aimed using a hover from “After a flight”."),
            ownState(t, "noise-filter", "The noise filter is", ask) || el("p", {}, "Not set for this drone yet."),
            m ? el("p", {}, "The newest flight log shows the motor noise at " + m.freq + " Hz, at " + t.at + "% throttle" + (t.chosen && t.chosen.freq === m.freq ? ", which is what the filter is aimed at." : "."))
              : el("p", {class: "fl-small"}, t.on ? "To aim it again, it needs a hover recorded before filtering. " + t.why : t.why),
            el("div", {class: "fl-actions"},
                el("button", {type: "button", class: m && !t.chosen ? "main" : "", disabled: !m, onclick: function () { act(ask("own", {set: "noise-filter"}), this); }}, t.chosen ? "Aim it at the newest log instead" : "Show what the filter would change"),
                ownOff(t, "noise-filter", ask)),
            answer(c, t, "noise-filter"),
            el("p", {class: "fl-small"}, "Choosing writes nothing. The card shows what would change and waits for you to tick the box and press Write. It also makes the log record the gyro after filtering, so the next flight shows how much noise is left."));
    }

    // The tune in the air (ArduPilot's QuikTune): set up here, flown by the pilot. Locked until the logs show it is safe to try
    function tuneInAir(c, ask) {
        var t = c.own["tune-in-the-air"], was = t.chosen || {};
        var body = [el("p", {class: "fl-small"}, "ArduPilot's QuikTune finds this drone's own gains while it hovers in Loiter. You start it with a switch on the remote: it raises one gain at a time until the drone just begins to shake, backs off, and goes on to the next. HARIS only sets it up on the ground. It never starts it, and takes no part in the flight."),
            el("ul", {class: "fl-ready"}, t.lines.map(function (r) {
                return el("li", {class: r.done ? "done" : "open"}, el("span", {"aria-hidden": "true"}, r.done ? "✓" : "○"), r.what, el("span", {class: "fl-small"}, r.done ? " done" : " to do"));
            }))];
        if (!t.unlocked) {
            body.push(el("p", {}, el("strong", {}, "Locked. "), "It opens once both lines above are done: fly, then read the log under “After a flight”."));
            return el("details", {}, el("summary", {}, "Tune in the air"), body);
        }
        var pack = el("select", {}, t.plans.map(function (p) { return el("option", {value: p.seconds, selected: p.seconds === 70}, "about " + p.seconds + " seconds"); }));
        var says = el("p", {});
        var plan = function () { says.textContent = t.plans.filter(function (p) { return String(p.seconds) === pack.value; })[0].says; };
        pack.addEventListener("change", plan); plan();
        body.push(el("h4", {}, "1. How it fits on a battery"), el("div", {class: "fl-fields"}, el("label", {}, "A battery lasts", pack)), says,
            el("p", {class: "fl-small"}, "The times come from a simulated drone, with a margin. A real one can be quicker or slower, so land on the battery, not on the plan."));
        body.push(el("h4", {}, "2. The script"),
            t.scriptOn ? el("p", {}, el("strong", {}, "On the drone and running."), t.script ? " " + t.script.file + ", copied " + t.script.when + "." : "")
                : t.script && t.scripts ? el("p", {}, "Copied to the drone " + t.script.when + ". Scripts are on, and it takes a few seconds after a restart to begin: press “Check again” below if this line doesn't change.")
                : t.script ? el("p", {}, "Copied to the drone " + t.script.when + " (" + t.script.where + "). It starts once scripts are switched on, which is part of step 3.")
                : el("p", {}, "The script isn't on this drone yet. HARIS fetches the one that belongs to its firmware from ArduPilot and copies it to the memory card. Needs the internet once."),
            approval(t.script ? "Copy the script again" : "Put the tuning script on the drone", function () { return ask("tuneScript"); }),
            el("p", {class: "fl-small"}, "This is done here, with the drone plugged in by USB. Don't copy the script over the radio link: it is too slow for files and a dropped piece can leave a broken script on the card."));
        var channel = el("select", {}, el("option", {value: ""}, "Choose"), t.channels.map(function (n) {
            var free = t.free.indexOf(n) >= 0 || n === was.channel;
            return el("option", {value: n, selected: n === was.channel, disabled: !free}, "Channel " + n + (free ? "" : " (in use)"));
        }));
        var positions = el("select", {}, el("option", {value: 3, selected: was.positions !== 2}, "Three positions"), el("option", {value: 2, selected: was.positions === 2}, "Two positions"));
        var axes = el("select", {}, el("option", {value: ""}, "Choose"), t.axes.map(function (a) { return el("option", {value: a.id, selected: a.id === was.axes}, a.name.charAt(0).toUpperCase() + a.name.slice(1)); }));
        var show = el("button", {type: "button", class: t.chosen ? "" : "main", disabled: !t.chosen, onclick: function () {
            act(ask("own", {set: "tune-in-the-air", channel: Number(channel.value), axes: Number(axes.value), positions: Number(positions.value)}), this);
        }}, "Show what these would change");
        var ready = function () { show.disabled = !(channel.value && axes.value); };
        channel.addEventListener("change", ready); axes.addEventListener("change", ready);
        body.push(el("h4", {}, "3. The switch and what to tune"),
            ownState(t, "tune-in-the-air", "The tune in the air is", ask) || el("p", {}, "Not set up on this drone yet."),
            el("div", {class: "fl-fields"}, el("label", {}, "A spare switch on the remote", channel), el("label", {}, "That switch has", positions), el("label", {}, "Tune", axes)),
            el("div", {class: "fl-actions"}, show, ownOff(t, "tune-in-the-air", ask)),
            answer(c, t, "tune-in-the-air"),
            el("p", {class: "fl-small"}, "Pick a switch that does nothing else: not the mode switch and not the arming switch. Its channel number is on the remote's own mixer screen. Choosing writes nothing. The card shows what would change and waits for you to tick the box and press Write. The drone shows some of these settings only once the script is running, so it can take two presses."));
        body.push(el("h4", {}, "4. In the air"), el("ol", {},
            ["Calm air, props on, the tune switch low. Take off and hover at about 2 m in Loiter, hands off the sticks.",
             "Put the tune switch to the middle" + (was.positions === 2 ? " (high, on a two-position switch)" : "") + ". The drone twitches a little as each gain reaches its limit. Moving a stick pauses the tune until 4 seconds after you let go.",
             was.positions === 2 ? "It saves by itself 10 seconds after it finishes. Stay in the air until then." : "When it has finished, or the battery says land, put the switch high to save. What was finished is kept.",
             "If it shakes badly or anything looks wrong, put the switch low: every gain goes back to what it was. Landing and disarming without saving also puts them back.",
             "Land, plug it in, and read the log under “After a flight”. Then open “Starting values for tuning” and press “Keep what the drone has now”, so that this page doesn't offer to undo the tune."
            ].map(function (w) { return el("li", {}, w); })));
        return el("details", {open: !!(t.goingBack || (t.chosen && !t.on))}, el("summary", {}, "Tune in the air"), body);
    }

    function afterFlight(c, ask) {
        var g = c.log, body = [el("p", {class: "fl-small"}, "The drone keeps its own record of each flight, far more detailed than the radio link carries. Reading it changes nothing on the drone. While fast logging is on for tuning, a log grows by roughly 14 MB for each minute of flying, so a few minutes in the air can take a long while to come off over the cable: the card shows how far it has got, and a read that is stopped or interrupted carries on from where it was. Do it with the props off or the battery out.")];
        if (g) {
            body.push(el("p", {class: "fl-small"}, "Read " + g.when + " · " + g.file));
            if (g.rows.length) {
                body.push(el("div", {class: "fl-scroll"}, el("table", {}, el("thead", {}, el("tr", {}, el("th", {}, ""), el("th", {}, "This flight"), el("th", {}, g.compared ? "The flight before" : ""))),
                    el("tbody", {}, g.rows.map(function (r) { return el("tr", {}, el("td", {}, r[0]), el("td", {}, r[1]), el("td", {}, g.compared ? r[2] : "")); })))));
            }
            g.remarks.forEach(function (t) { body.push(el("p", {}, t)); });
            body.push(el("p", {class: "fl-turn you"}, el("strong", {}, "One next step"), g.next));
        }
        body.push(el("div", {class: "fl-actions"}, el("button", {type: "button", class: g ? "" : "main", onclick: function () { act(ask("readLog")); }}, g ? "Read the newest log again" : "Read the newest flight log")));
        return el("details", {open: !!(c.done && /flight log/.test(c.done))}, el("summary", {}, "After a flight"), body);
    }

    function megabytes(bytes) { return (bytes / 1048576).toFixed(bytes < 10485760 ? 1 : 0) + " MB"; }
    function minutes(s) { return s >= 90 ? Math.round(s / 60) + " minutes" : s >= 60 ? "1 minute" : s < 8 ? "a few seconds" : Math.round(s / 5) * 5 + " seconds"; }

    /** A flight log coming off the drone: how big, how far, how fast, how long still. */
    function transfer(c) {
        var t = c.transfer, pc = t.of ? Math.floor(100 * t.done / t.of) : 0;
        return el("div", {class: "fl-transfer"},
            el("label", {class: "fl-bar"}, "Log " + t.log, el("progress", {max: 100, value: pc}), el("span", {}, pc + "%")),
            el("p", {}, megabytes(t.done) + " of " + megabytes(t.of) + (t.rate ? " · " + (t.rate >= 1048576 ? (t.rate / 1048576).toFixed(1) + " MB" : Math.round(t.rate / 1024) + " KB") + " a second" : "")
                + (t.left != null ? " · about " + minutes(t.left) + " left" : t.rate ? "" : " · waiting for the drone")),
            t.resumed ? el("p", {class: "fl-small"}, "Carried on from " + megabytes(t.resumed) + " that had arrived before.") : null,
            t.tries > 1 ? el("p", {class: "fl-small"}, "The drone went quiet, so HARIS asked again from where it stopped (go " + t.tries + " of 3).") : null,
            el("div", {class: "fl-actions"}, el("button", {type: "button", onclick: function () { act({type: "logStop", key: c.key}, this); }}, "Stop. What has arrived is kept")));
    }

    /** Whose move it is: the person's, or HARIS's while the person waits. */
    function turn(yours, text) {
        return el("p", {class: "fl-turn " + (yours ? "you" : "haris"), role: "status"},
            el("strong", {}, yours ? "Your turn" : "HARIS is working"), text, yours ? null : el("span", {}, "Nothing for you to do yet."));
    }

    /** Under way. The bars are filled in by show(), so that the Stop button isn't redrawn while someone presses it. */
    function calibrating(c, ask) {
        return [
            c.place ? el("p", {class: "fl-place", role: "status"}, el("span", {}, c.position + " of " + c.of), c.place) : null,
            turn(c.yours, c.message),
            (c.compasses || []).map(function (i) {
                return el("label", {class: "fl-bar"}, "Compass " + (Number(i) + 1), el("progress", {max: 100, value: 0, "data-bar": c.key + "/" + i}), el("span", {}));
            }),
            el("div", {class: "fl-actions"},
                c.ready ? el("button", {type: "button", class: "main", onclick: function () { act(ask("calibrateNext", {position: c.position}), this); }}, "Next") : null,
                el("button", {type: "button", onclick: function () { act(ask("calibrateStop"), this); }}, "Stop"))];
    }

    function fillBars(bench) {
        bench.forEach(function (c) {
            Object.keys(c.percents || {}).forEach(function (i) {
                document.querySelectorAll("[data-bar]").forEach(function (bar) {
                    if (bar.dataset.bar !== c.key + "/" + i) return;
                    bar.value = c.percents[i];
                    bar.nextSibling.textContent = c.percents[i] + "%";
                });
            });
        });
    }

    function benchCard(c) {
        var stage = STAGES[c.stage] || STAGES.busy, n = (c.changes || []).length, parts = [];
        var ask = function (type, more) { return Object.assign({type: type, key: c.key, board: c.board, approve: c.approve}, more); };
        if (c.stage === "right" && c.calibrate && c.calibrate.length) stage = ["Calibrate before flying", "warn"];
        else if (c.stage === "right" && c.ready) stage = c.ready.every(function (r) { return r.done; }) ? ["Ready to fly", "ok"] : ["Not ready to fly", "warn"];
        if (c.stage === "calibrate" && c.what === "remote") stage = ["Checking the remote", "warn"];
        parts.push(el("div", {class: "fl-head"},
            c.number && c.name ? el("span", {class: "fl-num"}, String(c.number)) : null,
            el("h3", {}, c.name || (c.stage === "new" ? "New drone" : "Drone on " + c.port)),
            el("span", {class: "fl-pill " + stage[1]}, stage[0])));
        if (c.board) parts.push(el("p", {class: "fl-small"}, c.firmware + " · board " + c.board + " · " + c.port));
        if (c.stage === "calibrate") return el("article", {class: "fl-card"}, parts, calibrating(c, ask));
        if (c.trouble) parts.push(el("p", {class: "fl-trouble", role: "status"}, c.trouble));
        if (c.done && c.stage !== "busy") parts.push(el("p", {class: "fl-done"}, el("strong", {}, "HARIS has done"), c.done));
        if (c.stage === "busy") {
            parts.push(turn(false, c.message));
            if (c.spinning) parts.push(el("div", {class: "fl-actions"}, el("button", {type: "button", class: "main", onclick: function () { act({type: "motorStop", key: c.key}, this); }}, "Stop")));
            if (c.transfer) parts.push(transfer(c));
        }
        else if (c.stage === "problem") parts.push(turn(true, c.message + " Then unplug the drone and plug it in again, or press Check again."));
        else if (c.stage === "restore") parts.push(turn(true, n ? "Look at what would change, then put it back or cancel." : "Press Cancel to go back."));
        else if (c.step) parts.push(turn(true, c.step));
        else parts.push(el("p", {class: "fl-turn none", role: "status"}, el("strong", {}, "Nothing waiting"), "This drone is ready to fly. Unplug it when you like."));
        if (c.ready && (c.stage === "right" || c.stage === "differs")) {
            parts.push(el("h4", {}, "Ready to fly"), el("ul", {class: "fl-ready"}, c.ready.map(function (r) {
                return el("li", {class: r.done ? "done" : "open"}, el("span", {"aria-hidden": "true"}, r.done ? "✓" : "○"), r.what, el("span", {class: "fl-small"}, r.done ? " done" : " to do"));
            })), el("p", {class: "fl-small"}, "HARIS takes over this drone only when every line is done. It can't stop anyone flying it with the remote."));
        }

        if (c.stage === "restore") {
            parts.push(el("h4", {}, n ? n + " settings to put back from “" + c.file + "”" : "The drone already matches “" + c.file + "”"));
            if (c.unsure) parts.push(el("p", {}, "This file doesn't say which drone it came from. Make sure it is this one."));
            if (c.tuning) parts.push(el("p", {class: "fl-trouble"}, "This backup would also change " + c.tuning + (c.tuning === 1 ? " setting" : " settings") + " that " + (c.tuning === 1 ? "was" : "were") + " worked out for this drone (" + c.tuningOf + "). If the drone flies better now than when this backup was saved, loading it takes that away. Look for them in the list below."));
            if (n) {
                parts.push(changeTable(c.changes), el("p", {class: "fl-small"}, "Calibration stays as it is now. The old settings may have fewer safety checks and no geofence. The drone comes off your list and stops joining HARIS by itself."),
                    approval("Put these back", function () { return ask("restore", {file: c.file}); }));
            }
            parts.push(el("div", {class: "fl-actions"}, el("button", {type: "button", onclick: function () { act(ask("check"), this); }}, "Cancel")));
            return el("article", {class: "fl-card"}, parts);
        }

        if (c.stage === "new" || c.stage === "differs") {
            var number, name;
            if (c.stage === "new") {
                number = el("input", {type: "number", min: 1, max: 250, value: c.number});
                name = el("input", {type: "text", maxlength: 40, placeholder: "Drone " + c.number});
                number.addEventListener("input", function () { name.placeholder = "Drone " + number.value; });
                if (c.clash) parts.push(el("p", {}, c.clash));
                parts.push(el("div", {class: "fl-fields"}, el("label", {}, "Number on its label", number), el("label", {}, "Name", name)));
            }
            parts.push(el("h4", {}, n ? n + (n === 1 ? " setting" : " settings") + " to change" : "The agreed settings are already right"));
            if (n) parts.push(changeTable(c.changes));
            parts.push(approval(c.stage === "new" ? "Set up this drone" : "Write " + (n === 1 ? "this setting" : "these settings"), function () {
                return ask("setup", number ? {number: Number(number.value), name: name.value} : {});
            }));
        }
        if (c.extras && c.extras.length && (c.stage === "right" || c.stage === "differs")) {
            parts.push(el("details", {open: c.extras.some(function (x) { return x.on || x.goingBack; })}, el("summary", {}, "Settings for this drone only"),
                c.extras.map(function (x) {
                    var box = el("input", {type: "checkbox", checked: x.on});
                    box.addEventListener("change", function () { act(ask("extra", {extra: x.id, on: box.checked})); });
                    return [el("label", {class: "fl-check"}, box, " " + x.name), x.why ? el("p", {class: "fl-small"}, x.why) : null,
                        x.goingBack ? el("p", {class: "fl-trouble"}, "This set is coming off this drone. The changes above put back what the drone had before it. Tick the box there and press Write.") : null,
                        x.canPutBack ? el("div", {class: "fl-actions"}, el("button", {type: "button", onclick: function () { act(ask("extra", {extra: x.id, on: false}), this); }}, "Put back what this set changed")) : null];
                }),
                el("p", {class: "fl-small"}, "Ticking or unticking a box writes nothing. The card then shows what would change, and waits for you to press Write. Taking a set off puts back the values this drone had before HARIS wrote the set. If HARIS has no record of those, nothing is offered: load a backup instead.")));
        }
        if (c.own && (c.stage === "right" || c.stage === "differs")) parts.push(startingValues(c, ask), battery(c, ask), noiseFilter(c, ask), tuneInAir(c, ask));
        parts.push(list("For you to do before it flies", c.todo));
        parts.push(list("The drone's own checks (battery, GPS and radio ones are normal on a cable indoors)", c.complaints));
if (c.stage === "right" || c.stage === "differs") parts.push(afterFlight(c, ask));
                if (c.stage !== "busy") {
            parts.push(el("div", {class: "fl-actions"}, el("button", {type: "button", onclick: function () { act(ask("check"), this); }}, "Check again")));
        }
        if (c.motorCheck && (c.stage === "right" || c.stage === "differs")) parts.push(motorCheck(c, ask));
        else if (c.motors && (c.stage === "right" || c.stage === "differs")) {
            parts.push(el("details", {}, el("summary", {}, "Motor check"),
                el("p", {}, c.motors.ok && c.motors.current ? "Counted as checked by hand, " + c.motors.when + "." : "This drone's motor layout isn't one this page can check: it knows quad X and the two Betaflight X layouts. Check each motor's place and direction another way, with the props off."),
                c.motors.ok && c.motors.current ? null : byHand(ask, "motors", "I have checked each motor's place and direction myself")));
        }
        if (c.remote && (c.stage === "right" || c.stage === "differs")) parts.push(remoteCheck(c, ask));
        if (c.stage === "right" || c.stage === "differs") {
            parts.push(el("details", {open: !!c.trouble && !(c.motorCheck && c.motorCheck.step > 1)}, el("summary", {}, "Calibrate"),
                orientation(c, ask),
                Object.keys(SENSORS).map(function (what) {
                    return [el("h4", {}, SENSORS[what][0]), el("p", {class: "fl-small"}, SENSORS[what][1]),
                        approval("Calibrate the " + SENSORS[what][0].toLowerCase(), function () { return ask("calibrate", {what: what}); })];
                }),
                el("p", {class: "fl-small"}, "The drone saves the new calibration only if it worked.")));
        }
        if (c.backups && c.backups.length) {
            var pick = el("select", {}, c.backups.map(function (b) { return el("option", {value: b.file}, b.file.replace(/\.params?$/, "") + (b.unsure ? " (drone not named)" : "")); }));
            parts.push(el("details", {}, el("summary", {}, "Load an earlier backup"),
                el("p", {class: "fl-small"}, "For example, to give a drone back as it was. You'll see what would change first."),
                el("div", {class: "fl-actions"}, el("label", {}, "Backup ", pick),
                    el("button", {type: "button", onclick: function () { act(ask("compare", {file: pick.value}), this); }}, "Compare"))));
        }
        return el("article", {class: "fl-card"}, parts);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Known drones and radio links

    function droneCard(d) {
        var k = d.link, pill = ["Off", ""];
        if (k) pill = k.problem ? ["Not in the mission", "warn"] : !k.id ? ["Waiting for GPS", "warn"] : k.control === "haris" ? ["HARIS is flying", "ok"] : ["In the mission", "ok"];
        var due = d.calibrate && d.calibrate.length && !(k && k.control === "haris");
        var open = (d.open || []).filter(function (w) { return !/calibrated/.test(w); });
        if (k && k.control === "haris") open = [];
        if (due) pill = ["Calibrate before flying", "warn"];
        else if (open.length) pill = ["Not ready to fly", "warn"];
        var facts = [];
        function fact(name, value) { facts.push(el("dt", {}, name), el("dd", {}, value)); }
        if (k) {
            fact("Mode", (k.mode || "?") + (k.armed ? ", armed" : ", disarmed"));
            fact("Height", k.alt == null ? "–" : k.alt + " m");
            fact("Battery", k.battery == null ? "–" : k.battery + "%");
            fact("GPS", (FIXES[k.fix] || "No position yet") + ", " + k.satellites + " satellites");
        }
        // Its own screen needs the drone to be in HARIS; when it isn't, say what is missing
        var noView = k ? null : "Opens once the drone is switched on and heard on a radio link.";
        // In a mission it has HARIS's full drone screen. Otherwise a screen that only listens: no mission and no hand-over needed
        var view = k && k.id ? "drone.html?id=" + encodeURIComponent(k.id) : "watch.html?board=" + encodeURIComponent(d.board);
        var ask = function (type) { return function () { act({type: type, address: k.address, board: d.board}, this); }; };
        return el("article", {class: "fl-card"},
            el("div", {class: "fl-head"}, el("span", {class: "fl-num"}, String(d.number)), el("h3", {}, d.name), el("span", {class: "fl-pill " + pill[1]}, pill[0])),
            el("p", {class: "fl-small"}, (d.firmware || "") + " · last on USB " + String(d.seen || "").slice(0, 16)),
            k ? el("dl", {class: "fl-facts"}, facts) : null,
            k && k.number !== d.number ? el("p", {}, "It calls itself number " + k.number + ". Plug it in by USB to put that right.") : null,
            due ? el("p", {class: "fl-turn you"}, el("strong", {}, "Your turn"), "Its " + d.calibrate.join(" and ") + (d.calibrate.length > 1 ? " need" : " needs") + " calibrating. Plug it in by USB to do it. HARIS won't fly it until then.") : null,
            !due && open.length ? el("p", {class: "fl-turn you"}, el("strong", {}, "Your turn"), "Still to do before HARIS may fly it: " + open.join("; ").toLowerCase() + ". Plug it in by USB.") : null,
            k && k.problem ? el("p", {}, k.problem) : null,
            el("div", {class: "fl-actions"},
                !(k && k.id) ? null : k.control === "haris" ? el("button", {type: "button", onclick: ask("hold")}, "Hold still")
                    : el("button", {type: "button", class: "main", disabled: !!k.notReady, onclick: ask("handover")}, "Hand over to HARIS"),
                el("button", {type: "button", disabled: !!noView, onclick: function () { window.open(view, "haris-drone-" + d.board); }}, "Open its map and live data")),
            noView ? el("p", {class: "fl-small"}, noView) : null,
            k && k.id && k.notReady && !due && k.control !== "haris" ? el("p", {class: "fl-small"}, "Can't hand over yet: " + k.notReady) : null,
            k && k.control === "haris" ? el("p", {class: "fl-small"}, "Move the mode switch on the remote to take it back.") : null);
    }

    /** Why no drone is on this link, as plainly as the evidence allows. A list of things to check, most likely first. */
    function whyNoDrone(k) {
        if (!k.running) return ["HARIS can't open this port. Is the radio plugged in, and is another program (Mission Planner, QGroundControl) using it?"];
        if (k.stale) return ["The listener on this link has stopped answering, so what it last said is " + k.stale + " seconds old. HARIS is opening the link again by itself; give it a few seconds."];
        if (k.heard != null) return ["The drone was here and has gone quiet. It may be switched off or out of range, or the remote has been switched on and taken over its receiver."];
        if (k.radio && k.radioLinked) return ["The radio is connected to a receiver, but no drone data is coming through it.",
            "Check that the receiver is wired to a serial port on the flight controller that is set to MAVLink."];
        if (k.radio) return ["The radio is on, but it isn't connected to a drone's receiver.",
            "Is the drone's battery in? The receiver doesn't run from the USB cable.",
            "Is the remote switched on? A receiver listens to the remote or to this radio, never both. Switch the remote off, or fly with this radio's data coming through the remote.",
            "Is the receiver bound to this radio (same bind phrase)?"];
        return [/^(udp|tcp)/.test(k.address) ? "Nothing has arrived at this address yet." : "Nothing is arriving on this port. Is it the right one, and is the radio switched on?"];
    }

    /** For a link on a serial port that isn't working: [short name, what to tell the person, offer Bluetooth settings?,
     *  only worth an alarm if no other link has a drone?], or null. */
    function portTrouble(k, windows) {
        var p = k.port;
        if (!p || (k.running && p.present)) return null;
        if (!p.present && p.usb) return ["Unplugged", k.address + " is a radio on a USB cable, and it isn't plugged in. Plug it in if you want to use it; HARIS then connects by itself.", false, true];
        var settings = windows ? " Turn it on in Windows' Bluetooth settings; HARIS then connects by itself within a few seconds." : "";
        if (!p.present && p.radio === "off") return ["Bluetooth is off", "Your laptop's Bluetooth is off, so HARIS can't hear the remote on " + k.address + "." + settings, true];
        if (!p.present && p.bluetooth) return ["Port gone", k.address + " is the remote's Bluetooth port, and it has gone from this laptop. The laptop's Bluetooth is probably off, or the remote is no longer paired." + settings, true];
        if (!p.present) return ["Port missing", k.address + " isn't on this computer right now. Is the radio's cable plugged in? If it is a Bluetooth port, check that the laptop's Bluetooth is on.", windows && p.radio !== "on", p.radio === "on"];
        if (p.bluetooth) return ["Can't reach the remote", "The laptop's Bluetooth is on, but " + k.address + " won't open. Is the remote switched on and within a few metres? Is another program (Mission Planner, QGroundControl) using the port?", false];
        return null;
    }

    function linkState(k, windows) {
        var t = portTrouble(k, windows);
        if (t) return [t[0], t[3] ? "" : "bad"];
        if (!k.running) return ["Can't open it", "bad"];
        if (k.stale) return ["Not answering: opening it again", "warn"];
        if (k.heard == null || k.heard > 10) return [k.radio ? "Radio on, no drone yet" : k.heard == null ? "Listening" : "Silent", ""];
        if (k.board && !k.known) return ["Not set up", "warn"];
        return [k.name || "Drone found", "ok"];
    }

    function bluetoothButton() {
        return el("button", {type: "button", onclick: function () { act({type: "bluetoothSettings"}, this); }}, "Open Bluetooth settings");
    }

    function linkCard(k, windows) {
        var s = linkState(k, windows), t = portTrouble(k, windows);
        var again = el("button", {type: "button", onclick: function () { act({type: "retryLink", address: k.address}, this); }}, "Try again now");
        if (t) {
            return el("article", {class: "fl-card"},
                el("div", {class: "fl-head"}, el("h3", {}, k.address + (k.port.bluetooth ? " · the remote, by Bluetooth" : "")), el("span", {class: "fl-pill " + (t[3] ? "" : "bad")}, t[0]),
                    el("button", {type: "button", onclick: function () { act({type: "removeLink", address: k.address}, this); }}, "Remove")),
                el("p", {class: "fl-turn you"}, el("strong", {}, "Your turn"), t[1]),
                el("div", {class: "fl-actions"}, t[2] ? bluetoothButton() : null, again),
                el("p", {class: "fl-small"}, "HARIS tries this link again by itself every few seconds."));
        }
        return el("article", {class: "fl-card"},
            el("div", {class: "fl-head"}, el("h3", {}, k.address + (k.port && k.port.bluetooth ? " · the remote, by Bluetooth" : "")), el("span", {class: "fl-pill " + s[1]}, s[0]),
                el("button", {type: "button", onclick: function () { act({type: "removeLink", address: k.address}, this); }}, "Remove")),
            s[0] === "Not set up" ? el("p", {class: "fl-small"}, "This drone hasn't been set up on this computer, so it can't join. Plug it in by USB first.") : null,
            s[1] === "ok" || s[0] === "Not set up" ? null : el("ul", {class: "fl-why"}, whyNoDrone(k).map(function (t) { return el("li", {}, t); })),
            !k.running && k.log.length ? el("p", {class: "fl-small"}, k.log[k.log.length - 1]) : null);
    }

    function empty(text) { return el("div", {class: "fl-card fl-empty"}, text); }

    function show(r) {
        var s = r.state || {}, on = r.running;
        if (!on) banner("The drone helper isn't running. Start it on this computer, in the HARIS folder (on Windows, double-click tools\\vehicles\\start-drones.bat):", "python tools/vehicles/fleet.py");
        else banner(s.note);
        var bench = (s.bench || []).map(function (c) {
            return Object.assign({}, c, {percents: undefined, compasses: c.percents && Object.keys(c.percents)});
        });
        redraw("fl-bench", [on, bench], function () {
            return on && bench.length ? bench.map(benchCard) : empty("Take the props off, unplug the battery, then plug a drone's flight controller into this computer.");
        });
        fillBars(s.bench || []);
        // Only what is shown, rounded, so that a card isn't redrawn under the pointer several times a second
        var drones = (s.drones || []).map(function (d) {
            var k = d.link;
            return Object.assign({}, d, {link: k && {address: k.address, id: k.id, mode: k.mode, armed: k.armed, control: k.control, problem: k.problem,
                notReady: k.notReady, number: k.number, satellites: k.satellites, fix: k.fix,
                alt: k.alt == null ? null : Math.round(k.alt), battery: k.battery == null ? null : Math.round(k.battery * 100)}});
        });
        redraw("fl-drones", [on, drones], function () {
            return drones.length ? drones.map(droneCard) : empty(on ? "None yet. The first one you set up appears here." : "Shown when the helper is running.");
        });
        var links = (s.links || []).map(function (k) {
            return {address: k.address, running: k.running, port: k.port, radio: k.radio, radioLinked: k.radioLinked, stale: k.stale ? Math.round(k.stale / 5) * 5 : 0, heard: k.heard == null ? null : k.heard > 10 ? 99 : 0, board: k.board, known: k.known, name: k.name,
                log: k.running ? [] : k.log};
        });
        // Said at the top too: outdoors, a radio that isn't there must not look like nothing happening
        // A spare radio that is unplugged is no alarm while another link has a drone
        var live = links.some(function (k) { return k.heard === 0; });
        var alerts = on ? links.map(function (k) { return portTrouble(k, s.windows); }).filter(function (t) { return t && !(t[3] && live); }) : [];
        redraw("fl-alerts", alerts, function () {
            return alerts.map(function (t) { return el("p", {class: "fl-alert"}, el("strong", {}, t[0] + ". "), t[1], t[2] ? bluetoothButton() : null); });
        });
        redraw("fl-bluetooth", [on, s.windows, s.bluetoothPorts], function () {
            if (!on || !s.windows) return [];
            var found = s.bluetoothPorts || [];
            return el("details", {open: found.length > 0}, el("summary", {}, "Connect the remote by Bluetooth"),
                found.length ? [el("p", {class: "fl-small"}, "Bluetooth serial ports on this laptop that aren't radio links yet. The remote's is usually named after its module."),
                    found.map(function (b) {
                        return el("div", {class: "fl-actions"}, el("button", {type: "button", class: "main", onclick: function () { act({type: "addLink", address: b.port}, this); }}, "Use " + b.port), el("span", {}, b.name));
                    })]
                    : el("p", {class: "fl-small"}, "No other Bluetooth serial port is on this laptop. Pairing happens in Windows: switch the remote on, pair it in Bluetooth settings, and its port then appears here. If the laptop's Bluetooth is off, nothing is listed."),
                el("div", {class: "fl-actions"}, bluetoothButton()));
        });
        var lines = (on && s.trail) || [];
        if (drawn["fl-trail"] !== lines.length + "/" + lines[lines.length - 1]) {
            drawn["fl-trail"] = lines.length + "/" + lines[lines.length - 1];
            var pre = $("fl-trail"), atEnd = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 8;
            pre.textContent = lines.join("\n") || "Nothing yet.";
            if (atEnd) pre.scrollTop = pre.scrollHeight;
        }
        redraw("fl-links", [on, links, s.windows], function () {
            return links.length ? links.map(function (k) { return linkCard(k, s.windows); }) : empty(on ? "None yet. Add the port your radio appears as." : "Shown when the helper is running.");
        });
        redraw("fl-phone", [on, s.addresses], function () {
            return ["See how strong each radio is, and record a range walk, on the ", el("a", {href: "range.html"}, "signal page"), "."].concat(
                on && (s.addresses || []).length ? [" On your phone, on the same network as this laptop, open: ", el("span", {}, s.addresses.map(function (ip, i) {
                    return [i ? " or " : "", el("strong", {}, "http://" + ip + ":" + (location.port || 80) + "/range.html")];
                }))] : []);
        });
        $("fl-add").querySelector("button").disabled = !on;
    }

    $("fl-add").addEventListener("submit", function (e) {
        e.preventDefault();
        var address = $("fl-address").value.trim();
        if (address) act({type: "addLink", address: address}).then(function () { $("fl-address").value = ""; });
    });

    (function poll() {
        fetch("fleet", {cache: "no-store"}).then(function (r) {
            return r.json().then(function (j) { if (!r.ok) throw new Error(j.error); show(j); });
        }).catch(function (e) {
            banner(e instanceof TypeError ? "HARIS isn't answering." : e.message);
        }).then(function () { setTimeout(poll, 700); });
    })();
})();
