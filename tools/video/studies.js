// Per-study clips for the demo pages and Will's paper pages: node studies.js <clip> [...]
// Each clip drives the real interface on a running server (live.js) and writes <paper-id>-<clip>.mp4 (1080p30) and a
// .marks.json with the moments used for posters and loops (see make_studies.sh). Clip names: see CLIPS at the end.
const {browser}=require('./scene');
const {LiveScene,state,post,sleep}=require('./live');
const fs=require('fs');const path=require('path');
const OUT=process.env.HARIS_STUDY_OUT||path.join(__dirname,'out','studies');fs.mkdirSync(OUT,{recursive:true});
const VP={width:1280,height:720};

// Every study ran on the interface before Moongazer, so its clips use the classic look (original plane icons and
// styling). HARIS_STUDY_LOOK=modern records them in the Moongazer look instead.
const LOOK=process.env.HARIS_STUDY_LOOK||'classic';
// Every clip shows the operator's pointer, so viewers can see each click
async function scene(b,name,vp=VP,opts={}){return new LiveScene(b,name,Object.assign({viewport:vp,look:LOOK,cursor:true},opts)).init();}
// Move the pointer to an element and click it
async function clickEl(s,loc,sec=1.0){const bb=await loc.boundingBox({timeout:5000});if(!bb)throw new Error('no box');
  await s.glide(bb.x+bb.width/2,bb.y+bb.height/2,sec);await s.tap(()=>loc.click({timeout:3000}).catch(()=>{}));}
const ep=async()=>(await state()).episode||{};
const val=(s,js,arg)=>s.page.evaluate(js,arg);
// The main map, with or without a Maps key
const GM="(window.$&&$('#map_canvas').gmap?$('#map_canvas').gmap('get','map'):(window.__mgMaps||[])[0])";
async function fitTo(s,pts,pad={top:40,left:40,bottom:40,right:40}){
  await s.page.evaluate(([pts,pad,GM])=>{const m=eval(GM);if(!m||!pts.length)return;const B=new google.maps.LatLngBounds();
    pts.forEach(p=>B.extend(new google.maps.LatLng(p[0],p[1])));
    if(pad==='center'){m.setCenter(B.getCenter());return;}
    m.fitBounds(B,pad);},[pts,pad,GM]);await sleep(600);}
async function zoomBy(s,dz,dx=0,dy=0){await s.page.waitForFunction(GM=>{try{return !!eval(GM);}catch(e){return false;}},GM,{timeout:15000}).catch(()=>{});
  const ok=await s.page.evaluate(([dz,dx,dy,GM])=>{const m=eval(GM);if(!m||m.getZoom()==null)return false;m.setZoom(m.getZoom()+dz);if(dx||dy)m.panBy(dx,dy);return true;},[dz,dx,dy,GM]).catch(()=>false);
  if(!ok)console.log('zoomBy: map not ready');await sleep(500);}
const ll=o=>[o.coordinate.latitude,o.coordinate.longitude];

// ---- Swarm size and workload (AHFE 2026) --------------------------------------------------------------------------
async function swarmView(s){
  // The study's fixed view, nudged so the flock stays on screen as the leader flies east
  await val(s,GM=>{const m=eval(GM);if(m)m.panBy(170,0);},GM);
}
async function answerReview(s,colour,wl,conf){
  await s.rec(1.2);
  if(colour){await s.page.check(`input[name=ep_colour][value=${colour}]`,{force:true});await s.rec(1.0);}
  await s.page.check(`input[name=ep_workload][value="${wl}"]`,{force:true});await s.rec(0.9);
  await s.page.check(`input[name=ep_performance][value="${conf}"]`,{force:true});await s.rec(0.9);
  await s.page.click('#episode_review_submit');
}
// Waits for a running episode, records it with a Space press `pressAfter` s after the disappearance, then answers the
// questionnaire if there is one. Marks deg<i> (disappearance) and review<i>.
async function swarmEpisode(s,i,{pressAfter=1.0,answer=null,degAt}){
  const t0=(await state()).time;let pressed=false;
  await s.recUntil(async()=>{const e=await ep();const into=(await state()).time-t0;
    if(!s.marks['deg'+i]&&into>=degAt)s.mark('deg'+i);
    if(!pressed&&into>=degAt+pressAfter){pressed=true;await s.page.keyboard.press('Space');}
    return e.phase==='review'||e.index!==i;},20);
  if(answer){s.mark('review'+i);await answerReview(s,...answer);
    await s.recUntil(async()=>{const e=await ep();return e.phase!=='review';},6);}
}
async function swarmTask(b){
  const s=await scene(b,'swarm_task');
  await s.start('Demos/SwarmSizeDemo.json',{startButton:false});
  await s.page.click('#start_scenario');
  await s.recUntil(async()=>(await ep()).phase==='running',10);await swarmView(s);
  await swarmEpisode(s,1,{degAt:5,pressAfter:1.1,answer:['yellow',4,6]});   // 12 drones
  await swarmEpisode(s,2,{degAt:4,pressAfter:0.9,answer:['red',3,6]});      // 8 drones
  await s.rec(1.5);
  return s;
}
async function swarmSizeChange(b){
  const s=await scene(b,'swarm_size');
  await s.start('Demos/SwarmSizeChange.json',{startButton:false});
  await s.page.click('#start_scenario');
  await s.recUntil(async()=>(await ep()).phase==='running',10);await swarmView(s);
  await swarmEpisode(s,1,{degAt:5,pressAfter:1.0});     // 8 drones
  await swarmEpisode(s,2,{degAt:4,pressAfter:1.6});     // 20 drones
  await swarmEpisode(s,3,{degAt:5,pressAfter:1.2,answer:['blue',5,5]});     // 12 drones, then the end questionnaire
  await s.rec(1.0);
  return s;
}


// ---- Predictive formal modelling (THRI 2025, HRI 2024) -------------------------------------------------------------
// The parcel delivery mission (40 deliveries, 6 minutes, £2,000). It runs in real time, as in the study (the PRISM
// estimates take several seconds each), and the clip is sped up 4x, so 90 s covers the whole mission.
// plan(st, s) is the operator: it returns 'add', 'remove' or null for the current state.
async function pfmRun(b,name,file,plan,{until=356}={}){
  const s=await scene(b,name);
  await s.start(file,{simSpeed:1});
  s.setSpeed(4);
  const scroll=()=>val(s,()=>{const e=document.querySelector('#remove_agent');if(e)e.scrollIntoView({block:'end'});});
  await scroll();
  await s.recUntil(async()=>{const st=await state();if(!st.inProgress||st.time>=until)return true;
    const act=plan(st);
    if(act){s.counts=s.counts||{};s.counts[act]=(s.counts[act]||0)+1;await scroll();s.setSpeed(1);   // each click plays at real time
      s.mark(act+s.counts[act]);await s.clickOn('#'+act+'_agent',0.9).catch(()=>{});await s.rec(0.8);s.setSpeed(4);}
    return false;},until+30);
  return s;
}
function withPrediction(){let adds=0,removes=0,last=-1e9,est0=null;
  return st=>{const t=st.time,est=st.estimatedCompletionTime,lim=st.timeLimit||360;
    if(adds<3&&t>=6+adds*3){adds++;last=t;return 'add';}          // add drones early
    if(est0===null&&est&&Math.abs(est-540)>0.01)est0=t;            // first estimate in
    if(est0===null||t-last<45||!est)return null;
    // Trim while the estimate says the deliveries finish comfortably in time; add one back if it slips over
    if(removes<2&&est<lim-60){removes++;last=t;return 'remove';}
    if(t<280&&est>lim+15){last=t;return 'add';}
    return null;};}
function withoutPrediction(){let adds=0;
  return st=>{if(adds<3&&st.time>=200+adds*4){adds++;return 'add';}return null;};}
const pfmWith=b=>pfmRun(b,'pfm_with','PFM_SFV.json',withPrediction());
const pfmWithout=b=>pfmRun(b,'pfm_without','PFM_SNV.json',withoutPrediction());


// ---- AAMAS 2023 demo: progressive-resolution scouting ---------------------------------------------------------------
async function scoutStart(s,simSpeed=1){
  await s.start('ScoutingDemo.json',{simSpeed});
  const st=await state();await fitTo(s,st.targets.map(ll),'center');await zoomBy(s,0,0,90);
  await val(s,GM=>{window.__home=eval(GM).getCenter();},GM);
}
async function scoutRun(s,op,until){await s.recUntil(async()=>{const st=await state();if(op)await op();
  return !st.inProgress||st.time>=until;},until+20);}
async function aamasOverview(b){const s=await scene(b,'aamas_overview');await scoutStart(s,1);await scoutRun(s,null,45);return s;}
// A person scouting, with the pointer on screen: quiet stretches play at 2x; when a possible casualty is in view with
// an image still coming in, it plays at 1x while the operator pans to it if needed, opens its blurry image, looks for
// `look` seconds and decides early. Marks open/sharp (the first image) and open<n>/decide<n>.
async function scoutUser(s,{secs=42,until=1e9,maxLevel=7,look=2.5,max=99}={}){const done=new Set();const t0=Date.now();
  while(Date.now()-t0<secs*1000&&done.size<max){const st=await state();if(!st.inProgress||st.time>=until)break;
    const res=(st.scouting&&st.scouting.results)||{};
    const c=(st.targets||[]).filter(t=>t.visible&&!res[t.id]&&!done.has(t.id)&&t.resolutionLevel<=maxLevel&&t.resolutionLevel>=2)
      .sort((a,b)=>a.resolutionLevel-b.resolutionLevel)[0];
    if(!c){s.setSpeed(2);await s.rec(0.5);continue;}
    s.setSpeed(1);
    let p=await mapPx(s,...ll(c));if(!p){await s.rec(0.5);continue;}
    const B=p.box,cx=(B.l+B.r)/2,cy=(B.t+B.b)/2;
    if(p.x<B.l+70||p.x>B.r-70||p.y<B.t+70||p.y>B.b-70){ // off screen: pan towards it
      const dx=Math.max(-380,Math.min(380,cx-p.x)),dy=Math.max(-250,Math.min(250,cy-p.y));
      await s.dragMap(cx-dx/2,cy-dy/2,cx+dx/2,cy+dy/2,1.2);await s.rec(0.3);p=await mapPx(s,...ll(c));if(!p)continue;}
    await s.glide(p.x,p.y-12,1.1);
    await s.tap(()=>s.page.evaluate(id=>{const mk=$('#map_canvas').gmap('get','markers')[id];if(mk)google.maps.event.trigger(mk,'click');},c.id));
    done.add(c.id);await s.rec(0.4);
    if(!(await s.page.$('#scout_popup_canvas'))){continue;}
    if(!s.marks.open){s.mark('open');}s.mark('open'+done.size);await s.rec(look*0.6);if(!s.marks.sharp)s.mark('sharp');await s.rec(look*0.4);
    const real=(st.targets.find(t=>t.id===c.id)||{}).real;
    // a drone may reach the target and close the popup first
    await s.clickOn(real?'#decide_casualty':'#decide_no_casualty',0.9).catch(()=>{});s.mark('decide'+done.size);await s.rec(1.2);}
  s.setSpeed(1);}
async function aamasClassifyEarly(b){const s=await scene(b,'aamas_early');await scoutStart(s,1);await s.rec(1.5);
  await scoutUser(s,{secs:50,maxLevel:5,look:3.5,max:4});await s.rec(1.5);return s;}
async function aamasHumanVsAuto(b){const s=await scene(b,'aamas_hva');
  await scoutStart(s,1);s.mark('human');await scoutUser(s,{secs:120,until:89.5,maxLevel:6,look:2});
  s.setSpeed(2);await scoutRun(s,null,89.5);
  s.setSpeed(1);await s.rec(2.5);s.setSpeed(2);
  await scoutStart(s,1);s.mark('auto');await scoutRun(s,null,89.5);s.setSpeed(1);await s.rec(2.5);return s;}


// ---- Visualisation quality and task density (RO-MAN 2023): the resolution study -----------------------------------
// The operator draws four search areas over Southampton Common and auto-allocates the five drones. The server runs at
// 4x. Scans arrive in the View Scans tab; each is classified, or a high-resolution revisit is requested.
const RES_AREAS=[[50.9246,-1.4075],[50.9322,-1.4128],[50.9334,-1.4044],[50.9245,-1.4122]];
const box=(lat,lng,h=0.0016,w=0.0024)=>[lat+h,lng-w,lat+h,lng+w,lat-h,lng+w,lat-h,lng-w].join(',');
async function resStart(s){
  await s.start('ResolutionStudy_SimpleHigh.json',{simSpeed:1});
  const st=await state();await fitTo(s,st.targets.map(ll),'center');await zoomBy(s,0,0,40);
  await s.rec(1.0);
  for(const [a,c] of RES_AREAS){await post('/tasks/region',{corners:box(a,c)});await s.rec(0.6);}
  s.mark('areas');
  await s.clickOn('text=Run Auto Allocation');await s.rec(1.0);
  await s.clickOn('text=Confirm Allocation');s.mark('allocated');await s.rec(1.0);
}
// Back on the map, pan to a target and point at it, so the drone sent to revisit it can be seen flying there
async function showTarget(s,id){const st=await state();const t=(st.targets||[]).find(x=>x.id===id);if(!t)return;
  await val(s,([GM,lat,lng])=>{eval(GM).panTo(new google.maps.LatLng(lat,lng));},[GM,...ll(t)]);await s.rec(1.2);
  const p=await mapPx(s,...ll(t));if(p)await s.glide(p.x+28,p.y+28,0.9);}
const scanBtn=(s,re)=>s.page.locator('#scans_list button, #scans_list div').filter({hasText:re});
async function openScan(s,re){const b=scanBtn(s,re).last();const id=((await b.textContent())||'').replace(/\(.*$/,'').trim();await clickEl(s,b);return id;}
async function classify(s,id){const st=await state();const t=(st.targets||[]).find(x=>x.id===id);
  await s.clickOn(t&&t.real?'#rev_real':'#rev_false');}
// Real time throughout, except the waits for scans, which play at 2x
const nScans=async()=>Object.keys((await state()).storedImages||{}).length;
async function resSearchClassify(b){const s=await scene(b,'res_search');await resStart(s);
  s.setSpeed(2);await s.recUntil(async()=>(await nScans())>=2,240);s.setSpeed(1);await s.rec(1.0);
  await s.clickOn('text=View Scans');await s.rec(1.0);
  let id=await openScan(s,/\(low\)$/);await s.rec(2.8);s.mark('classify');await classify(s,id);await s.rec(1.5);
  id=await openScan(s,/\(low\)$/);await s.rec(2.5);await classify(s,id);await s.rec(1.5);
  await s.clickOn('text=Monitor');await s.rec(5);return s;}
// The operator acts on the first scan that comes in: opens it, asks for a high-resolution revisit, then goes back to
// the map to watch a drone fly there; when the sharper image arrives, opens it and classifies
async function resHighRes(b){const s=await scene(b,'res_high');await resStart(s);
  s.setSpeed(2);await s.recUntil(async()=>(await nScans())>=1,240);s.setSpeed(1);await s.rec(1.0);
  await s.clickOn('text=View Scans');await s.rec(1.0);
  const id=await openScan(s,/\(low\)$/);s.mark('low');await s.rec(3.0);
  s.mark('request');await s.clickOn('#rev_deep');await s.rec(1.2);
  await s.clickOn('text=Monitor');await s.rec(0.5);await showTarget(s,id);s.mark('dispatch');await s.rec(6);
  s.setSpeed(2);await s.recUntil(async()=>((await state()).deepScannedIds||[]).includes(id),240);
  s.setSpeed(1);await s.rec(1.0);await s.clickOn('text=View Scans');await s.rec(1.0);
  await clickEl(s,scanBtn(s,new RegExp('^\\s*'+id+'\\(high\\)')).first());s.mark('highres');await s.rec(4.5);
  await classify(s,id);await s.rec(2.0);return s;}


// ---- Digital twin (book chapter 2024): the hurricane-response use case ----------------------------------------------
// Five drones and two ground vehicles; the server runs at 4x. Areas are created through the server API, as the
// drawing tools would, then the operator runs the planner and confirms.
const DT_AREAS=[[50.9330,-1.4120],[50.9335,-1.4055],[50.9245,-1.4115],[50.9240,-1.4065]];
const DT_PATROL=[50.9275,-1.4140,50.9275,-1.4050,50.9300,-1.4050,50.9300,-1.4140];
async function fillAllocation(){ // give any task the planner left empty to an idle drone, then confirm
  const st=await state();const busy=new Set(Object.keys(st.allocation||{}));const taken=new Set(Object.values(st.allocation||{}));
  const idle=st.agents.filter(a=>a.type==='standard'&&!busy.has(a.id));
  for(const t of st.tasks||[])if(!taken.has(t.id)&&idle.length)await post('/allocation/allocate',{agentId:idle.shift().id,taskId:t.id});
  await post('/allocation/confirm');}
async function dtStart(s,{fast=false}={}){
  await s.start('Demos/DigitalTwin.json',{simSpeed:4});
  const st=await state();await fitTo(s,st.targets.map(ll),'center');await zoomBy(s,0,0,40);
  await s.rec(fast?0.3:1.0);
  for(const [a,c] of DT_AREAS){await post('/tasks/region',{corners:box(a,c,0.0015,0.0022)});await s.rec(fast?0.2:0.7);}
  await post('/tasks/patrol',{path:DT_PATROL.join(',')});await s.rec(fast?0.3:1.0);s.mark('areas');
  await s.page.click('text=Run Auto Allocation');await s.rec(fast?0.4:1.4);
  await s.page.click('text=Confirm Allocation');await fillAllocation();s.mark('allocated');await s.rec(1.0);
}
async function toggle(s,id){await s.page.click('#'+id);await s.rec(0.2);}
async function dtOperator(b){const s=await scene(b,'dt_operator');await dtStart(s);await s.rec(6);
  s.mark('overlays');await toggle(s,'explored_overlay_toggle');await s.rec(5);
  await toggle(s,'hazard_overlay_toggle');await s.rec(4);
  await toggle(s,'uncertainties_toggle');await s.rec(3.5);
  await toggle(s,'ranges_toggle');await s.rec(4);
  await toggle(s,'ranges_toggle');await toggle(s,'uncertainties_toggle');await s.rec(3);return s;}
const PRIO=['#rev_high','#rev_med','#rev_low'];
async function dtAnalyst(b){const s=await scene(b,'dt_analyst');s.setSpeed(3);await dtStart(s,{fast:true});
  await s.recUntil(async()=>Object.keys((await state()).storedImages||{}).length>=4,90);s.setSpeed(1);
  await s.page.click('text=View Scans');await s.rec(1.2);
  for(let i=0;i<3;i++){const id=await openScan(s,/\(low\)$/);await s.rec(2.6);if(i===0)s.mark('triage');
    const st=await state();const t=(st.targets||[]).find(x=>x.id===id);
    await s.page.click(t&&t.real===false?'#rev_low':PRIO[i%3]).catch(()=>{});await s.rec(1.4);}
  await s.page.click('text=Monitor');await s.rec(4);return s;}
async function dtGround(b){const s=await scene(b,'dt_ground');s.setSpeed(3);await dtStart(s,{fast:true});
  const seen={};let n=0;s.setSpeed(4);   // a long, quiet stretch: shown at 4x
  await s.recUntil(async()=>{const st=await state();if(!st.inProgress||st.time>=290)return true;
    for(const [tid,ref] of Object.entries(st.storedImages||{})){if(seen[tid])continue;seen[tid]=1;
      await post('/review/classify',{ref,priority:[3,2,1][n++%3]});if(n===1)s.mark('firstTriage');}
    return false;},200);
  return s;}

// ---- Adaptive workload (ICRA 2024 workshop) --------------------------------------------------------------------------
// Tasks keep arriving and the operator keeps the drones busy with the planner; the workload slider (standing in for
// the fNIRS measure) switches the map between individual drones and tasks (levels 1-3) and the heatmap (4-5).
// Moving the slider across the heatmap threshold redraws the page: wait for that off camera, so the clip cuts
// straight from one view to the other.
async function setWorkload(s,v,crosses=false){
  const loaded=crosses?s.page.waitForEvent('load',{timeout:15000}).catch(()=>{}):null;
  await Promise.race([s.page.evaluate(v=>{const e=document.getElementById('workload_slider');e.value=v;$(e).trigger('change');},v),sleep(3000)]).catch(()=>{});
  if(crosses){await loaded;console.log('reloaded');await sleep(2500);await s.overlay().catch(()=>{});s.shown=null;s.setSpeed(s.speed);await zoomBy(s,-1);}}
async function adaptiveHeatmap(b){const s=await scene(b,'adaptive');
  await s.start('Demos/AdaptiveWorkload.json',{simSpeed:1});s.setSpeed(2);   // the heatmap is slow to capture
  await zoomBy(s,-1);
  const keep=async()=>{await post('/allocation/auto-allocate');await post('/allocation/confirm');};
  // Wall seconds below; the clip plays them at 2x
  await setWorkload(s,2);await s.rec(2);await keep();
  let last=Date.now();const tick=async()=>{if(Date.now()-last>6000){last=Date.now();await keep();}};
  await s.rec(14,tick);
  await setWorkload(s,3);await s.rec(5,tick);
  await setWorkload(s,4,true);s.mark('heat');await s.rec(12,tick);
  await setWorkload(s,5);await s.rec(10,tick);
  await setWorkload(s,3,true);s.mark('single');await s.rec(12,tick);
  await setWorkload(s,5,true);await s.rec(12,tick);return s;}

// ---- Moongazer site feature clips: an operator at work, in the Moongazer look, with a visible cursor ---------------
// Screen position of a map coordinate, and the map's on-screen box
async function mapPx(s,lat,lng){return s.page.evaluate(([lat,lng,GM])=>{const m=eval(GM);const p=m.getProjection(),b=m.getBounds();if(!p||!b)return null;
  const k=Math.pow(2,m.getZoom());const nw=p.fromLatLngToPoint(new google.maps.LatLng(b.getNorthEast().lat(),b.getSouthWest().lng()));
  const w=p.fromLatLngToPoint(new google.maps.LatLng(lat,lng));const r=m.getDiv().getBoundingClientRect();
  return {x:r.left+(w.x-nw.x)*k,y:r.top+(w.y-nw.y)*k,box:{l:r.left,t:r.top,r:r.right,b:r.bottom}};},[lat,lng,GM]);}
const feature=(b,name,o={})=>scene(b,name,VP,Object.assign({look:'modern',cursor:true},o));
// Scouting: the operator pans to a possible casualty, opens its image while it is still blurry, and decides early
async function featureScoutUser(b){const s=await feature(b,'feature_scout_user',{satellite:true});await scoutStart(s,1);await zoomBy(s,1);
  await s.rec(2);await scoutUser(s,{secs:50});return s;}
// Drone programmer: zoomed in on the swarm; the operator drops new waypoints as it runs and allocates them
// The swarm close-up is zoom 18 and the older programmer clips' whole-area view is 15; this clip is one level out
// from the close-up, so the labels have room
const PROG_ZOOM=-1;
// Allocation is automatic in this scenario: new waypoints are picked up without the operator confirming anything.
// The view sits between the whole-area view of the older programmer clips and a close-up on the swarm.
async function featureProgrammerTasks(b){const s=await feature(b,'feature_programmer',{satellite:true});await s.start('ProggedNoCom.json',{simSpeed:1});
  let st=await state();const pts=st.agents.map(ll);await fitTo(s,pts);await zoomBy(s,PROG_ZOOM);await s.rec(2.5);
  const addWaypoints=async offs=>{await s.clickOn('text=Task Edit',0.6);await s.clickOn('#add_waypoint_task_mode',0.6);
    for(const [ox,oy] of offs){const m=await mapPx(s,...pts[0]);const B=m.box,x=(B.l+B.r)/2+ox,y=(B.t+B.b)/2+oy;
      await s.glide(x,y,0.6);await s.tap();await s.rec(0.3);}
    await s.clickOn('#pan_mode',0.5).catch(()=>{});await s.rec(0.8);};
  await addWaypoints([[-220,-120],[180,-150],[-60,140]]);s.mark('first');await s.rec(7);
  await addWaypoints([[260,90],[-280,60]]);s.mark('second');await s.rec(8);return s;}

// Sea, air and land: short scenarios made for these clips (server/web/scenarios/SeaAirLand/Clips, Lyndhurst), where
// every drone, truck and boat has a job. The operator shows the road and water map, pans, draws one search area over
// each reported casualty and allocates them (one drone each); the drones fly out (sped up, labelled), the operator
// triages every scan, and the trucks and boats drive or sail to them over the terrain. opts.patrols: routes the
// operator then draws for the boats, which patrol them (UseCasePolicy) while they have no casualty to reach.
async function drawArea(s,p,half=95){const m=await mapPx(s,...p);if(!m)return;const B=m.box;
  const l=Math.max(m.x-half*1.25,B.l+12),r=Math.min(m.x+half*1.25,B.r-70),t=Math.max(m.y-half,B.t+12),b=Math.min(m.y+half,B.b-30);
  await s.dragMap(r,b,l,t,1.3);await s.rec(0.5);}   // from the bottom-right corner, clear of the overlay panel
async function drawPatrol(s,pts){const px=[];for(const p of pts)px.push(await mapPx(s,...p));
  for(let i=0;i<px.length;i++){await s.glide(px[i].x,px[i].y,i?0.45:0.7);
    if(i<px.length-1)await s.tap();else await s.tap(()=>s.page.mouse.dblclick(px[i].x,px[i].y));await s.rec(0.15);}
  await s.rec(0.6);}
// opts.reel: the cut for the site's single Sea, air and land video and the page-top backdrop, where the vehicles moving
// are the point: the operator pans, draws the areas and allocates as above, then the scans are triaged off screen while
// the map shows the drones, trucks and boats at work (4x), and the operator zooms in on them part way through.
async function reelMove(s,secs){
  s.setSpeed(4);s.mark('move');const done=new Set();let zoomed=false;const t0=s.outTime();
  // The scenario ends once every report is dealt with, so one is left for later: a false alarm if there is one
  const st0=await state();const all=st0.targets||[];const keep=(all.find(t=>t.real===false)||all[all.length-1]||{}).id;
  await s.recUntil(async()=>{const st=await state();
    for(const [tid,ref] of Object.entries(st.storedImages||{})){if(done.has(tid)||tid===keep)continue;done.add(tid);
      const t=(st.targets||[]).find(x=>x.id===tid);
      await post('/review/classify',t&&t.real===false?{ref,status:false}:{ref,priority:done.size%2?3:2});}
    // once a truck or boat is under way, zoom in (one wheel step) between it and where it is going
    const mv=st.agents.filter(a=>a.type!=='hub'&&/WATER|GROUND/.test(String(a.movement))&&(a.route||[]).length);
    if(!zoomed&&mv.length&&(s._mvAt=s._mvAt||s.outTime())&&s.outTime()-s._mvAt>1.2){zoomed=true;
      const a=mv[0],r=a.route[a.route.length-1],c=[(a.coordinate.latitude+r.latitude)/2,(a.coordinate.longitude+r.longitude)/2];
      const m=await mapPx(s,...c);
      if(m){const B=m.box,x=Math.min(Math.max(m.x,B.l+160),B.r-160),y=Math.min(Math.max(m.y,B.t+160),B.b-120);
        await s.glide(x,y,0.6);s.mark('zoom');await s.page.mouse.wheel(0,-120);await s.rec(0.8);}}
    return s.outTime()-t0>=secs||st.inProgress===false;},secs*8);
  s.mark('end');s.setSpeed(1);return s;}
async function featureSeaAirLand(b,file,{name,satellite=false,pan=[0,0],patrols=[],fp='#rev_med',reel=0}){
  const s=await feature(b,name,{satellite});await s.start(file,{simSpeed:1});
  let st=await state();const tg=(st.targets||[]).map(ll);
  const all=tg.concat(st.agents.map(ll)).concat(patrols.flat());
  await fitTo(s,all,{top:150,left:70,bottom:60,right:150});   // the top-left of the map holds the overlay panel
  // start a little off the area, so the operator's pan brings it into view
  await s.page.evaluate(([dx,dy,GM])=>{const m=eval(GM);if(m)m.panBy(dx,dy);},[pan[0],pan[1],GM]);await sleep(3000);
  await s.rec(1.5);
  // turn on Roads and water (some scenarios already have it on: then the operator turns it off and on again)
  const terrainOn=await s.page.isChecked('#terrain_overlay_toggle').catch(()=>false);
  if(terrainOn&&!reel){await s.clickOn('#terrain_overlay_toggle',0.9);await s.rec(0.8);}
  if(!terrainOn||!reel){await s.clickOn('#terrain_overlay_toggle',0.9);await s.rec(1.2);}s.mark('terrain');
  if(pan[0]||pan[1]){const m=await mapPx(s,...tg[0]);const B=m.box,cx=(B.l+B.r)/2,cy=(B.t+B.b)/2;
    await s.dragMap(cx-pan[0]/2,cy-pan[1]/2,cx+pan[0]/2,cy+pan[1]/2,1.3);await s.rec(0.8);}s.mark('panned');
  await s.clickOn('text=Task Edit',0.7).catch(()=>{});await s.clickOn('#add_region_task_mode',0.7);
  // each area as large as it can be without meeting the next one
  const tpx=[];for(const p of tg)tpx.push(await mapPx(s,...p));let gap=1e9;
  for(let i=0;i<tpx.length;i++)for(let j=i+1;j<tpx.length;j++)gap=Math.min(gap,Math.max(Math.abs(tpx[i].x-tpx[j].x)/1.25,Math.abs(tpx[i].y-tpx[j].y)));
  const half=Math.max(40,Math.min(72,gap*0.45));
  for(const p of tg){await drawArea(s,p,half);if(!s.marks.area1)s.mark('area1');}s.mark('areas');
  await s.clickOn('#pan_mode',0.5).catch(()=>{});
  await s.clickOn('text=Run Auto Allocation',0.8);await s.rec(1.2);
  await s.clickOn('text=Confirm Allocation',0.7);await fillAllocation();s.mark('allocated');await s.rec(1.0);
  if(patrols.length){await s.clickOn('text=Task Edit',0.7).catch(()=>{});await s.clickOn('#add_patrol_task_mode',0.7);for(const r of patrols)await drawPatrol(s,r);
    await s.clickOn('#pan_mode',0.5).catch(()=>{});s.mark('patrols');await s.rec(reel?0.6:2.0);}
  if(reel)return reelMove(s,reel);
  s.setSpeed(4);let seen=0;
  // triage each scan as it arrives; quiet stretches between them are sped up
  for(let i=0;i<tg.length;i++){
    if(!await s.recUntil(async()=>(await nScans())>=1,150))break;s.setSpeed(1);await s.rec(0.6);
    await s.clickOn('text=View Scans',0.8).catch(()=>{});await s.rec(0.6);
    const id=await openScan(s,/\(low\)$/).catch(()=>null);if(!id)break;await s.rec(2.6);if(!seen++)s.mark('triage');
    st=await state();const t=(st.targets||[]).find(x=>x.id===id);
    await s.clickOn(t&&t.real===false?fp:(i%2?'#rev_med':'#rev_high'),0.7).catch(()=>{});await s.rec(0.8);
    await s.clickOn('text=Monitor',0.7).catch(()=>{});await s.rec(0.8);s.setSpeed(4);}
  s.mark('routes');await s.rec(26);s.setSpeed(1);await s.rec(1.0);return s;}
const featureSalVillage=b=>featureSeaAirLand(b,'SeaAirLand/Lyndhurst.json',{name:'feature_sal_village',pan:[160,0],fp:'#rev_false'});
const featureSalCliffs=b=>featureSeaAirLand(b,'SeaAirLand/Clips/BeachyHead.json',{name:'feature_sal_cliffs',satellite:true,pan:[150,0],
  patrols:[[[50.733907,0.240747],[50.734808,0.244126],[50.735836,0.247506]],
           [[50.736122,0.249308],[50.736593,0.252688],[50.736979,0.256068]]]});
const featureSalLake=b=>featureSeaAirLand(b,'SeaAirLand/Clips/Windermere.json',{name:'feature_sal_lake',satellite:true,pan:[-140,0]});
const featureSalReelVillage=b=>featureSeaAirLand(b,'SeaAirLand/Lyndhurst.json',{name:'feature_sal_reel_village',pan:[160,0],reel:16});
const featureSalReelCliffs=b=>featureSeaAirLand(b,'SeaAirLand/Clips/BeachyHead.json',{name:'feature_sal_reel_cliffs',satellite:true,pan:[150,0],reel:16,
  patrols:[[[50.733907,0.240747],[50.734808,0.244126],[50.735836,0.247506]],
           [[50.736122,0.249308],[50.736593,0.252688],[50.736979,0.256068]]]});
const featureSalReelLake=b=>featureSeaAirLand(b,'SeaAirLand/Clips/Windermere.json',{name:'feature_sal_reel_lake',satellite:true,pan:[-140,0],reel:16});

// ---- The hurricane-response use case, Moongazer version (Demos/DigitalTwinRoads.json) ------------------------------
// The digital twin chapter's use case remade in the Moongazer look, as one clip: the same Common, drones and casualties,
// with rescue trucks that keep to the roads and paths drawn on the map. The study clips above stay classic
// (Demos/DigitalTwin.json). The operator draws three search areas and allocates the drones. When the first possible
// casualty shows up (and its drone has moved on), the video pauses and circles it. The operator opens its scan, zooms
// in on the person and triages it, starts on the next scan, and the video fades forward to the map, where the trucks
// drive out at real time with their routes drawn. It ends, with a fade, once every triaged casualty has been reached and
// the trucks are heading back.
const UR_FILE='Demos/DigitalTwinRoads.json';
// Search areas (centre, half height and half width in degrees): one west of the hub first, so the first find comes
// early, then one to the north and one to the south-east. They stay clear of the overlay panel (top left).
const UR_AREAS=[[50.92775,-1.41275,0.0022,0.0024],[50.93200,-1.40740,0.0017,0.0030],[50.92700,-1.40550,0.0014,0.0022]];
// The view: zoom 16, centred a little south-east of the Common's middle so the areas sit clear of the overlay panel.
// (Google's map draws the same paths at zoom 16, 17 and 18, so zooming in shows no more of them.)
const UR_VIEW=[50.9295,-1.4095,16];
// The roles clip's later search area, added by the operator in the small window (east of the second area, clear of the panel)
const ROLE_AREA4=[50.93160,-1.40275,0.0018,0.00125];
// Where the person is in each casualty image (fractions of the image), for the zoom
const UR_FIGURE={'ComplexLowT1.png':[0.64,0.24],'ComplexLowT2.png':[0.82,0.18],'ComplexLowT3.png':[0.78,0.69],
  'ComplexLowT4.png':[0.80,0.76],'ComplexLowT5.png':[0.56,0.10],'ComplexLowT6.png':[0.30,0.59],'ComplexLowT7.png':[0.60,0.57]};
async function urArea(s,[lat,lng,h,w]){const a=await mapPx(s,lat+h,lng-w),c=await mapPx(s,lat-h,lng+w);if(!a||!c)return;
  await s.dragMap(c.x,c.y,a.x,a.y,1.2);await s.rec(0.4);}   // from the bottom-right corner, clear of the overlay panel
// "Pause" the video: the current frame is held for `sec` seconds of output, with a pause badge
async function urPause(s,sec,draw){await s.page.evaluate(()=>{const e=document.getElementById('mgspeed');if(e){e.textContent='❚❚ Paused';e.style.display='block';}});
  if(draw)await draw();await s.hold(sec);}
async function urCircle(s,x,y,label){await s.page.evaluate(([x,y,label])=>{let r=document.getElementById('mgring');
  if(!r){r=document.createElement('div');r.id='mgring';document.body.appendChild(r);}
  r.style.cssText=`position:fixed;z-index:99998;left:${x-42}px;top:${y-42}px;width:84px;height:84px;border:5px solid #b3121f;border-radius:50%;box-shadow:0 0 0 3px rgba(255,255,255,.85);pointer-events:none`;
  let p=document.getElementById('mgpop');if(!label){if(p)p.remove();return;}
  if(!p){p=document.createElement('div');p.id='mgpop';document.body.appendChild(p);}
  p.textContent=label;const mr=(document.getElementById('map_canvas')||document.body).getBoundingClientRect().right;
  const left=x+56+250>mr?x-56-250:x+56,top=y-26;
  p.style.cssText=`position:fixed;z-index:99999;left:${left}px;top:${top}px;padding:10px 16px;background:#fff;color:#14213d;border:2px solid #14213d;border-radius:4px;font:600 20px/1.2 -apple-system,"Segoe UI",Roboto,sans-serif;box-shadow:0 6px 20px rgba(20,33,61,.3);white-space:nowrap;pointer-events:none`;},[x,y,label]);}
async function urUncircle(s){await s.page.evaluate(()=>{for(const id of ['mgring','mgpop']){const e=document.getElementById(id);if(e)e.remove();}});s.shown=null;s.setSpeed(s.speed);}
// A scan's card in the sensor viewer's gallery (side panel)
const urBtn=(s,id)=>s.page.locator(`button.sv-g-item[data-id="${id}"]`);
// Continue the output's clock from the last frame, as if no time passed since (for work done off camera)
function urJoin(s){const t=s.times[s.times.length-1];if(t)s.toff=t+1000/30*s.speed-Date.now();}
// Cross-fade: freeze the current picture over the page, do `work` off camera, then fade the picture away over `sec`
async function urCrossfade(s,work,sec=0.9){const shot=(await s.page.screenshot({type:'jpeg',quality:92})).toString('base64');
  await s.page.evaluate(src=>{const i=document.createElement('img');i.id='mgxf';i.src='data:image/jpeg;base64,'+src;
    i.style.cssText='position:fixed;left:0;top:0;width:100vw;height:100vh;z-index:100001;pointer-events:none';document.body.appendChild(i);},shot);
  await sleep(200);await work();urJoin(s);
  await s.rec(sec,async t=>s.page.evaluate(o=>{const i=document.getElementById('mgxf');if(i)i.style.opacity=o;},Math.max(0,1-t/sec)));
  await s.page.evaluate(()=>{const i=document.getElementById('mgxf');if(i)i.remove();});}
// Triage a scan off camera, as the operator's click on a triage button would (the same request and map markers)
async function urTriage(s,st,k,rescue,pg=s.page){const t=(st.targets||[]).find(x=>x.id===k),ref=(st.storedImages||{})[k];if(ref==null)return;
  const fp=t&&t.real===false;if(!fp)rescue.add(k);const prio=[3,2,1][Object.keys(st.storedImages).indexOf(k)%3];
  await pg.evaluate(([k,ref,fp,prio])=>{const C=MapTargetController;if(!C.classifiedIds.includes(k)){C.classifiedIds.push(k);
      $.post('/review/classify',fp?{ref,status:false}:{ref,priority:prio});}
    const mk=$('#map_canvas').gmap('get','markers')[k];
    if(mk){const pos=mk.getPosition();C.clearReviewedTarget(mk);if(fp)C.placeEmptyTargetMarker(pos,k,false);else C.placeEmptyTargetMarkerByPrio(pos,k,prio);}},[k,ref,fp,prio]);}
async function urShowcase(b){const s=await feature(b,'dt_roads');await s.start(UR_FILE,{simSpeed:1});
  // the view covers the search areas (the middle of the Common)
  await zoomBy(s,0);   // waits for the map
  await s.page.evaluate(([v,GM])=>{const m=eval(GM);if(m){m.setZoom(v[2]);m.setCenter(new google.maps.LatLng(v[0],v[1]));}},[UR_VIEW,GM]);
  await sleep(2500);await s.rec(1.5);
  // the operator draws the search areas and lets the planner allocate the drones
  await s.clickOn('text=Task Edit',0.8).catch(()=>{});await s.clickOn('#add_region_task_mode',0.7);
  for(const a of UR_AREAS){await urArea(s,a);if(!s.marks.area1)s.mark('area1');}s.mark('areas');
  await s.clickOn('#pan_mode',0.5).catch(()=>{});
  await s.clickOn('text=Run Auto Allocation',0.8);await s.rec(1.2);
  await s.clickOn('text=Confirm Allocation',0.7);await fillAllocation();s.mark('allocated');await s.rec(0.8);
  await s.clickOn('text=Monitor',0.7).catch(()=>{});
  // the pointer rests on the side panel, off the map, so it never hides a find
  const pan=await s.page.locator('#map_canvas').boundingBox();await s.glide(pan.x+pan.width+150,560,0.8);await s.rec(0.3);
  // the drones fly out (sped up) until the first possible casualty is shown on the map, and its drone has moved on
  s.setSpeed(4);let first=null;
  await s.recUntil(async()=>{const st=await state();first=(st.targets||[]).find(t=>t.visible);return !!first;},240);
  if(first){const far=a=>Math.hypot((a.coordinate.latitude-first.coordinate.latitude)*111000,(a.coordinate.longitude-first.coordinate.longitude)*70000)>110;
    await s.recUntil(async()=>(await state()).agents.filter(a=>/^UAV/.test(a.id)).every(far),30);}
  s.setSpeed(1);await s.rec(0.3);
  if(first){const m=await mapPx(s,...ll(first));s.mark('found');
    await urPause(s,0.8);await urPause(s,0.9,()=>urCircle(s,m.x,m.y));await urPause(s,3.0,()=>urCircle(s,m.x,m.y,'Possible target found'));
    await urUncircle(s);await s.rec(0.8);}
  // the operator opens its scan in the sensor viewer, zooms in on the person and triages it
  await s.recUntil(async()=>(await nScans())>=1,30);
  await s.clickOn('text=View Scans',0.9);await s.rec(0.8);
  const want=first&&urBtn(s,first.id);
  const btn=want&&await want.count()?want.first():s.page.locator('button.sv-g-item').first();
  const id=await btn.getAttribute('data-id');await clickEl(s,btn,0.9);await s.rec(1.5);s.mark('scan');
  let st=await state();const tg=(st.targets||[]).find(t=>t.id===id)||{};
  const fig=UR_FIGURE[String(tg.lowResFileName||'').split('/').pop()]||[0.5,0.5];
  // the person's place on screen (the image is scaled and moved by the viewer), and the viewer's stage
  const where=async()=>s.page.evaluate(f=>{const st=document.querySelector('.sv-stage');
    const m=[...st.querySelectorAll('.sv-media')].find(e=>e.offsetParent!==null&&e.getBoundingClientRect().width>0);
    const r=m.getBoundingClientRect(),v=st.getBoundingClientRect();
    return {x:r.left+r.width*f[0],y:r.top+r.height*f[1],v:[v.left,v.top,v.right,Math.min(v.bottom,innerHeight)]};},fig);
  let p=await where();const mid=q=>[(q.v[0]+q.v[2])/2,(q.v[1]+q.v[3])/2];
  await s.glide(p.x,p.y,1.0);await s.rec(0.4);s.mark('zoom');
  // scroll to zoom in at the person (the viewer zooms about the pointer)
  for(let i=0;i<10;i++){p=await where();await s.cursor(p.x,p.y);await s.page.mouse.move(p.x,p.y);await s.page.mouse.wheel(0,-120);await s.rec(0.3);}
  // bring the person to the middle of the stage, as the operator would by dragging the image
  p=await where();const [cx,cy]=mid(p);
  if(Math.abs(p.x-cx)>60||Math.abs(p.y-cy)>60){await s.dragMap(p.x,p.y,cx,cy,1.0);p=await where();}
  // then the pointer moves off the image, so the person is in plain view
  const bar=await s.page.locator('.sv-act-hi >> visible=true').first().boundingBox();
  await s.glide(bar.x+bar.width/2,bar.y+bar.height+90,0.9);await s.rec(2.2);
  await s.clickOn('.sv-act-hi',0.7);s.mark('triaged');await s.rec(0.9);
  // the viewer moves on to the next scan by itself: the operator decides that one too, then the video fades forward
  // to the map, and the scans already in the list are triaged off camera (one false alarm stays unreviewed, so the
  // mission keeps running)
  st=await state();const done=new Set([id]),rescue=new Set([id]);
  const keep=((st.targets||[]).find(t=>t.real===false&&t.id!==id&&(st.storedImages||{})[t.id]==null)||{}).id||
    ((st.targets||[]).find(t=>t.real===false&&t.id!==id)||{}).id;
  const next=await s.page.evaluate(()=>{const b=document.querySelector('button.sv-g-item.is-active');return b&&b.getAttribute('data-id');});
  if(next&&next!==id&&next!==keep&&(st.storedImages||{})[next]!=null){await s.rec(1.2);done.add(next);
    const t=(st.targets||[]).find(x=>x.id===next);const fp=t&&t.real===false;if(!fp)rescue.add(next);
    await s.clickOn(fp?'.sv-act-no':'.sv-act-med',0.7).catch(()=>{});await s.rec(0.5);}
  s.mark('rest');
  await urCrossfade(s,async()=>{st=await state();
    for(const k of Object.keys(st.storedImages||{}))if(!done.has(k)&&k!==keep){done.add(k);await urTriage(s,st,k,rescue);}
    await s.page.click('text=Monitor >> visible=true',{timeout:3000}).catch(()=>{});
    // the trucks' planned routes, drawn on the map (the app draws them while Roads and water is on; here without the layer)
    await s.page.evaluate(()=>{if(window.MapTerrainController)MapTerrainController.visible=true;});
    const bb=await s.page.locator('#map_canvas').boundingBox();await s.cursor(bb.x+bb.width+150,560);await sleep(600);});
  s.mark('watch');
  await s.page.evaluate(()=>{window.__mgCaption('Ground teams now travel to casualties based on priority');});
  await s.rec(0.4,async t=>s.page.evaluate(o=>window.__mgCapOpacity(o),Math.min(1,t/0.4)));await s.page.evaluate(()=>window.__mgCapOpacity(1));
  // real time from here: the trucks drive out to each triaged casualty in priority order and come back. The clip ends
  // once every casualty found so far has been triaged and reached, and the trucks are on their way home.
  // Scans that arrive meanwhile are triaged off camera a few seconds after they come in, as an analyst would.
  const t1=s.outTime();let reached=null;const seen={},asked=new Set();
  await s.recUntil(async()=>{st=await state();
    if(s.outTime()-t1>8)await s.page.evaluate(()=>window.__mgCapOpacity(0)).catch(()=>{});
    let open=0;
    for(const k of Object.keys(st.storedImages||{})){if(done.has(k)||k===keep)continue;open++;
      if(seen[k]==null)seen[k]=s.outTime();else if(s.outTime()-seen[k]>=3){done.add(k);await urTriage(s,st,k,rescue);}}
    // a find whose scan never came in (the app only asks for one when it reveals the target itself) is asked for here
    for(const t of st.targets||[])if(t.visible&&!done.has(t.id)&&t.id!==keep&&(st.storedImages||{})[t.id]==null&&!asked.has(t.id)){
      asked.add(t.id);await post('/targets/reveal/'+t.id,{}).catch(()=>{});}
    // a triaged casualty is a rescue task (type 7) until a truck reaches it
    const waiting=(st.tasks||[]).filter(x=>x.type===7);
    open+=(st.targets||[]).filter(t=>t.visible&&!done.has(t.id)&&t.id!==keep&&(st.storedImages||{})[t.id]==null).length;
    if(!waiting.length&&!open){if(reached==null)reached=s.outTime();}else reached=null;
    const end=(reached!=null&&s.outTime()-reached>=4)||s.outTime()-t1>=120||st.inProgress===false;
    if(end)console.log('showcase end',JSON.stringify({rescue:[...rescue],waiting:waiting.length,t:s.outTime()-t1,open,inProgress:st.inProgress,keep}));return end;},400);
  s.mark('end');
  await s.page.evaluate(()=>{const d=document.createElement('div');d.id='mgend';d.style.cssText='position:fixed;inset:0;background:#fff;opacity:0;z-index:100002';document.body.appendChild(d);});
  await s.rec(1.0,async t=>s.page.evaluate(o=>{document.getElementById('mgend').style.opacity=o;},Math.min(1,t/0.9)));
  return s;}


// ---- Multiple roles: an operator and an analyst on one simulation (the use case, two screens) ---------------------
// The page becomes two windows of the same scenario page (on the hosted demo both frames share the seat's cookie), on
// the hurricane-response use case. The person in focus has the big window and the other a small one in the corner;
// when the work passes from one to the other, the windows trade places. The operator plans the search; a drone finds
// a possible casualty; the analyst finds the scan too blurry and asks for a sharper one; on the operator's map a drone
// turns back for it; the analyst triages the sharp image (the detector boxes the person); the operator's map shows the
// rescue trucks setting off.
const ROLE_SLOT={big:{x:16,y:16,k:0.92},small:{x:1200,y:632,k:0.3}};
async function rolesHost(s,url){
  const u=new URL(url);await s.page.goto(u.origin+'/__roles',{waitUntil:'domcontentloaded'}).catch(()=>{});
  await s.page.evaluate(([url,S])=>{document.open();document.write(`<!doctype html><html><head><meta charset="utf-8"><style>
    html,body{margin:0;height:100%;overflow:hidden;background:#e9ecf1}
    .win{position:absolute;border:2px solid #1d2a44;border-radius:6px;background:#fff;overflow:hidden;box-shadow:0 14px 40px rgba(29,42,68,.28)}
    .bar{height:34px;box-sizing:border-box;display:flex;align-items:baseline;gap:12px;padding:8px 14px 0;background:#1d2a44;white-space:nowrap;overflow:hidden;
      font:700 19px/1 Charter,"Bitstream Charter","Sitka Text",Cambria,serif;color:#fff}
    .bar small{font:400 14px/1 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;color:#c9d0dc}
    .vp{overflow:hidden}
    iframe{display:block;border:0;width:1280px;height:720px;transform-origin:0 0}
    </style></head><body>
    <div class="win" id="win-op"><div class="bar">Operator <small>plans the search and tasks the drones</small></div><div class="vp"><iframe name="op" src="${url}"></iframe></div></div>
    <div class="win" id="win-an"><div class="bar">Analyst <small>reviews what the drones find</small></div><div class="vp"><iframe name="an" src="${url}"></iframe></div></div>
    </body></html>`);document.close();
    // place a window: top-left corner and scale of its screen
    window.__roleSet=(n,x,y,k,z)=>{const w=document.getElementById('win-'+n),W=Math.round(1280*k),H=Math.round(720*k);
      w.style.left=x+'px';w.style.top=y+'px';w.style.width=W+'px';w.style.zIndex=z;
      w.querySelector('.vp').style.cssText=`width:${W}px;height:${H}px`;w.querySelector('iframe').style.transform=`scale(${k})`;
      w.querySelector('small').style.display=k<0.5?'none':'';};
    __roleSet('op',S.big.x,S.big.y,S.big.k,1);__roleSet('an',S.small.x,S.small.y,S.small.k,2);},[url,ROLE_SLOT]);
  await sleep(1500);
  const f={op:s.page.frame({name:'op'}),an:s.page.frame({name:'an'})};
  for(const k of ['op','an']){await f[k].waitForSelector('#map_canvas',{timeout:60000});await f[k].waitForLoadState('load').catch(()=>{});}
  await sleep(3000);await s.overlay();s._focus='op';return f;}
// The second person's pointer (the one in the small window): drawn like the main one, moved by bg* helpers
async function cur2(s,x,y,down){s._p2={x,y};await s.page.evaluate(([x,y,d])=>{let g=document.getElementById('mgcur2');const c=document.getElementById('mgcur');
  if(!g&&c){const st=document.createElement('style');st.textContent='#mgcur2{position:fixed;z-index:100000;width:40px;height:40px;pointer-events:none;filter:drop-shadow(0 2px 3px rgba(0,0,0,.55))}#mgcur2 svg{position:relative;z-index:1}#mgcur2.down::after{content:"";position:absolute;z-index:0;left:-22px;top:-22px;width:44px;height:44px;border-radius:50%;background:rgba(251,157,35,.55);box-shadow:0 0 0 3px rgba(251,157,35,.9)}';
    document.head.appendChild(st);g=document.createElement('div');g.id='mgcur2';g.innerHTML=c.innerHTML;document.body.appendChild(g);}
  if(g){g.style.left=x+'px';g.style.top=y+'px';g.classList.toggle('down',!!d);}},[x,y,!!down]);}
// The window's screen area on the page for a slot
const roleRect=W=>({l:W.x+2,t:W.y+36,w:1280*W.k,h:720*W.k});
// Give the big window to `who` (op or an): the two windows trade places over `sec` seconds, each pointer moving with
// its person's window. The main pointer always belongs to the person in the big window.
async function focusOn(s,who,sec=1.0){if(s._focus===who)return;const other=who==='op'?'an':'op',B=ROLE_SLOT.big,S=ROLE_SLOT.small;
  const ease=k=>k<.5?2*k*k:1-Math.pow(-2*k+2,2)/2;
  const rb=roleRect(B),rs=roleRect(S),p2=s._p2||{x:rs.l+rs.w*0.5,y:rs.t+rs.h*0.5};
  // where each pointer sits in its own screen (fractions), so it can ride along
  const fBig=[(s.cx-rb.l)/rb.w,(s.cy-rb.t)/rb.h],fSmall=[(p2.x-rs.l)/rs.w,(p2.y-rs.t)/rs.h];
  const at=(W,fr)=>{const r=roleRect(W);return [r.l+r.w*fr[0],r.t+r.h*fr[1]];};
  await s.rec(sec,async t=>{const e=ease(Math.min(1,t/sec)),m=(a,b)=>({x:a.x+(b.x-a.x)*e,y:a.y+(b.y-a.y)*e,k:a.k+(b.k-a.k)*e});
    const Wwho=m(S,B),Woth=m(B,S);
    await s.page.evaluate(([who,other,a,b,top])=>{__roleSet(who,a.x,a.y,a.k,top?2:1);__roleSet(other,b.x,b.y,b.k,top?1:2);},[who,other,Wwho,Woth,e>0.5]);
    const [x1,y1]=at(Woth,fBig),[x2,y2]=at(Wwho,fSmall);await s.cursor(x1,y1);await cur2(s,x2,y2);});
  await s.page.evaluate(([who,other,B,S])=>{__roleSet(who,B.x,B.y,B.k,1);__roleSet(other,S.x,S.y,S.k,2);},[who,other,B,S]);
  // the pointers swap names: the person now in the big window gets the main pointer
  const [bx,by]=at(B,fSmall),[sx,sy]=at(S,fBig);await s.cursor(bx,by);await cur2(s,sx,sy);
  s._focus=who;await sleep(200);}
// The other person at work in the small window, while the recording runs (these use wall time, so only at 1x)
// (timed by the clock, not by steps: while frames are being captured each step is slow)
async function bgGlide(s,x,y,sec=0.8){const p=s._p2||{x,y},t0=Date.now(),e=k=>k<.5?2*k*k:1-Math.pow(-2*k+2,2)/2;
  for(;;){const u=Math.min(1,(Date.now()-t0)/1000/sec),k=e(u);await cur2(s,p.x+(x-p.x)*k,p.y+(y-p.y)*k);if(u>=1)break;await sleep(25);}}
async function bgClick(s,f,sel,sec=0.8){const loc=f.locator(sel+' >> visible=true').first();const bb=await loc.boundingBox({timeout:1500}).catch(()=>null);if(!bb){console.log('bg: no',sel);return false;}
  await bgGlide(s,bb.x+bb.width/2,bb.y+bb.height/2,sec);await sleep(150);await cur2(s,s._p2.x,s._p2.y,true);
  await loc.evaluate(el=>el.click()).catch(()=>{});await sleep(250);await cur2(s,s._p2.x,s._p2.y,false);await sleep(250);return true;}
// The operator, in the small window, draws a search area and has the planner allocate it
async function bgArea(s,f,[lat,lng,h,w]){const T0=Date.now();try{
  await bgClick(s,f,'text=Task Edit',0.7);await bgClick(s,f,'#add_region_task_mode',0.6);
  const a=await fMapPx(s,f,'op',lat+h,lng-w),c=await fMapPx(s,f,'op',lat-h,lng+w);if(!a||!c)return;
  await bgGlide(s,c.x,c.y,0.7);await cur2(s,c.x,c.y,true);
  const t0=Date.now();for(let u=0;u<1;){u=Math.min(1,(Date.now()-t0)/1100);const k=u,x=c.x+(a.x-c.x)*k,y=c.y+(a.y-c.y)*k;await cur2(s,x,y,true);
    await s.page.evaluate(([l,t,r,b])=>{let d=document.getElementById('mgdrag');if(!d){d=document.createElement('div');d.id='mgdrag';document.body.appendChild(d);}
      d.style.cssText=`position:fixed;z-index:99990;left:${l}px;top:${t}px;width:${r-l}px;height:${b-t}px;border:2px solid #e53935;background:rgba(229,57,53,.25);pointer-events:none`;},
      [Math.min(x,c.x),Math.min(y,c.y),Math.max(x,c.x),Math.max(y,c.y)]);await sleep(33);}
  await post('/tasks/region',{corners:box(lat,lng,h,w)});await cur2(s,a.x,a.y,false);await sleep(500);
  await s.page.evaluate(()=>{const d=document.getElementById('mgdrag');if(d)d.remove();});
  await bgClick(s,f,'#pan_mode',0.5);await bgClick(s,f,'text=Run Auto Allocation',0.7);await sleep(600);
  await bgClick(s,f,'text=Confirm Allocation',0.6);await fillAllocation();await bgClick(s,f,'text=Monitor',0.6);
  }finally{console.log('bgArea took',((Date.now()-T0)/1000).toFixed(1),'s');}}
// The analyst, in the small window, decides the scans waiting in the list (one false alarm is left, so the mission
// keeps running); returns the ids decided
async function bgTriage(s,f,skip,max=3){const done=[];
  for(let i=0;i<max;i++){const st=await state();const keep=((st.targets||[]).find(t=>t.real===false)||{}).id;
    const ids=Object.keys(st.storedImages||{}).filter(k=>!skip.has(k)&&k!==keep&&!(st.deepScannedIds||[]).includes(k)&&!done.includes(k));if(!ids.length)break;
    const k=ids[0];if(!await bgClick(s,f,`button.sv-g-item[data-id="${k}"]`,0.7))break;await sleep(1200);
    const t=(st.targets||[]).find(x=>x.id===k);await bgClick(s,f,t&&t.real===false?'.sv-act-no':['.sv-act-med','.sv-act-hi','.sv-act-low'][i%3],0.6);
    done.push(k);skip.add(k);await sleep(500);}
  return done;}
// The analyst keeps working in the small window until told to stop: opens each new scan, zooms in on it and decides
// it (one false alarm is left, so the mission keeps running); with nothing new, looks back over a decided one
async function bgZoom(s,f,fig,steps){for(let i=0;i<steps;i++){
    const r=await f.evaluate(([fr,dy])=>{const V=window.simulator&&simulator.views&&simulator.views.review,D=V&&V.detections&&V.detections[0];if(D&&D.box)fr=[D.box[0]+D.box[2]/2,D.box[1]+D.box[3]/2];const st=document.querySelector('.sv-stage');if(!st)return null;
      const m=[...st.querySelectorAll('.sv-media')].find(e=>e.offsetParent!==null&&e.getBoundingClientRect().width>0);if(!m)return null;
      const b=m.getBoundingClientRect(),x=b.left+b.width*fr[0],y=b.top+b.height*fr[1];
      st.dispatchEvent(new WheelEvent('wheel',{deltaY:dy,clientX:x,clientY:y,bubbles:true,cancelable:true}));return {x,y};},[fig,-120]).catch(()=>null);
    if(!r)return;const o=await frameOff(s,'an'),K=o.width/1280;
    if(i===0)await bgGlide(s,o.x+r.x*K,o.y+r.y*K,0.6);else await cur2(s,o.x+r.x*K,o.y+r.y*K);await sleep(320);}}
async function bgAnalyst(s,f,skip,ctl){let n=0;const done=[];
  while(!ctl.stop){const st=await state();const keep=((st.targets||[]).find(t=>t.real===false)||{}).id;
    const ids=Object.keys(st.storedImages||{}).filter(k=>!skip.has(k)&&k!==keep&&!(st.pendingIds||[]).includes(k)&&!done.includes(k));
    // the newest scan is always left for later: deciding every report found so far can end the scenario early
    const k=ids.length>=2?ids[0]:null;
    if(!k){const any=Object.keys(st.storedImages||{});const b=any.length?any[(n++)%any.length]:null;
      if(b&&await bgClick(s,f,`button.sv-g-item[data-id="${b}"]`,0.7)){await sleep(400);await bgZoom(s,f,[0.4+0.2*Math.random(),0.4+0.2*Math.random()],2);}
      await sleep(1200);continue;}
    if(!await bgClick(s,f,`button.sv-g-item[data-id="${k}"]`,0.7)){await sleep(800);continue;}
    if(ctl.stop)break;await sleep(500);
    const t=(st.targets||[]).find(x=>x.id===k)||{};const fig=UR_FIGURE[String(t.lowResFileName||'').split('/').pop()]||[0.5,0.5];
    await bgZoom(s,f,fig,3);if(ctl.stop)break;await sleep(900);
    await bgClick(s,f,t.real===false?'.sv-act-no':['.sv-act-med','.sv-act-hi','.sv-act-low'][n++%3],0.6);
    done.push(k);skip.add(k);await sleep(700);}}
// Checks a condition in the background, so the recording isn't held up by each check (which made it judder)
function poller(fn,ms=350){const o={v:false,stop:false};(async()=>{while(!o.stop&&!o.v){try{if(await fn())o.v=true;}catch(e){}await sleep(ms);}})();return o;}
// Keep recording while background work p runs, so the video never freezes on one frame while it waits
async function recDuring(s,p,max=20){let d=false;p.then(()=>{d=true;},()=>{d=true;});await s.recUntil(async()=>d,max);return p;}
async function recUntilBg(s,fn,max){const p=poller(fn);const r=await s.recUntil(async()=>p.v,max);p.stop=true;return r;}
// Run a background job while the recording carries on, and wait for it before the next step that needs both people
const bgRun=fn=>fn().catch(e=>console.log('bg:',String(e).split('\n')[0]));
// Where a frame's map point is on the page (the frame's scale is read from its window, which can change)
async function frameOff(s,name){return s.page.locator(`iframe[name=${name}]`).boundingBox();}
async function fMapPx(s,f,name,lat,lng){const r=await f.evaluate(([lat,lng,GM])=>{const m=eval(GM);const p=m.getProjection(),b=m.getBounds();if(!p||!b)return null;
  const k=Math.pow(2,m.getZoom());const nw=p.fromLatLngToPoint(new google.maps.LatLng(b.getNorthEast().lat(),b.getSouthWest().lng()));
  const w=p.fromLatLngToPoint(new google.maps.LatLng(lat,lng));const r=m.getDiv().getBoundingClientRect();
  return {x:r.left+(w.x-nw.x)*k,y:r.top+(w.y-nw.y)*k,box:{l:r.left,t:r.top,r:r.right,b:r.bottom}};},[lat,lng,GM]);
  if(!r)return null;const o=await frameOff(s,name),K=o.width/1280;
  return {x:o.x+r.x*K,y:o.y+r.y*K,box:{l:o.x+r.box.l*K,t:o.y+r.box.t*K,r:o.x+r.box.r*K,b:o.y+r.box.b*K}};}
async function fClick(s,f,sel,sec=0.9,after){const v=sel+' >> visible=true';const bb=await f.locator(v).first().boundingBox({timeout:4000});if(!bb)throw new Error('no box '+sel);
  await s.glide(bb.x+bb.width/2,bb.y+bb.height/2,sec);await s.tap(async()=>{await f.click(v,{timeout:3000}).catch(()=>{});if(after)await after();});}
// A caption in the space under the big window
async function say(s,title,sub=''){await s.page.evaluate(([a,b])=>{window.__mgCaption(a,b);const c=document.getElementById('mgcap');
  if(c){c.style.right='auto';c.style.bottom='auto';c.style.maxWidth='1120px';c.style.left='24px';c.style.top='738px';}
  window.__mgCapOpacity(1);},[title,sub]);}
async function unsay(s){await s.page.evaluate(()=>window.__mgCapOpacity(0)).catch(()=>{});}
// The analyst zooms the scan in on the person: scroll steps at their place in the image (fractions `fig`)
async function anZoom(s,f,fig,steps=6){
  const where=async()=>{const r=await f.evaluate(fr=>{const V=window.simulator&&simulator.views&&simulator.views.review,D=V&&V.detections&&V.detections[0];if(D&&D.box)fr=[D.box[0]+D.box[2]/2,D.box[1]+D.box[3]/2];const st=document.querySelector('.sv-stage');if(!st)return null;
      const m=[...st.querySelectorAll('.sv-media')].find(e=>e.offsetParent!==null&&e.getBoundingClientRect().width>0);if(!m)return null;
      const r=m.getBoundingClientRect();return {x:r.left+r.width*fr[0],y:r.top+r.height*fr[1]};},fig);
    if(!r)return null;const o=await frameOff(s,'an'),K=o.width/1280;return {x:o.x+r.x*K,y:o.y+r.y*K};};
  let p=await where();if(!p)return;await s.glide(p.x,p.y,0.9);await s.rec(0.3);
  for(let i=0;i<steps;i++){p=await where();if(!p)break;await s.cursor(p.x,p.y);await s.page.mouse.move(p.x,p.y);await s.page.mouse.wheel(0,-120);await s.rec(0.3);}
  // then the pointer moves off the person, toward the decision bar
  const bar=await f.locator('.sv-act-hi >> visible=true').first().boundingBox().catch(()=>null);
  if(bar)await s.glide(bar.x+bar.width/2,bar.y+bar.height+90,0.8);}
async function featureRoles(b){
  const s=await scene(b,'feature_roles',{width:1600,height:900},{look:'modern',cursor:true});
  // The interface keeps its tab (monitor, task edit, scans) in the shared simulation state, so a second screen would
  // follow the first one's tab. Each screen here keeps its own tab once its person has picked one.
  await s.ctx.addInitScript({content:`window.addEventListener('load',()=>{const S=window.App&&App.Models&&App.Models.State;if(!S)return;
    const parse=S.prototype.parse,push=S.prototype.pushMode;
    S.prototype.parse=function(r){if(this._ownTab&&r)delete r.editMode;return parse.call(this,r);};
    S.prototype.pushMode=function(m){this._ownTab=true;return push.call(this,m);};});
    // no "A target has been found" pop-ups over the screens
    window.addEventListener('DOMContentLoaded',()=>{const st=document.createElement('style');st.textContent='.spop-container,.spop{display:none!important}';document.head.appendChild(st);});`});
  await s.start(UR_FILE,{simSpeed:1,startButton:false});
  const f=await rolesHost(s,s.page.url());
  s.page.on('dialog',d=>{console.log('DIALOG',d.message());d.dismiss().catch(()=>{});});
  for(const k of ['op','an'])await f[k].evaluate(([v,GM])=>{const m=eval(GM);if(m){m.setZoom(v[2]);m.setCenter(new google.maps.LatLng(v[0],v[1]));}},[UR_VIEW,GM]).catch(()=>{});
  await sleep(1500);
  const rs=roleRect(ROLE_SLOT.small);await cur2(s,rs.l+rs.w*0.8,rs.t+rs.h*0.35);await s.rec(1.0);
  await fClick(s,f.op,'text=Start Scenario',0.8).catch(()=>post('/mode/scenario/start'));
  await f.an.click('text=Start Scenario >> visible=true',{timeout:1500}).catch(()=>{});s.mark('start');
  await f.op.click('text=Monitor >> visible=true',{timeout:3000}).catch(()=>{});await sleep(400);
  // the analyst watches the map in the small window while the operator plans the search in the big one
  let bg=bgRun(async()=>{await sleep(600);await bgGlide(s,rs.l+rs.w*0.55,rs.t+rs.h*0.45,1.2);});
  await say(s,'The operator plans the search','Draws search areas and lets the planner assign the drones');
  await fClick(s,f.op,'text=Task Edit',0.7).catch(()=>{});await fClick(s,f.op,'#add_region_task_mode',0.7);
  for(const [lat,lng,h,w] of UR_AREAS.slice(0,2)){const a=await fMapPx(s,f.op,'op',lat+h,lng-w),c=await fMapPx(s,f.op,'op',lat-h,lng+w);if(!a||!c)continue;
    await s.dragMap(c.x,c.y,a.x,a.y,1.0);await s.rec(0.3);if(!s.marks.area1)s.mark('area1');}
  s.mark('areas');await fClick(s,f.op,'#pan_mode',0.5).catch(()=>{});
  await fClick(s,f.op,'text=Run Auto Allocation',0.8);await s.rec(1.0);
  await fClick(s,f.op,'text=Confirm Allocation',0.7);await fillAllocation();s.mark('allocated');await s.rec(0.8);
  await fClick(s,f.op,'text=Monitor',0.6).catch(()=>{});await unsay(s);await recDuring(s,bg);
  // the drones search (sped up) until the first scan comes in
  const ob=await frameOff(s,'op');await s.glide(ob.x+ob.width*0.86,ob.y+ob.height*0.62,0.6);
  s.setSpeed(2);await recUntilBg(s,async()=>(await nScans())>=1,240);s.setSpeed(1);
  await say(s,'A drone reports a possible casualty','Its scan goes to the analyst');
  // circle it on the operator's map (no pause)
  // (found off camera: keep recording while it is worked out, or the video stops and then jumps ahead)
  await recDuring(s,(async()=>{const st0=await state();const k0=Object.keys(st0.storedImages||{})[0];const t0=(st0.targets||[]).find(x=>x.id===k0);
    if(t0){const m=await fMapPx(s,f.op,'op',...ll(t0));if(m)await urCircle(s,m.x,m.y,'Possible casualty found');}})());
  // the analyst, small, opens the scans as it comes in
  await recDuring(s,bgClick(s,f.an,'text=View Scans',0.9));await s.rec(1.2);await urUncircle(s);await unsay(s);
  // the analyst takes the big screen: zooms in, finds the scan too blurry, asks for a sharper one; meanwhile the
  // operator, now in the small window, adds a search area
  await focusOn(s,'an');s.mark('analyst');
  let st=await state();const id1=Object.keys(st.storedImages||{})[0];const tg1=(st.targets||[]).find(x=>x.id===id1)||{};
  const fig=UR_FIGURE[String(tg1.lowResFileName||'').split('/').pop()]||[0.5,0.5];
  bg=bgRun(async()=>{await sleep(800);await bgArea(s,f.op,UR_AREAS[2]);});
  await say(s,'The analyst checks the scan','While the operator adds another search area');
  const card=id=>f.an.locator(`button.sv-g-item[data-id="${id}"]`);
  // opens a scan from the list (scrolled into view first: the list can be longer than its box)
  const openCard=async id=>{const c=card(id).first();await c.waitFor({state:'attached',timeout:8000}).catch(()=>{});
    await c.evaluate(el=>el.scrollIntoView({block:'nearest'})).catch(()=>{});await s.rec(0.2);
    const bb=await c.boundingBox().catch(()=>null);if(!bb){console.log('no card',id);return;}
    await s.glide(bb.x+bb.width/2,bb.y+bb.height/2,0.8);await s.tap(()=>c.click({timeout:3000}).catch(()=>{}));
    await f.an.locator('.sv-actions .sv-act-no').first().waitFor({state:'visible',timeout:6000}).catch(()=>{}),await f.an.locator('.sv-actions').first().waitFor({timeout:6000}).catch(()=>console.log('no decision bar for',id));};
  await openCard(id1);
  await f.an.locator('.sv-act-deep >> visible=true').first().waitFor({timeout:5000}).catch(()=>console.log('no revisit button for',id1));
  await s.rec(1.0);s.mark('scan1');await anZoom(s,f.an,fig,6);await s.rec(1.0);
  await recDuring(s,bg);
  // a pause on the request: the pointer rests on the button while the caption says why
  {const bb=await f.an.locator('.sv-act-deep >> visible=true').first().boundingBox({timeout:4000}).catch(()=>null);
    if(bb)await s.glide(bb.x+bb.width/2,bb.y+bb.height/2,0.9);}
  await say(s,'The image is too blurry to call','So the analyst requests a higher resolution image');await s.rec(2.6);
  // the drone that takes the revisit gets there in a second or two, so the sim runs in slow motion (labelled) from
  // the click until the operator has zoomed in on it
  const simSpeed=async(v,label)=>{await post('/mode/timing',{speed:v}).catch(()=>{});await s.page.evaluate(t=>{const e=document.getElementById('mgspeed');if(!e)return;
      e.textContent=t||'';e.style.display=t?'block':'none';},label||'').catch(()=>{});if(!label){s.shown=null;s.setSpeed(1);}};
  await fClick(s,f.an,'.sv-act-deep',0.3,()=>simSpeed(0.25,'Slow motion \u00bc\u00d7'));s.mark('request');await s.rec(0.5);await unsay(s);
  await sleep(300);let deepTask=null,deepDrone=null;
  {const st=await state();deepTask=(st.tasks||[]).filter(t=>t.type===4).map(t=>t.id).pop();
    const a=(st.agents||[]).find(x=>deepTask&&x.allocatedTaskId===deepTask)||(st.agents||[]).find(x=>(x.taskQueue||[]).some?.(q=>q===deepTask||(q&&q.id===deepTask)));
    deepDrone=a?a.id:null;console.log('revisit',deepTask,'by',deepDrone);}
  // straight to the operator's screen, where a drone turns back for it; the analyst, small, works through the
  // other scans
  await focusOn(s,'op');
  const skip=new Set([id1]);let an={stop:false};bg=bgRun(async()=>{await sleep(500);await bgAnalyst(s,f.an,skip,an);});
  await say(s,'Request sent: the nearest drone turns back for it','While the analyst works through the other scans');
  // the operator zooms in on the casualty to watch a drone come back for it
  const opZoom=async(lat,lng,z)=>f.op.evaluate(([lat,lng,z,GM])=>{const m=eval(GM);if(m){m.panTo(new google.maps.LatLng(lat,lng));m.setZoom(z);}},[lat,lng,z,GM]).catch(()=>{});
  // the sharper image is in once the stored scan for it is the high-resolution file
  const hasDeep=async()=>{const st=await state();return /High Res/i.test(String((st.storedImages||{})[id1]||''))||st.inProgress===false;};
  // which drone took the revisit: the one whose route now ends at the casualty
  const [la,ln]=ll(tg1);let rd=null;
  for(let i=0;i<10&&!rd;i++){const st=await state();rd=(st.agents||[]).find(a=>a.id===deepDrone)||(st.agents||[]).find(a=>deepTask&&a.allocatedTaskId===deepTask)||(st.agents||[]).find(a=>{const r=a.route||[];const e=r[r.length-1];return e&&Math.hypot(e.latitude-la,e.longitude-ln)<0.0004;});if(!rd)await s.rec(0.3);}
  if(!rd)console.log('revisit drone not found');
  // zoom so the drone and the casualty fill the map, slowly, and keep a ring on the drone as it flies
  const fit=async()=>f.op.evaluate(([la,ln,dl,dn,GM])=>{const m=eval(GM);if(!m)return;const b=new google.maps.LatLngBounds();b.extend(new google.maps.LatLng(la,ln));
      if(dl!=null)b.extend(new google.maps.LatLng(dl,dn));m.fitBounds(b,110);google.maps.event.addListenerOnce(m,'idle',()=>{if(m.getZoom()>18)m.setZoom(18);});},
    [la,ln,rd&&rd.coordinate.latitude,rd&&rd.coordinate.longitude,GM]).catch(()=>{});
  {let m=await fMapPx(s,f.op,'op',la,ln);if(m)await s.glide(m.x+70,m.y+60,0.7);}
  await opZoom(la,ln,17);await s.rec(1.0);await fit();await s.rec(1.2);
  {const m=await fMapPx(s,f.op,'op',la,ln);const ob=await frameOff(s,'op');if(m)await s.glide(Math.min(m.x+150,ob.x+ob.width*0.7),m.y+110,0.8);}
  // a ring on the drone for its first stretch only: its marker's place is read straight from the operator's map, so
  // the ring keeps up with it
  let ring={stop:false};const ob0=await frameOff(s,'op'),K0=ob0.width/1280;
  const ringJob=(async()=>{const t0=Date.now();while(!ring.stop&&rd&&Date.now()-t0<6000){
      const p=await f.op.evaluate(([id,GM])=>{const m=eval(GM),mk=$('#map_canvas').gmap('get','markers')[id];if(!m||!mk)return null;
        const pr=m.getProjection(),b=m.getBounds();if(!pr||!b)return null;const k=Math.pow(2,m.getZoom());
        const nw=pr.fromLatLngToPoint(new google.maps.LatLng(b.getNorthEast().lat(),b.getSouthWest().lng())),w=pr.fromLatLngToPoint(mk.getPosition());
        const r=m.getDiv().getBoundingClientRect();return {x:r.left+(w.x-nw.x)*k,y:r.top+(w.y-nw.y)*k};},[rd.id,GM]).catch(()=>null);
      if(p&&!ring.stop)await urCircle(s,ob0.x+p.x*K0,ob0.y+p.y*K0,'Going back for a sharper image');await sleep(30);}
    await urUncircle(s);})();
  // half speed while the drone reaches the casualty and scans it, then real time while it carries the image home
  await simSpeed(0.5,'Slow motion \u00bd\u00d7');
  await recUntilBg(s,async()=>{const st=await state();const a=(st.agents||[]).find(x=>rd&&x.id===rd.id);const r=a&&a.route||[];const e=r[r.length-1];
    // until it is over the casualty (or the image is in)
    return !a||Math.hypot(a.coordinate.latitude-la,a.coordinate.longitude-ln)<0.00025||/High Res/i.test(String((st.storedImages||{})[id1]||''));},14);
  ring.stop=true;await ringJob;await s.rec(0.6);await simSpeed(1);
  await say(s,'The drone brings the sharper image back','While the analyst works through the other scans');
  await opZoom(la,ln,17);await s.rec(0.6);await opZoom(UR_VIEW[0],UR_VIEW[1],UR_VIEW[2]);await s.rec(1.0);
  await recUntilBg(s,hasDeep,30);
  if(!await hasDeep()){s.setSpeed(2);await recUntilBg(s,hasDeep,120);s.setSpeed(1);}
  await s.rec(1.0);an.stop=true;await recDuring(s,bg);await unsay(s);
  // back out to the whole search before the analyst takes over
  await opZoom(UR_VIEW[0],UR_VIEW[1],UR_VIEW[2]);await s.rec(0.4);
  // the sharper image arrives: the analyst zooms in on the detector's box and triages it; the operator adds an area
  await focusOn(s,'an');
  bg=bgRun(async()=>{await sleep(900);await bgArea(s,f.op,ROLE_AREA4);});
  await say(s,'The sharper image arrives','The detector marks the person');
  await openCard(id1);
  // the analyst's screen can take a moment to show the new image
  await s.recUntil(async()=>await f.an.locator('.sv-actions .sv-act-hi').first().isVisible().catch(()=>false),12);
  s.mark('highres');await s.rec(1.0);await anZoom(s,f.an,fig,5);await s.rec(1.4);
  st=await state();const real=((st.targets||[]).find(x=>x.id===id1)||{}).real!==false;
  await fClick(s,f.an,real?'.sv-act-hi':'.sv-act-no',0.8).catch(async e=>{await s.page.screenshot({path:'/tmp/fail.png'});
    const t=(st.targets||[]).find(x=>x.id===id1);console.log('DEBUG',id1,JSON.stringify(t),'stored',Object.keys(st.storedImages||{}),'deep',st.deepScannedIds,'inProg',st.inProgress,
      await f.an.evaluate(()=>{const v=simulator.views.review;return JSON.stringify({cur:v.currentImageName,item:v.items&&v.items[v.currentImageName]&&v.items[v.currentImageName].status,bar:document.querySelector('.sv-actions')&&document.querySelector('.sv-actions').innerText});}));throw e;});s.mark('triaged');await s.rec(0.5);
  {const ab=await frameOff(s,'an');await s.glide(ab.x+ab.width*0.45,ab.y+ab.height*0.8,0.7);}await s.rec(0.5);await recDuring(s,bg);await unsay(s);
  // the operator's map: the rescue trucks set off along the paths, while the analyst carries on with the scans
  await f.op.evaluate(()=>{if(window.MapTerrainController)MapTerrainController.visible=true;});
  await focusOn(s,'op');s.mark('trucks');
  await say(s,'Ground teams set off','Rescue trucks drive to the casualties along the paths');
  an={stop:false};bg=bgRun(async()=>{await sleep(600);await bgAnalyst(s,f.an,skip,an);});
  await s.rec(12.0);an.stop=true;await recDuring(s,bg);await unsay(s);await s.rec(0.5);
  await s.page.evaluate(()=>{const d=document.createElement('div');d.id='mgend';d.style.cssText='position:fixed;inset:0;background:#fff;opacity:0;z-index:100002';document.body.appendChild(d);});
  await s.rec(1.0,async t=>s.page.evaluate(o=>{document.getElementById('mgend').style.opacity=o;},Math.min(1,t/0.9)));
  return s;}


// ---- registry ----------------------------------------------------------------------------------------------------
const CLIPS={
  'paper-swarm-size-workload-task':swarmTask,
  'paper-swarm-size-workload-size-change':swarmSizeChange,
  'paper-user-study-predictive-modelling-with-prediction':pfmWith,
  'paper-user-study-predictive-modelling-without-prediction':pfmWithout,
  'paper-visualisation-quality-search-and-classify':resSearchClassify,
  'paper-visualisation-quality-high-res-request':resHighRes,
  'paper-adaptive-workload-heatmap':adaptiveHeatmap,
  'paper-digital-twin-operator':dtOperator,
  'paper-digital-twin-analyst':dtAnalyst,
  'paper-digital-twin-ground-teams':dtGround,
  'paper-aamas-demo-overview':aamasOverview,
  'paper-aamas-demo-classify-early':aamasClassifyEarly,
  'paper-aamas-demo-human-vs-auto':aamasHumanVsAuto,
  'feature-scout-user':featureScoutUser,
  'feature-programmer-tasks':featureProgrammerTasks,
  'feature-sal-village':featureSalVillage,
  'feature-sal-cliffs':featureSalCliffs,
  'feature-sal-lake':featureSalLake,
  'feature-sal-reel-village':featureSalReelVillage,
  'feature-sal-reel-cliffs':featureSalReelCliffs,
  'feature-sal-reel-lake':featureSalReelLake,
  'feature-roles':featureRoles,
  'paper-digital-twin-roads':urShowcase,
};
if(require.main===module)(async()=>{const b=await browser();
  for(const n of process.argv.slice(2)){if(!CLIPS[n])throw new Error('unknown clip '+n);
    const s=await CLIPS[n](b);s.encode(path.join(OUT,n+'.mp4'));await s.close();console.log('done',n,s.outTime().toFixed(1)+'s',JSON.stringify(s.marks));}
  await post('/reset').catch(()=>{});await b.close();})().catch(e=>{console.error(e);process.exit(1)});
module.exports={CLIPS};
