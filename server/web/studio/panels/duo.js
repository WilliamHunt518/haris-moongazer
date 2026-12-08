// Panels shared by both roles of the duo game (Relay Rescue): header with pings, the partner strip, and the overlay
// that runs the game's flow (choose a game, start, end). See docs/studio.md, "Duo mode".
import { registerPanel } from "../core/registry.js";
import { esc, patch, div } from "../core/study.js";
import { DUO_TYPES, PINGS, ROLE_NAME, SIZE_NAME, TASK_ICON, dtype, icon, needDots, fmtClock, ago, describe, droneName } from "../core/duo.js";

const other = (role) => (role === "strategic" ? "tactical" : "strategic");

// ── Header: role badge, clock, team score, partner, ping buttons and incoming pings ──────────────────────────────
registerPanel("duoHeader", {
    create(el, ctx) {
        el.style.flex = "none";
        const bar = div("st-header duo-header", el);
        bar.innerHTML = `<span class="st-badge"></span><span class="st-title"></span><span class="duo-partner-tag"></span>
            <span class="st-spacer"></span><span class="duo-pings"></span><span class="duo-toast" hidden></span>
            <span class="st-score">Team score <b>0</b></span><span class="st-clock">0:00</span>`;
        const badge = bar.querySelector(".st-badge"), title = bar.querySelector(".st-title"), partner = bar.querySelector(".duo-partner-tag");
        const pingBox = bar.querySelector(".duo-pings"), toast = bar.querySelector(".duo-toast");
        const score = bar.querySelector(".st-score b"), clock = bar.querySelector(".st-clock");
        badge.textContent = ctx.view.badge || "";
        badge.style.color = ctx.view.accent || "var(--st-accent)";
        title.textContent = ctx.view.title || "Relay Rescue";
        for (const text of PINGS) {
            const b = document.createElement("button");
            b.className = "st-btn st-btn-sm duo-ping";
            b.textContent = text;
            b.title = "Send your partner a quick message";
            b.onclick = () => ctx.send({ type: "DUO_PING", text });
            pingBox.appendChild(b);
        }
        let seenPings = null, toastTimer = null, lastPartner = null;
        return {
            update(s) {
                const playing = s.phase === "playing";
                pingBox.style.visibility = playing ? "visible" : "hidden";
                if (!s.missions) return;
                clock.textContent = fmtClock(s.duration - s.t);
                clock.classList.toggle("duo-late", s.duration - s.t <= 30);
                score.textContent = s.score.total;
                if (s.you && s.seats) {
                    const seat = s.seats[other(s.you)];
                    const kind = !seat ? "" : seat.kind === "human" ? "another player" : seat.kind === "ai" ? "the AI"
                        : seat.kind === "chat" ? "an AI you can chat with (Claude)" : "nobody yet";
                    const why = !seat || !seat.takenOver ? "" : seat.reason === "left" ? "your partner left" : "no one else was free";
                    patch(partner, `Partner: <b>${esc(kind)}</b>${why ? ` <span class="st-dim">(${why})</span>` : ""}`);
                    // Say so when the AI takes over from a partner during the game
                    const was = lastPartner;
                    lastPartner = seat ? seat.kind : null;
                    if (playing && was === "human" && seat && seat.kind === "ai") {
                        toast.textContent = "Your partner left. The AI has taken over their role.";
                        toast.hidden = false;
                        clearTimeout(toastTimer);
                        toastTimer = setTimeout(() => { toast.hidden = true; }, 8000);
                    }
                }
                // A partner's new ping shows for four seconds
                const theirs = (s.pings || []).filter((p) => p.role !== s.you);
                const key = theirs.length ? theirs[theirs.length - 1].t + theirs[theirs.length - 1].text : "";
                if (seenPings !== null && key && key !== seenPings) {
                    const p = theirs[theirs.length - 1];
                    toast.textContent = ROLE_NAME[p.role] + ": " + p.text;
                    toast.hidden = false;
                    clearTimeout(toastTimer);
                    toastTimer = setTimeout(() => { toast.hidden = true; }, 4000);
                }
                seenPings = key;
            },
        };
    },
});

// ── Partner strip: what the other role is doing, in brief ────────────────────────────────────────────────────────
registerPanel("duoPartner", {
    create(el, ctx) {
        const box = div("duo-partner", el);
        const chat = chatBox(ctx);
        const screen = partnerScreen(ctx);
        return {
            update(s) {
                chat.update(s);
                screen.update(s);
                if (!s.missions || !s.you) { patch(box, ""); return; }
                const them = other(s.you);
                let status = "";
                if (them === "tactical") {
                    const active = s.missions.filter((m) => m.status === "active");
                    const short = active.filter((m) => (m.planProblems || []).length);
                    const open = s.requests.filter((r) => r.status === "open");
                    status = `<span><b>${active.length}</b> missions in progress</span>`
                        + `<span class="${short.length ? "warn" : ""}"><b>${short.length}</b> with tasks not yet covered</span>`
                        + `<span class="${open.length ? "warn" : ""}"><b>${open.length}</b> open requests to you</span>`;
                } else {
                    const hub = s.reserve.hub, ret = s.reserve.returning;
                    status = `<span>At the hub</span>` + DUO_TYPES.map((t) =>
                        `<span class="duo-chip" style="color:${dtype(ctx, t).text}">${icon(ctx, t, 16)}<b>${hub[t]}</b>${ret[t] ? `<small>+${ret[t]}</small>` : ""}</span>`).join("")
                        + (s.forecast.bigMissionLikely ? '<span class="warn">Big mission likely soon</span>' : "");
                    const mine = s.requests.filter((r) => r.status === "open");
                    if (mine.length) status += `<span class="warn"><b>${mine.length}</b> of your requests waiting</span>`;
                }
                const feed = (s.feed || []).filter((e) => e.role === them).slice(0, 4)
                    .map((e) => `<li><span class="st-dim">${ago(s.t, e.t)}</span> ${esc(describe(ctx, e))}</li>`).join("");
                patch(box, `<div class="duo-partner-head"><span class="duo-partner-role">${esc(ROLE_NAME[them])} partner</span>${status}</div>`
                    + `<ul class="duo-feed">${feed || '<li class="st-dim">Nothing yet</li>'}</ul>`);
            },
        };
    },
});

// ── The AI partner's screen, in miniature: what it is looking at and its decision taking shape ──────────────────
// The server sends "partnerScreen" for an AI partner: the decision due soonest, how far through its thinking time it
// is, and the part of the decision made so far (a team filling up, a plan building one assignment at a time).
function partnerScreen(ctx) {
    const box = document.createElement("div");
    box.className = "duo-buddy";
    box.hidden = true;
    box.innerHTML = `<div class="duo-buddy-head"><span class="duo-buddy-title"></span><button class="st-link duo-buddy-min" title="Hide">–</button></div>
        <div class="duo-buddy-status"><i class="duo-buddy-dot"></i><span class="duo-buddy-text"></span></div>
        <div class="duo-buddy-bar"><i></i></div><div class="duo-buddy-body"></div><div class="duo-buddy-queue"></div>`;
    document.body.appendChild(box);
    const title = box.querySelector(".duo-buddy-title"), text = box.querySelector(".duo-buddy-text"), bar = box.querySelector(".duo-buddy-bar i");
    const body = box.querySelector(".duo-buddy-body"), queue = box.querySelector(".duo-buddy-queue"), dot = box.querySelector(".duo-buddy-dot");
    let minimised = false;
    box.querySelector(".duo-buddy-min").onclick = () => { minimised = !minimised; box.classList.toggle("min", minimised); };
    const typeName = (t) => dtype(ctx, t).label;
    const plural = (n, w) => `${n} ${w}${n === 1 ? "" : "s"}`;

    function taskName(m, id) { const t = m && m.tasks.find((x) => x.id === id); return t ? t.name : id; }
    function didText(s, a) {
        const n = (a.droneIds || []).length;
        switch (a.type) {
            case "DUO_DISPATCH": return a.requestId ? `Sent ${(a.droneIds || []).map((id) => droneName(ctx, id)).join(", ")} to ${a.missionId} for your request`
                : `Sent a team of ${plural(n, "drone")} to ${a.missionId}`;
            case "DUO_PLAN": return `Deployed the plan for ${a.missionId}`;
            case "DUO_REQUEST": return `Asked you for ${a.count} ${typeName(a.droneType)} for ${a.missionId}`;
            case "DUO_RELEASE": return `Released ${plural(n, "drone")} back to you`;
            default: return "Done";
        }
    }
    function statusText(s, a, role) {
        const m = a.missionId;
        switch (a.status) {
            case "looking": return `Looking at ${m}…`;
            case "choosing": return `Choosing a team for ${m}…`;
            case "waitingForDrones": return `${m} needs a type that isn't at the hub; waiting for drones to come home`;
            case "reading": return `Reading your request: ${m} needs ${a.count} ${typeName(a.droneType)}`;
            case "answering": return `Sending ${(a.droneIds || []).map((id) => droneName(ctx, id)).join(", ") || "a drone"} to ${m}…`;
            case "planning": {
                const mi = s.missions.find((x) => x.id === m);
                return a.droneId ? `Planning ${m}: ${droneName(ctx, a.droneId)} → ${taskName(mi, a.taskId)}` : `Planning ${m}…`;
            }
            case "done": return didText(s, a.did);
            default: return role === "strategic" ? "Idle: watching for new missions and requests" : "Idle: waiting for a team to plan";
        }
    }
    function missionHead(m) {
        return `<div class="duo-card-head"><span class="st-mid">${esc(m.id)}</span><span class="st-cat st-cat-${m.size}">${m.size} · ${SIZE_NAME[m.size]}</span></div>
            <div class="duo-tasks">${m.tasks.filter((t) => t.status !== "completed").map((t) => `<span class="duo-task"><img src="${TASK_ICON[t.type]}" alt="">${esc(t.name)}<span class="dots">${needDots(ctx, t.need)}</span></span>`).join("")}</div>`;
    }
    function strategicBody(s, a) {
        const m = s.missions.find((x) => x.id === a.missionId);
        if (a.status === "done" && a.did) return "";
        if (!m) {
            const hub = s.reserve.hub;
            return `<div class="duo-buddy-hub">At the hub ${DUO_TYPES.map((t) => `<span class="duo-chip" style="color:${dtype(ctx, t).text}">${icon(ctx, t, 14)}<b>${hub[t]}</b></span>`).join("")}</div>`;
        }
        if (a.status === "reading" || a.status === "answering") {
            const r = s.requests.find((x) => x.id === a.requestId);
            const picks = a.droneIds || [];
            return `<div class="duo-card duo-request"><div class="duo-card-head"><span class="st-mid">${esc(m.id)}</span> needs <b style="color:${dtype(ctx, a.droneType).text}">${a.count} ${esc(typeName(a.droneType))}</b>${icon(ctx, a.droneType, 16)}</div>`
                + (picks.length ? `<div class="duo-cands">${picks.map((id) => `<span class="duo-cand on">${icon(ctx, a.droneType, 14)}<b>${esc(droneName(ctx, id))}</b><span>nearest</span></span>`).join("")}</div>` : "")
                + "</div>";
        }
        const c = a.counts || {};
        let total = 0;
        for (const t of DUO_TYPES) total += c[t] || 0;
        return `<div class="duo-card duo-new">${missionHead(m)}<div class="duo-picker">`
            + DUO_TYPES.map((t) => `<span class="duo-pick${m.types.includes(t) ? "" : " unused"}" style="--c:${dtype(ctx, t).colour}">${icon(ctx, t, 14)}<b>${c[t] || 0}</b></span>`).join("")
            + `</div><span class="st-deploy duo-buddy-btn${a.status === "choosing" && a.progress > 0.9 ? " press" : ""}">Send ${plural(total, "drone")}</span></div>`;
    }
    function tacticalBody(s, a) {
        const m = s.missions.find((x) => x.id === a.missionId);
        if (!m || !(a.status === "looking" || a.status === "planning")) return "";
        const chains = a.chains || {};
        const rows = (a.team || []).map((id) => {
            const chain = chains[id] || [];
            const latest = id === a.droneId;
            return `<div class="duo-buddy-row${latest ? " latest" : ""}">${icon(ctx, s.drones.find((d) => d.id === id)?.type || "Fast", 14)}<b>${esc(droneName(ctx, id))}</b>`
                + `<span class="duo-buddy-chain">${chain.length ? chain.map((t, i) => `<span class="duo-task${latest && i === chain.length - 1 ? " new" : ""}"><img src="${TASK_ICON[m.tasks.find((x) => x.id === t)?.type] || ""}" alt="">${esc(taskName(m, t))}</span>`).join("<i>→</i>") : '<span class="st-dim">nothing yet</span>'}</span></div>`;
        }).join("");
        const short = a.short ? Object.entries(a.short).map(([t, n]) => `${n} ${typeName(t)}`).join(", ") : "";
        return `<div class="duo-card">${missionHead(m)}${rows}${short ? `<div class="duo-buddy-short">Missing ${esc(short)}: will ask you</div>` : ""}</div>`;
    }
    function update(s) {
        const a = s.partnerScreen;
        box.hidden = !a || s.phase !== "playing";
        if (box.hidden) return;
        const role = s.you === "strategic" ? "tactical" : "strategic";
        const seat = (s.seats || {})[role] || {};
        patch(title, `Your partner's screen <span class="st-dim">· ${seat.kind === "chat" ? "AI (Claude)" : "AI"}, ${ROLE_NAME[role].toLowerCase()}</span>`);
        const busy = a.status !== "idle" && a.status !== "done";
        dot.className = "duo-buddy-dot" + (busy ? " busy" : a.status === "done" ? " done" : "");
        const t = statusText(s, a, role);
        if (text.textContent !== t) text.textContent = t;
        bar.style.width = (busy && a.progress != null ? Math.round(a.progress * 100) : a.status === "done" ? 100 : 0) + "%";
        patch(body, role === "strategic" ? strategicBody(s, a) : tacticalBody(s, a));
        patch(queue, a.queue && a.queue.length ? `Next: ${a.queue.map(esc).join(", ")}` : "");
    }
    return { update };
}

// ── Chat with the AI partner (only when the partner is the chatting AI) ─────────────────────────────────────────
// The partner's moves come from the same simple rules as the plain AI; lines marked "move" are its own explanations of
// them, written from those rules. Messages typed here go to Claude (Anthropic) through the HARIS server.
function chatBox(ctx) {
    const box = document.createElement("div");
    box.className = "duo-chat";
    box.hidden = true;
    box.innerHTML = `<div class="duo-chat-head"><b>Chat with your AI partner</b><button class="st-link duo-chat-min" title="Hide">–</button></div>
        <ol class="duo-chat-lines" aria-live="polite"></ol>
        <form class="duo-chat-form"><input type="text" autocomplete="off" placeholder="Ask your partner something"><button class="st-btn st-btn-sm st-btn-primary">Send</button></form>
        <p class="duo-chat-note"></p>`;
    document.body.appendChild(box);
    const list = box.querySelector(".duo-chat-lines"), form = box.querySelector("form"), input = form.querySelector("input");
    const send = form.querySelector("button"), note = box.querySelector(".duo-chat-note");
    let shown = "", minimised = false, err = "", lastState = null;
    box.querySelector(".duo-chat-min").onclick = () => { minimised = !minimised; box.classList.toggle("min", minimised); };
    form.onsubmit = async (e) => {
        e.preventDefault();
        const text = input.value.trim();
        if (!text) return;
        send.disabled = true;
        const r = await ctx.send({ type: "DUO_CHAT", text });
        if (r && r.ok) { input.value = ""; err = ""; } else err = (r && r.error) || "Could not send";
        send.disabled = false;
        if (lastState) update(lastState);
    };
    function update(s) {
        lastState = s;
        const c = s.chat;
        box.hidden = !c || s.phase !== "playing";
        if (!c) return;
        input.maxLength = c.maxChars || 300;
        let html = "";
        for (const l of c.lines) {
            const who = l.who === "you" ? "You" : l.who === "note" ? "Partner's move" : "Partner";
            html += `<li class="duo-chat-${esc(l.who)}"><span class="duo-chat-who">${who} <span class="st-dim">${fmtClock(l.t)}</span></span>${esc(l.text)}</li>`;
        }
        if (c.thinking) html += '<li class="duo-chat-partner duo-chat-typing"><span class="duo-chat-who">Partner</span>…</li>';
        if (html !== shown) { shown = html; list.innerHTML = html || '<li class="st-dim">Your partner will explain its moves here. Ask it anything about the game.</li>'; list.scrollTop = list.scrollHeight; }
        const left = `${c.left} message${c.left === 1 ? "" : "s"} left this game.`;
        patch(note, err ? `<span class="duo-err">${esc(err)}</span>` : `${left} Your partner is an AI (Claude): what you type goes to Anthropic, so please don't type personal details.`);
        input.disabled = c.left <= 0;
    }
    return { update };
}

// ── The game's flow, over the whole view: choose a game, a short how-to-play, start it, end questions, results ───
const TUTORIAL = {
    strategic: (r) => [
        ["You run the hub", "Search and rescue missions appear on the map and in the list on the left. Each one needs a team of drones from the hub. Your partner, the tactical player, plans what each drone in the team does."],
        ["Send a team", "Every mission uses three of the four drone types: Fast, Camera, Lifter and Medic. Choose how many of each type to send with + and −, then press Send. Drones on a team chain from task to task, so a team needs the most any single task needs of each type. Missions lose points while they wait, faster for big ones."],
        ["Answer requests", `About half of all missions uncover a new task, usually one that needs the type the team does not have. Your partner then asks you for it, and the request appears at the top of your list in red. Send one of the nearest drones, or click one on the map. A new task finished within ${Math.round(r.discoveredBonusWindow)} s earns a bonus.`],
        ["Plan ahead", "The forecast shows how busy the next two minutes look and which types missions will lack, so keep some of each type at the hub. Drones your partner releases fly home to you. The four buttons in the top bar send your partner a quick message."],
    ],
    tactical: (r) => [
        ["You plan the missions", "Your partner, the strategic player, sends a team of drones to each new mission. You decide which tasks each drone does, and in what order. Tasks score points when done; the sooner the better."],
        ["Plan a team", "Choose a mission on the left. Click a drone, then click its tasks in order, in the list or on the map. Drones on the same task wait for each other and start together. The timeline shows when each task will start. Press Deploy plan to send them."],
        ["New tasks", `About half of all missions uncover a new task. If it needs a drone type your team lacks, press its Ask button and your partner will send one. Finish a new task within ${Math.round(r.discoveredBonusWindow)} s for a bonus.`],
        ["Release spare drones", "When no task left on a mission uses a drone, release it so your partner can send it elsewhere. The four buttons in the top bar send your partner a quick message."],
    ],
};

const QUESTIONS = [
    ["trust", (p) => `How much did you trust ${p} to do their part well?`, "Not at all", "Completely"],
    ["understanding", (p) => `How well did you understand what ${p} was doing, and why?`, "Not at all", "Completely"],
    ["demand", () => "How mentally demanding was the game?", "Very low", "Very high"],
];

const CHAT_QUESTION = ["chatHelp", () => "How much did chatting with your partner help?", "Not at all", "A great deal"];

function histogramSvg(h) {
    const n = h.counts.length, max = Math.max(1, ...h.counts), W = 360, H = 90, bw = W / n;
    let bars = "";
    h.counts.forEach((c, i) => {
        const bh = c ? Math.max(3, (c / max) * (H - 16)) : 0;
        bars += `<rect x="${i * bw + 1}" y="${H - 14 - bh}" width="${bw - 2}" height="${bh}" rx="2" fill="${i === h.you ? "#22d3ee" : "#374151"}"/>`;
    });
    bars += `<path d="M${h.you * bw + bw / 2} ${H - 12} l-5 8 h10 z" fill="#22d3ee"/>`;
    return `<svg class="duo-hist" viewBox="0 0 ${W} ${H}" role="img" aria-label="Scores of other teams">${bars}`
        + `<text x="0" y="${H}" fill="#6b7280" font-size="10">${h.start}</text>`
        + `<text x="${W}" y="${H}" fill="#6b7280" font-size="10" text-anchor="end">${h.start + h.width * n}</text></svg>`;
}

// ── The practice round's coach: one instruction at a time, each step done by the player (or watched, for the AI) ──
// Each step has a check on the game state; the coach moves on as soon as it is true.
const lifterRequest = (s) => s.requests.find((r) => r.type === "Lifter");
const found = (s) => { const m = s.missions[0]; return m && m.tasks.find((t) => t.discovered); };
const PRACTICE = {
    strategic: [
        { head: "Send a team", target: ".duo-new",
          text: "M1 has arrived and needs a team. Its tasks use <b>Fast</b>, <b>Camera</b> and <b>Medic</b> drones (the coloured dots on each task). Press + to choose 1 Fast, 1 Camera and 1 Medic, then press <b>Send</b>.",
          done: (s) => s.missions[0] && s.missions[0].status === "active" },
        { head: "Watch your partner plan", target: ".duo-buddy",
          text: "Your partner, the tactical player, now plans what each drone does at M1. Watch it work in the top right corner: it picks a drone, then its tasks, then deploys the plan.",
          done: (s) => s.drones.some((d) => d.missionId === "M1" && (d.chain || []).length) },
        { head: "The drones go to work", target: "[data-panel=duoMap]",
          text: "The team flies out. Drones on the same task wait for each other and start together. Finished tasks often uncover new ones, so keep an eye on M1.",
          done: (s) => !!found(s) },
        { head: "A new task", target: ".duo-buddy",
          text: "The Recce found a casualty to <b>evacuate</b>. That needs a <b>Lifter</b>, and the team has none. Your partner will ask you for one.",
          done: (s) => !!lifterRequest(s) },
        { head: "Answer the request", target: ".duo-request",
          text: "The request is at the top of your list, in red. Press the nearest Lifter to send it. (You can also choose one on the map.)",
          done: (s) => { const r = lifterRequest(s); return r && r.status !== "open"; } },
        { head: "That's the game", final: true,
          text: "Send teams to new missions, answer your partner's requests, and keep some of each type at the hub: the forecast on the left shows what is coming. The four buttons at the top send your partner a quick message." },
    ],
    tactical: [
        { head: "Your partner sends a team", target: ".duo-buddy",
          text: "A mission, M1, has arrived. Your partner, the strategic player, chooses a team for it. Watch its screen in the top right corner.",
          done: (s) => s.missions[0] && s.missions[0].status === "active" },
        { head: "Plan the team", target: "[data-panel=duoMissionMap]",
          text: "Drag each drone on the map onto the task it should do: the <b>Fast</b> drone to the Recce, the <b>Camera</b> and the <b>Medic</b> to Casualty care. (Or click a drone in the list, then its tasks.) Then press <b>Deploy plan</b>.",
          done: (s) => { const m = s.missions[0]; return m && m.projectedFinish != null; } },
        { head: "The drones go to work", target: "[data-panel=duoMissionMap]",
          text: "Drones on the same task wait for each other and start together. Finished tasks often uncover new ones: watch the Recce.",
          done: (s) => !!found(s) },
        { head: "Ask for what you lack", target: ".duo-ask",
          text: "The Recce found a casualty to <b>evacuate</b>. That needs a Lifter and a Medic, and your team has no <b>Lifter</b>. Press <b>Ask for 1 Lifter</b> in the planner.",
          done: (s) => !!lifterRequest(s) },
        { head: "Your partner answers", target: ".duo-buddy",
          text: "Watch your partner read your request and send the nearest Lifter.",
          done: (s) => { const r = lifterRequest(s); return r && r.status !== "open"; } },
        { head: "Plan the new task", target: "[data-panel=duoMissionMap]",
          text: "When the Lifter joins the team, drag it and the Medic onto Evacuate (the Medic after Casualty care), then press <b>Deploy plan</b>.",
          done: (s) => { const t = found(s); return t && Object.keys(t.need).every((ty) => !t.need[ty]
              || s.drones.some((d) => d.type === ty && ((d.chain || []).includes(t.id) || d.taskId === t.id))); } },
        { head: "That's the game", final: true,
          text: "Plan each team so tasks start as soon as their drones arrive, ask for types you lack, and release drones you no longer need so your partner can use them elsewhere. The four buttons at the top send a quick message." },
    ],
};

function practiceCoach(ctx, finish) {
    const box = document.createElement("div");
    box.className = "duo-coach";
    box.hidden = true;
    document.body.appendChild(box);
    let step = 0, shownStep = -1, role = null;
    box.addEventListener("click", (e) => {
        const b = e.target.closest("[data-act]");
        if (b && (b.dataset.act === "coach-finish" || b.dataset.act === "coach-skip")) finish();
    });
    function mark(sel) {
        for (const x of document.querySelectorAll(".duo-coach-target")) if (!sel || !x.matches(sel)) x.classList.remove("duo-coach-target");
        if (sel) for (const x of document.querySelectorAll(sel)) x.classList.add("duo-coach-target");
    }
    return {
        update(s) {
            const on = s.tutorial && s.phase === "playing";
            box.hidden = !on;
            if (!on) { mark(null); return; }
            role = s.you;
            const steps = PRACTICE[role] || PRACTICE.strategic;
            while (step < steps.length - 1 && steps[step].done(s)) step++;
            const st = steps[step];
            mark(st.target || null);
            if (shownStep === step) return;
            shownStep = step;
            box.innerHTML = `<p class="duo-kicker">Practice · step ${step + 1} of ${steps.length}</p><h3>${esc(st.head)}</h3><p>${st.text}</p>`
                + `<div class="duo-nav">${st.final ? '<span></span><button class="st-btn st-btn-primary" data-act="coach-finish">Start the real game</button>'
                    : '<button class="st-link" data-act="coach-skip">Skip the rest</button><span></span>'}</div>`;
        },
    };
}

registerPanel("duoFlow", {
    create(el, ctx) {
        const card = div("duo-flow", el);
        let shown = "", last = null, tut = 0, picks = {}, compare = null, sending = false, receivedAt = Date.now();
        const coach = practiceCoach(ctx, () => {
            try { sessionStorage.setItem("relay-practised", (sessionStorage.getItem("relay-practised") || "") + " " + (last && last.you)); } catch (e) { /* ignore */ }
            const next = pendingPlay();
            clearPending();
            if (next) perform(next); else leave();
        });
        // Before the game, count down to the AI joining or the forced start
        // (only the numbers change, so a click on a button is never lost to a redraw)
        function countdown() {
            if (!last || last.waitLeft == null) return;
            const left = String(Math.max(0, Math.ceil(last.waitLeft - (Date.now() - receivedAt) / 1000)));
            for (const sp of card.querySelectorAll("[data-left]")) if (sp.textContent !== left) sp.textContent = left;
        }
        setInterval(countdown, 1000);
        // Opens a game and moves this tab into it. how: "tab" opens the partner's seat in a second tab on this computer,
        // "invite" keeps a link to it to send to a friend. With url "/strattac/match" the server finds the partner.
        async function newGame(seats, role, how, url = "/strattac/room", body = { seats }) {
            const r = await fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
            if (!r.ok) { const e = card.querySelector(".duo-err"); if (e) e.textContent = (await r.text()) || "The server could not start a game."; return; }
            const room = await r.json();
            role = role || Object.keys(room.tokens)[0];
            const open = (asRole) => "studio.html?" + new URLSearchParams({ view: asRole, room: room.roomId, token: room.tokens[asRole] });
            try {
                sessionStorage.setItem("relay-room", JSON.stringify({ room: room.roomId, token: room.tokens[role] }));
                sessionStorage.removeItem("relay-invite");
                if (how === "invite") sessionStorage.setItem("relay-invite", JSON.stringify({ room: room.roomId, url: new URL(open(other(role)), location.href).href }));
            } catch (e) { /* ignore */ }
            if (how === "tab") window.open(open(other(role)), "_blank");
            location.href = open(role);
        }
        function invite(s) {
            try { const i = JSON.parse(sessionStorage.getItem("relay-invite") || "null"); return i && i.room === s.room ? i.url : null; } catch (e) { return null; }
        }
        const both = { strategic: "human", tactical: "human" };
        const myRole = () => (ctx.viewName === "tactical" ? "tactical" : "strategic");
        const solo = (role, kind = "ai") => newGame(role === "strategic" ? { strategic: "human", tactical: kind } : { strategic: kind, tactical: "human" }, role);
        function leave() {
            try { sessionStorage.removeItem("relay-room"); } catch (e) { /* ignore */ }
            location.href = "studio.html?view=" + encodeURIComponent(ctx.viewName);
        }
        async function answer(skip) {
            if (sending) return;
            sending = true;
            const r = await ctx.send(skip ? { type: "DUO_ANSWERS", skip: true } : { type: "DUO_ANSWERS", ...picks });
            sending = false;
            if (r.ok) compare = r.compare;
            render();
        }
        card.addEventListener("click", (e) => {
            const b = e.target.closest("[data-act]");
            if (!b) return;
            const act = b.dataset.act;
            if (PLAY_ACTS.includes(act)) play({ act, role: b.dataset.role || null });
            else if (act === "practice-done") { const next = pendingPlay(); clearPending(); if (next) perform(next); else leave(); }
            else if (act === "practice-start") ctx.send({ type: "DUO_START" });
            else if (act === "copy") { const i = card.querySelector(".duo-invite input"); i.select(); navigator.clipboard && navigator.clipboard.writeText(i.value).catch(() => {}); b.textContent = "Copied"; }
            else if (act === "next") { tut++; render(); }
            else if (act === "back") { tut = Math.max(0, tut - 1); render(); }
            else if (act === "start") ctx.send({ type: "DUO_START" });
            else if (act === "pick") { picks[b.dataset.q] = Number(b.dataset.v); render(); }
            else if (act === "submit") answer(false);
            else if (act === "skip") answer(true);
            else if (act === "again-other") solo(other(last.you), partnerKind(last) === "chat" ? "chat" : "ai");
            else if (act === "again-same") solo(last.you, partnerKind(last) === "chat" ? "chat" : "ai");
            else if (act === "leave") leave();
        });

        // ── Practice round first (unless the player unticks it): the real choice waits in sessionStorage meanwhile
        const PLAY_ACTS = ["solo-strategic", "solo-tactical", "chat-strategic", "chat-tactical", "match", "friend", "pair"];
        function roleOf(a) {
            if (a.act.endsWith("-strategic")) return "strategic";
            if (a.act.endsWith("-tactical")) return "tactical";
            if (a.act === "match") return a.role === "either" ? null : a.role;
            return myRole();
        }
        function practised(role) { try { return (sessionStorage.getItem("relay-practised") || "").includes(role); } catch (e) { return false; } }
        function pendingPlay() { try { return JSON.parse(sessionStorage.getItem("relay-next") || "null"); } catch (e) { return null; } }
        function clearPending() { try { sessionStorage.removeItem("relay-next"); } catch (e) { /* ignore */ } }
        function play(a) {
            const box = card.querySelector("[data-practice]");
            const role = roleOf(a) || "tactical";
            if (box && box.checked && !practised(role)) {
                try { sessionStorage.setItem("relay-next", JSON.stringify(a)); } catch (e) { /* ignore */ }
                newGame(role === "strategic" ? { strategic: "human", tactical: "ai" } : { strategic: "ai", tactical: "human" }, role, null,
                    "/strattac/room", { seats: role === "strategic" ? { strategic: "human", tactical: "ai" } : { strategic: "ai", tactical: "human" }, tutorial: true });
            } else perform(a);
        }
        function perform(a) {
            if (a.act === "solo-strategic") solo("strategic");
            else if (a.act === "solo-tactical") solo("tactical");
            else if (a.act === "chat-strategic") solo("strategic", "chat");
            else if (a.act === "chat-tactical") solo("tactical", "chat");
            else if (a.act === "match") newGame(null, null, null, "/strattac/match", { role: a.role });
            else if (a.act === "friend") newGame(both, myRole(), "invite");
            else if (a.act === "pair") newGame(both, myRole(), "tab");
        }

        function partnerKind(s) {
            const seat = s.seats && s.seats[other(s.you)];
            return !seat ? "" : seat.kind === "ai" || seat.kind === "chat" ? seat.kind : "human";
        }

        function results(s, c) {
            const sm = s.summary, role = s.you === "strategic" ? sm.strategic : sm.tactical;
            const line = s.you === "strategic"
                ? `You answered ${role.requestsAnswered} request${role.requestsAnswered === 1 ? "" : "s"}${role.meanRequestResponse != null ? `, in ${role.meanRequestResponse} s on average` : ""}.`
                : `You deployed ${role.plansDeployed} plan${role.plansDeployed === 1 ? "" : "s"} and asked for help ${role.requests} time${role.requests === 1 ? "" : "s"}.`;
            const versus = c.games === 0 ? "Yours is the first team on the board."
                : `Your team scored higher than <b>${c.percentile}%</b> of the ${c.games} other game${c.games === 1 ? "" : "s"} played so far.`;
            let top = "";
            for (const t of c.top) top += `<tr class="${t.you ? "you" : ""}"><td>${t.rank}</td><td>${esc(t.name)}${t.you ? " (you)" : ""}</td><td class="st-dim">${esc(t.partner)}</td><td>${t.score}</td></tr>`;
            if (c.rank && c.rank > c.top.length) top += `<tr class="you"><td>${c.rank}</td><td>${esc(c.name)} (you)</td><td></td><td>${c.score}</td></tr>`;
            const ai = partnerKind(s) !== "human";
            return `<h2>Game over</h2><p class="st-dim duo-team-name">Your team: <b>${esc(c.name)}</b></p>
                <p class="duo-big">Team score <b>${c.score}</b></p>
                <p>${versus}</p>
                ${c.games ? histogramSvg(c.histogram) : ""}
                <p class="duo-small">${sm.tasksCompleted} tasks done, ${sm.tasksFailed} unfinished; ${sm.missionsCompleted} of ${sm.missions} missions completed;
                    ${sm.discovered} new tasks found, ${sm.discoveredOnTime} finished in time for the bonus. ${esc(line)}</p>
                ${c.top.length ? `<table class="duo-board"><thead><tr><th>#</th><th>Team</th><th></th><th>Score</th></tr></thead><tbody>${top}</tbody></table>` : ""}
                <div class="duo-choices">${ai
                    ? `<button class="st-btn st-btn-primary" data-act="again-other">Play again as the ${esc(ROLE_NAME[other(s.you)].toLowerCase())} player</button>
                       <button class="st-btn" data-act="again-same">Play again as the ${esc(ROLE_NAME[s.you].toLowerCase())} player</button>`
                    : '<button class="st-btn st-btn-primary" data-act="leave">Back to the start</button>'}</div>`;
        }

        function render() {
            const s = last;
            if (!s) return;
            let html = "";
            if (s.phase === "lobby" || s.phase === "gone") {
                html = `<h2>Relay Rescue</h2>
                    <p>Drone search and rescue for two. The <b>strategic</b> player sends teams of drones from the hub to new missions
                    and answers calls for help. The <b>tactical</b> player plans each team through its tasks. Missions often
                    uncover a new task that needs a drone the team does not have, so you will need each other.</p>
                    <p class="st-dim duo-small">A game lasts ${fmtClock((ctx.config.rules || {}).duration || 360)}, after a short how-to-play. At the end you answer three quick questions
                    and see how your team compares with others. Nothing that identifies you is kept.</p>
                    ${s.phase === "gone" ? '<p class="duo-err">That game has finished or expired.</p>' : '<p class="duo-err"></p>'}
                    <label class="duo-practice"><input type="checkbox" data-practice ${practised("strategic") && practised("tactical") ? "" : "checked"}>
                      Start with a practice round (about 2 minutes): you play one mission step by step, with the AI as your partner</label>
                    <p class="duo-label duo-choice-label">With the AI as your partner</p>
                    <div class="duo-row2">
                      <button class="st-btn st-btn-primary" data-act="solo-strategic">Play strategic</button>
                      <button class="st-btn st-btn-primary" data-act="solo-tactical">Play tactical</button>
                    </div>
                    ${(ctx.config.rules || {}).chat ? `<p class="duo-label duo-choice-label">With an AI you can chat with (Claude)</p>
                    <div class="duo-row2">
                      <button class="st-btn" data-act="chat-strategic">Play strategic</button>
                      <button class="st-btn" data-act="chat-tactical">Play tactical</button>
                    </div>
                    <p class="st-dim duo-small">It plays exactly like the AI above, but explains its moves and answers questions. What you type goes to Anthropic's Claude, so please don't type personal details.</p>` : ""}
                    <p class="duo-label duo-choice-label">With another person</p>
                    <div class="duo-row2">
                      <button class="st-btn" data-act="match" data-role="strategic">Strategic</button>
                      <button class="st-btn" data-act="match" data-role="tactical">Tactical</button>
                      <button class="st-btn" data-act="match" data-role="either">Either role</button>
                    </div>
                    <p class="st-dim duo-small">We pair you with the next person who wants the other role. If nobody comes within a minute, the AI plays it, and you will be told.</p>
                    <div class="duo-row2">
                      <button class="st-btn" data-act="friend">Invite a friend (get a link to send)</button>
                      <button class="st-btn" data-act="pair">Both roles on this computer</button>
                    </div>`;
            } else if (s.phase === "setup" && s.tutorial) {
                html = `<p class="duo-kicker">Practice round · the ${esc((ROLE_NAME[s.you] || "").toLowerCase())} player</p>
                    <h2>Learn by doing</h2>
                    <p>One mission, no time pressure. A box at the bottom of the screen tells you what to do next, and you do it.
                    Your partner here is the AI. Its screen is shown in the top right corner, so you can watch what it does.</p>
                    <div class="duo-nav"><button class="st-link" data-act="practice-done">Skip the practice</button><span></span>
                      <button class="st-btn st-btn-primary" data-act="practice-start">Start the practice</button></div>`;
            } else if (s.phase === "setup") {
                if (practised(s.you) && tut === 0) tut = 99;
                const pages = (TUTORIAL[s.you] || TUTORIAL.strategic)(ctx.config.rules || {});
                tut = Math.min(tut, pages.length);
                if (tut < pages.length) {
                    const [head, text] = pages[tut];
                    html = `<p class="duo-kicker">How to play · the ${esc((ROLE_NAME[s.you] || "").toLowerCase())} player · ${tut + 1} of ${pages.length}</p>
                        <h2>${esc(head)}</h2><p>${text}</p>
                        <div class="duo-dots">${pages.map((_, i) => `<i class="${i === tut ? "on" : ""}"></i>`).join("")}</div>
                        <div class="duo-nav">${tut ? '<button class="st-btn" data-act="back">Back</button>' : "<span></span>"}
                          <button class="st-link" data-act="start">Skip and start</button>
                          <button class="st-btn st-btn-primary" data-act="next">Next</button></div>`;
                } else {
                    const seat = (s.seats || {})[other(s.you)] || {}, me = (s.seats || {})[s.you] || {};
                    const left = s.waitLeft != null ? Math.max(0, Math.ceil(s.waitLeft - (Date.now() - receivedAt) / 1000)) : null;
                    let partner;
                    if (seat.kind === "chat") partner = "<b>an AI you can chat with</b> (Claude). It plays by the same simple rules as the plain AI, explains its moves in a chat box, and answers your questions.";
                    else if (seat.kind === "ai") partner = seat.takenOver ? "<b>the AI</b>: no one else joined in time." : "<b>the AI</b>.";
                    else if (seat.kind === "human" && seat.joined) partner = seat.ready ? "<b>another player</b>, who is ready." : "<b>another player</b>, who is reading how to play.";
                    else partner = `not here yet. ${left != null ? `If nobody joins in <span data-left></span> s, the AI will play the ${esc(ROLE_NAME[other(s.you)].toLowerCase())} role.` : ""}`;
                    const link = invite(s);
                    html = `<h2>Ready?</h2>
                        <p>You are the <b>${esc((ROLE_NAME[s.you] || "").toLowerCase())}</b> player. Your partner is ${partner} The game lasts ${fmtClock(s.duration)}.</p>
                        ${link && seat.kind === "human" && !seat.joined ? `<p class="duo-small">Send this link to your friend:</p><div class="duo-invite"><input readonly value="${esc(link)}"><button class="st-btn" data-act="copy">Copy</button></div>` : ""}
                        ${me.ready ? `<p class="duo-wait">Waiting for your partner to press Start${left != null ? `. The game starts in <span data-left></span> s anyway.` : "."}</p>` : ""}
                        <div class="duo-nav"><button class="st-btn" data-act="back">Back</button><span></span>
                          <button class="st-btn st-btn-primary" data-act="start" ${me.ready ? "disabled" : ""}>${me.ready ? "Ready" : "Start the game"}</button></div>`;
                }
            } else if (s.phase === "playing" && s.you && s.seats && s.seats[s.you] && s.seats[s.you].takenOver) {
                html = `<h2>The AI has taken your seat</h2>
                    <p>We did not hear from this page for a while, so the AI took over the ${esc(ROLE_NAME[s.you].toLowerCase())} role to keep the game going for your partner.</p>
                    <div class="duo-choices"><button class="st-btn st-btn-primary" data-act="leave">Back to the start</button></div>`;
            } else if (s.phase === "ended" && s.summary) {
                const c = compare || s.compare;
                if (c) html = results(s, c);
                else {
                    const p = partnerKind(s) !== "human" ? "your AI partner" : "your partner";
                    html = `<h2>Game over</h2><p>Three quick questions before your results. Answer from 1 to 7.</p>`;
                    const qs = partnerKind(s) === "chat" ? [...QUESTIONS, CHAT_QUESTION] : QUESTIONS;
                    for (const [k, q, lo, hi] of qs) {
                        let scale = "";
                        for (let v = 1; v <= 7; v++) scale += `<button class="duo-lk${picks[k] === v ? " on" : ""}" data-act="pick" data-q="${k}" data-v="${v}">${v}</button>`;
                        html += `<div class="duo-q"><p>${esc(q(p))}</p><div class="duo-scale">${scale}</div><div class="duo-anchors"><span>${lo}</span><span>${hi}</span></div></div>`;
                    }
                    const all = qs.every(([k]) => picks[k]);
                    html += `<div class="duo-nav"><span></span><button class="st-link" data-act="skip">Skip</button>
                        <button class="st-btn st-btn-primary" data-act="submit" ${all ? "" : "disabled"}>See results</button></div>`;
                }
            }
            coach.update(s);
            el.hidden = !html;
            if (html !== shown) { shown = html; card.innerHTML = html; }
            countdown();
        }
        return { update(s) { last = s; receivedAt = Date.now(); render(); } };
    },
});

export { other };
