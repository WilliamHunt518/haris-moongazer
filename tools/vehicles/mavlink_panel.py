#!/usr/bin/env python3
"""A browser panel showing everything one MAVLink drone (ArduPilot or PX4) sends: flight state, attitude, position,
battery, GPS, estimator health, RC channels, motor outputs, vibration, live graphs, and every message with its rate.

It only listens, so it can sit on a copy of a ground station's link. Needs pymavlink.

  python tools/vehicles/mavlink_panel.py --connect udpin:127.0.0.1:14580 --port 8100 --name Alpha
  then open http://localhost:8100
"""
import argparse, json, math, threading, time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from pymavlink import mavutil

M = mavutil.mavlink
PX4_MAIN = {1: "MANUAL", 2: "ALTITUDE", 3: "POSITION", 4: "AUTO", 5: "ACRO", 6: "OFFBOARD", 7: "STABILIZED"}
PX4_AUTO = {2: "TAKEOFF", 3: "HOLD", 4: "MISSION", 5: "RTL", 6: "LAND"}
EKF_BITS = ["attitude", "vel horiz", "vel vert", "pos horiz rel", "pos horiz abs", "pos vert abs", "pos vert agl",
            "const pos", "pred pos horiz rel", "pred pos horiz abs", "gps glitch", "accel error"]


def clean(v):
    if isinstance(v, float):
        return round(v, 4) if math.isfinite(v) else None
    if isinstance(v, list):
        return [clean(i) for i in v]
    return v


class State:
    def __init__(self, name):
        self.lock = threading.Lock()
        self.d = {"name": name, "autopilot": None, "sysid": None, "msgs": {}, "texts": [], "hist": {"alt": [], "speed": [], "climb": []}}
        self.counts, self.t_rate = {}, time.time()

    def update(self, x):
        t, now, d = x.get_type(), time.time(), self.d
        if t == "BAD_DATA" or x.get_srcComponent() != 1:
            return
        if t == "HEARTBEAT" and x.autopilot in (3, 12) and d["sysid"] in (None, x.get_srcSystem()):
            d["sysid"], d["autopilot"] = x.get_srcSystem(), "ArduPilot" if x.autopilot == 3 else "PX4"
            d["armed"] = bool(x.base_mode & 128)
            if x.autopilot == 3:
                d["mode"] = mavutil.mode_mapping_acm.get(x.custom_mode, str(x.custom_mode))
            else:
                main, sub = (x.custom_mode >> 16) & 0xFF, (x.custom_mode >> 24) & 0xFF
                d["mode"] = PX4_AUTO.get(sub, "AUTO") if main == 4 else PX4_MAIN.get(main, str(main))
        if x.get_srcSystem() != d["sysid"]:
            return
        self.counts[t] = self.counts.get(t, 0) + 1
        f = x.to_dict(); f.pop("mavpackettype", None)
        if t == "STATUSTEXT":
            d["texts"] = ([time.strftime("%H:%M:%S") + "  " + x.text] + d["texts"])[:8]
        else:
            m = d["msgs"].setdefault(t, {"rate": 0})
            m["fields"] = {k: clean(v) for k, v in f.items()
                           if not isinstance(v, (bytes, bytearray)) and not (isinstance(v, list) and len(v) > 24)}
        if t == "VFR_HUD":
            for k, v in (("alt", x.alt), ("speed", x.groundspeed), ("climb", x.climb)):
                h = d["hist"][k]; h.append(round(v, 2))
                del h[:-240]
        if now - self.t_rate >= 2:
            for k, n in self.counts.items():
                if k in d["msgs"]:
                    d["msgs"][k]["rate"] = round(n / (now - self.t_rate), 1)
            self.counts, self.t_rate = {}, now

    def json(self):
        with self.lock:
            return json.dumps(self.d)


PAGE = r"""<!doctype html><html><head><meta charset="utf-8"><title>Drone</title><style>
:root{--bg:#0d1117;--card:#161b22;--line:#30363d;--txt:#c9d1d9;--dim:#8b949e;--acc:#79c0ff;--ok:#3fb950;--warn:#d29922;--bad:#f85149}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--txt);font:13px/1.35 Inter,system-ui,sans-serif;padding:12px;overflow:hidden}
h1{margin:0;font-size:24px;font-weight:600}.sub{color:var(--dim);font-size:13px}.row{display:flex;gap:10px}.col{flex:1;min-width:0}
.card{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:9px 11px;margin-bottom:10px}
.card h2{margin:0 0 6px;font-size:11px;letter-spacing:.08em;text-transform:uppercase;color:var(--dim);font-weight:600}
.kv{display:grid;grid-template-columns:auto 1fr;gap:2px 10px}.kv span:nth-child(odd){color:var(--dim)}.kv span:nth-child(even){text-align:right;font-variant-numeric:tabular-nums}
.big{font-size:20px;font-weight:600;font-variant-numeric:tabular-nums}.pill{display:inline-block;padding:2px 9px;border-radius:99px;font-weight:600;font-size:12px}
.bars{display:grid;grid-template-columns:28px 1fr 42px;gap:3px 6px;align-items:center;font-size:11px;font-variant-numeric:tabular-nums}
.bar{height:9px;background:#21262d;border-radius:3px;position:relative;overflow:hidden}.bar i{position:absolute;top:0;bottom:0;background:var(--acc);border-radius:3px}
.bar.mid i{background:#a371f7}canvas{width:100%;height:58px;display:block}
table{width:100%;border-collapse:collapse;font-size:11px;font-variant-numeric:tabular-nums}td{padding:1px 4px;border-bottom:1px solid #21262d;white-space:nowrap}td:last-child{text-align:right;color:var(--dim)}
.flags span{display:inline-block;margin:2px 4px 2px 0;padding:1px 6px;border-radius:4px;font-size:11px;background:#21262d;color:var(--dim)}.flags span.on{background:#12361f;color:var(--ok)}
.msgs{display:grid;grid-template-columns:1fr 1fr;gap:0 8px;font-size:10.5px;font-variant-numeric:tabular-nums}
.msgs div{display:flex;justify-content:space-between;padding:1px 4px;border-bottom:1px solid #21262d;cursor:pointer;white-space:nowrap;overflow:hidden}
.msgs div b{font-weight:400;overflow:hidden;text-overflow:ellipsis}.msgs div span{color:var(--dim);margin-left:6px}.msgs div.sel{background:#1f3a5f}
.fields{font-size:11px}.fields span:nth-child(even){overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.texts{font:11px/1.4 ui-monospace,monospace;color:var(--dim);white-space:pre;overflow:hidden}
</style></head><body>
<div class="row" style="align-items:flex-end;margin-bottom:10px"><div class="col"><h1 id="name">-</h1><div class="sub" id="sub">waiting for the drone</div></div>
<div style="text-align:right"><span class="pill" id="mode">-</span> <span class="pill" id="armed">-</span></div></div>
<div class="row">
 <div class="col">
  <div class="card"><h2>Flight</h2><div class="row"><div class="col"><div class="sub">Height</div><div class="big" id="alt">-</div></div><div class="col"><div class="sub">Ground speed</div><div class="big" id="gs">-</div></div><div class="col"><div class="sub">Heading</div><div class="big" id="hdg">-</div></div></div>
   <div class="kv" style="margin-top:6px"><span>Climb</span><span id="climb">-</span><span>Roll / pitch / yaw</span><span id="att">-</span><span>Throttle</span><span id="thr">-</span><span>Position</span><span id="pos">-</span></div></div>
  <div class="card"><h2>Height (m) and speed (m/s), last 60 s</h2><canvas id="g"></canvas></div>
  <div class="card"><h2>Power and GPS</h2><div class="kv"><span>Battery</span><span id="bat">-</span><span>Voltage / current</span><span id="volt">-</span><span>GPS</span><span id="gps">-</span><span>HDOP / VDOP</span><span id="dop">-</span><span>CPU load</span><span id="cpu">-</span><span>Vibration x / y / z</span><span id="vib">-</span></div></div>
  <div class="card"><h2>Position estimate</h2><div class="flags" id="ekf"></div></div>
  <div class="card"><h2>Messages from the drone</h2><div class="texts" id="texts"></div></div>
  <div class="card"><h2 id="selname">Message fields</h2><div class="kv fields" id="sel"></div></div>
 </div>
 <div class="col">
  <div class="card"><h2>RC channels <span style="text-transform:none">(µs)</span></h2><div class="bars" id="rc"></div></div>
  <div class="card"><h2>Motor outputs <span style="text-transform:none">(µs)</span></h2><div class="bars" id="servo"></div></div>
  <div class="card"><h2>Every message, live (click one to see its fields)</h2><div class="msgs" id="msgs"></div></div>
 </div>
</div>
<script>
const $=id=>document.getElementById(id),f=(v,d=1)=>v==null||isNaN(v)?'-':(+v).toFixed(d);
function bars(el,vals){el.innerHTML='';vals.forEach((v,i)=>{const p=Math.max(0,Math.min(1,(v-900)/1200));el.insertAdjacentHTML('beforeend',`<span>${i+1}</span><div class="bar ${Math.abs(v-1500)<40?'mid':''}"><i style="left:0;width:${p*100}%"></i></div><span>${v||'-'}</span>`)})}
function graph(h){const c=$('g'),x=c.getContext('2d'),W=c.width=c.clientWidth*2,H=c.height=116;x.clearRect(0,0,W,H);
 [['alt','#79c0ff',40],['speed','#3fb950',15]].forEach(([k,col,max])=>{const a=h[k]||[];if(a.length<2)return;x.strokeStyle=col;x.lineWidth=3;x.beginPath();
 a.forEach((v,i)=>{const px=i/(240-1)*W,py=H-4-(v/max)*(H-8);i?x.lineTo(px,py):x.moveTo(px,py)});x.stroke()})}
async function tick(){let d;try{d=await (await fetch('state')).json()}catch(e){return}const m=d.msgs,g=t=>(m[t]||{}).fields||{};
 $('name').textContent=d.name;$('sub').textContent=d.autopilot?`${d.autopilot} · system ${d.sysid}`:'waiting for the drone';
 $('mode').textContent=d.mode||'-';$('mode').style.background='#1f3a5f';$('armed').textContent=d.armed?'ARMED':'DISARMED';$('armed').style.background=d.armed?'#5a1e1e':'#21262d';
 const v=g('VFR_HUD'),a=g('ATTITUDE'),p=g('GLOBAL_POSITION_INT'),s=g('SYS_STATUS'),b=g('BATTERY_STATUS'),gp=g('GPS_RAW_INT'),vb=g('VIBRATION');
 $('alt').textContent=f(p.relative_alt/1000)+' m';$('gs').textContent=f(v.groundspeed)+' m/s';$('hdg').textContent=f(v.heading,0)+'°';$('climb').textContent=f(v.climb)+' m/s';
 $('att').textContent=[a.roll,a.pitch,a.yaw].map(r=>f(r*57.3,1)+'°').join(' / ');$('thr').textContent=(v.throttle??'-')+' %';$('pos').textContent=p.lat?f(p.lat/1e7,6)+', '+f(p.lon/1e7,6):'-';
 $('bat').textContent=(s.battery_remaining??'-')+' %';$('volt').textContent=f(s.voltage_battery/1000,2)+' V / '+f(s.current_battery/100,1)+' A';
 $('gps').textContent=gp.fix_type!=null?`fix ${gp.fix_type}, ${gp.satellites_visible} satellites`:'-';$('dop').textContent=f(gp.eph/100,2)+' / '+f(gp.epv/100,2);$('cpu').textContent=f(s.load/10,1)+' %';
 $('vib').textContent=[vb.vibration_x,vb.vibration_y,vb.vibration_z].map(z=>f(z,2)).join(' / ');
 const ek=g('EKF_STATUS_REPORT').flags??g('ESTIMATOR_STATUS').flags;$('ekf').innerHTML=EKF.map((n,i)=>`<span class="${ek&(1<<i)?'on':''}">${n}</span>`).join('');
 const rc=g('RC_CHANNELS');if(rc.chancount)bars($('rc'),Array.from({length:Math.min(16,rc.chancount)},(_,i)=>rc['chan'+(i+1)+'_raw']||0));else $('rc').innerHTML='<span style="grid-column:1/4;color:var(--dim)">No radio connected to this drone</span>';
 const so=g('SERVO_OUTPUT_RAW'),ac=g('ACTUATOR_OUTPUT_STATUS');if(so.servo1_raw!=null)bars($('servo'),Array.from({length:8},(_,i)=>so['servo'+(i+1)+'_raw']||0));
 else if(ac.actuator)bars($('servo'),ac.actuator.slice(0,Math.max(4,ac.active||0)).map(Math.round));else $('servo').innerHTML='<span style="grid-column:1/4;color:var(--dim)">Not sent by this drone</span>';
 $('texts').textContent=(d.texts||[]).join('\n');graph(d.hist);
 $('msgs').innerHTML=Object.keys(m).sort().map(k=>`<div data-k="${k}" class="${k==SEL?'sel':''}"><b>${k}</b><span>${m[k].rate>=10?Math.round(m[k].rate):m[k].rate} Hz</span></div>`).join('');
 const sf=(m[SEL]||{}).fields||{};$('selname').textContent=SEL+' fields';
 $('sel').innerHTML=Object.entries(sf).slice(0,24).map(([k,v])=>`<span>${k}</span><span>${Array.isArray(v)?v.slice(0,8).join(', '):v}</span>`).join('')}
let SEL=new URLSearchParams(location.search).get('msg')||'ATTITUDE';
$('msgs').onclick=e=>{const r=e.target.closest('[data-k]');if(r){SEL=r.dataset.k;tick()}};
const EKF=__EKF__;setInterval(tick,250);tick();
</script></body></html>"""


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--connect", required=True, help="pymavlink address to listen on, e.g. udpin:127.0.0.1:14580")
    ap.add_argument("--port", type=int, default=8100)
    ap.add_argument("--name", default="Drone")
    a = ap.parse_args()
    st = State(a.name)
    conn = mavutil.mavlink_connection(a.connect, source_system=254, source_component=191)

    def read():
        while True:
            x = conn.recv_match(blocking=True, timeout=1)
            if x:
                with st.lock:
                    st.update(x)
    threading.Thread(target=read, daemon=True).start()
    page = PAGE.replace("__EKF__", json.dumps(EKF_BITS)).encode()

    class H(BaseHTTPRequestHandler):
        def do_GET(self):
            body, kind = (st.json().encode(), "application/json") if self.path.startswith("/state") else (page, "text/html")
            self.send_response(200); self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store"); self.end_headers(); self.wfile.write(body)

        def log_message(self, *args):
            pass
    print("panel for %s on http://localhost:%d" % (a.name, a.port), flush=True)
    ThreadingHTTPServer(("127.0.0.1", a.port), H).serve_forever()


if __name__ == "__main__":
    main()
