// The strategic player's panels in the duo game: the hub reserve and forecast, the queue of requests and missions
// with the send-team picker, and the whole-area map.
import { registerPanel } from "../core/registry.js";
import { createWorldMap } from "../core/worldmap.js";
import { esc, patch, div } from "../core/study.js";
import { DUO_TYPES, SIZE_NAME, TASK_ICON, dtype, icon, needDots, minimumTeam, fmtClock, eta, droneName, duoStore } from "../core/duo.js";

// ── Reserve and forecast ─────────────────────────────────────────────────────────────────────────────────────────
registerPanel("duoReserve", {
    create(el, ctx) {
        el.style.flex = "none";
        const box = div("duo-reserve", el);
        return {
            update(s) {
                if (!s.missions) { patch(box, ""); return; }
                const r = s.reserve, f = s.forecast;
                let h = '<div class="duo-label">At the hub</div><div class="duo-stock">';
                for (const t of DUO_TYPES) {
                    const d = dtype(ctx, t);
                    h += `<div class="duo-stock-type" style="color:${d.text}" title="${esc(d.label)}: ${r.hub[t]} at the hub, ${r.returning[t]} flying home, ${r.out[t]} on missions">`
                        + `${icon(ctx, t, 26)}<b>${r.hub[t]}</b><span>${esc(d.label)}</span>`
                        + `<small>${r.returning[t] ? "+" + r.returning[t] + " home soon" : "&nbsp;"}</small></div>`;
                }
                h += "</div>";
                // Forecast: how busy the next two minutes look, how big, and which type missions will lack
                h += `<div class="duo-label">Next ${Math.round(f.window / 60 * 10) / 10 || 0} min <span class="st-dim">· about ${Math.round(f.expectedMissions)} missions</span>`
                    + (f.bigMissionLikely ? '<span class="duo-big-warn">Big mission likely</span>' : "") + "</div>";
                h += '<div class="duo-fbar" title="Expected mission sizes">';
                for (const k of ["A", "B", "C", "D", "E"]) {
                    const p = f.size[k] || 0;
                    if (p > 0.02) h += `<span class="duo-size-${k}" style="flex:${p}" title="${SIZE_NAME[k]} ${Math.round(p * 100)}%">${p >= 0.12 ? k : ""}</span>`;
                }
                h += '</div><div class="duo-flegend"><span>small</span><span>big</span></div>';
                h += '<div class="duo-label duo-label-sub" title="Requests from your partner will usually ask for the type a mission lacks">Types missions will lack</div><div class="duo-miss">';
                for (const t of DUO_TYPES) {
                    const p = f.missing[t] || 0;
                    h += `<div title="${Math.round(p * 100)}% of expected missions will not use ${esc(dtype(ctx, t).label)}">${icon(ctx, t, 14)}`
                        + `<span class="duo-miss-bar"><i style="width:${Math.round(p * 100)}%;background:${dtype(ctx, t).colour}"></i></span><small>${Math.round(p * 100)}%</small></div>`;
                }
                h += "</div>";
                patch(box, h);
            },
        };
    },
});

// ── Queue: requests first, then new missions to send teams to, then missions in progress ─────────────────────────
registerPanel("duoQueue", {
    create(el, ctx) {
        const store = duoStore(ctx);
        const list = div("st-scroll duo-queue", el);
        const pickers = {};   // mission id -> chosen counts while the player edits them
        let last = null;

        list.addEventListener("click", (e) => {
            const b = e.target.closest("[data-act]");
            if (!b || !last) return;
            const { act, mission, type, request, drone } = b.dataset;
            if (act === "inc" || act === "dec") {
                const m = last.missions.find((x) => x.id === mission);
                const p = pickers[mission] || (pickers[mission] = noTeam());
                p[type] = Math.max(0, Math.min(last.reserve.hub[type], p[type] + (act === "inc" ? 1 : -1)));
                draw(last);
            } else if (act === "send") {
                const m = last.missions.find((x) => x.id === mission);
                const counts = pickers[mission];
                if (!counts) return;
                ctx.send({ type: "DUO_DISPATCH", missionId: mission, counts }).then((r) => { if (r.ok) delete pickers[mission]; });
            } else if (act === "answer") {
                ctx.send({ type: "DUO_DISPATCH", missionId: mission, droneIds: drone.split(","), requestId: request });
                store.set({ pick: null });
            } else if (act === "pick") {
                store.set({ pick: store.pick && store.pick.requestId === request ? null : { requestId: request, missionId: mission, type }, selected: mission });
            } else if (act === "select") {
                store.set({ selected: store.selected === mission ? null : mission });
            }
        });
        store.on(() => last && draw(last));

        // The player chooses the whole team: the picker starts empty
        function noTeam() {
            const out = {};
            for (const t of DUO_TYPES) out[t] = 0;
            return out;
        }

        // Text that changes every tick (waiting clocks, distances) is filled in after the cards are drawn, so the cards
        // themselves are rebuilt only when something real changes and a click is never lost to a redraw
        function draw(s) {
            let h = "";
            const live = {};
            const liveSpan = (k, text) => { live[k] = text; return `<span data-live="${esc(k)}"></span>`; };
            // Requests from the tactical player
            const open = s.requests.filter((r) => r.status === "open");
            if (open.length) {
                h += `<div class="st-section-label"><i style="background:#ef4444"></i>Requests from your partner (${open.length})</div>`;
                for (const r of open) {
                    const m = s.missions.find((x) => x.id === r.missionId);
                    const d = dtype(ctx, r.type);
                    const cands = s.drones.filter((x) => x.type === r.type && x.owner === "strategic")
                        .map((x) => ({ x, eta: eta(ctx, x, m.center) })).sort((a, b) => a.eta - b.eta).slice(0, 4);
                    const picking = store.pick && store.pick.requestId === r.id;
                    h += `<div class="duo-card duo-request${picking ? " picking" : ""}${store.selected === r.missionId ? " sel" : ""}">`
                        + `<div class="duo-card-head"><span class="st-mid">${esc(r.missionId)}</span> needs <b style="color:${d.text}">${r.count - r.sent} ${esc(d.label)}</b>`
                        + `${icon(ctx, r.type, 18)}<span class="st-spacer"></span><span class="st-dim st-xs">waiting ${liveSpan("rq" + r.id, fmtClock(s.t - r.createdAt))}</span></div>`;
                    if (!cands.length) h += `<div class="st-xs st-dim">No ${esc(d.label)} drones at the hub or flying home. Wait for one, or ping "Can't spare one".</div>`;
                    else {
                        h += '<div class="duo-cands">';
                        for (const c of cands) {
                            const where = c.x.state === "hub" ? "at hub" : "flying home";
                            h += `<button class="duo-cand" data-act="answer" data-mission="${esc(r.missionId)}" data-request="${esc(r.id)}" data-drone="${esc(c.x.id)}"`
                                + ` title="Send ${esc(droneName(ctx, c.x.id))}">${icon(ctx, r.type, 14)}<b>${esc(droneName(ctx, c.x.id))}</b><span>${where} · ${liveSpan("eta" + r.id + c.x.id, Math.round(c.eta) + " s away")}</span></button>`;
                        }
                        const want = Math.min(r.count - r.sent, cands.length);
                        if (want > 1) h += `<button class="st-deploy duo-send-all" data-act="answer" data-mission="${esc(r.missionId)}" data-request="${esc(r.id)}" data-drone="${esc(cands.slice(0, want).map((c) => c.x.id).join(","))}">Send the nearest ${want}</button>`;
                        h += `</div><button class="st-link" data-act="pick" data-mission="${esc(r.missionId)}" data-request="${esc(r.id)}" data-type="${esc(r.type)}">`
                            + `${picking ? "Stop choosing on the map" : "Or choose a drone on the map"}</button>`;
                    }
                    h += "</div>";
                }
            }
            // New missions
            const waiting = s.missions.filter((m) => m.status === "waiting").sort((a, b) => a.arrivalTime - b.arrivalTime);
            h += `<div class="st-section-label${open.length ? " st-section-gap" : ""}"><i style="background:#f59e0b"></i>New missions (${waiting.length})</div>`;
            if (!waiting.length) h += '<div class="duo-empty">No missions waiting for a team.</div>';
            for (const m of waiting) {
                const min = minimumTeam(m);
                const pick = pickers[m.id] || noTeam();
                const rate = ctx.config.rules.sizeRate[m.size];
                let total = 0;
                for (const t of DUO_TYPES) total += pick[t];
                h += `<div class="duo-card duo-new${store.selected === m.id ? " sel" : ""}" data-act="select" data-mission="${esc(m.id)}">`
                    + `<div class="duo-card-head"><span class="st-mid">${esc(m.id)}</span><span class="st-cat st-cat-${m.size}">${m.size} · ${SIZE_NAME[m.size]}</span>`
                    + `<span class="st-spacer"></span><span class="st-dim st-xs" title="Waiting penalties grow faster for bigger missions">waiting ${liveSpan("m" + m.id, fmtClock(s.t - m.arrivalTime))} · penalty x${Math.round(rate * 20)}</span></div>`
                    + `<div class="duo-tasks">${m.tasks.map((t) => `<span class="duo-task" title="${esc(t.name)}: ${t.points} points, ${t.workTime} s of work"><img src="${TASK_ICON[t.type]}" alt="">${esc(t.name)}<span class="dots">${needDots(ctx, t.need)}</span></span>`).join("")}</div>`
                    + `<div class="duo-uses st-xs">Uses ${m.types.map((t) => `<b style="color:${dtype(ctx, t).text}">${esc(dtype(ctx, t).label)}</b>`).join(", ")} · no <b style="color:${dtype(ctx, m.missingType).text}">${esc(dtype(ctx, m.missingType).label)}</b> needed now</div>`
                    + '<div class="duo-picker">';
                for (const t of DUO_TYPES) {
                    const d = dtype(ctx, t);
                    h += `<span class="duo-pick${min[t] ? "" : " unused"}" style="--c:${d.colour}" title="${esc(d.label)}: ${s.reserve.hub[t]} at the hub">`
                        + `<button data-act="dec" data-mission="${esc(m.id)}" data-type="${t}">−</button>${icon(ctx, t, 16)}<b>${pick[t]}</b>`
                        + `<button data-act="inc" data-mission="${esc(m.id)}" data-type="${t}">+</button></span>`;
                }
                h += `</div><button class="st-deploy" data-act="send" data-mission="${esc(m.id)}" ${total ? "" : "disabled"}>Send ${total} drone${total === 1 ? "" : "s"}</button></div>`;
            }
            // In progress
            const active = s.missions.filter((m) => m.status === "active");
            if (active.length) {
                h += `<div class="st-section-label st-section-gap"><i style="background:#3b82f6"></i>In progress (${active.length})</div>`;
                for (const m of active) {
                    const done = m.tasks.filter((t) => t.status === "completed").length;
                    const team = s.drones.filter((d) => d.missionId === m.id);
                    const found = m.tasks.some((t) => t.discovered && t.status !== "completed");
                    h += `<div class="duo-row${store.selected === m.id ? " sel" : ""}" data-act="select" data-mission="${esc(m.id)}"><span class="st-mid">${esc(m.id)}</span>`
                        + `<span class="st-cat st-cat-${m.size}">${m.size}</span><span class="st-xs">${done}/${m.tasks.length} tasks</span>`
                        + (found ? '<span class="duo-found st-xs">new task</span>' : "")
                        + `<span class="st-spacer"></span><span class="duo-team">${team.map((d) => `<i class="dd" style="background:${dtype(ctx, d.type).colour}" title="${esc(droneName(ctx, d.id))}"></i>`).join("")}</span></div>`;
                }
            }
            patch(list, h);
            for (const sp of list.querySelectorAll("[data-live]")) if (sp.textContent !== live[sp.dataset.live]) sp.textContent = live[sp.dataset.live] ?? "";
        }
        return { update(s) { if (!s.missions) { patch(list, ""); return; } last = s; draw(s); } };
    },
});

// ── The map. options.mode: "strategic" (whole area) ──────────────────────────────────────────────────────────────
const HALO = 'paint-order="stroke" stroke="#0b1220" stroke-linejoin="round"';
function setSvg(g, html) { if (g._html !== html) { g._html = html; g.innerHTML = html; } }

// options.partner: a store of its own ({selected, pick, focus}), set by the partner's screen to show what the
// strategic partner is doing; the map is then only looked at, never clicked.
registerPanel("duoMap", {
    create(el, ctx, options = {}) {
        const partner = options.partner || null;
        const store = partner || duoStore(ctx);
        const map = createWorldMap(el, ctx, partner ? { gestures: "none" } : { zoomTop: true });
        const zones = map.layer("zones"), routes = map.layer("routes"), tasks = map.layer("tasks"), hubL = map.layer("hub"), dronesL = map.layer("drones");
        routes.style.pointerEvents = tasks.style.pointerEvents = "none";
        const hint = document.createElement("div");
        hint.className = "st-map-chrome";
        el.appendChild(hint);
        let last = null;

        if (partner) hint.style.display = "none";
        zones.addEventListener("click", (e) => {
            if (partner) return;
            const g = e.target.closest("[data-mission]");
            if (g) store.set({ selected: store.selected === g.dataset.mission ? null : g.dataset.mission });
        });
        // pointerdown, not click: the drone layer is redrawn every tick, which would swallow a click
        dronesL.addEventListener("pointerdown", (e) => {
            const g = e.target.closest("[data-drone]");
            if (partner || !g || !store.pick || !last) return;
            const d = last.drones.find((x) => x.id === g.dataset.drone);
            if (!d || d.type !== store.pick.type || d.owner !== "strategic") return;
            ctx.send({ type: "DUO_DISPATCH", missionId: store.pick.missionId, droneIds: [d.id], requestId: store.pick.requestId });
            store.set({ pick: null });
        });
        // While choosing for a request, the hub itself can be clicked to send one of its drones of that type
        hubL.addEventListener("pointerdown", () => {
            if (partner || !store.pick || !last) return;
            const d = last.drones.find((x) => x.state === "hub" && x.type === store.pick.type);
            if (!d) return;
            ctx.send({ type: "DUO_DISPATCH", missionId: store.pick.missionId, droneIds: [d.id], requestId: store.pick.requestId });
            store.set({ pick: null });
        });
        if (!partner) store.on(() => last && draw(last));

        function draw(s) {
            // The partner's screen shows the whole map small, so its labels and drones are drawn larger
            const k = partner ? 1.9 : 1;
            const hub = (ctx.config.strattac.world || {}).hub || [700, 400];
            const openReq = new Set(s.requests.filter((r) => r.status === "open").map((r) => r.missionId));
            let z = "";
            const order = { completed: 0, failed: 0, active: 1, waiting: 2 };
            for (const m of [...s.missions].sort((a, b) => order[a.status] - order[b.status])) {
                if (m.status === "completed" && s.t - m.completionTime > 20) continue;
                const { x, y } = m.center, sel = store.selected === m.id;
                const stroke = m.status === "waiting" ? "#f59e0b" : m.status === "active" ? (openReq.has(m.id) ? "#ef4444" : "#3b82f6") : "#4b5563";
                const fill = m.status === "waiting" ? "rgba(120,53,15,.35)" : m.status === "active" ? "rgba(11,18,32,.35)" : "rgba(17,24,39,.25)";
                z += `<g data-mission="${esc(m.id)}" style="cursor:pointer" opacity="${m.status === "completed" ? 0.5 : 1}">`
                    + `<circle cx="${x}" cy="${y}" r="${m.radius}" fill="${fill}" stroke="${stroke}" stroke-width="${sel ? 3.5 : 1.8}"${m.status === "waiting" ? ' stroke-dasharray="7 4"' : ""}/>`
                    + (partner && sel ? `<circle cx="${x}" cy="${y}" r="${m.radius + 12}" fill="none" stroke="#fff" stroke-width="3" class="duo-pulse"/>` : "")
                    + (openReq.has(m.id) ? `<circle cx="${x}" cy="${y}" r="${m.radius + 6}" fill="none" stroke="#ef4444" stroke-width="1.5" class="duo-pulse"/>` : "")
                    + `<text x="${x}" y="${y - m.radius - 8 * k}" text-anchor="middle" fill="#fff" font-size="${15 * k}" font-weight="700" font-family="monospace" ${HALO} stroke-width="3">${esc(m.id)} · ${m.size}</text>`;
                // The three types the mission uses, and the one it does not (hollow)
                let i = 0;
                for (const t of DUO_TYPES) {
                    const used = m.types.includes(t), cx = x - 27 * k + i * 18 * k, cy = y + m.radius + 12 * k;
                    z += `<circle cx="${cx}" cy="${cy}" r="${5.5 * k}" fill="${used ? dtype(ctx, t).colour : "none"}" stroke="${dtype(ctx, t).colour}" stroke-width="1.5" ${used ? "" : 'stroke-dasharray="2 2"'}/>`;
                    i++;
                }
                if (m.status === "waiting") z += `<text x="${x}" y="${y - m.radius + 22}" text-anchor="middle" fill="#fbbf24" font-size="${13 * k}" font-weight="700" font-family="sans-serif" ${HALO} stroke-width="3">needs a team</text>`;
                if (m.status === "completed") z += `<text x="${x}" y="${y + 5}" text-anchor="middle" fill="#86efac" font-size="${13 * k}" font-family="sans-serif" ${HALO} stroke-width="3">done</text>`;
                z += "</g>";
            }
            setSvg(zones, z);

            let w = "";
            for (const m of s.missions) {
                if (m.status === "completed" || m.status === "failed") continue;
                for (const t of m.tasks) {
                    const { x, y } = t.waypoint;
                    const c = t.status === "completed" ? "#4ade80" : t.status === "working" ? "#f59e0b" : t.discovered ? "#f87171" : "#94a3b8";
                    w += `<circle cx="${x}" cy="${y}" r="${7 * k}" fill="rgba(15,23,42,.85)" stroke="${c}" stroke-width="1.4"/><image href="${TASK_ICON[t.type]}" x="${x - 5 * k}" y="${y - 5 * k}" width="${10 * k}" height="${10 * k}" opacity="${t.status === "completed" ? 0.4 : 1}"/>`;
                }
            }
            setSvg(tasks, w);

            let r = "", d = "";
            const picking = store.pick;
            for (const x of s.drones) {
                if (x.state === "hub") continue;
                const t = dtype(ctx, x.type);
                if (x.state === "flying" && x.to) r += `<line x1="${x.pos.x}" y1="${x.pos.y}" x2="${x.to.x}" y2="${x.to.y}" stroke="${t.colour}" stroke-width="1.2" opacity="${x.purpose === "to_hub" ? 0.2 : 0.4}" stroke-dasharray="${x.purpose === "to_hub" ? "3 4" : ""}"/>`;
                const can = picking && x.type === picking.type && x.owner === "strategic";
                const home = x.purpose === "to_hub";
                d += `<g data-drone="${esc(x.id)}" style="cursor:${can ? "pointer" : "default"}" opacity="${home && !can ? 0.55 : 1}">`
                    + (can ? `<circle cx="${x.pos.x}" cy="${x.pos.y}" r="${13 * k}" fill="none" stroke="#fff" stroke-width="2" class="duo-pulse"/>` : "")
                    + `<circle cx="${x.pos.x}" cy="${x.pos.y}" r="${8 * k}" fill="${t.colour}" fill-opacity="0.22" stroke="${t.colour}" stroke-width="1"/>`
                    + `<image href="${esc(t.icon)}" x="${x.pos.x - 6 * k}" y="${x.pos.y - 6 * k}" width="${12 * k}" height="${12 * k}"/></g>`;
            }
            setSvg(routes, r);
            dronesL.innerHTML = d;

            const counts = DUO_TYPES.map((t) => `<tspan fill="${dtype(ctx, t).text}">${dtype(ctx, t).short}${s.reserve.hub[t]}</tspan>`).join(" ");
            const hubPick = picking && s.reserve.hub[picking.type] > 0;
            hubL.style.cursor = hubPick ? "pointer" : "default";
            setSvg(hubL, (hubPick ? `<circle cx="${hub[0]}" cy="${hub[1]}" r="${22 * k}" fill="none" stroke="#fff" stroke-width="2" class="duo-pulse"/>` : "")
                + `<circle cx="${hub[0]}" cy="${hub[1]}" r="${14 * k}" fill="#1e3a8a" stroke="#60a5fa" stroke-width="2"/>`
                + `<text x="${hub[0]}" y="${hub[1] + 5 * k}" text-anchor="middle" fill="#bfdbfe" font-size="${11 * k}" font-weight="700" font-family="monospace">HUB</text>`
                + `<text x="${hub[0]}" y="${hub[1] + 32 * k}" text-anchor="middle" font-size="${12 * k}" font-weight="700" font-family="monospace" ${HALO} stroke-width="3">${counts}</text>`);
            if (!partner) patch(hint, `<span>${picking ? `Click a highlighted ${esc(dtype(ctx, picking.type).label)} drone${hubPick ? " or the hub" : ""} to send it to ${esc(picking.missionId)}` : "Click a mission to find it in the list · scroll or drag to move the map"}</span>`);
        }
        return { update(s) { if (!s.missions) return; last = s; draw(s); }, destroy() { map.destroy(); } };
    },
});
