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
        let seenPings = null, toastTimer = null;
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
                    const kind = !seat ? "" : seat.kind === "human" ? "another player" : seat.kind === "ai" ? "the AI" : "nobody yet";
                    patch(partner, `Partner: <b>${esc(kind)}</b>${seat && seat.takenOver ? ' <span class="st-dim">(took over)</span>' : ""}`);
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
        return {
            update(s) {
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

// ── The game's flow, over the whole view: choose a game, start it, and the end screen ────────────────────────────
registerPanel("duoFlow", {
    create(el, ctx) {
        const card = div("duo-flow", el);
        let shown = "";
        async function newGame(seats, role) {
            const r = await fetch("/strattac/room", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ seats }) });
            if (!r.ok) { card.querySelector(".duo-err").textContent = (await r.text()) || "The server could not start a game."; return; }
            const room = await r.json();
            const open = (asRole) => "studio.html?" + new URLSearchParams({ view: asRole, room: room.roomId, token: room.tokens[asRole] });
            try { sessionStorage.setItem("relay-room", JSON.stringify({ room: room.roomId, token: room.tokens[role] })); } catch (e) { /* ignore */ }
            if (seats.strategic === "human" && seats.tactical === "human") window.open(open(other(role)), "_blank");
            location.href = open(role);
        }
        function leave() {
            try { sessionStorage.removeItem("relay-room"); } catch (e) { /* ignore */ }
            location.href = "studio.html?view=" + encodeURIComponent(ctx.viewName);
        }
        card.addEventListener("click", (e) => {
            const b = e.target.closest("button[data-act]");
            if (!b) return;
            const act = b.dataset.act;
            if (act === "solo-strategic") newGame({ strategic: "human", tactical: "ai" }, "strategic");
            else if (act === "solo-tactical") newGame({ strategic: "ai", tactical: "human" }, "tactical");
            else if (act === "pair") newGame({ strategic: "human", tactical: "human" }, ctx.viewName === "tactical" ? "tactical" : "strategic");
            else if (act === "start") ctx.send({ type: "DUO_START" });
            else if (act === "again") leave();
        });
        return {
            update(s) {
                let html = "";
                if (s.phase === "lobby" || s.phase === "gone") {
                    html = `<h2>Relay Rescue</h2>
                        <p>Drone search and rescue for two. The <b>strategic</b> player sends teams of drones from the hub to new missions
                        and answers calls for help. The <b>tactical</b> player plans each team through its tasks. Missions often
                        uncover a new task that needs a drone the team does not have, so you will need each other.</p>
                        ${s.phase === "gone" ? '<p class="duo-err">That game has finished or expired.</p>' : '<p class="duo-err"></p>'}
                        <div class="duo-choices">
                          <button class="st-btn st-btn-primary" data-act="solo-strategic">Play strategic with an AI partner</button>
                          <button class="st-btn st-btn-primary" data-act="solo-tactical">Play tactical with an AI partner</button>
                          <button class="st-btn" data-act="pair">Two players on this computer (opens a second tab)</button>
                        </div>`;
                } else if (s.phase === "setup") {
                    const seat = s.seats && s.seats[other(s.you)];
                    const partner = !seat ? "" : seat.kind === "ai" ? "an AI" : "another player";
                    html = `<h2>You are the ${esc(ROLE_NAME[s.you] || "")} player</h2>
                        <p>${s.you === "strategic"
                            ? "Send each new mission a team of drones from the hub, watch the forecast for big missions, and answer your partner's requests for drone types their teams lack."
                            : "Each team your partner sends is yours to plan: chain every drone through the mission's tasks in a good order. When a mission uncovers a task your team cannot do, ask for the drone type you need."}</p>
                        <p>Your partner is <b>${esc(partner)}</b>. The game lasts ${fmtClock(s.duration)}.</p>
                        <div class="duo-choices"><button class="st-btn st-btn-primary" data-act="start">Start the game</button></div>`;
                } else if (s.phase === "ended" && s.summary) {
                    const sm = s.summary, role = s.you === "strategic" ? sm.strategic : sm.tactical;
                    const line = s.you === "strategic"
                        ? `You answered ${role.requestsAnswered} requests${role.meanRequestResponse != null ? `, in ${role.meanRequestResponse} s on average` : ""}.`
                        : `You deployed ${role.plansDeployed} plans and asked for help ${role.requests} times.`;
                    html = `<h2>Game over</h2><p class="duo-big">Team score <b>${sm.score}</b></p>
                        <p>${sm.tasksCompleted} tasks done, ${sm.tasksFailed} unfinished; ${sm.missionsCompleted} of ${sm.missions} missions completed;
                        ${sm.discovered} tasks discovered, ${sm.discoveredOnTime} finished in time for the bonus.</p><p>${esc(line)}</p>
                        <div class="duo-choices"><button class="st-btn st-btn-primary" data-act="again">Play again</button></div>`;
                }
                el.hidden = !html;
                if (html !== shown) { shown = html; card.innerHTML = html; }
            },
        };
    },
});

export { other };
