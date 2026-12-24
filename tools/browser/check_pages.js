#!/usr/bin/env node
/* Checks HARIS's pages in a browser: the Mission page from an empty map to a flown path, with a drone that this script plays,
 * and that every other page opens without an error. No key, no drone, no internet; about half a minute.
 *
 *   (cd server && ./gradlew installDist)
 *   npm install --no-save playwright-core
 *   node tools/browser/check_pages.js [--shots folder]
 *
 * It starts its own HARIS on port 45300. The browser is an installed Chrome, or the one CHROME names. */
"use strict";
const {spawn} = require("child_process"), fs = require("fs"), os = require("os"), path = require("path");
const {chromium} = (() => { try { return require("playwright-core"); } catch (e) { return require("playwright"); } })();

const ROOT = path.resolve(__dirname, "../.."), PORT = 45300, BASE = "http://localhost:" + PORT + "/", HUB = {lat: 51.5, lng: -0.12};
const shots = process.argv.indexOf("--shots") > 0 ? process.argv[process.argv.indexOf("--shots") + 1] : null;
const failed = [], sleep = ms => new Promise(r => setTimeout(r, ms));

function check(what, ok, seen) {
    console.log(ok ? "  ok  " : " FAIL ", what);
    if (!ok) { failed.push(what); if (seen !== undefined) console.log("       saw:", typeof seen === "string" ? seen : JSON.stringify(seen)); }
    return !!ok;
}

async function until(f, seconds = 8) {
    for (const end = Date.now() + seconds * 1000; Date.now() < end; await sleep(100)) {
        const x = await Promise.resolve().then(f).catch(() => null);
        if (x) return x;
    }
    return null;
}

async function http(method, where, body, headers = {}) {
    const r = await fetch(BASE + where, {method, body: body === undefined ? undefined : JSON.stringify(body), headers: {"Content-Type": "application/json", "X-HARIS-Fleet": "1", "X-HARIS-Mission": "1", ...headers}});
    const text = await r.text();
    return {status: r.status, ...(text.trim().startsWith("{") ? JSON.parse(text) : {text})};
}

/** What fleet.py and a drone's adapter say to HARIS, as this script wants it: the page can't tell the difference. */
class Drone {
    constructor() {
        this.at = {...HUB, alt: 0};
        this.state = {control: "pilot", flightState: "landed", mode: "LOITER", armed: false, battery: 0.9, handovers: 0};
        this.notReady = "not armed: the pilot arms and takes off";
        this.asked = [];
        this.commands = [];
    }
    link() {
        const s = this.state;
        return {address: "COM9", board: "B1", known: true, running: true, heard: 0.2, radio: true, name: "Drone 1", id: this.id, mode: s.mode, armed: s.armed, alt: this.at.alt,
            battery: s.battery, fix: 3, satellites: 14, hdop: 0.8, prearm: [], control: s.control, notReady: this.notReady, signal: {position: [this.at.lat, this.at.lng]}, log: []};
    }
    async report() {
        const helper = await http("POST", "fleet/helper", {links: [this.link()], bench: [], drones: [], trail: []});
        this.asked.push(...(helper.actions || []));
        const s = this.state, body = {name: "Drone 1", board: "B1", position: this.at, heading: 0, positionAge: 0, ...s};
        if (!this.id) {
            const r = await http("POST", "vehicles", {...body, protocol: 1, platform: "mavlink", model: "check"});
            if (r.id) { this.id = r.id; this.token = r.token; }
            return;
        }
        const r = await http("POST", "vehicles/" + this.id + "/telemetry", body, {"X-Vehicle-Token": this.token});
        if (r.status === 404) this.id = null;           // the fence was changed: join again
        if (r.command && (this.commands.at(-1) || {}).id !== r.command.id) this.commands.push(r.command);
    }
    run() { this.timer = setInterval(() => this.report().catch(() => {}), 250); }
    stop() { clearInterval(this.timer); }
    last() { return this.commands.at(-1) || {}; }
}

async function mission(browser) {
    const page = await browser.newPage({viewport: {width: 1400, height: 1000}}), errors = [], outside = new Set();
    await page.addInitScript(() => localStorage.setItem("haris-voice", "off"));
    watch(page, errors, outside);
    const drone = new Drone();
    const turn = () => page.locator("#fm-turn").innerText(), panel = () => page.locator("#fm-panel").innerText();
    const button = name => page.locator("#fm-panel button", {hasText: name}).first();
    const press = async name => {
        const b = button(name);
        if (!await until(() => b.isEnabled(), 6)) throw new Error("There is no \"" + name + "\" to press. The page says: " + (await panel()).slice(0, 700));
        await b.click();
    };
    const says = (re, seconds) => until(async () => re.test(await turn()), seconds);
    const shot = async name => { if (shots) await page.screenshot({path: path.join(shots, name + ".png")}); };
    try {
        await http("POST", "mission/start", {});
        await page.goto(BASE + "sandbox.html?field=1");
        check("the Mission panel appears", await until(() => page.locator("#fm-turn").isVisible(), 20), errors);
        check("and asks where you are", await says(/where you are/i), await turn());

        await page.fill("#fm-typed", HUB.lat + ", " + HUB.lng);
        await page.locator("#fm-where button", {hasText: "Go"}).click();
        check("a typed position places the hub", await until(async () => { const h = (await http("GET", "mission")).hub; return h && Math.abs(h.lat - HUB.lat) < 1e-6; }));
        check("then it asks for the fence and the flying height", await says(/flying height/i), await turn());

        await press("Use this fence");
        await until(() => page.locator("#fm-note").isVisible());
        const note = await page.locator("#fm-note").innerText();
        check("without a flying height the fence isn't taken, and it says why", /flying height/i.test(note) && !(await http("GET", "mission")).limits, note);
        drone.run();
        await sleep(1000);
        check("no drone can join before the fence is in force", !drone.id);

        await page.fill("#fm-radius", "40");
        await page.fill("#fm-cruise", "5");
        await press("Use this fence");
        const limits = await until(async () => (await http("GET", "mission")).limits);
        check("with one it is in force, as typed", limits && limits.geofence.radius === 40 && limits.cruiseAltitude === 5 && limits.maxAltitude === 20 && limits.maxSpeed === 2, limits);
        check("the drone joins and is listed", await until(async () => drone.id && /Drone 1/.test(await page.locator("#fm-drones-body").innerText())), await panel());
        check("it can't be handed over on the ground", await until(async () => await button("Hand over to HARIS").isDisabled()));

        // A path, clicked on the map
        await press("Plot a path on the map");
        const box = await page.locator("#map_canvas").boundingBox();
        const click = (north, east) => page.locator("#map_canvas").click({position: {x: box.width * (0.5 + east / 400), y: box.height * (0.5 - north / 400)}, force: true});
        await click(20, 0); await click(20, 20);
        await press("Done");
        const plotted = await until(async () => (await http("GET", "mission")).paths[0]);
        check("a path clicked on the map is kept", plotted && plotted.plotted && Math.abs(plotted.metres - 20) <= 3, plotted);
        await shot("plotted");

        // In the air, with its pilot
        Object.assign(drone.state, {armed: true, flightState: "flying"});
        drone.at.alt = 3;
        drone.notReady = "switch to LOITER first";
        check("in the air it says what stops a hand-over", await until(async () => /switch to LOITER first/.test(await panel())), await panel());
        drone.notReady = null;
        check("the fence is locked while it is up", await until(async () => await page.locator("#fm-radius").isDisabled() && await page.locator("#fm-cruise").isDisabled()));
        await press("Hand over to HARIS");
        check("Hand over reaches the drone's own link", await until(() => drone.asked.some(a => a.type === "handover" && a.address === "COM9" && a.board === "B1")), drone.asked);
        check("and waits for it", await until(async () => /Waiting for the hand-over/.test(await panel()), 3), await panel());
        Object.assign(drone.state, {control: "haris", mode: "GUIDED", handovers: 1});
        check("the page shows that HARIS has it", await until(async () => /HARIS is flying it/.test(await panel())), await panel());
        await sleep(1200);
        check("handed over, it is told to hold and nothing else", drone.commands.length > 0 && drone.commands.every(c => c.type === "hold" || !(c.waypoints || []).length), drone.commands);

        const fly = page.locator("#fm-plot button, #fm-paths button", {hasText: /^Fly /}).first();
        if (check("there is a button to fly the path", await until(() => fly.isEnabled()), await panel())) await fly.click();
        check("which sends the drone round it, at the flying height", await until(() => drone.last().type === "mission" && drone.last().waypoints.length > 2 && Math.max(...drone.last().waypoints.map(w => w.alt)) === 5), drone.last());
        check("Stop is offered first", await until(async () => /Stop Drone 1 and hold here/.test(await turn())), await turn());
        await shot("flying");
        await press("Stop Drone 1");
        check("and holds the drone", await until(() => drone.last().type === "hold", 3), drone.last());

        Object.assign(drone.state, {control: "pilot", mode: "LOITER"});
        check("a take-over shows at once", await until(async () => /You are flying it/.test(await panel()), 3), await panel());
        Object.assign(drone.state, {mode: "LAND", flightState: "landing", lowBattery: true, battery: 0.24});
        check("on a low battery it says that HARIS has let go", await until(async () => /Low battery/.test(await panel())), await panel());
        await shot("low-battery");
        Object.assign(drone.state, {armed: false, flightState: "landed"});
        drone.at.alt = 0;
        drone.notReady = "its battery failsafe has gone off";
        check("and on the ground asks for a fresh pack, not for the next flight", await says(/^YOUR TURN\s+Fit a fresh pack/i), await turn());

        // A fresh pack, and a task instead of a path
        Object.assign(drone.state, {mode: "LOITER", lowBattery: false, battery: 1});
        drone.notReady = null;
        await until(async () => !/Low battery/.test(await panel()));
        Object.assign(drone.state, {armed: true, flightState: "flying"});
        drone.at.alt = 3;
        await fetch(BASE + "tasks", {method: "POST", headers: {"Content-Type": "application/x-www-form-urlencoded"}, body: "type=0&lat=" + (HUB.lat + 0.0001) + "&lng=" + HUB.lng});
        await press("Give Task-1 to Drone 1");
        check("a task is given to a drone by name", await until(async () => (await http("GET", "mission")).tasks.some(t => t.drones.includes(drone.id))));
        const sent = drone.commands.length;
        Object.assign(drone.state, {control: "haris", mode: "GUIDED", handovers: 2});
        check("handed over, it holds with its task until it is told to go", await says(/holding still and has Task-1/), await turn());
        check("and was sent nowhere", !drone.commands.slice(sent).some(c => c.type === "mission" && (c.waypoints || []).length), drone.commands.slice(sent));
        await press("Fly Task-1 with Drone 1");
        check("Fly Task-1 sends it", await until(() => drone.last().type === "mission" && drone.last().waypoints.length > 0), drone.last());

        drone.stop();
        check("a drone that goes silent shows as lost", await until(async () => /Link lost/.test(await panel()), 25), await panel());
    } catch (e) {
        check("the mission can go on: " + e.message, false);
        await shot("stopped");
    }
    drone.stop();
    check("no error on the page", !errors.length, errors);
    check("nothing was asked of any other site", !outside.size, [...outside]);
    await page.close();
}

/** Notes errors, answers for Google's map with the stand-in, and stops and notes anything else that would leave this computer. */
function watch(page, errors, outside) {
    page.on("pageerror", e => errors.push(String(e.stack || e).slice(0, 400)));
    page.route(u => u.hostname !== "localhost" && u.hostname !== "127.0.0.1", route => {
        const u = new URL(route.request().url());
        if (u.hostname === "maps.googleapis.com" && u.pathname === "/maps/api/js") return route.fulfill({contentType: "text/javascript", body: fs.readFileSync(path.join(__dirname, "fake_maps.js"), "utf8")});
        // The map's own pointers and markers: pictures the marker library names, from Google's picture host
        if (u.hostname !== "maps.gstatic.com") outside.add(u.origin + u.pathname);
        return route.abort();
    });
}

async function others(browser) {
    const pages = [["index.html", "body"], ["sandbox.html", "#map_canvas"], ["deploy.html", "body"], ["fleet.html", "body"], ["watch.html", "body"], ["monitor.html", "body"], ["range.html", "body"], ["drone.html?id=UAV-1", "body"], ["studio.html", "body"]];
    await Promise.all(pages.map(async ([where, part]) => {
        const page = await browser.newPage(), errors = [];
        watch(page, errors, new Set());
        const r = await page.goto(BASE + where).catch(e => ({status: () => String(e)}));
        await page.waitForTimeout(2500);
        const text = (await page.locator(part).innerText().catch(() => "")).trim();
        check(where + " opens without an error", r.status() === 200 && !errors.length && (text.length > 20 || part !== "body"), [r.status(), errors, text.slice(0, 80)]);
        await page.close();
    }));
}

(async () => {
    if (shots) fs.mkdirSync(shots, {recursive: true});
    const data = fs.mkdtempSync(path.join(os.tmpdir(), "check-pages-"));
    fs.mkdirSync(path.join(ROOT, "server/log"), {recursive: true});
    // No weather service either: nothing listens there
    const haris = spawn("java", ["-Dharis.weather=http://localhost:9", "-cp", path.join(ROOT, "server/build/install/haris-moongazer/lib/*"), "server.Simulator", String(PORT)],
        {cwd: path.join(ROOT, "server"), env: {...process.env, HARIS_LOCAL_DATA: data, HARIS_MAPS_KEY: "check-placeholder"}, stdio: ["ignore", fs.openSync(path.join(data, "server.log"), "w"), "inherit"]});
    let browser;
    try {
        if (!check("HARIS starts", await until(() => http("GET", "mission"), 40))) return;
        browser = await chromium.launch(process.env.CHROME ? {executablePath: process.env.CHROME} : {channel: "chrome"});
        await mission(browser);
        await others(browser);
    } finally {
        if (browser) await browser.close();
        haris.kill();
        console.log(failed.length ? "FAILED: " + failed.join("; ") : "All passed");
        process.exitCode = failed.length ? 1 : 0;
    }
})();
