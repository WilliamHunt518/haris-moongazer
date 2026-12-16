// Live scene recorder: drives a running HARIS server in real time (no frozen clock) and records the HARIS view.
// Each captured frame keeps its wall-clock time, so the encoded video plays at true speed, or faster where a
// segment was recorded with a speed-up. Used for the per-study clips (studies.js), where the operator's actions
// (review panels, scan requests, adding drones) must happen in the real interface rather than in a replay.
const {Scene,sleep,post:directPost,BASE,FPS}=require('./scene');
// HARIS_GATEWAY=1: BASE is the hosted demo (for example https://haris-moongazer.fly.dev), where a gateway gives each
// browser its own simulator by cookie. Server calls then go through the browser context so they share that cookie,
// scenarios are opened with /play, and the demo banner is hidden.
const GATEWAY=!!process.env.HARIS_GATEWAY;let REQ=null;
// HARIS_MAX_SPEED caps how fast the finished video runs: simulation speed times any speed-up of the recording.
const MAX_SPEED=Number(process.env.HARIS_MAX_SPEED)||Infinity;
// HARIS_REAL_TIME=1 runs every simulation at 1x; a clip that asked for a faster simulation is sped up in the edit
// instead, with an on-screen speed label, and its waits are lengthened to match.
const REAL_TIME=process.env.HARIS_REAL_TIME==='1';
async function post(p,data={}){if(GATEWAY&&REQ){const r=await REQ.post(BASE+p,{form:data});return {ok:r.ok(),status:r.status()};}return directPost(p,data);}
const fs=require('fs');const path=require('path');const {execFileSync}=require('child_process');

// On the hosted demo each new browser would take another player seat (held until it times out), so every clip
// reuses the first one's cookie: one seat for the whole run.
const SEAT_FILE=path.join(require('os').tmpdir(),'haris-gateway-seat.json');
class LiveScene extends Scene{
  constructor(b,name,opts={}){super(b,name,Object.assign({clock:false},GATEWAY&&fs.existsSync(SEAT_FILE)?{storageState:SEAT_FILE}:{},opts));this.times=[];this.speeds=[];this.marks={};this.speed=1;this.t0=null;}
  async init(){await super.init();this.page.on('dialog',d=>d.dismiss().catch(()=>{}));
    if(GATEWAY){REQ=this.ctx.request;await this.ctx.addInitScript({content:'window.addEventListener("DOMContentLoaded",()=>{const s=document.createElement("style");s.textContent="#mg-demo-banner{display:none!important}";document.head.appendChild(s);});'});}
    // The drawn cursor is hidden unless opts.cursor (then the clip shows where the operator points)
    if(!this.opts.cursor) await this.ctx.addInitScript({content:'window.addEventListener("DOMContentLoaded",()=>{const s=document.createElement("style");s.textContent="#mgcur{display:none!important}";document.head.appendChild(s);});'});
    return this;}
  // Load a scenario on the server, open its page and start it. simSpeed: server speed (0.25 to 8).
  async start(file,{simSpeed=null,page=null,startButton=true,before=null}={}){
    this.slow=1;if(REAL_TIME&&simSpeed>1){this.slow=simSpeed;simSpeed=1;}
    if(simSpeed)simSpeed=Math.min(simSpeed,MAX_SPEED);this.sim=simSpeed||1;
    // On the hosted demo, reuse the seat from an earlier clip; if that session has ended, take a new seat with /play
    let reuse=GATEWAY&&!!this.opts.storageState;
    if(reuse){await post('/reset').catch(()=>{});await sleep(300);
      const r=await post('/mode/scenario',{'file-name':file}).catch(()=>({ok:false}));if(!r.ok)reuse=false;}
    if(GATEWAY&&!reuse){ // a new seat; the hosted machine may be asleep: allow it time to wake
      const u=BASE+'/play?scenario='+encodeURIComponent(file);
      await this.page.goto(u,{waitUntil:'domcontentloaded',timeout:120000}).catch(()=>this.page.goto(u,{waitUntil:'domcontentloaded',timeout:120000}));
      // /play may pass through a waking or loading page before the interface: wait for the map itself
      await this.page.waitForSelector('#map_canvas',{state:'attached',timeout:150000}).catch(async e=>{
        throw new Error('no HARIS page at '+this.page.url()+': '+((await this.page.textContent('body').catch(()=>''))||'').slice(0,200));});
      await this.page.waitForLoadState('load',{timeout:60000}).catch(()=>{});await sleep(3000);
      await this.ctx.storageState({path:SEAT_FILE}).catch(()=>{}); // keep the seat for the next clip, even if this one fails
      if(simSpeed)await post('/mode/timing',{speed:simSpeed});}
    else{
    if(!reuse){await post('/reset');await sleep(300);
      const r=await post('/mode/scenario',{'file-name':file});if(!r.ok)throw new Error('cannot load '+file);}
    if(simSpeed)await post('/mode/timing',{speed:simSpeed});
    if(!page){const j=GATEWAY&&REQ?await (await REQ.get(BASE+'/mode/page')).json():await (await fetch(BASE+'/mode/page')).json();page=j.page||'sandbox.html';}
    await this.page.goto(BASE+'/'+page);await sleep(2500);}
    if(before)await before(this);
    await this.overlay();this.shown=null;
    // opts.satellite: Google's satellite imagery instead of the road map
    if(this.opts.satellite)await this.page.evaluate(()=>{const m=(window.$&&$('#map_canvas').gmap?$('#map_canvas').gmap('get','map'):null)||(window.__mgMaps||[])[0];if(m)m.setMapTypeId('satellite');}).catch(()=>{});if(this.slow>1)this.setSpeed(Math.max(this.speed,Math.min(this.slow,2)));else this.setSpeed(this.speed);
    if(startButton){await this.page.click('text=Start Scenario',{timeout:8000}).catch(()=>post('/mode/scenario/start'));}
    await sleep(800);this.started=true;
  }
  // Move the drawn cursor (and the mouse) to x,y over `sec` seconds of recording
  async glide(x,y,sec=1.0){const x0=this.cx<0?x+160:this.cx,y0=this.cy<0?y+120:this.cy;
    await this.rec(sec,async t=>{const k=Math.min(1,t/sec),e=k<.5?2*k*k:1-Math.pow(-2*k+2,2)/2;await this.cursor(x0+(x-x0)*e,y0+(y-y0)*e);});
    await this.cursor(x,y);}
  // Show a press at the cursor; fn performs the click itself (a real click, or a scripted one)
  async tap(fn){await this.rec(0.25);await this.cursor(this.cx,this.cy,true);await this.rec(0.25);if(fn)await fn();else await this.page.mouse.click(this.cx,this.cy);
    await this.rec(0.35);await this.cursor(this.cx,this.cy,false);}
  // The visible match only: some controls (the scout popup's buttons) also exist as hidden templates
  async clickOn(sel,sec=1.0){const v=sel+' >> visible=true';const bb=await this.page.locator(v).first().boundingBox({timeout:3000});if(!bb)throw new Error('no box '+sel);const x=bb.x+bb.width/2,y=bb.y+bb.height/2;await this.glide(x,y,sec);await this.tap(()=>this.page.click(v,{timeout:3000}).catch(()=>{}));}
  // Drag the map from x1,y1 to x2,y2 over `sec` seconds, as a person panning
  async dragMap(x1,y1,x2,y2,sec=1.0){await this.glide(x1,y1,0.5);await this.page.mouse.down();await this.cursor(x1,y1,true);
    await this.rec(sec,async t=>{const k=Math.min(1,t/sec),e=k<.5?2*k*k:1-Math.pow(-2*k+2,2)/2;const x=x1+(x2-x1)*e,y=y1+(y2-y1)*e;
      await this.page.mouse.move(x,y);await this.cursor(x,y,true);});
    await this.page.mouse.up();await this.cursor(x2,y2,false);await this.rec(0.2);}
  async close(){if(GATEWAY)await this.ctx.storageState({path:SEAT_FILE}).catch(()=>{});await super.close();}
  async timing(speed){if(REAL_TIME){this.setSpeed(speed);return;}speed=Math.min(speed,MAX_SPEED);this.sim=speed;await post('/mode/timing',{speed});}
  setSpeed(x){this.speed=Math.max(1,Math.min(x,MAX_SPEED/(this.sim||1)));const v=this.speed*(this.sim||1);
    if(this.page&&v!==this.shown){this.shown=v;this.page.evaluate(v=>window.__mgSpeed&&window.__mgSpeed(v),v).catch(()=>{});}}
  mark(name){this.marks[name]=this.outTime();}
  outTime(){let t=0;for(let i=1;i<this.times.length;i++)t+=(this.times[i]-this.times[i-1])/1000/this.speeds[i];return t;}
  async frame(){
    // The context's device scale already makes the page 1920 px wide, so no clip (which forces a slower re-render)
    // A capture can stall while the page reloads itself: give up on that frame after 3 s
    let r=await Promise.race([this.cdp.send('Page.captureScreenshot',{format:'jpeg',quality:90}),sleep(3000).then(()=>null)]).catch(e=>{console.log('capture error',String(e).slice(0,120));return null;});
    if(!r){this.stalls=(this.stalls||0)+1;console.log('capture stalled');
      try{this.cdp=await this.ctx.newCDPSession(this.page);}catch(e){}
      return;}
    this.times.push(Date.now()+(this.toff||0));this.speeds.push(this.speed);
    fs.writeFileSync(path.join(this.dir,String(this.n++).padStart(6,'0')+'.jpg'),Buffer.from(r.data,'base64'));
  }
  // Record for `sec` wall seconds; fn(elapsedSec) runs before each frame and may act on the page.
  async rec(sec,fn){const t0=Date.now();let next=t0;
    while(Date.now()-t0<sec*1000){if(fn)await fn((Date.now()-t0)/1000);await this.frame();
      next+=1000/FPS;const w=next-Date.now();if(w>0)await sleep(w);else next=Date.now();}}
  // Hold the current view for `sec` seconds of output, as if the video were paused (the simulation runs on meanwhile,
  // but only for the moment a capture takes)
  async hold(sec){await this.frame();this.toff=(this.toff||0)+sec*1000*this.speed;}
  // Record until cond() is true (checked about every frame) or `max` seconds pass.
  async recUntil(cond,max=60){max*=this.slow||1;const t0=Date.now();while(Date.now()-t0<max*1000){if(await cond())return true;await this.rec(0.25);}return false;}
  // Encode to H.264 1080p30, each frame shown for its real duration divided by its segment's speed-up.
  encode(out){
    const list=path.join(this.dir,'list.txt');let s='';
    for(let i=0;i<this.n;i++){const f=String(i).padStart(6,'0')+'.jpg';
      const d=i+1<this.n?(this.times[i+1]-this.times[i])/1000/this.speeds[i+1]:1/FPS;
      if(d>0.6&&i+1<this.n)console.log('long frame: '+d.toFixed(2)+' s shown at frame '+i+' (the script stopped recording while it waited)');
      s+=`file '${f}'\nduration ${Math.max(d,0.001).toFixed(4)}\n`;}
    s+=`file '${String(this.n-1).padStart(6,'0')}.jpg'\n`;fs.writeFileSync(list,s);
    execFileSync('ffmpeg',['-y','-loglevel','error','-f','concat','-safe','0','-i',list,'-vf','fps=30,scale=1920:1080,format=yuv420p',
      '-c:v','libx264','-preset','slow','-crf','18','-r','30','-movflags','+faststart',out]);
    fs.writeFileSync(out.replace(/\.mp4$/,'.marks.json'),JSON.stringify({marks:this.marks,duration:this.outTime()},null,1));
    return out;
  }
}
// The hosted demo sometimes answers with an HTML error page for a moment (a busy proxy or a slow simulator): try again,
// and fall back to the last good state rather than abandon a long clip
let LAST_STATE=null;
async function state(){for(let i=0;i<5;i++){try{const t=GATEWAY&&REQ?await (await REQ.get(BASE+'/state.json')).text():await (await fetch(BASE+'/state.json')).text();
    try{LAST_STATE=JSON.parse(t);}catch(e){e.body=t;throw e;}return LAST_STATE;}catch(e){if(i===0)console.log('state.json: not JSON, retrying',String(e).slice(0,80),String(e.body||'').replace(/<[^>]*>/g,' ').replace(/\s+/g,' ').slice(0,300));await sleep(800);}}
  if(LAST_STATE)return LAST_STATE;throw new Error('state.json unavailable');}
module.exports={LiveScene,state,post,sleep,BASE};
