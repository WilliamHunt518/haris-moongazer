// Shared helpers for the duo game (Relay Rescue) panels: drone types, task looks, a small selection store, and maths
// that mirrors the server's (travel times). The rules themselves come from the server in config.rules.
import { esc } from "./study.js";

export const DUO_TYPES = ["Fast", "Camera", "Lifter", "Medic"];
const FALLBACK = {
    Fast: { colour: "#3b82f6", text: "#60a5fa", icon: "studio/icons/drone-blue.svg" },
    Camera: { colour: "#22c55e", text: "#86efac", icon: "studio/icons/drone-green.svg" },
    Lifter: { colour: "#ef4444", text: "#f87171", icon: "studio/icons/drone-red.svg" },
    Medic: { colour: "#eab308", text: "#fde047", icon: "studio/icons/drone-yellow.svg" },
};
export const TASK_ICON = {
    1: "studio/icons/task-t1-recce.svg", 2: "studio/icons/task-t2-recon.svg", 3: "studio/icons/task-t5-search-supply.svg",
    4: "studio/icons/task-t3-minor-drop.svg", 5: "studio/icons/task-casualty.svg", 6: "studio/icons/task-t4-major-drop.svg",
};
export const SIZE_NAME = { A: "Routine", B: "Moderate", C: "Significant", D: "Critical", E: "Major incident" };
/** Quick messages, by the role that sends them (the server accepts any of them from either role). */
export const PINGS = {
    strategic: ["Send drones home when free", "Can't spare one", "Hurry please", "Thanks"],
    tactical: ["On it", "Sending drones home", "Hurry please", "Thanks"],
};
export const ROLE_NAME = { strategic: "Strategic", tactical: "Tactical" };

/** A drone type's look: label, colour, text colour and icon (the scenario's droneTypes, filled in from defaults). */
export function dtype(ctx, type) {
    const t = ctx.types[type] || {};
    const f = FALLBACK[type] || { colour: "#9ca3af", text: "#d1d5db", icon: "" };
    return { id: type, label: t.label || type, short: t.short || type.charAt(0), colour: t.colour || f.colour, text: t.text || f.text, icon: t.icon || f.icon };
}

export function droneTypeOf(id) {
    if (id.startsWith("Md")) return "Medic";
    return { F: "Fast", C: "Camera", L: "Lifter" }[id.charAt(0)] || "Fast";
}

/** "Md3" -> "Medic 3" */
export function droneName(ctx, id) {
    const type = droneTypeOf(id);
    return dtype(ctx, type).label + " " + id.replace(/^[A-Za-z]+/, "");
}

export function icon(ctx, type, size, extra) {
    return `<img src="${esc(dtype(ctx, type).icon)}" alt="${esc(type)}" style="width:${size}px;height:${size}px;flex:none" ${extra || ""}>`;
}

/** One coloured dot per drone a task needs. */
export function needDots(ctx, need, size = 9) {
    let h = "";
    for (const type of DUO_TYPES) for (let i = 0; i < (need[type] || 0); i++)
        h += `<i class="dd" style="width:${size}px;height:${size}px;background:${dtype(ctx, type).colour}" title="${esc(dtype(ctx, type).label)}"></i>`;
    return h;
}

/** Per type, the most any single unfinished task needs: the smallest team that can chain through every task. */
export function minimumTeam(m) {
    const want = { Fast: 0, Camera: 0, Lifter: 0, Medic: 0 };
    for (const t of m.tasks) if (t.status !== "completed") for (const type of DUO_TYPES) want[type] = Math.max(want[type], t.need[type] || 0);
    return want;
}

export function fmtClock(s) {
    s = Math.max(0, s);
    return Math.floor(s / 60) + ":" + String(Math.floor(s % 60)).padStart(2, "0");
}

export function ago(now, t) {
    const d = Math.max(0, Math.round(now - t));
    return d < 60 ? d + " s ago" : Math.floor(d / 60) + " min ago";
}

export function dist(a, b) { return Math.hypot(a.x - b.x, a.y - b.y); }

/** Seconds for a drone to reach a point from where it is now. */
export function eta(ctx, d, p) {
    const speed = (ctx.config.rules.speed || {})[d.type] || 10;
    return dist(d.pos, p) / speed;
}

export function taskRule(ctx, type) {
    return ctx.config.rules.tasks.find((t) => t.id === type);
}

/** What the partner did, in a short sentence, from a feed event. */
export function describe(ctx, e) {
    const n = (ids) => (ids || []).map((id) => droneName(ctx, String(id).split("@")[0])).join(", ");
    switch (e.type) {
        case "drones_dispatched": return `Sent ${n(e.droneIds)} to ${e.missionId}`;
        case "plan_deployed": return `Planned ${e.missionId}` + (e.projectedFinish != null ? `, done by ${fmtClock(e.projectedFinish)} elapsed` : (e.problems && e.problems.length ? " (incomplete)" : ""));
        case "drones_released": return `Released ${n(e.droneIds)}`;
        case "request_sent": return `Asked for ${e.count} ${dtype(ctx, e.droneType).label} for ${e.missionId}`;
        case "request_closed": return `Withdrew request ${e.requestId}`;
        case "ping": return `"${e.text}"`;
        case "task_discovered": return `${e.missionId}: a new task was found`;
        case "mission_arrived": return `New mission ${e.missionId} (${e.size})`;
        default: return e.type.replace(/_/g, " ");
    }
}

/** A tiny shared store for what the player has selected, so the list and the map stay in step. */
export function createStore() {
    const listeners = [];
    const store = {
        selected: null,       // a mission id
        pick: null,           // { requestId, missionId, type } while choosing a drone for a request
        set(patch) { Object.assign(store, patch); listeners.forEach((fn) => fn(store)); },
        on(fn) { listeners.push(fn); },
    };
    return store;
}

export function duoStore(ctx) {
    if (!ctx.duo) ctx.duo = createStore();
    return ctx.duo;
}
