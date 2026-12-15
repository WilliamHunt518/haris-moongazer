#!/usr/bin/env python3
"""
Write the per-study demo pages, site/demos/<paper-id>/index.html, and the list at site/demos/index.html.

Each page is the stable landing point that Will's paper pages link to (https://williamhunt518.github.io/papers/<id>/
links to .../haris-moongazer/demos/<id>/). Keep the paths: when a demo becomes playable, change `status` and the
page body here, never the URL. Clips are web copies (720p) of the study recordings made by tools/video/make_studies.sh,
in site/demos/media/. Visitor-facing text stays high level: no file names or internal tooling.

Usage: python3 tools/build_demo_pages.py
"""
import html, json, os
from urllib.parse import quote

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
SITE = os.path.join(ROOT, "site")
PAPER = "https://williamhunt518.github.io/papers/{}/"
# The online demo (docs/hosting.md). Play buttons appear only once "live" is true in site/demos/play.json.
PLAY_CONFIG = os.path.join(SITE, "demos", "play.json")
PLAY = json.load(open(PLAY_CONFIG)) if os.path.exists(PLAY_CONFIG) else {"base": "", "live": False}
PFM_PLAY = [("with prediction", "PFM_SFV.json"), ("without prediction", "PFM_SNV.json")]

PFM_CLIPS = [
    ("paper-user-study-predictive-modelling-with-prediction", "With prediction",
     "The estimated completion time is on. The operator adds drones as soon as it shows the mission running late, "
     "then keeps adjusting the fleet as the estimate updates. The deliveries finish in time, a little over budget."),
    ("paper-user-study-predictive-modelling-without-prediction", "Without prediction",
     "The same mission with no estimate. With nothing to warn them, the operator adds drones only late in the "
     "mission, once it is clear deliveries are falling behind."),
]
PFM_LEDE = ("A parcel delivery mission: 40 deliveries in 6 minutes on a £2,000 budget, with 3 to 10 drones. The "
            "operator can add or remove drones at any time. With prediction on, a formal model of the mission "
            "estimates when it will finish, and the Add Agent and Remove Agent buttons show how that would change.")

STUDIES = [
    {
        "id": "paper-swarm-size-workload",
        "play": [("the monitoring task", "Demos/SwarmSizeDemo.json")],
        "title": "Effects of swarm size variability on operator workload",
        "venue": "AHFE 2026",
        "authors": "W. Hunt, A. Landowska, H. A. Maior, S. D. Ramchurn, M. D. Soorati",
        "pdf": "https://arxiv.org/pdf/2604.21707",
        "lede": "The monitoring task. A swarm of coloured drones follows a leader across the map, and partway through "
                "one drone disappears without warning. The operator presses Space as soon as they notice, then says "
                "which colour vanished and rates how demanding the episode was. The swarm size changes from one "
                "episode to the next.",
        "clips": [
            ("paper-swarm-size-workload-task", "One episode",
             "A 12-drone episode: a yellow drone disappears, the operator reports it and answers the review. "
             "The next episode, with 8 drones, follows."),
            ("paper-swarm-size-workload-size-change", "Size change",
             "Consecutive episodes with a big jump in swarm size, from 8 drones to 20 and back down to 12."),
        ],
    },
    {
        "id": "paper-user-study-predictive-modelling",
        "play": PFM_PLAY,
        "title": "A user study evaluation of predictive formal modelling at runtime in human-swarm interaction",
        "venue": "ACM THRI 2025",
        "authors": "A. O. Abioye, W. Hunt, Y. Gu, E. Schneiders, M. Naiseh, B. Archibald, M. Sevegnani, S. D. Ramchurn, J. E. Fischer, M. D. Soorati",
        "pdf": "",
        "lede": PFM_LEDE,
        "clips": PFM_CLIPS,
    },
    {
        "id": "paper-predictive-formal-modelling-demo",
        "play": PFM_PLAY,
        "title": "The effect of predictive formal modelling at runtime on performance in human-swarm interaction",
        "venue": "HRI Companion 2024",
        "authors": "A. O. Abioye, W. Hunt, Y. Gu, E. Schneiders, M. Naiseh, J. E. Fischer, S. D. Ramchurn, M. D. Soorati, B. Archibald, M. Sevegnani",
        "pdf": "https://dl.acm.org/doi/pdf/10.1145/3610978.3640725",
        "lede": PFM_LEDE,
        "clips": PFM_CLIPS,
        "shared": "The same delivery mission as the THRI 2025 user study.",
    },
    {
        "id": "paper-successful-swarms-roman",
        "play": PFM_PLAY,
        "title": "Successful swarms: operator situational awareness with modelling and verification at runtime",
        "venue": "IEEE RO-MAN 2023",
        "authors": "Y. Gu, W. Hunt, B. Archibald, M. Xu, M. Sevegnani, M. D. Soorati",
        "pdf": "https://eprints.gla.ac.uk/300328/2/300328.pdf",
        "lede": "Runtime modelling and verification tell the operator, while the mission runs, whether the swarm will "
                "finish in time. HARIS shows this in the delivery mission from the follow-up studies: a live "
                "completion estimate, and the predicted effect of adding or removing a drone.",
        "clips": PFM_CLIPS,
        "shared": "Shown with the delivery mission from the predictive formal modelling studies.",
    },
    {
        "id": "paper-visualisation-quality",
        "play": [("search and classify", "ResolutionStudy_SimpleHigh.json")],
        "title": "The effect of data visualisation quality and task density on human-swarm interaction",
        "venue": "IEEE RO-MAN 2023",
        "authors": "A. O. Abioye, M. Naiseh, W. Hunt, J. Clark, S. D. Ramchurn, M. D. Soorati",
        "pdf": "https://arxiv.org/pdf/2307.08590",
        "lede": "Search and rescue over Southampton Common. The operator sends drones to search areas, and each "
                "possible casualty they find arrives as a low-resolution scan to classify. When unsure, the operator "
                "can request a high-resolution revisit, and a drone flies back for a clearer image.",
        "clips": [
            ("paper-visualisation-quality-search-and-classify", "Search and classify",
             "The operator draws search areas, the drones sweep them, and a low-resolution scan is classified."),
            ("paper-visualisation-quality-high-res-request", "High-resolution request",
             "Unsure of a scan, the operator requests a better image; a drone revisits and the clearer image arrives."),
        ],
    },
    {
        "id": "paper-aamas-demo",
        "play": [("the scouting demo", "ScoutingDemo.json")],
        "title": "Demonstrating performance benefits of human-swarm teaming",
        "venue": "AAMAS 2023 Demo Track · Best Demo",
        "authors": "W. Hunt, J. Ryan, A. O. Abioye, S. D. Ramchurn, M. D. Soorati",
        "pdf": "https://arxiv.org/pdf/2303.12390",
        "lede": "The original command-centre demo. Five drones fly to twelve reported casualties. Each target's image "
                "sharpens as a drone approaches, so the operator can classify it early and free that drone for the "
                "next target. Left alone, the drones classify on arrival and are right 80% of the time.",
        "clips": [
            ("paper-aamas-demo-overview", "Overview",
             "Drones search the area and the allocation updates as targets are claimed and classified."),
            ("paper-aamas-demo-classify-early", "Classify early",
             "The operator opens a target, watches its image sharpen as a drone closes in, and classifies it early."),
            ("paper-aamas-demo-human-vs-auto", "Human vs autonomous",
             "The same mission twice: first with the operator classifying early, then fully autonomous."),
        ],
    },
    {
        "id": "paper-adaptive-workload",
        "play": [("the adaptive interface", "Demos/AdaptiveWorkload.json")],
        "title": "Adaptive human-swarm interaction based on workload measurement using functional near-infrared spectroscopy",
        "venue": "arXiv preprint, 2024",
        "authors": "A. O. Abioye, A. Landowska, W. Hunt, H. Maior, S. D. Ramchurn, M. Naiseh, A. Banks, M. D. Soorati",
        "pdf": "https://arxiv.org/pdf/2405.07834",
        "lede": "An interface that adapts to the operator's workload. As workload rises, individual drones and tasks "
                "are grouped into areas on a heatmap, so there is less to track. Here the workload level is set "
                "with a slider; in the study it came from an fNIRS brain-activity measurement.",
        "clips": [
            ("paper-adaptive-workload-heatmap", "Heatmap",
             "The slider raises and lowers the workload level: at high workload the map switches to the heatmap, "
             "and at low workload back to individual drones and tasks."),
        ],
    },
    {
        "id": "paper-digital-twin",
        "play": [("the hurricane response", "Demos/DigitalTwin.json")],
        "title": "Enabling trustworthiness in human-swarm systems through a digital twin",
        "venue": "Book chapter, Putting AI in the Critical Loop (Elsevier), 2024",
        "authors": "M. D. Soorati, M. Naiseh, W. Hunt, K. Parnell, J. Clark, S. D. Ramchurn",
        "pdf": "https://www.sciencedirect.com/science/chapter/edited-volume/pii/B978044315988600008X",
        "lede": "The co-created hurricane-response use case. Drones search and patrol the area, low-resolution scans "
                "of possible casualties are triaged by priority, and autonomous ground vehicles carry out rescues in "
                "that order.",
        "clips": [
            ("paper-digital-twin-operator", "Operator",
             "The operator creates search and patrol areas, auto-allocates drones to them and uses the map overlays."),
            ("paper-digital-twin-analyst", "Analyst",
             "Scans arrive for review and each one is triaged as high, medium or low priority."),
            ("paper-digital-twin-ground-teams", "Ground teams",
             "Ground vehicles respond to the triaged casualties in priority order."),
        ],
        "shared": "In this version one person plays both the operator and analyst roles on one screen.",
        # The same use case remade in the Moongazer look, with the rescue trucks on the Common's roads and paths. The
        # study links above stay classic; this one opens in the modern look.
        "modern": {
            "heading": "The Moongazer version: rescue trucks on the roads",
            "lede": "The same use case on the same part of Southampton Common, in the current HARIS look. The rescue "
                    "trucks now drive along the Common's roads, tracks and paths, and only crawl across open grass, so "
                    "the quickest route to a casualty is rarely a straight line. Roads and water shows the map they "
                    "use and the route each truck plans.",
            "play": [("the Moongazer version", "Demos/DigitalTwinRoads.json")],
            "clips": [
                ("paper-digital-twin-roads-operator", "Operator",
                 "The operator draws search areas and a patrol around the hub, auto-allocates the drones and turns on "
                 "the map overlays."),
                ("paper-digital-twin-roads-analyst", "Analyst",
                 "Scans are triaged as high, medium or low priority, and the trucks set off along the paths."),
                ("paper-digital-twin-roads-ground-teams", "Ground teams",
                 "A rescue truck follows its planned route (purple) along the Common's tracks to a triaged casualty."),
            ],
        },
    },
]

CSS = """

:root{--bg:#ffffff;--surface:#ffffff;--ink:#14213d;--muted:#5d6678;--line:#dde2ea;--accent:#1f4fa3;--accent-ink:#173c7d;--signal:#b3121f;
  --display:Charter,"Bitstream Charter","Sitka Text",Cambria,Georgia,serif;--body:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,Helvetica,Arial,sans-serif;
  --mono:ui-monospace,"SFMono-Regular",Menlo,Consolas,monospace;--r:3px}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font:16px/1.6 var(--body);-webkit-font-smoothing:antialiased}
a{color:var(--accent)}
:focus-visible{outline:2px solid var(--accent);outline-offset:3px;border-radius:4px}
.wrap{max-width:1080px;margin:0 auto;padding-left:max(16px,env(safe-area-inset-left,0px));padding-right:max(16px,env(safe-area-inset-right,0px))}
header{border-bottom:1px solid var(--line);background:var(--bg)}
header .wrap{display:flex;align-items:center;gap:16px;padding-block:12px;flex-wrap:wrap}
.brand{display:flex;align-items:center;gap:8px;text-decoration:none;color:var(--ink)}
.brand img{width:28px;height:28px}
.brand b{font:600 22px/1 var(--display)}
.brand span{font:400 18px/1 var(--display);color:var(--muted)}
header nav{margin-left:auto;display:flex;gap:16px;font-size:14px}
header nav a{color:var(--muted);text-decoration:none}
header nav a:hover{color:var(--ink)}
main{padding-block:36px 56px}
.eyebrow{font:600 14px/1.3 var(--body);color:var(--signal);display:flex;gap:10px;align-items:center;flex-wrap:wrap}
.status{font:400 14px/1.3 var(--body);color:var(--muted)}
.status::before{content:"\\00b7  "}
.status.playable{color:var(--muted)}
h1{font:700 clamp(30px,4.4vw,46px)/1.08 var(--display);letter-spacing:-.01em;margin:12px 0 0;text-wrap:balance}
.authors{margin:10px 0 0;font-size:15px;color:var(--muted)}
.lede{margin:16px 0 0;font-size:18px;color:var(--muted);max-width:68ch}
.shared{margin:10px 0 0;font-size:14px;color:var(--muted)}
.player{margin-top:28px;background:var(--surface);border:1px solid var(--line);border-radius:var(--r);overflow:hidden;}
.player video{display:block;width:100%;height:auto;aspect-ratio:16/9;background:#14213d}
.tabs[hidden]{display:none}
.tabs{display:flex;gap:8px;flex-wrap:wrap;padding:14px 16px 0}
.tabs button{font:500 14px/1 var(--body);padding:9px 14px;border-radius:2px;border:1px solid var(--line);background:var(--bg);color:var(--ink);cursor:pointer}
.tabs button[aria-pressed="true"]{background:var(--ink);color:var(--bg);border-color:var(--ink)}
h2.section{font:700 clamp(24px,3vw,32px)/1.15 var(--display);margin:56px 0 0;padding-top:32px;border-top:1px solid var(--line)}
.caption{padding:12px 16px 16px;color:var(--muted);font-size:15px;min-height:3.2em}
.cta{display:flex;gap:12px;flex-wrap:wrap;margin-top:24px}
.btn{display:inline-flex;align-items:center;gap:8px;padding:11px 18px;border-radius:2px;font-weight:600;font-size:15px;text-decoration:none;border:1px solid var(--line);color:var(--ink);background:var(--surface)}
.btn.primary{background:var(--ink);border-color:var(--ink);color:var(--bg)}
.btn:hover{border-color:var(--ink)}
.about{margin-top:40px;padding-top:24px;border-top:1px solid var(--line);color:var(--muted);font-size:15px;max-width:72ch}
.list{display:grid;grid-template-columns:repeat(auto-fill,minmax(300px,1fr));gap:18px;margin-top:28px}
.card{display:block;text-decoration:none;color:inherit;background:var(--surface);border:1px solid var(--line);border-radius:var(--r);overflow:hidden}
.card img{display:block;width:100%;aspect-ratio:16/9;object-fit:cover;background:#f3f5f8}
.card div{padding:14px 16px 16px}
.card h2{font:700 21px/1.25 var(--display);margin:6px 0 0}
.card:hover{border-color:var(--accent)}
footer{border-top:1px solid var(--line);padding-block:24px 36px;color:var(--muted);font-size:13px}
"""

HEAD = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title}</title>
<meta name="description" content="{desc}">
<link rel="stylesheet" href="{up}demos.css">
<link rel="icon" href="{up}../img/hare-wordmark.svg">
</head>
<body>
<header><div class="wrap">
  <a class="brand" href="{up}../"><img src="{up}../img/hare-wordmark.svg" alt=""><b>HARIS</b><span>Moongazer</span></a>
  <nav><a href="{up}">All study demos</a><a href="{up}../">About HARIS</a></nav>
</div></header>
"""

FOOT = """<footer><div class="wrap">HARIS · Human And Robot Interactive Swarm simulator · open source research platform</div></footer>
</body>
</html>
"""

SCRIPT = """<script>
(function(){
  var want=(location.hash||'').slice(1);
  document.querySelectorAll('.player').forEach(function(p){
    var v=p.querySelector('video'),cap=p.querySelector('.caption'),tabs=p.querySelectorAll('.tabs button');
    function show(b,play){tabs.forEach(function(x){x.setAttribute('aria-pressed',x===b);});
      v.poster=b.dataset.poster;v.src=b.dataset.src;cap.textContent=b.dataset.caption;if(play)v.play().catch(function(){});}
    tabs.forEach(function(b){b.addEventListener('click',function(){show(b,true);});});
    var start=tabs[0];tabs.forEach(function(b){if(want&&b.dataset.clip===want){start=b;p.scrollIntoView();}});
    if(start)show(start,false);
  });
})();
</script>
"""


def esc(s):
    return html.escape(s, quote=True)


def playable_links(st):
    """(label, URL) for each Play button, or [] while the online demo is not live."""
    if not PLAY.get("live") or not PLAY.get("base"):
        return []
    base = PLAY["base"].rstrip("/")
    # look=classic: every study ran on the interface before Moongazer, so it opens in that look
    return [(label, f"{base}/play?scenario={quote(f)}&look=classic") for label, f in st.get("play", [])]


def player(sid, clips):
    out = ['<div class="player">\n']
    if len(clips) > 1:
        out.append('<div class="tabs" role="group" aria-label="Choose a clip">\n')
        for cid, label, cap in clips:
            short = cid[len(sid) + 1:] if cid.startswith(sid + "-") else cid.split("-")[-1]
            out.append(f'  <button type="button" data-clip="{esc(short)}" data-src="../media/{cid}.mp4" '
                       f'data-poster="../media/{cid}-poster.webp" data-caption="{esc(cap)}">{esc(label)}</button>\n')
        out.append('</div>\n')
    first = clips[0]
    out.append(f'<video controls playsinline preload="metadata" poster="../media/{first[0]}-poster.webp" '
               f'src="../media/{first[0]}.mp4"></video>\n')
    out.append(f'<p class="caption">{esc(first[2])}</p>\n')
    if len(clips) == 1:
        # Keep the same markup hooks so the script works with one clip
        out.append(f'<div class="tabs" hidden><button type="button" data-clip="" data-src="../media/{first[0]}.mp4" '
                   f'data-poster="../media/{first[0]}-poster.webp" data-caption="{esc(first[2])}"></button></div>\n')
    out.append('</div>\n')
    return "".join(out)


def page(st):
    out = [HEAD.format(title=esc(st["title"]) + " · HARIS demo", desc=esc(st["lede"][:200]), up="../")]
    playable = playable_links(st)
    status = "playable" if playable else st.get("status", "recording")
    out.append('<main><div class="wrap">\n')
    out.append(f'<p class="eyebrow"><span>{esc(st["venue"])}</span><span class="status {status}">'
               f'{"Playable" if status == "playable" else "Recording"}</span></p>\n')
    out.append(f'<h1>{esc(st["title"])}</h1>\n<p class="authors">{esc(st["authors"])}</p>\n'
               f'<p class="lede">{esc(st["lede"])}</p>\n')
    if st.get("shared"):
        out.append(f'<p class="shared">{esc(st["shared"])}</p>\n')
    out.append(player(st["id"], st["clips"]))
    out.append('<div class="cta">\n')
    for label, href in playable:
        out.append(f'  <a class="btn primary" href="{esc(href)}">Play {esc(label)}</a>\n')
    out.append(f'  <a class="btn{"" if playable else " primary"}" href="{PAPER.format(st["id"])}">Read about the paper</a>\n')
    if st.get("pdf"):
        out.append(f'  <a class="btn" href="{esc(st["pdf"])}">Full paper</a>\n')
    out.append('  <a class="btn" href="../../">What is HARIS?</a>\n</div>\n')
    if playable:
        out.append('<p class="shared">Play runs a private copy of HARIS in your browser for up to 30 minutes. It can '
                   'take a few seconds to start, nothing personal is recorded, and if both seats are taken you can '
                   'try again in a few minutes.</p>\n')
    m = st.get("modern")
    # shown once its clips have been recorded (make_studies.sh writes them to site/demos/media)
    if m and all(os.path.exists(os.path.join(SITE, "demos", "media", c[0] + ".mp4")) for c in m["clips"]):
        out.append(f'<h2 class="section">{esc(m["heading"])}</h2>\n<p class="lede">{esc(m["lede"])}</p>\n')
        out.append(player(st["id"], m["clips"]))
        links = [(l, h.replace("look=classic", "look=modern")) for l, h in playable_links(m)]
        if links:
            out.append('<div class="cta">\n' + "".join(
                f'  <a class="btn primary" href="{esc(h)}">Play {esc(l)}</a>\n' for l, h in links) + '</div>\n')
    out.append('<p class="about">These clips were recorded in HARIS, an open-source simulator for studying how people '
               'supervise swarms of drones and ground robots. The study ran in HARIS, and the clips recreate its task '
               'in the current version.' + ('' if playable else ' A playable version of this demo will appear on this page.')
               + '</p>\n')
    out.append('</div></main>\n')
    out.append(SCRIPT)
    out.append(FOOT)
    return "".join(out)


def index():
    out = [HEAD.format(title="HARIS study demos", desc="Recorded demos of the studies that ran in HARIS.", up="")]
    out.append('<main><div class="wrap">\n<p class="eyebrow">HARIS Moongazer</p>\n<h1>Study demos</h1>\n'
               '<p class="lede">Each study that ran in HARIS has a demo here: a recording of its scenario in the '
               'current version' + (', and a version you can play in your browser.' if PLAY.get("live") else
                                    ', and later a version you can play.') + '</p>\n<div class="list">\n')
    for st in STUDIES:
        c = st["clips"][0][0]
        out.append(f'<a class="card" href="{st["id"]}/"><img src="media/{c}-poster.webp" alt="" loading="lazy">'
                   f'<div><p class="eyebrow">{esc(st["venue"])}</p><h2>{esc(st["title"])}</h2>'
                   f'<p class="authors">{esc(st["authors"])}</p></div></a>\n')
    out.append('</div>\n</div></main>\n')
    out.append(FOOT)
    return "".join(out).replace('href="../"', 'href="../"')


def main():
    d = os.path.join(SITE, "demos")
    os.makedirs(os.path.join(d, "media"), exist_ok=True)
    open(os.path.join(d, "demos.css"), "w").write(CSS.lstrip())
    for st in STUDIES:
        os.makedirs(os.path.join(d, st["id"]), exist_ok=True)
        open(os.path.join(d, st["id"], "index.html"), "w").write(page(st))
    open(os.path.join(d, "index.html"), "w").write(index())
    json.dump([{"id": s["id"], "clips": [c[0] for c in s["clips"]],
                "status": "playable" if playable_links(s) else s.get("status", "recording"),
                "play": [{"label": l, "scenario": f} for l, f in s.get("play", [])]}
               for s in STUDIES], open(os.path.join(d, "demos.json"), "w"), indent=1)
    print("wrote", len(STUDIES), "demo pages")


if __name__ == "__main__":
    main()
