"""A browser panel showing everything one Crazyflie reports, served by crazyflie_adapter.py (--panel PORT).

A Crazyflie takes one client at a time, so the panel lives inside the adapter and shares its link. It shows flight state,
position (in the room and on the map), attitude, a height and speed graph, motors, battery, link quality, the controller's
target, the firmware console, and an explorer over every log variable and parameter the firmware has (click a group to
stream it). The firmware caps how many variables stream at once, so the explorer follows one group at a time.
"""
import json
import math
import struct
import threading
import time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler

from cflib.crazyflie.log import LogConfig, LogTocElement

# Streamed all the time, if the firmware has them
FIXED = ["stateEstimate.x", "stateEstimate.y", "stateEstimate.z", "stateEstimate.vx", "stateEstimate.vy", "stateEstimate.vz",
         "stateEstimate.roll", "stateEstimate.pitch", "stateEstimate.yaw", "pm.vbat", "pm.state", "pm.batteryLevel",
         "motor.m1", "motor.m2", "motor.m3", "motor.m4", "ctrltarget.x", "ctrltarget.y", "ctrltarget.z",
         "stabilizer.thrust", "radio.rssi", "radio.isConnected", "supervisor.info", "sys.canfly", "sys.isFlying", "sys.isTumbled"]
BLOCK_BYTES = 26          # payload of one log block
PM_STATE = {0: "battery", 1: "charging", 2: "charged", 3: "low power", 4: "shut down"}


def _type_id(ctype):
    for k, (c, _, _) in LogTocElement.types.items():
        if c == ctype:
            return k
    return 7


class Panel:
    def __init__(self, cf, port, name, status):
        self.cf, self.port, self.name, self.status = cf, port, name, status
        self.lock = threading.Lock()
        self.v, self.t = {}, {}                # variable -> value, time
        self.hist = {"alt": [], "speed": []}
        self.console, self.line = [], ""
        self.link_q = None
        self.blocks, self.group, self.group_blocks = [], None, []
        cf.fully_connected.add_callback(self._connected)
        cf.console.receivedChar.add_callback(self._char)
        cf.link_statistics.link_quality_updated.add_callback(lambda q: setattr(self, "link_q", round(q)))
        threading.Thread(target=self._serve, daemon=True).start()
        threading.Thread(target=self._sample, daemon=True).start()

    # ---- log blocks ----
    def _toc(self):
        return self.cf.log.toc.toc if self.cf.log.toc else {}

    def _element(self, full):
        g, n = full.split(".", 1)
        return self._toc().get(g, {}).get(n)

    def _start_blocks(self, names, period_ms, tag):
        made, block, used = [], None, BLOCK_BYTES
        for full in names:
            el = self._element(full)
            if el is None:
                continue
            size = struct.calcsize(LogTocElement.types[_type_id(el.ctype)][1])
            if used + size > BLOCK_BYTES:
                block, used = LogConfig("%s%d" % (tag, len(made)), period_ms), 0
                made.append(block)
            block.add_variable(full)
            used += size
        for b in made:
            try:
                self.cf.log.add_config(b)
                b.data_received_cb.add_callback(self._data)
                b.start()
            except (KeyError, AttributeError) as e:
                print("panel: could not stream %s: %s" % (b.name, e), flush=True)
        return made

    def _connected(self, uri):
        self.blocks = self._start_blocks(FIXED, 100, "panel")
        print("panel: streaming %d variables in %d blocks" % (sum(len(b.variables) for b in self.blocks), len(self.blocks)), flush=True)

    def follow(self, group):
        if group not in self._toc() or group == self.group:
            return
        for b in self.group_blocks:
            try:
                b.delete()
            except Exception:
                pass
        self.group = group
        names = ["%s.%s" % (group, n) for n in sorted(self._toc()[group]) if "%s.%s" % (group, n) not in FIXED]
        self.group_blocks = self._start_blocks(names[:40], 200, "explore")

    def _data(self, ts, data, conf):
        now = time.time()
        with self.lock:
            for k, x in data.items():
                self.v[k], self.t[k] = (round(x, 4) if isinstance(x, float) and math.isfinite(x) else x), now

    def _char(self, text):
        self.line += text
        while "\n" in self.line:
            ln, self.line = self.line.split("\n", 1)
            if ln.strip():
                with self.lock:
                    self.console = ([time.strftime("%H:%M:%S") + "  " + ln.strip()] + self.console)[:10]

    def _sample(self):
        while True:
            time.sleep(0.25)
            with self.lock:
                z, vx, vy = (self.v.get("stateEstimate." + k) for k in ("z", "vx", "vy"))
                if z is not None:
                    self.hist["alt"] = (self.hist["alt"] + [round(z, 2)])[-240:]
                    self.hist["speed"] = (self.hist["speed"] + [round(math.hypot(vx or 0, vy or 0), 2)])[-240:]

    def state(self):
        toc = self._toc()
        params = {}
        try:
            for g, d in (self.cf.param.values or {}).items():
                params[g] = len(d)
        except Exception:
            pass
        with self.lock:
            return json.dumps({"name": self.name, "status": self.status(), "v": self.v, "hist": self.hist, "console": self.console,
                               "link": self.link_q, "groups": {g: len(n) for g, n in sorted(toc.items())}, "group": self.group,
                               "params": params, "streaming": sum(len(b.variables) for b in self.blocks + self.group_blocks),
                               "pm": PM_STATE.get(self.v.get("pm.state"))})

    def params(self, group):
        try:
            return json.dumps(dict(sorted((self.cf.param.values or {}).get(group, {}).items())))
        except Exception:
            return "{}"

    # ---- web ----
    def _serve(self):
        panel = self

        class H(BaseHTTPRequestHandler):
            def do_GET(self):
                p = self.path
                if p.startswith("/state"):
                    body, kind = panel.state().encode(), "application/json"
                elif p.startswith("/follow?g="):
                    panel.follow(p.split("=", 1)[1])
                    body, kind = b"{}", "application/json"
                elif p.startswith("/params?g="):
                    body, kind = panel.params(p.split("=", 1)[1]).encode(), "application/json"
                else:
                    body, kind = PAGE.encode(), "text/html; charset=utf-8"
                self.send_response(200)
                self.send_header("Content-Type", kind)
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *a):
                pass
        ThreadingHTTPServer(("127.0.0.1", self.port), H).serve_forever()


PAGE = r"""<!doctype html><html><head><meta charset="utf-8"><title>Crazyflie</title><style>
:root{--bg:#0d1117;--card:#161b22;--line:#30363d;--txt:#c9d1d9;--dim:#8b949e;--acc:#79c0ff;--ok:#3fb950}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--txt);font:13px/1.35 Inter,system-ui,sans-serif;padding:12px;overflow:hidden}
h1{margin:0;font-size:24px;font-weight:600}.sub{color:var(--dim);font-size:13px}.row{display:flex;gap:10px}.col{flex:1;min-width:0}
.card{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:9px 11px;margin-bottom:10px}
.card h2{margin:0 0 6px;font-size:11px;letter-spacing:.08em;text-transform:uppercase;color:var(--dim);font-weight:600}
.kv{display:grid;grid-template-columns:auto 1fr;gap:2px 10px}.kv span:nth-child(odd){color:var(--dim)}.kv span:nth-child(even){text-align:right;font-variant-numeric:tabular-nums;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.big{font-size:20px;font-weight:600;font-variant-numeric:tabular-nums}.pill{display:inline-block;padding:2px 9px;border-radius:99px;font-weight:600;font-size:12px;background:#21262d}
.bars{display:grid;grid-template-columns:28px 1fr 52px;gap:3px 6px;align-items:center;font-size:11px;font-variant-numeric:tabular-nums}
.bar{height:9px;background:#21262d;border-radius:3px;position:relative;overflow:hidden}.bar i{position:absolute;top:0;bottom:0;left:0;background:var(--acc);border-radius:3px}
canvas{width:100%;height:58px;display:block}.texts{font:11px/1.4 ui-monospace,monospace;color:var(--dim);white-space:pre;overflow:hidden}
.groups{display:grid;grid-template-columns:1fr 1fr;gap:0 8px;font-size:10.5px}.groups div{display:flex;justify-content:space-between;padding:1px 4px;border-bottom:1px solid #21262d;cursor:pointer;white-space:nowrap}
.groups div span{color:var(--dim)}.groups div.sel{background:#1f3a5f}.fields{font-size:11px}
</style></head><body>
<div class="row" style="align-items:flex-end;margin-bottom:10px"><div class="col"><h1 id="name">-</h1><div class="sub" id="sub">waiting for the Crazyflie</div></div>
<div style="text-align:right"><span class="pill" id="ctl">-</span> <span class="pill" id="fly">-</span></div></div>
<div class="row">
 <div class="col">
  <div class="card"><h2>Flight</h2><div class="row"><div class="col"><div class="sub">Height</div><div class="big" id="alt">-</div></div><div class="col"><div class="sub">Speed</div><div class="big" id="spd">-</div></div><div class="col"><div class="sub">Yaw</div><div class="big" id="yaw">-</div></div></div>
   <div class="kv" style="margin-top:6px"><span>In the room (x, y, z)</span><span id="xyz">-</span><span>On the map</span><span id="map">-</span><span>Velocity (x, y, z)</span><span id="vel">-</span><span>Roll / pitch</span><span id="att">-</span><span>Target (x, y, z)</span><span id="tgt">-</span></div></div>
  <div class="card"><h2>Height (m) and speed (m/s), last 60 s</h2><canvas id="g"></canvas></div>
  <div class="card"><h2>Power and link</h2><div class="kv"><span>Battery</span><span id="bat">-</span><span>Power state</span><span id="pm">-</span><span>Link quality</span><span id="lq">-</span><span>Radio RSSI</span><span id="rssi">-</span><span>Can fly / flying / tumbled</span><span id="sys">-</span></div></div>
  <div class="card"><h2>Firmware console</h2><div class="texts" id="con"></div></div>
 </div>
 <div class="col">
  <div class="card"><h2>Motors (PWM of 65535) and thrust</h2><div class="bars" id="mot"></div></div>
  <div class="card"><h2 id="lh">Log variables (click a group to stream it)</h2><div class="groups" id="groups"></div></div>
  <div class="card"><h2 id="gh">-</h2><div class="kv fields" id="gv"></div></div>
 </div>
</div>
<script>
const $=id=>document.getElementById(id),f=(v,d=2)=>v==null||isNaN(v)?'-':(+v).toFixed(d);
function graph(h){const c=$('g'),x=c.getContext('2d'),W=c.width=c.clientWidth*2,H=c.height=116;x.clearRect(0,0,W,H);
 [['alt','#79c0ff',2],['speed','#3fb950',1]].forEach(([k,col,max])=>{const a=h[k]||[];if(a.length<2)return;x.strokeStyle=col;x.lineWidth=3;x.beginPath();
 a.forEach((v,i)=>{const px=i/239*W,py=H-4-(Math.min(v,max)/max)*(H-8);i?x.lineTo(px,py):x.moveTo(px,py)});x.stroke()})}
let SEL=null;
async function tick(){let d;try{d=await (await fetch('state')).json()}catch(e){return}const v=d.v,s=d.status||{},g=k=>v[k];
 $('name').textContent=d.name;$('sub').textContent=`Crazyflie · ${Object.keys(d.groups).length} log groups, ${Object.values(d.groups).reduce((a,b)=>a+b,0)} variables, ${Object.values(d.params).reduce((a,b)=>a+b,0)} parameters · ${d.streaming} streaming`;
 $('ctl').textContent=s.control=='haris'?'HARIS HAS CONTROL':'PILOT';$('ctl').style.background=s.control=='haris'?'#1f3a5f':'#21262d';
 $('fly').textContent=(s.flightState||'-').toUpperCase();$('fly').style.background=s.flightState=='flying'?'#5a1e1e':'#21262d';
 $('alt').textContent=f(g('stateEstimate.z'))+' m';$('spd').textContent=f(Math.hypot(g('stateEstimate.vx')||0,g('stateEstimate.vy')||0))+' m/s';$('yaw').textContent=f(g('stateEstimate.yaw'),0)+'°';
 $('xyz').textContent=['x','y','z'].map(k=>f(g('stateEstimate.'+k))).join(', ')+' m';$('map').textContent=s.lat?f(s.lat,6)+', '+f(s.lng,6)+` (×${s.scale})`:'-';
 $('vel').textContent=['vx','vy','vz'].map(k=>f(g('stateEstimate.'+k))).join(', ')+' m/s';$('att').textContent=f(g('stateEstimate.roll'),1)+'° / '+f(g('stateEstimate.pitch'),1)+'°';
 $('tgt').textContent=['x','y','z'].map(k=>f(g('ctrltarget.'+k))).join(', ');
 $('bat').textContent=f(g('pm.vbat'))+' V'+(g('pm.batteryLevel')!=null?` (${g('pm.batteryLevel')} %)`:'');$('pm').textContent=d.pm||'-';
 $('lq').textContent=d.link==null?'-':d.link+' %';$('rssi').textContent=g('radio.rssi')!=null?'-'+g('radio.rssi')+' dBm':'-';
 $('sys').textContent=[g('sys.canfly'),g('sys.isFlying'),g('sys.isTumbled')].map(x=>x==null?'-':x?'yes':'no').join(' / ');
 const m=[1,2,3,4].map(i=>g('motor.m'+i)||0);$('mot').innerHTML=m.map((x,i)=>`<span>M${i+1}</span><div class="bar"><i style="width:${x/655.35}%"></i></div><span>${x}</span>`).join('')
  +`<span>T</span><div class="bar"><i style="width:${(g('stabilizer.thrust')||0)/655.35}%;background:#a371f7"></i></div><span>${f(g('stabilizer.thrust'),0)}</span>`;
 $('con').textContent=(d.console||[]).join('\n');graph(d.hist);
 if(!SEL&&d.groups.kalman)follow('kalman');
 $('groups').innerHTML=Object.entries(d.groups).map(([k,n])=>`<div data-g="${k}" class="${k==SEL?'sel':''}"><b style="font-weight:400">${k}</b><span>${n}${d.params[k]?' · '+d.params[k]+' p':''}</span></div>`).join('');
 if(SEL){const rows=Object.entries(v).filter(([k])=>k.startsWith(SEL+'.')).slice(0,22);let ps={};try{ps=await (await fetch('params?g='+SEL)).json()}catch(e){}
  $('gh').textContent=`${SEL}: ${rows.length} log values, ${Object.keys(ps).length} parameters`;
  $('gv').innerHTML=rows.map(([k,x])=>`<span>${k.slice(SEL.length+1)}</span><span>${x}</span>`).join('')+Object.entries(ps).slice(0,Math.max(0,24-rows.length)).map(([k,x])=>`<span>param ${k}</span><span>${x}</span>`).join('')}}
function follow(g){SEL=g;fetch('follow?g='+g)}
$('groups').onclick=e=>{const r=e.target.closest('[data-g]');if(r)follow(r.dataset.g)};
setInterval(tick,300);tick();
</script></body></html>"""
