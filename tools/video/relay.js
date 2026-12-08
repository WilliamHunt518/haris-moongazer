// Relay Rescue demo video: both players' screens of one live two-player game, cut together.
//   node relay.js            (server running with RelayRescue.json available; writes $HARIS_VIDEO_OUT/relay_raw.mp4)
// The strategic screen opens the lobby, shows the practice round, then starts "Both roles on this computer", which
// opens the tactical screen in a second tab. The script plays the on-screen moves through the real interface;
// relay_bot.js plays everything off screen through the same endpoints, so the game keeps moving. Only the screen in
// view is recorded; cut() drops the time between shots, and setSpeed() fast-forwards with an on-screen label.
const {browser}=require('./scene');
const {LiveScene,sleep,BASE}=require('./live');
const {Bot,TYPES}=require('./relay_bot');
const path=require('path');
const OUT=process.env.HARIS_VIDEO_OUT||path.join(__dirname,'out');
const FPS=30;
const VP={width:1600,height:900};
const EXTRA_CSS=`
#mgcap{max-width:520px;left:22px;bottom:22px}
#mgcap b{font-size:24px}#mgcap span{font-size:17px}
.st-map-note{display:none!important}
body.mg-tac #mgcap{left:auto;right:22px}
#mgflip{position:fixed;z-index:99998;left:50%;top:50%;transform:translate(-50%,-50%);padding:18px 34px;border-radius:14px;
  font:800 34px/1.1 "Segoe UI",system-ui,Roboto,Arial,sans-serif;letter-spacing:1px;color:#fff;background:rgba(2,6,23,.86);
  border:3px solid var(--c,#22d3ee);box-shadow:0 10px 40px rgba(0,0,0,.5);opacity:0;pointer-events:none;text-align:center}
#mgflip small{display:block;font-size:18px;font-weight:500;letter-spacing:0;color:#cbd5e1;margin-top:6px}`;

class Duo extends LiveScene{
  constructor(b){super(b,'relay',{viewport:VP,cursor:true});this.skip=0;this.cutNext=false;this.pages=[];}
  async init(){await super.init();this.track(this.page);return this;}
  track(p){if(!this.pages.includes(p)){this.pages.push(p);p.on('dialog',d=>d.dismiss().catch(()=>{}));
    p.on('pageerror',e=>console.log('page error',String(e).slice(0,160)));}}
  // Point the camera (and the drawn pointer) at another tab
  async use(p){this.track(p);this.page=p;if(!p._cdp)p._cdp=await this.ctx.newCDPSession(p);this.cdp=p._cdp;
    await p.bringToFront().catch(()=>{});await this.dress(p);this.cx=p._cx??-50;this.cy=p._cy??-50;this.shown=null;this.setSpeed(this.speed);}
  async dress(p){if(p._dressed===p.url())return;await p.waitForLoadState('domcontentloaded');
    await p.evaluate(css=>{if(!document.getElementById('mgcap'))window.__mgOverlay(css[0]);
      const st=document.createElement('style');st.textContent=css[1];document.head.appendChild(st);
      if(/view=tactical/.test(location.search))document.body.classList.add('mg-tac');
      if(!document.getElementById('mgflip')){const f=document.createElement('div');f.id='mgflip';document.body.appendChild(f);}},
      [require('fs').readFileSync(path.join(__dirname,'overlay.css'),'utf8'),EXTRA_CSS]);p._dressed=p.url();}
  async cursor(x,y,down){if(this.page){this.page._cx=x;this.page._cy=y;}try{await super.cursor(x,y,down);}catch(e){/* the page is navigating */}}
  // The next frame follows straight on from the last one: the time between is left out of the video
  cut(){this.cutNext=true;}
  async frame(){
    let r=await Promise.race([this.cdp.send('Page.captureScreenshot',{format:'jpeg',quality:90}),sleep(3000).then(()=>null)]).catch(e=>null);
    if(!r){console.log('capture stalled');try{this.cdp=this.page._cdp=await this.ctx.newCDPSession(this.page);}catch(e){}return;}
    let now=Date.now()-this.skip;
    if(this.cutNext&&this.times.length){const last=this.times[this.times.length-1];this.skip+=now-last-1000/FPS;now=last+1000/FPS;}
    this.cutNext=false;this.times.push(now);this.speeds.push(this.speed);
    require('fs').writeFileSync(path.join(this.dir,String(this.n++).padStart(6,'0')+'.jpg'),Buffer.from(r.data,'base64'));
  }
  async say(title,sub){await this.page.evaluate(([a,b])=>{window.__mgCaption(a,b);window.__mgCapOpacity(1);},[title,sub||'']);}
  async unsay(){await this.page.evaluate(()=>window.__mgCapOpacity(0));}
  // A short full-screen label when the camera flips to the other player's screen
  async flip(p,label,sub,colour){await this.unsay().catch(()=>{});this.cut();await this.use(p);
    await p.evaluate(([l,s,c])=>{const f=document.getElementById('mgflip');f.innerHTML=l+(s?'<small>'+s+'</small>':'');f.style.setProperty('--c',c);f.style.opacity=1;},[label,sub||'',colour]);
    await this.rec(1.1);
    await this.rec(0.35,async t=>p.evaluate(o=>{document.getElementById('mgflip').style.opacity=o;},Math.max(0,1-t/0.35)));
    await p.evaluate(()=>{document.getElementById('mgflip').style.opacity=0;});}
  // Press and drag from one point to another, as a person dragging a drone
  async dragTo(x1,y1,x2,y2,sec=0.9){await this.glide(x1,y1,0.55);await this.page.mouse.move(x1,y1);await this.page.mouse.down();await this.cursor(x1,y1,true);await this.rec(0.15);
    await this.rec(sec,async t=>{const k=Math.min(1,t/sec),e=k<.5?2*k*k:1-Math.pow(-2*k+2,2)/2;const x=x1+(x2-x1)*e,y=y1+(y2-y1)*e;
      await this.page.mouse.move(x,y,{steps:1});await this.cursor(x,y,true);});
    await this.page.mouse.move(x2,y2);await this.rec(0.15);await this.page.mouse.up();await this.cursor(x2,y2,false);await this.rec(0.25);}
  // The planner and lists are redrawn every tick, so an element can be replaced between finding and measuring it
  async clickOn(sel,sec=1.0){let bb=null;const v=sel+' >> visible=true';
    for(let i=0;i<8&&!bb;i++){try{const l=this.page.locator(v).first();await l.scrollIntoViewIfNeeded({timeout:1500});bb=await l.boundingBox({timeout:1500});}catch(e){}if(!bb)await sleep(150);}
    if(!bb)throw new Error('no box '+sel);
    const x=bb.x+bb.width/2,y=bb.y+bb.height/2;await this.glide(x,y,sec);
    await this.tap(async()=>{for(let i=0;i<4;i++){try{await this.page.click(v,{timeout:1500});return;}catch(e){}}await this.page.mouse.click(x,y);});}
  async center(sel){let bb=null;for(let i=0;i<8&&!bb;i++){bb=await this.page.locator(sel).first().boundingBox({timeout:1500}).catch(()=>null);if(!bb)await sleep(150);}if(!bb)throw new Error('no box '+sel);return [bb.x+bb.width/2,bb.y+bb.height/2,bb];}
}

const S={strategic:'#22d3ee',tactical:'#f59e0b'};
(async()=>{
  const b=await browser();const s=await new Duo(b).init();
  const strat=s.page;
  await fetch(BASE+'/reset',{method:'POST'}).catch(()=>{});await sleep(300);
  const r=await fetch(BASE+'/mode/scenario',{method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'},body:'file-name=RelayRescue.json'});
  if(!r.ok)throw new Error('cannot load RelayRescue.json');
  await strat.goto(BASE+'/studio.html?view=strategic');await sleep(2500);await s.use(strat);

  // ── 1. The lobby ─────────────────────────────────────────────────────────────────────────────────────────────
  await s.say('Relay Rescue','Two-player drone search and rescue, built on the HARIS server and Studio pages');
  await s.rec(1.1);
  await s.glide(...(await s.center('[data-act=solo-strategic]')).slice(0,2),1.0);await s.rec(0.6);
  await s.say('Play with the AI, or with another person','Matched online, by an invite link, or both roles on one computer');
  await s.glide(...(await s.center('[data-act=match][data-role=either]')).slice(0,2),0.9);await s.rec(1.0);

  // ── 2. The practice round (tactical, against the AI): start it and show the spotlight tour ──────────────────
  await s.glide(...(await s.center('[data-act=solo-tactical]')).slice(0,2),0.9);
  await s.tap(()=>strat.click('[data-act=solo-tactical]'));
  // newGame() navigates this tab to the tactical practice room
  await strat.waitForURL(/room=/,{timeout:10000});await sleep(2000);s.cut();await s.use(strat);
  await s.say('Practice round first','A spotlight tour of the screen, then one mission step by step');
  await s.rec(1.6);
  await s.clickOn('[data-act=practice-start]',0.8);await s.rec(1.2);
  for(let i=0;i<2;i++){ // explaining steps: Next
    const nx=strat.locator('[data-act=tut-next]');if(!(await nx.count()))break;
    await s.rec(i?1.2:1.6);await s.clickOn('[data-act=tut-next]',0.6);
  }
  await s.rec(1.2);
  // Leave the practice for the real game (the round itself is about three minutes)
  await strat.evaluate(()=>{try{sessionStorage.removeItem('relay-next');sessionStorage.setItem('relay-practised',' strategic tactical');sessionStorage.removeItem('relay-room');}catch(e){}});
  await s.unsay();
  await strat.goto(BASE+'/studio.html?view=strategic');await sleep(2500);s.cut();await s.use(strat);

  // ── 3. Both roles on this computer: the tactical screen opens in a second tab ────────────────────────────────
  await s.say('Two players, two screens','Here both roles run on one computer, so we can flip between them');
  await s.rec(1.2);
  const popup=s.ctx.waitForEvent('page');
  await s.clickOn('[data-act=pair]',0.9);
  const tac=await popup;await strat.waitForURL(/room=/,{timeout:10000});
  await sleep(2500);
  const q=new URL(strat.url()).searchParams,qt=new URL(tac.url()).searchParams;
  const room={roomId:q.get('room'),tokens:{strategic:q.get('token'),tactical:qt.get('token')}};
  const bot=new Bot(BASE,room);
  bot.on.strategic=bot.on.tactical=false;bot.askOff=true;
  await s.use(strat);s.cut();await s.rec(1.5);         // the How to play card
  await s.clickOn('[data-act=start]',0.8);await s.rec(0.6);
  if(await strat.locator('[data-act=start]:not([disabled])').count())await s.clickOn('[data-act=start]',0.6);
  await bot.act('tactical',{type:'DUO_START'});
  await s.rec(1.2);
  let loop=true;(async()=>{while(loop){try{await bot.step();}catch(e){console.log('bot',String(e).slice(0,120));}await sleep(700);}})();

  // ── 4. Strategic: the first mission arrives; choose a team (the picker starts empty) and send it ─────────────
  await s.unsay();
  await s.rec(0.8);s.cut();for(let i=0;i<60&&!(await strat.locator('.duo-new').count());i++)await sleep(500);await sleep(600);
  const st0=await bot.state('strategic');const m1=st0.missions[0].id;bot.manual.strategic.add(m1);bot.manual.tactical.add(m1);
  await s.say('Strategic: send a team to each new mission','The team picker starts empty: choose how many of each drone type');
  await s.rec(1.2);
  const need={};for(const t of TYPES)need[t]=Math.max(0,...st0.missions[0].tasks.map(k=>k.need[t]||0));
  for(const t of TYPES)for(let i=0;i<need[t];i++){await s.clickOn(`.duo-new [data-act=inc][data-type=${t}]`,i?0.35:0.6);}
  await s.rec(0.6);
  await s.clickOn('.duo-new [data-act=send]',0.7);await s.rec(1.6);

  // ── 5. Tactical: drag each drone from the dock onto its tasks, then deploy ─────────────────────────────────
  await s.flip(tac,'TACTICAL SCREEN','the other player',S.tactical);
  await s.clickOn(`[data-panel=duoMissions] [data-mission=${m1}]`,0.8);await s.rec(1.0);
  await s.say('Tactical: plan the team','Drag drones from the dock onto tasks. Labels like 1/1F show what each task still needs');
  const plan=async(fast)=>{ // drag every drone onto every task it is needed for (first few at normal speed)
    let st=await bot.state('tactical');const m=st.missions.find(x=>x.id===m1);const team=st.drones.filter(d=>d.missionId===m1);
    const load={};team.forEach(d=>load[d.id]=0);let n=0;
    for(const t of m.tasks.filter(t=>t.status==='pending'))for(const ty of TYPES){
      const picks=team.filter(x=>x.type===ty).sort((a,b)=>load[a.id]-load[b.id]).slice(0,t.need[ty]||0);
      for(const d of picks){load[d.id]++;
        const [x1,y1]=await s.center(`.duo-dock-d[data-drone="${d.id}"]`).catch(()=>[0,0]);
        const [x2,y2]=await s.center(`[data-panel=duoMissionMap] [data-task="${t.id}"]`).catch(()=>[0,0]);
        if(!x1||!x2)continue;
        if(n===2&&fast)s.setSpeed(2.5);
        await s.dragTo(x1,y1,x2,y2,n<3?0.9:0.6);n++;}}
    s.setSpeed(1);};
  await plan(true);
  await s.rec(0.8);
  s.mark('poster');await s.clickOn('.duo-deploy',0.7);await s.rec(1.5);
  await s.say('The timeline shows each drone’s tasks','Flying, waiting for teammates and working. Drones on the same task start together');
  await s.glide(800,780,0.8);await s.rec(1.8);

  // ── 6. Strategic: the partner's screen shows the tactical player's plan ─────────────────────────────────────
  bot.on.strategic=true;bot.on.tactical=true;bot.manual.strategic.delete(m1);   // M1 stays the on-screen tactical mission until its spare drone goes home (step 8)
  await s.flip(strat,'STRATEGIC SCREEN','hub command',S.strategic);
  await s.say('Each player sees the partner’s screen','Bottom right: the tactical player’s mission map, live');
  await s.glide(1380,700,0.9);await s.rec(2.2);
  await s.unsay();
  // Fast-forward: missions arrive, teams go out
  s.setSpeed(6);await s.rec(3.5);s.setSpeed(1);
  await s.rec(0.5);

  // ── 7. A discovered task needs a type the team lacks: tactical asks, strategic answers ─────────────────────
  // Wait (off camera) for a mission whose new task needs a drone type its team does not have
  s.cut();let found=null;const t0=Date.now();
  while(!found&&Date.now()-t0<150000){const st=await bot.state('tactical');
    for(const m of st.missions.filter(m=>m.status==='active')){const team=st.drones.filter(d=>d.missionId===m.id);
      for(const t of m.tasks.filter(t=>t.discovered&&t.status==='pending'))for(const ty of TYPES)if((t.need[ty]||0)>team.filter(d=>d.type===ty).length)found=found||{m:m.id,t:t.id,type:ty};}
    if(!found)await sleep(500);}
  console.log('discovery',found);
  if(found){
    bot.manual.tactical.add(found.m);bot.manual.strategic.add(found.m);
    await s.flip(tac,'TACTICAL SCREEN','',S.tactical);
    await s.clickOn(`[data-panel=duoMissions] [data-mission=${found.m}]`,0.7);await s.rec(0.8);
    await s.say('Missions uncover new tasks','This one needs a drone type the team does not have, so ask your partner');
    await s.rec(1.6);
    await s.clickOn(`.duo-ask[data-act=ask]`,0.8);await s.rec(1.0);
    await s.flip(strat,'STRATEGIC SCREEN','',S.strategic);
    await s.say('The request arrives in red','Pick the nearest drone of that type to send');
    await s.rec(1.4);
    await s.clickOn('.duo-request .duo-cand',0.8);await s.rec(1.4);
    await s.unsay();
    bot.manual.strategic.delete(found.m);
    // Tactical: the drone flies in; plan it onto the new task
    await s.flip(tac,'TACTICAL SCREEN','',S.tactical);
    await s.clickOn(`[data-panel=duoMissions] [data-mission=${found.m}]`,0.5).catch(()=>{});
    s.setSpeed(6);await s.recUntil(async()=>{const st=await bot.state('tactical');return st.drones.some(d=>d.missionId===found.m&&d.type===found.type&&d.state!=='flying');},40);s.setSpeed(1);
    const st=await bot.state('tactical');const d=st.drones.find(d=>d.missionId===found.m&&d.type===found.type);
    if(d){const a=await s.center(`.duo-dock-d[data-drone="${d.id}"]`).catch(()=>null),b2=await s.center(`[data-panel=duoMissionMap] [data-task="${found.t}"]`).catch(()=>null);
      if(a&&b2){await s.dragTo(a[0],a[1],b2[0],b2[1],0.9);}}
    await s.rec(0.6);await s.clickOn('.duo-deploy',0.6).catch(()=>{});await s.rec(1.0);
    if(found.m!==m1)bot.manual.tactical.delete(found.m);
  }
  bot.askOff=false;

  // ── 8. Tactical: send a spare drone home, and tell the partner ─────────────────────────────────────────────
  // Find a drone of the selected mission that no pending task needs
  const spare=async()=>{const st=await bot.state('tactical');
    const ms=st.missions.filter(m=>m.status==='active').sort((a,b)=>bot.manual.tactical.has(b.id)-bot.manual.tactical.has(a.id));
    for(const m of ms)for(const d of st.drones.filter(d=>d.missionId===m.id&&d.state!=='working'&&d.state!=='flying'))
      if(!m.tasks.some(t=>t.status!=='completed'&&t.need[d.type]))return {m:m.id,d:d.id};return null;};
  let sp=await spare();const t1=Date.now();if(!sp){s.cut();while(!sp&&Date.now()-t1<60000){await sleep(700);sp=await spare();}}
  if(sp){bot.manual.tactical.add(sp.m);
    await s.clickOn(`[data-panel=duoMissions] [data-mission=${sp.m}]`,0.7);await s.rec(0.8);
    await s.say('Done with a drone? Send it home','Drag it onto Return to hub, so your partner can use it again');
    const a=await s.center(`.duo-dock-d[data-drone="${sp.d}"]`).catch(()=>null),h=await s.center('.duo-home').catch(()=>null);
    if(a&&h)await s.dragTo(a[0],a[1],h[0],h[1],1.0);
    await s.rec(0.6);
    await s.clickOn('button:has-text("Sending drones home")',0.8);await s.rec(1.0);
    bot.manual.tactical.clear();
    await s.flip(strat,'STRATEGIC SCREEN','',S.strategic);
    await s.say('Quick messages','Four set phrases per role keep the two players in step, with no free text');
    await s.rec(2.0);
  }

  // ── 9. Fast-forward to the end of the game ──────────────────────────────────────────────────────────────────
  await s.unsay();s.setSpeed(8);await s.rec(4.0);s.setSpeed(1);
  s.cut();
  await (async()=>{while(true){const st=await bot.state('strategic');if(st.phase!=='playing'||st.duration-st.t<9)return;await sleep(1000);}})();
  await s.say('Six minutes per game','');s.setSpeed(2);
  await s.recUntil(async()=>(await bot.state('strategic')).phase==='ended',20);s.setSpeed(1);
  loop=false;
  await s.rec(1.0);
  // ── 10. Three questions, then the results and the leaderboard ──────────────────────────────────────────────
  await s.say('Three quick questions, then the results','Team score, how it compares with other teams, and a leaderboard');
  for(const [k,v] of [['trust',5],['understanding',6],['demand',4]]){
    const sel=`.duo-lk[data-q=${k}][data-v="${v}"]`;if(await strat.locator(sel).count())await s.clickOn(sel,0.5);}
  if(!(await strat.locator('.duo-lk.on').count())){ // question keys differ: answer the first row of each scale
    const rows=await strat.locator('.duo-q').count();for(let i=0;i<rows;i++)await s.clickOn(`.duo-q:nth-of-type(${i+2}) .duo-lk:nth-child(5)`,0.5).catch(()=>{});}
  await s.rec(0.4);
  await s.clickOn('[data-act=submit]',0.7);await s.rec(1.0);
  await tac.click('[data-act=skip]').catch(()=>{});
  await s.glide(800,420,1.0);await s.rec(3.0);
  await s.unsay();
  s.encode(path.join(OUT,'relay_raw.mp4'));
  console.log('frames',s.n,'duration',s.outTime().toFixed(1));
  await b.close();
})().catch(e=>{console.error(e);process.exit(1);});
