// The tactical player's panels in the duo game: the list of missions with teams, the planner where each drone gets
// an ordered chain of tasks (with a projected timeline), and a map zoomed on the chosen mission.
// Plans are drafts in the browser until the player deploys them; the server previews each draft (DUO_PREVIEW).
import { registerPanel } from "../core/registry.js";
import { createWorldMap } from "../core/worldmap.js";
import { esc, patch, div } from "../core/study.js";
import { DUO_TYPES, SIZE_NAME, TASK_ICON, dtype, icon, needDots, fmtClock, droneName, duoStore } from "../core/duo.js";

// ── Shared plan logic ────────────────────────────────────────────────────────────────────────────────────────────

/** The tactical player's drones on a mission. */
function teamOf(s, missionId) {
    return s.drones.filter((d) => d.missionId === missionId && d.owner === "tactical");
}

/** Each drone's remaining planned tasks as the server has them, without a working drone's current task. */
function liveChains(s, m) {
    const pending = new Set(m.tasks.filter((t) => t.status === "pending").map((t) => t.id));
    const out = {};
    // A working drone's current task is not in the draft (the server keeps it at the head); a drone still flying to
    // or waiting at its next task keeps that task in the draft, so a later deploy does not take it away
    for (const d of teamOf(s, m.id)) out[d.id] = (d.chain || []).filter((id) => pending.has(id) && !(d.state === "working" && id === d.taskId));
    return out;
}

/** The draft for a mission, kept in step with the team and tasks (drones that left and finished tasks drop out). */
function draftOf(store, s, m) {
    const live = liveChains(s, m);
    const saved = store.drafts[m.id];
    if (!saved) return { chains: live, dirty: false };
    const pending = new Set(m.tasks.filter((t) => t.status === "pending").map((t) => t.id));
    const chains = {};
    for (const id of Object.keys(live)) chains[id] = (saved[id] || []).filter((t) => pending.has(t));
    return { chains, dirty: JSON.stringify(chains) !== JSON.stringify(live) };
}

/** How many drones of each type a task would have under a draft (working drones count for their current task). */
function staffing(s, m, chains, task) {
    const have = { Fast: 0, Camera: 0, Lifter: 0, Medic: 0 };
    for (const d of teamOf(s, m.id)) if ((chains[d.id] || []).includes(task.id) || (d.state === "working" && d.taskId === task.id)) have[d.type]++;
    return have;
}

function teamCounts(s, m) {
    const c = { Fast: 0, Camera: 0, Lifter: 0, Medic: 0 };
    for (const d of teamOf(s, m.id)) c[d.type]++;
    return c;
}

function openRequests(s, missionId) {
    return s.requests.filter((r) => r.missionId === missionId && r.status === "open");
}

/** Adds the task to the selected drone's chain, or takes it off. Returns a message when that is not possible. */
function toggleTask(store, s, m, taskId) {
    const task = m.tasks.find((t) => t.id === taskId);
    const d = s.drones.find((x) => x.id === store.drone && x.missionId === m.id);
    if (!task || task.status !== "pending") return "That task has already started.";
    if (!d) return "Choose a drone first, then the tasks it should do in order.";
    if (!(task.need[d.type] > 0)) return `${task.name} does not use ${d.type} drones.`;
    const { chains } = draftOf(store, s, m);
    const next = {};
    for (const k of Object.keys(chains)) next[k] = [...chains[k]];
    const c = next[d.id] || (next[d.id] = []);
    if (c.includes(taskId)) c.splice(c.indexOf(taskId), 1);
    else {
        if (staffing(s, m, next, task)[d.type] >= task.need[d.type]) return `${task.name} already has the ${task.need[d.type]} ${d.type} it needs.`;
        c.push(taskId);
    }
    store.drafts[m.id] = next;
    store.set({ note: "" });
    return "";
}

function selectedMission(store, s) {
    return s.missions.find((m) => m.id === store.selected && m.status === "active") || null;
}

// ── Missions list ────────────────────────────────────────────────────────────────────────────────────────────────
registerPanel("duoMissions", {
    create(el, ctx) {
        const store = duoStore(ctx);
        if (!store.drafts) store.drafts = {};
        const list = div("st-scroll duo-queue", el);
        let last = null;
        list.addEventListener("pointerdown", (e) => {
            const b = e.target.closest("[data-mission]");
            if (b) store.set({ selected: b.dataset.mission, drone: null, note: "" });
        });
        store.on(() => last && draw(last));

        function flags(s, m) {
            const out = [];
            const team = teamOf(s, m.id);
            const arrived = team.some((d) => d.state !== "flying");
            if (m.tasks.some((t) => t.discovered && t.status === "pending")) out.push('<span class="duo-found st-xs">new task</span>');
            if (openRequests(s, m.id).length) out.push('<span class="duo-flag-req st-xs">waiting for drones</span>');
            if (draftOf(store, s, m).dirty) out.push('<span class="duo-flag-draft st-xs">not deployed</span>');
            else if ((m.planProblems || []).length) out.push(`<span class="duo-flag-gap st-xs">${arrived ? "tasks not covered" : "needs a plan"}</span>`);
            return out.join("");
        }

        function draw(s) {
            const active = s.missions.filter((m) => m.status === "active");
            // Choose a mission for the player when none is chosen: the first one that needs attention
            if (!selectedMission(store, s) && active.length) {
                const first = active.find((m) => (m.planProblems || []).length) || active[0];
                store.selected = first.id;
                store.drone = null;
            }
            let h = `<div class="st-section-label"><i style="background:#3b82f6"></i>Your missions (${active.length})</div>`;
            if (!active.length) h += '<div class="duo-empty">No teams yet. Your partner sends a team to each new mission.</div>';
            for (const m of active) {
                const done = m.tasks.filter((t) => t.status === "completed").length;
                const team = teamOf(s, m.id);
                h += `<div class="duo-card duo-mission${store.selected === m.id ? " sel" : ""}" data-mission="${esc(m.id)}">`
                    + `<div class="duo-card-head"><span class="st-mid">${esc(m.id)}</span><span class="st-cat st-cat-${m.size}">${m.size} · ${SIZE_NAME[m.size]}</span>`
                    + `<span class="st-spacer"></span><span class="st-xs st-dim">${done}/${m.tasks.length} tasks</span></div>`
                    + `<div class="duo-mission-row"><span class="duo-team">${team.map((d) => `<i class="dd" style="background:${dtype(ctx, d.type).colour}" title="${esc(droneName(ctx, d.id))}"></i>`).join("") || '<span class="st-dim st-xs">no drones</span>'}</span>`
                    + `<span class="st-spacer"></span>${m.projectedFinish != null ? `<span class="st-xs st-dim">done in ${fmtClock(m.projectedFinish - s.t)}</span>` : ""}</div>`
                    + `<div class="duo-flags">${flags(s, m)}</div></div>`;
            }
            const waiting = s.missions.filter((m) => m.status === "waiting");
            if (waiting.length) {
                h += `<div class="st-section-label st-section-gap"><i style="background:#f59e0b"></i>Waiting for a team (${waiting.length})</div>`;
                for (const m of waiting) h += `<div class="duo-row duo-row-quiet"><span class="st-mid">${esc(m.id)}</span><span class="st-cat st-cat-${m.size}">${m.size}</span>`
                    + `<span class="st-xs st-dim">${m.tasks.length} tasks</span><span class="st-spacer"></span><span class="st-xs st-dim">for ${fmtClock(s.t - m.arrivalTime)}</span></div>`;
            }
            patch(list, h);
        }
        return { update(s) { if (!s.missions) { patch(list, ""); return; } last = s; draw(s); } };
    },
});

// ── Planner: tasks, drones with their chains, the projected timeline, requests and deploy ───────────────────────
registerPanel("duoPlanner", {
    create(el, ctx) {
        const store = duoStore(ctx);
        if (!store.drafts) store.drafts = {};
        const box = div("st-scroll duo-planner", el);
        let last = null, preview = null, previewKey = "", previewAt = -1e9, busy = false;

        // pointerdown, not click: the planner shows live times and is redrawn every tick, which would swallow a click
        box.addEventListener("pointerdown", async (e) => {
            if (e.button !== 0) return;
            const b = e.target.closest("[data-act]");
            if (!b || !last) return;
            const m = selectedMission(store, last);
            if (!m) return;
            const { act, drone, task, type, count, request } = b.dataset;
            if (act === "drone") store.set({ drone: store.drone === drone ? null : drone, note: "" });
            else if (act === "task") { const msg = toggleTask(store, last, m, task); if (msg) store.set({ note: msg }); }
            else if (act === "unchain") {
                const { chains } = draftOf(store, last, m);
                const next = {};
                for (const k of Object.keys(chains)) next[k] = chains[k].filter((t) => !(k === drone && t === task));
                store.drafts[m.id] = next;
                store.set({ note: "" });
            } else if (act === "earlier") {
                const { chains } = draftOf(store, last, m);
                const next = {};
                for (const k of Object.keys(chains)) next[k] = [...chains[k]];
                const c = next[drone], i = c.indexOf(task);
                if (i > 0) { [c[i - 1], c[i]] = [c[i], c[i - 1]]; store.drafts[m.id] = next; store.set({ note: "" }); }
            } else if (act === "reset") { delete store.drafts[m.id]; store.set({ note: "" }); }
            else if (act === "clear") {
                const next = {};
                for (const d of teamOf(last, m.id)) next[d.id] = [];
                store.drafts[m.id] = next;
                store.set({ note: "" });
            } else if (act === "deploy" && !busy) {
                busy = true;
                const r = await ctx.send({ type: "DUO_PLAN", missionId: m.id, chains: draftOf(store, last, m).chains });
                busy = false;
                if (r.ok) { delete store.drafts[m.id]; store.set({ note: "" }); }
                else store.set({ note: r.error || "The plan was refused." });
            } else if (act === "release") {
                const r = await ctx.send({ type: "DUO_RELEASE", droneIds: [drone] });
                if (!r.ok) store.set({ note: r.error }); else store.set({ drone: null, note: "" });
            } else if (act === "ask") {
                const r = await ctx.send({ type: "DUO_REQUEST", missionId: m.id, droneType: type, count: Number(count), taskId: task || undefined });
                if (!r.ok) store.set({ note: r.error });
            } else if (act === "cancel") ctx.send({ type: "DUO_CANCEL_REQUEST", requestId: request });
        });
        store.on(() => last && draw(last));

        // The server projects the draft: when each task would start and end, and what cannot happen
        async function refreshPreview(s, m, chains) {
            const key = m.id + JSON.stringify(chains) + teamOf(s, m.id).map((d) => d.id + d.state).join();
            if (key === previewKey && s.t - previewAt < 2) return;
            previewKey = key; previewAt = s.t;
            const r = await ctx.send({ type: "DUO_PREVIEW", missionId: m.id, chains });
            if (r.ok && previewKey === key) { preview = { key, missionId: m.id, ...r.projection }; if (last) draw(last); }
        }

        function draw(s) {
            const m = selectedMission(store, s);
            if (!m) { patch(box, '<div class="duo-empty duo-planner-empty">Choose a mission on the left to plan its drones.</div>'); return; }
            const { chains, dirty } = draftOf(store, s, m);
            refreshPreview(s, m, chains);
            const pr = preview && preview.missionId === m.id ? preview : null;
            const team = teamOf(s, m.id);
            const counts = teamCounts(s, m);
            const reqs = openRequests(s, m.id);
            const sel = team.find((d) => d.id === store.drone) || null;
            const rules = ctx.config.rules;
            let h = "";

            // Heading and deploy
            const finish = pr ? pr.finish : m.projectedFinish;
            h += `<div class="duo-plan-head"><span class="st-mid duo-big-id">${esc(m.id)}</span><span class="st-cat st-cat-${m.size}">${m.size} · ${SIZE_NAME[m.size]}</span>`
                + `<span class="duo-plan-finish">${finish != null ? `All done in <b>${fmtClock(finish - s.t)}</b>` : '<b class="warn">Some tasks cannot be done with this plan</b>'}</span>`
                + `<span class="st-spacer"></span>`
                + `<button class="st-btn st-btn-sm" data-act="clear">Clear</button>`
                + (dirty ? '<button class="st-btn st-btn-sm" data-act="reset">Undo changes</button>' : "")
                + `<button class="st-deploy duo-deploy${dirty ? " duo-dirty" : ""}" data-act="deploy" ${dirty ? "" : "disabled"}>${dirty ? "Deploy plan" : "Plan deployed"}</button></div>`;
            h += `<div class="duo-note">${esc(store.note || (sel ? `Click tasks in the order ${droneName(ctx, sel.id)} should do them.` : "Click a drone, then the tasks it should do in order. Drones on the same task start together."))}</div>`;

            // Drones and their chains, with the projected timeline
            const horizon = Math.max(60, ...Object.values((pr && pr.drones) || {}).flat().map((x) => x.end - s.t));
            h += `<div class="duo-label">Drones <span class="st-dim">· timeline to ${fmtClock(horizon)}</span></div><div class="duo-dlist">`;
            for (const d of team) {
                const t = dtype(ctx, d.type);
                const chain = chains[d.id] || [];
                const head = d.state === "working" && d.taskId ? m.tasks.find((x) => x.id === d.taskId) : null;
                const state = d.state === "flying" ? (d.purpose === "to_mission" ? "flying in" : "moving") : d.state === "working" ? "working" : d.state === "waiting" ? "waiting for team" : "idle";
                let chips = head ? `<span class="duo-chip-t locked" title="Working on it now">${esc(head.name)}</span>` : "";
                chain.forEach((id, i) => {
                    const task = m.tasks.find((x) => x.id === id);
                    chips += `<span class="duo-chip-t">${i > 0 || head ? `<button data-act="earlier" data-drone="${esc(d.id)}" data-task="${esc(id)}" title="Do this one earlier">‹</button>` : ""}`
                        + `${esc(task ? task.name : id)}<button data-act="unchain" data-drone="${esc(d.id)}" data-task="${esc(id)}" title="Take it off this drone">×</button></span>`;
                });
                if (!chips) chips = '<span class="st-xs st-dim">nothing planned</span>';
                let bar = "";
                for (const sl of (pr && pr.drones[d.id]) || []) {
                    const x = (v) => Math.max(0, Math.min(100, (v - s.t) / horizon * 100));
                    bar += `<i class="tl-wait" style="left:${x(sl.arrive)}%;width:${x(sl.start) - x(sl.arrive)}%"></i>`
                        + `<i class="tl-work" style="left:${x(sl.start)}%;width:${Math.max(0.5, x(sl.end) - x(sl.start))}%;--c:${t.colour}" title="${esc((m.tasks.find((k) => k.id === sl.taskId) || {}).name || "")}"></i>`;
                }
                h += `<div class="duo-drow${store.drone === d.id ? " sel" : ""}" data-act="drone" data-drone="${esc(d.id)}" style="--c:${t.colour}">`
                    + `<span class="duo-dname">${icon(ctx, d.type, 18)}<b>${esc(droneName(ctx, d.id))}</b><small>${state}</small></span>`
                    + `<span class="duo-chain">${chips}</span>`
                    + (d.state !== "working" && !m.tasks.some((k) => k.status === "pending" && k.need[d.type] > 0)
                        ? `<button class="duo-ask duo-release-now" data-act="release" data-drone="${esc(d.id)}" title="No task left here uses this drone: send it back to the hub for your partner">Not needed: release</button>`
                        : d.state !== "working" ? `<button class="st-link duo-release" data-act="release" data-drone="${esc(d.id)}" title="Send it back to the hub for your partner to use">Release</button>` : "<span></span>")
                    + `<span class="duo-tl">${bar}</span></div>`;
            }
            h += "</div>";

            // Tasks
            h += '<div class="duo-label">Tasks</div><div class="duo-tlist">';
            const order = { working: 0, pending: 1, completed: 2, failed: 3 };
            const tasks = [...m.tasks].sort((a, b) => order[a.status] - order[b.status] || (b.discovered - a.discovered));
            for (const t of tasks) {
                const have = staffing(s, m, chains, t);
                const usable = sel && t.status === "pending" && t.need[sel.type] > 0;
                const inSel = sel && (chains[sel.id] || []).includes(t.id);
                const slot = pr && pr.tasks[t.id];
                let staff = "";
                for (const type of DUO_TYPES) for (let i = 0; i < (t.need[type] || 0); i++)
                    staff += `<i class="dd${i < have[type] || t.status !== "pending" ? "" : " hollow"}" style="--c:${dtype(ctx, type).colour}" title="${esc(dtype(ctx, type).label)}"></i>`;
                let gap = "";
                if (t.status === "pending") for (const type of DUO_TYPES) {
                    const lack = (t.need[type] || 0) - counts[type];
                    if (lack <= 0) continue;
                    const asked = reqs.filter((r) => r.type === type).reduce((n, r) => n + r.count - r.sent, 0);
                    gap += lack > asked
                        ? `<button class="duo-ask" data-act="ask" data-type="${type}" data-count="${lack - asked}" data-task="${esc(t.id)}">Ask for ${lack - asked} ${esc(dtype(ctx, type).label)}</button>`
                        : `<span class="duo-asked st-xs">${esc(dtype(ctx, type).label)} asked for</span>`;
                }
                const bonus = t.discovered && t.status !== "completed" && t.discoveredAt != null ? t.discoveredAt + rules.discoveredBonusWindow - s.t : null;
                h += `<div class="duo-trow s-${t.status}${t.discovered ? " found" : ""}${usable ? " usable" : ""}${inSel ? " insel" : ""}" ${t.status === "pending" ? `data-act="task" data-task="${esc(t.id)}"` : ""}>`
                    + `<img src="${TASK_ICON[t.type]}" alt=""><span class="duo-tname">${esc(t.name)}${t.discovered ? ' <span class="duo-found st-xs">new</span>' : ""}</span>`
                    + `<span class="duo-staff">${staff}</span>`
                    + `<span class="st-xs st-dim duo-tmeta">${t.points} pts · ${t.workTime} s</span>`
                    + `<span class="st-xs duo-twhen">${t.status === "completed" ? '<span class="duo-ok">done</span>' : t.status === "working" ? '<span class="duo-work">working</span>'
                        : slot ? `starts in ${fmtClock(slot[0] - s.t)}` : '<span class="warn">not covered</span>'}</span>`
                    + (bonus != null && bonus > 0 ? `<span class="st-xs duo-bonus" title="Finish it in time for a bonus of ${rules.discoveredBonus}">bonus ${fmtClock(bonus)}</span>` : "")
                    + (gap ? `<span class="duo-gap">${gap}</span>` : "")
                    + "</div>";
            }
            h += "</div>";


            // Requests for this mission
            if (reqs.length) {
                h += '<div class="duo-label">Asked of your partner</div>';
                for (const r of reqs) h += `<div class="duo-row duo-row-quiet">${icon(ctx, r.type, 16)}<span>${r.count} ${esc(dtype(ctx, r.type).label)}</span>`
                    + `<span class="st-xs st-dim">${r.sent} sent · waiting ${fmtClock(s.t - r.createdAt)}</span><span class="st-spacer"></span>`
                    + `<button class="st-link" data-act="cancel" data-request="${esc(r.id)}">Withdraw</button></div>`;
            }
            patch(box, h);
        }
        return { update(s) { if (!s.missions) { patch(box, ""); return; } last = s; draw(s); } };
    },
});

// ── Map zoomed on the chosen mission ─────────────────────────────────────────────────────────────────────────────
const HALO = 'paint-order="stroke" stroke="#0b1220" stroke-linejoin="round"';
function setSvg(g, html) { if (g._html !== html) { g._html = html; g.innerHTML = html; } }

// options.partner: a store of its own ({selected, drone, drafts}), set by the partner's screen to show the tactical
// partner's plan taking shape; the map is then only looked at, never dragged.
registerPanel("duoMissionMap", {
    create(el, ctx, options = {}) {
        const partner = options.partner || null;
        const store = partner || duoStore(ctx);
        if (!store.drafts) store.drafts = {};
        const map = createWorldMap(el, ctx, { gestures: "none" })   // no panning: dragging is for drones;
        const zones = map.layer("zones"), routes = map.layer("routes"), tasksL = map.layer("tasks"), dragL = map.layer("drag"), dronesL = map.layer("drones");
        zones.style.pointerEvents = routes.style.pointerEvents = dragL.style.pointerEvents = "none";
        let drag = null;   // { droneId, x, y, startX, startY, moved, target }
        const hint = document.createElement("div");
        hint.className = "st-map-chrome";
        el.appendChild(hint);
        let last = null, fitted = null;

        // pointerdown, not click: these layers are redrawn every tick, which would swallow a click
        if (partner) hint.style.display = "none";
        // The team's drones, pinned down the side of the map: drag one from here onto a task, wherever the drone is
        const dock = partner ? null : div("duo-dock", el);
        const dockList = dock ? div("duo-dock-list", dock) : null;
        const home = dock ? div("duo-home", dock) : null;
        if (home) home.innerHTML = '<b>⌂ Return to hub</b><small>Drop a drone here to send it home for your partner</small>';
        let side = "left";
        if (dock) dock.addEventListener("pointerdown", (e) => {
            const c = e.target.closest("[data-drone]");
            if (!c || e.button !== 0) return;
            c.setPointerCapture(e.pointerId);
            const b = c.getBoundingClientRect();
            drag = { droneId: c.dataset.drone, x: 0, y: 0, startX: e.clientX, startY: e.clientY, moved: false, target: null,
                from: map.clientToWorld(side === "right" ? b.left : b.right, b.top + b.height / 2) };
            e.preventDefault();
        });
        tasksL.addEventListener("pointerdown", (e) => {
            if (partner) return;
            const g = e.target.closest("[data-task]");
            const m = last && selectedMission(store, last);
            if (!g || !m) return;
            const msg = toggleTask(store, last, m, g.dataset.task);
            if (msg) store.set({ note: msg });
        });
        // Drag a drone onto a task to add that task to its chain; a click without dragging selects the drone instead
        dronesL.addEventListener("pointerdown", (e) => {
            const g = e.target.closest("[data-drone]");
            if (!g || partner) return;
            map.svg.setPointerCapture(e.pointerId);
            const p = map.clientToWorld(e.clientX, e.clientY);
            drag = { droneId: g.dataset.drone, x: p.x, y: p.y, startX: e.clientX, startY: e.clientY, moved: false, target: null };
            e.preventDefault();
        });
        window.addEventListener("pointermove", (e) => {
            if (!drag || !last) return;
            if (Math.hypot(e.clientX - drag.startX, e.clientY - drag.startY) > 5) drag.moved = true;
            const p = map.clientToWorld(e.clientX, e.clientY);
            drag.x = p.x; drag.y = p.y;
            const atHome = drag.moved && overHome(e);
            if (home) { home.classList.toggle("armed", drag.moved); home.classList.toggle("over", atHome); }
            drag.target = drag.moved && !atHome ? nearestUsable(last, drag.droneId, p) : null;
            drawDrag(last);
        });
        const overHome = (e) => { if (!home) return false; const b = home.getBoundingClientRect(); return e.clientX >= b.left && e.clientX <= b.right && e.clientY >= b.top && e.clientY <= b.bottom; };
        window.addEventListener("pointerup", async (e) => {
            if (!drag) return;
            const d = drag;
            drag = null;
            setSvg(dragL, "");
            if (home) home.classList.remove("over", "armed");
            if (!d.moved) { store.set({ drone: store.drone === d.droneId ? null : d.droneId, note: "" }); return; }
            if (overHome(e)) {
                const r = await ctx.send({ type: "DUO_RELEASE", droneIds: [d.droneId] });
                store.set({ drone: null, note: r.ok ? "" : (r.error || "Could not send it home") + (/busy/.test(r.error || "") ? ": send it home when its task is done." : "") });
                return;
            }
            const m = last && selectedMission(store, last);
            if (!m || !d.target) return;
            const { chains } = draftOf(store, last, m);
            if ((chains[d.droneId] || []).includes(d.target)) { store.set({ drone: d.droneId }); return; }
            store.drone = d.droneId;
            const msg = toggleTask(store, last, m, d.target);
            store.set({ drone: d.droneId, note: msg });
        });
        /** The pending task nearest the pointer that this drone's type can do, within snapping distance. */
        function nearestUsable(s, droneId, p) {
            const m = selectedMission(store, s);
            const dr = s.drones.find((x) => x.id === droneId);
            if (!m || !dr) return null;
            let best = null, bd = m.radius * 0.35;
            for (const t of m.tasks) {
                if (t.status !== "pending" || !(t.need[dr.type] > 0)) continue;
                const dd = Math.hypot(t.waypoint.x - p.x, t.waypoint.y - p.y);
                if (dd < bd) { bd = dd; best = t.id; }
            }
            return best;
        }
        function drawDrag(s) {
            const m = selectedMission(store, s);
            const dr = m && s.drones.find((x) => x.id === drag.droneId);
            if (!dr || !drag.moved) { setSvg(dragL, ""); return; }
            const t = drag.target && m.tasks.find((x) => x.id === drag.target);
            const to = t ? t.waypoint : { x: drag.x, y: drag.y };
            const u = (2 * m.radius * 1.35) / Math.max(150, Math.min(el.clientWidth, el.clientHeight) - 40);
            const col = dtype(ctx, dr.type).colour;
            const from = drag.from || dr.pos;
            setSvg(dragL, `<line x1="${from.x}" y1="${from.y}" x2="${to.x}" y2="${to.y}" stroke="${col}" stroke-width="${2 * u}" stroke-dasharray="${5 * u} ${3 * u}"/>`
                + (t ? `<circle cx="${to.x}" cy="${to.y}" r="${20 * u}" fill="none" stroke="#fff" stroke-width="${2.5 * u}"/>` : "")
                + `<image href="${esc(dtype(ctx, dr.type).icon)}" x="${drag.x - 9 * u}" y="${drag.y - 9 * u}" width="${18 * u}" height="${18 * u}" opacity="0.8"/>`);
        }
        if (!partner) store.on(() => last && draw(last));

        function draw(s) {
            const m = selectedMission(store, s);
            const hub = (ctx.config.strattac.world || {}).hub || [700, 400];
            if (!m) { setSvg(zones, ""); setSvg(tasksL, ""); setSvg(routes, ""); dronesL.innerHTML = ""; patch(hint, ""); if (dock) patch(dockList, ""); return; }
            if (fitted !== m.id) {
                fitted = m.id;
                const r = m.radius * 1.35;
                // The drone dock goes on the side the hub is on (where the drones come from), with room left for it
                side = hub[0] >= m.center.x ? "right" : "left";
                if (dock) dock.className = "duo-dock duo-dock-" + side;
                const extra = dock ? 190 * (2 * r) / Math.max(150, el.clientHeight - 40) : 0;
                map.fit({ x: m.center.x - r - (side === "left" ? extra : 0), y: m.center.y - r, w: 2 * r + extra, h: 2 * r }, 20);
            }
            const { chains } = draftOf(store, s, m);
            const sel = s.drones.find((d) => d.id === store.drone && d.missionId === m.id) || null;
            // The map is zoomed on the mission, so sizes are given in screen pixels times u (world units per pixel)
            const u = (2 * m.radius * 1.35) / Math.max(150, Math.min(el.clientWidth, el.clientHeight) - 40);
            const n = (px) => +(px * u).toFixed(2);
            setSvg(zones, `<circle cx="${m.center.x}" cy="${m.center.y}" r="${m.radius}" fill="rgba(11,18,32,.35)" stroke="#3b82f6" stroke-width="${n(1.5)}"/>`
                + `<circle cx="${hub[0]}" cy="${hub[1]}" r="${n(10)}" fill="#1e3a8a" stroke="#60a5fa" stroke-width="${n(2)}"/>`);

            const byId = Object.fromEntries(m.tasks.map((t) => [t.id, t]));
            let r = "";
            for (const d of teamOf(s, m.id)) {
                const pts = [d.pos];
                if (d.state === "working" && d.taskId) pts.push(byId[d.taskId].waypoint);
                for (const id of chains[d.id] || []) if (byId[id]) pts.push(byId[id].waypoint);
                if (pts.length > 1) r += `<polyline points="${pts.map((p) => p.x + "," + p.y).join(" ")}" fill="none" stroke="${dtype(ctx, d.type).colour}" stroke-width="${n(d.id === store.drone ? 2.6 : 1.4)}" opacity="${!sel || d.id === store.drone ? 0.85 : 0.3}" stroke-dasharray="${d.id === store.drone ? "" : n(4) + " " + n(3)}"/>`;
            }
            setSvg(routes, r);

            // Under each task, as in the study: drones planned of each type it needs, "1/1F 0/1C" (green once covered)
            function staffLabel(t, x, y) {
                const ty = n(30);
                if (t.status === "completed") return `<text x="${x}" y="${y + ty}" text-anchor="middle" fill="#4ade80" font-size="${n(12)}" font-family="monospace" ${HALO} stroke-width="${n(3)}">✓</text>`;
                const have = staffing(s, m, chains, t);
                const met = DUO_TYPES.every((k) => have[k] >= (t.need[k] || 0));
                const spans = DUO_TYPES.filter((k) => t.need[k] > 0).map((k, i) => {
                    const col = met ? "#4ade80" : have[k] >= t.need[k] ? "#9ca3af" : dtype(ctx, k).text;
                    return `<tspan fill="${col}">${i ? " " : ""}${have[k]}/${t.need[k]}${esc(dtype(ctx, k).short)}</tspan>`;
                }).join("");
                return `<text x="${x}" y="${y + ty}" text-anchor="middle" font-size="${n(11.5)}" font-weight="700" font-family="monospace" ${HALO} stroke-width="${n(3)}">${spans}</text>`;
            }
            let w = "";
            for (const t of m.tasks) {
                const { x, y } = t.waypoint;
                const usable = sel && t.status === "pending" && t.need[sel.type] > 0;
                const c = t.status === "completed" ? "#4ade80" : t.status === "working" ? "#f59e0b" : t.discovered ? "#f87171" : "#94a3b8";
                const order = sel ? (chains[sel.id] || []).indexOf(t.id) : -1;
                w += `<g data-task="${esc(t.id)}" style="cursor:${t.status === "pending" ? "pointer" : "default"}" opacity="${sel && !usable && t.status === "pending" ? 0.45 : 1}">`
                    + (usable ? `<circle cx="${x}" cy="${y}" r="${n(19)}" fill="none" stroke="#fff" stroke-width="${n(1.5)}" stroke-dasharray="${n(3)} ${n(3)}"/>` : "")
                    + `<circle cx="${x}" cy="${y}" r="${n(14)}" fill="rgba(15,23,42,.9)" stroke="${c}" stroke-width="${n(2)}"/>`
                    + `<image href="${TASK_ICON[t.type]}" x="${x - n(9)}" y="${y - n(9)}" width="${n(18)}" height="${n(18)}" opacity="${t.status === "completed" ? 0.4 : 1}"/>`
                    + `<text x="${x}" y="${y - n(20)}" text-anchor="middle" fill="#e5e7eb" font-size="${n(12)}" font-family="sans-serif" ${HALO} stroke-width="${n(3)}">${esc(t.name)}</text>`
                    + staffLabel(t, x, y)
                    + (order >= 0 ? `<circle cx="${x + n(14)}" cy="${y + n(12)}" r="${n(8)}" fill="#fff"/><text x="${x + n(14)}" y="${y + n(16)}" text-anchor="middle" font-size="${n(11)}" font-weight="700" fill="#111827">${order + 1}</text>` : "")
                    + "</g>";
            }
            setSvg(tasksL, w);

            let d = "";
            for (const x of teamOf(s, m.id)) {
                const t = dtype(ctx, x.type), on = x.id === store.drone;
                d += `<g data-drone="${esc(x.id)}" style="cursor:${partner ? "default" : "grab"}">`
                    + (on ? `<circle cx="${x.pos.x}" cy="${x.pos.y}" r="${n(17)}" fill="none" stroke="#fff" stroke-width="${n(2)}"/>` : "")
                    + `<circle cx="${x.pos.x}" cy="${x.pos.y}" r="${n(13)}" fill="${t.colour}" fill-opacity="0.25" stroke="${t.colour}" stroke-width="${n(1.2)}"/>`
                    + `<image href="${esc(t.icon)}" x="${x.pos.x - n(10)}" y="${x.pos.y - n(10)}" width="${n(20)}" height="${n(20)}"/></g>`;
            }
            dronesL.innerHTML = d;
            if (dock) patch(dockList, teamOf(s, m.id).map((x) => {
                const t = dtype(ctx, x.type), n2 = (chains[x.id] || []).length + (x.state === "working" ? 1 : 0);
                const state = x.state === "flying" ? (x.purpose === "to_mission" ? "flying in" : "moving") : x.state === "working" ? "working" : x.state === "waiting" ? "waiting" : "idle";
                return `<div class="duo-dock-d${x.id === store.drone ? " sel" : ""}" data-drone="${esc(x.id)}" style="--c:${t.colour}" title="Drag onto a task">${icon(ctx, x.type, 22)}`
                    + `<span><b>${esc(droneName(ctx, x.id))}</b><small>${state}${n2 ? ` · ${n2} task${n2 === 1 ? "" : "s"}` : ""}</small></span></div>`;
            }).join(""));
            if (!partner) patch(hint, `<span>${sel ? `${esc(droneName(ctx, sel.id))}: drag it onto its next task, or click its tasks in order (numbers show its chain)` : `Drag a drone (on the map or from the ${side}) onto a task to add it to its chain, or onto Return to hub to send it home`}</span>`);
        }
        return { update(s) { if (!s.missions) return; last = s; draw(s); }, destroy() { map.destroy(); } };
    },
});
