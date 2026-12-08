// Panels shared by both roles of the duo game (Relay Rescue): header with pings, the partner strip, and the overlay
// that runs the game's flow (choose a game, start, end). See docs/studio.md, "Duo mode".
import { registerPanel } from "../core/registry.js";
import { esc, patch, div } from "../core/study.js";
import { DUO_TYPES, PINGS, ROLE_NAME, dtype, icon, fmtClock, ago, describe } from "../core/duo.js";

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
        return {
            update(s) {
                chat.update(s);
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
        ["Send a team", "Every mission uses three of the four drone types: Fast, Camera, Lifter and Medic. The picker starts at the smallest team that can do every task (the most any single task needs of each type). Press Send. Missions lose points while they wait, faster for big ones."],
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

registerPanel("duoFlow", {
    create(el, ctx) {
        const card = div("duo-flow", el);
        let shown = "", last = null, tut = 0, picks = {}, compare = null, sending = false, receivedAt = Date.now();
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
            if (act === "solo-strategic") solo("strategic");
            else if (act === "solo-tactical") solo("tactical");
            else if (act === "chat-strategic") solo("strategic", "chat");
            else if (act === "chat-tactical") solo("tactical", "chat");
            else if (act === "match") newGame(null, null, null, "/strattac/match", { role: b.dataset.role });
            else if (act === "friend") newGame(both, myRole(), "invite");
            else if (act === "pair") newGame(both, myRole(), "tab");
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
            } else if (s.phase === "setup") {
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
            el.hidden = !html;
            if (html !== shown) { shown = html; card.innerHTML = html; }
            countdown();
        }
        return { update(s) { last = s; receivedAt = Date.now(); render(); } };
    },
});

export { other };
