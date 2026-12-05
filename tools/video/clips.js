// Captionless loops and stills for the website.
const {browser,replay,Scene,OUT:BASEOUT}=require('./scene');
const fs=require('fs');
const OUT=BASEOUT+'/site';fs.mkdirSync(OUT,{recursive:true});
const F={all:[{top:20,left:20,bottom:120,right:20},0,[0,1]],
  heat:[{top:20,left:20,bottom:60,right:260},0,[0,.3]],
  ag:[{top:20,left:260,bottom:120,right:20},0,[0,.6],['agents']],
  at:[{top:30,left:30,bottom:150,right:30},0,[0,.6],['agents','targets']]};
const CLIPS={
  pfm_live:['pfm-live-prism',6,20,8,'all'], pfm_placebo:['pfm-placebo',6,20,8,'all'], pfm_none:['pfm-no-prediction',6,20,8,'all'],
  tri:['triage',3,5,10,'at'], scout:['scouting',2,4,8,'at'],
  heat_lens:['heatmap-lens',4,4,8,'heat'], heat_teams:['heatmap-teams',4,4,8,'all'], heat_study:['heatmap',2,3,8,'all'],
  prog_c:['programmer-limited-comms',3,3,8,'ag'], prog_u:['programmer-full-comms',3,3,8,'ag'],
};
async function clip(b,name){const [id,sp,sk,dur,f]=CLIPS[name];const s=await replay(b,'clip_'+name,id,{speed:sp,seek:sk});
  await s.fit(...F[f]);await s.hold(dur);s.encode(OUT+'/'+name+'_raw.mp4');await s.close();}
// Operator lenses: one clip per lens, and lenses.mp4, which turns them on in turn. The communication-range and
// path-prediction lenses don't draw in a replay, so they have no clip.
const LENSES={uncertainty:'#uncertainties_toggle',commsrange:'#ranges_toggle',explored:'#explored_overlay_toggle',hazard:'#hazard_overlay_toggle',prediction:'#prediction_slider'};
async function setLens(s,name,on){const sel=LENSES[name];
  if(name==='prediction'){await s.page.evaluate(([sel,on])=>{const e=document.querySelector(sel);if(!e)return;
    e.value=on?(window.__mgPredict||Math.round(Number(e.min||0)+(Number(e.max||100)-Number(e.min||0))*0.6)):(e.min||0);
    e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));},[sel,on]);return;}
  if(await s.page.isChecked(sel)!==on)await s.page.evaluate(sel=>document.querySelector(sel).click(),sel);}
async function lensClip(b,only){const s=await replay(b,'clip_lens_'+(only||'all'),'lenses',{speed:2,seek:(only==='explored'||only==='hazard')?15:3});
  await s.fit({top:20,left:300,bottom:120,right:20},0,[0,.18],['agents']);
  for(const n in LENSES)if(n!=='explored'||only&&only!=='explored')await setLens(s,n,false);await s.settle(300);
  if(only){await setLens(s,only,true);await s.hold(8);s.encode(OUT+'/lens_'+only+'_raw.mp4');}
  else{for(const n of ['uncertainty','hazard']){await setLens(s,n,true);await s.hold(3.2);await setLens(s,n,false);}
    await s.hold(2.5);s.encode(OUT+'/lenses_raw.mp4');}
  await s.close();}
// Lens loops: the same 24 s of the same recorded run, at the same zoom, once per lens setting (none, or one lens on),
// so a page can switch between them and only the lens changes. Written as lensloop_<setting>_raw.mp4, on satellite
// imagery. The run (replay lenses-tasks: Demos/OperatorLenses.json recorded with record_replay.py --operator spread
// --hazard-every 2) has large search areas over fires, patrols and the odd waypoint, with idle drones flocking, so
// the paths, hazard heatmap and explored areas build up and new tasks arrive during the loop. Predicted paths are drawn thicker
// and brighter than in the interface so they read on satellite imagery. Path prediction shows 4 steps
// of each route, and the uncertainty circles are drawn at 50 m so they can be seen at this zoom.
const LOOP={id:'lenses-tasks',seek:18,secs:24,speed:1,predict:4,uncertainty:60,zoom:16};
async function lensLoop(b,only){const s=await replay(b,'lensloop_'+only,LOOP.id,{speed:LOOP.speed,seek:LOOP.seek});
  // Zoom 16 on the scenario centre, nudged right of the lens panel: the search areas fill the view
  await s.page.evaluate(L=>{const m=(window.__mgMaps||[])[0]||$('#map_canvas').gmap('get','map');const c=MGReplay.full[0].gameCentre;
    m.setMapTypeId('satellite');m.setZoom(L.zoom);m.setCenter({lat:c.latitude,lng:c.longitude});m.panBy(-50,10);
    window.__mgPredict=L.predict;MapController.uncertaintyRadius=L.uncertainty;
    const o=$('#map_canvas').gmap('get','overlays > Circle',[]);for(const k in o)if(k.endsWith('_unc'))o[k].setOptions({radius:L.uncertainty,fillOpacity:0.45});
    const P=App.Views.Map.prototype,draw=P.drawPredictedPath;
    P.drawPredictedPath=function(d){draw.call(this,d);const o=this.$el.gmap('get','overlays > Polyline',[]);
      for(const k in o)if(k.endsWith('_pred'))o[k].setOptions({strokeColor:'#ff4d3a',strokeWeight:3,strokeOpacity:1});};},LOOP);
  await s.settle(1200);
  // In a replay the recorded state decides which overlays are drawn (its uiOptions, [on, operator may toggle]), so set
  // them there: every frame shares that object
  await s.page.evaluate(only=>{const u=MGReplay.full[0].uiOptions;const on=k=>[only===k,true];
    u.uncertainties=on('uncertainty');u.ranges=on('commsrange');u.explored=on('explored');u.hazard=on('hazard');},only);
  await setLens(s,'prediction',only==='prediction');
  await s.page.evaluate(([t,sp])=>{MGReplay.playT=t;MGReplay.speed=sp;},[LOOP.seek,LOOP.speed]);await s.settle(400);
  await s.hold(LOOP.secs);s.encode(OUT+'/lensloop_'+only+'_raw.mp4');await s.close();}
async function launch(b){const s=await new Scene(b,'launchstill',{viewport:{width:1200,height:800}}).init();await s.goto('');await s.page.screenshot({path:OUT+'/launch.png'});await s.close();}
(async()=>{const b=await browser();for(const n of process.argv.slice(2)){
  if(n==='launch')await launch(b);else if(n.startsWith('lensloop_'))await lensLoop(b,n.slice(9));else if(n==='lenses')await lensClip(b);else if(n.startsWith('lens_'))await lensClip(b,n.slice(5));else await clip(b,n);console.log('done',n);}
 await b.close();})().catch(e=>{console.error(e);process.exit(1)});
