#!/usr/bin/env node
/* Checks what the pages say aloud about a drone (server/web/app/voice.js): which changes are spoken, which are not, and what
 * cuts a line short. No browser and no sound; under a second.
 *
 *   node tools/check_voice.js */
"use strict";
const fs = require("fs"), path = require("path");

let said = [], now = 1e6, failed = 0;
Date.now = () => now;
global.window = {
    speechSynthesis: {getVoices: () => [{lang: "en-GB", name: "A voice", localService: true}], speak: u => said.push(u.text), cancel: () => said.push("(cut)"), addEventListener() {}},
    localStorage: {kept: {}, getItem(k) { return this.kept[k]; }, setItem(k, v) { this.kept[k] = v; }}
};
global.SpeechSynthesisUtterance = function (text) { this.text = text; };
const voice = new Function(fs.readFileSync(path.join(__dirname, "../server/web/app/voice.js"), "utf8") + "; return HarisVoice;")();
voice.start({rank: 2});
voice.setOn(true);

let drone = {quiet: false, armed: false, mode: "LOITER", battery: 100, landsAt: 25, gps: false, satellites: 5, complaints: [], control: "pilot"};

/** `seconds` later this has changed: these lines are spoken, in this order, and nothing else. */
function then(change, lines, seconds = 1) {
    now += seconds * 1000;
    drone = {...drone, ...change};
    said = [];
    voice.status("Drone 1", {...drone});
    const want = lines.map(l => l === "(cut)" ? l : "Drone 1, " + l), ok = said.join("|") === want.join("|");
    if (!ok) failed++;
    console.log(ok ? "  ok  " : " FAIL ", JSON.stringify(change), "->", said.join(" | ") || "(nothing)", ok ? "" : "\n       wanted: " + (want.join(" | ") || "(nothing)"));
}

then({}, []);
then({satellites: 6}, ["G P S configuring, 6 satellites"]);
then({}, [], 30);
then({}, ["G P S configuring, 6 satellites"], 31);
then({complaints: ["PreArm: Compass not calibrated"]}, ["not ready, Compass not calibrated"]);
then({complaints: [], gps: true, ready: true}, ["G P S ready", "ready to arm"]);
then({armed: true, ready: false, mode: "ALT_HOLD"}, ["armed", "Alt Hold"]);
then({mode: "LOITER"}, ["Loiter"]);
then({waiting: true}, []);
then({waiting: false, notReady: "no recent position from the drone"}, ["hand-over not taken, no recent position from the drone"]);
then({control: "haris", mode: "GUIDED", notReady: null}, ["HARIS flying"]);
then({mode: "BRAKE"}, []);
then({message: "Mission cut short: next waypoint is outside the geofence"}, ["stopped short, the next point is outside the geofence"]);
then({message: "Take over, mode switch to the middle: the GPS has no fix, so HARIS has stopped. The middle needs no GPS"}, ["Take over, mode switch to the middle: the G P S has no fix, so HARIS has stopped"]);
then({battery: 89}, ["battery 90 percent"], 30);
then({battery: 79}, ["battery 80 percent, about 3 minutes"], 40);
then({quiet: true}, ["(cut)", "link lost"]);
then({quiet: true}, []);
then({quiet: false}, ["(cut)", "link back"]);
then({control: "pilot", mode: "LOITER"}, ["(cut)", "you have control"]);
then({battery: 34}, ["(cut)", "battery low, 40 percent, under a minute"], 150);
then({battery: 28}, ["battery low, 30 percent, under a minute"], 30);
then({low: true, mode: "LAND"}, ["(cut)", "battery low, landing itself", "landing"]);
then({armed: false}, ["disarmed"]);

console.log(failed ? "FAILED: " + failed + " of the lines" : "All passed");
process.exitCode = failed ? 1 : 0;
