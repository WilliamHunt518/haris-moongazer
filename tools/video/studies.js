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
async function featureSeaAirLand(b,file,{name,satellite=false,pan=[0,0],patrols=[],fp='#rev_med'}){
  const s=await feature(b,name,{satellite});await s.start(file,{simSpeed:1});
  let st=await state();const tg=(st.targets||[]).map(ll);
  const all=tg.concat(st.agents.map(ll)).concat(patrols.flat());
  await fitTo(s,all,{top:150,left:70,bottom:60,right:150});   // the top-left of the map holds the overlay panel
  // start a little off the area, so the operator's pan brings it into view
  await s.page.evaluate(([dx,dy,GM])=>{const m=eval(GM);if(m)m.panBy(dx,dy);},[pan[0],pan[1],GM]);await sleep(3000);
  await s.rec(1.5);
  // turn on Roads and water (some scenarios already have it on: then the operator turns it off and on again)
  if(await s.page.isChecked('#terrain_overlay_toggle').catch(()=>false)){await s.clickOn('#terrain_overlay_toggle',0.9);await s.rec(0.8);}
  await s.clickOn('#terrain_overlay_toggle',0.9);await s.rec(1.2);s.mark('terrain');
  if(pan[0]||pan[1]){const m=await mapPx(s,...tg[0]);const B=m.box,cx=(B.l+B.r)/2,cy=(B.t+B.b)/2;
    await s.dragMap(cx-pan[0]/2,cy-pan[1]/2,cx+pan[0]/2,cy+pan[1]/2,1.3);await s.rec(0.8);}
  await s.clickOn('text=Task Edit',0.7).catch(()=>{});await s.clickOn('#add_region_task_mode',0.7);
  // each area as large as it can be without meeting the next one
  const tpx=[];for(const p of tg)tpx.push(await mapPx(s,...p));let gap=1e9;
  for(let i=0;i<tpx.length;i++)for(let j=i+1;j<tpx.length;j++)gap=Math.min(gap,Math.max(Math.abs(tpx[i].x-tpx[j].x)/1.25,Math.abs(tpx[i].y-tpx[j].y)));
  const half=Math.max(40,Math.min(72,gap*0.45));
for(const p of tg)await drawArea(s,p,half);s.mark('areas');
  await s.clickOn('#pan_mode',0.5).catch(()=>{});
  await s.clickOn('text=Run Auto Allocation',0.8);await s.rec(1.2);
  await s.clickOn('text=Confirm Allocation',0.7);await fillAllocation();s.mark('allocated');await s.rec(1.0);
  if(patrols.length){await s.clickOn('text=Task Edit',0.7).catch(()=>{});await s.clickOn('#add_patrol_task_mode',0.7);for(const r of patrols)await drawPatrol(s,r);
    await s.clickOn('#pan_mode',0.5).catch(()=>{});s.mark('patrols');await s.rec(2.0);}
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
};
if(require.main===module)(async()=>{const b=await browser();
  for(const n of process.argv.slice(2)){if(!CLIPS[n])throw new Error('unknown clip '+n);
    const s=await CLIPS[n](b);s.encode(path.join(OUT,n+'.mp4'));await s.close();console.log('done',n,s.outTime().toFixed(1)+'s',JSON.stringify(s.marks));}
  await post('/reset').catch(()=>{});await b.close();})().catch(e=>{console.error(e);process.exit(1)});
module.exports={CLIPS};
