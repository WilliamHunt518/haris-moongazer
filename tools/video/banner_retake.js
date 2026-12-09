// Stills for the LinkedIn banner (Dec 2026 retake), filmed from recorded runs so they need only one map load each:
//   scan:     the AAMAS 2023 scouting demo in the CLASSIC look (plane icons): the scan pop-up for Target-Unknown-1, with
//             its sentence, blurred aerial image and Casualty / No Casualty buttons, moved just below its target so
//             that above it UAV-2 flies in from the right along its path line to that labelled target.
//   delivery: the predictive formal modelling study with prediction (package delivery, nine drones) in the MODERN look on satellite
//             imagery: task pins, quadrotors with their paths, and the side panel's mission cost bar and buttons.
// No cursor, time boxes or score overlay. Writes $HARIS_VIDEO_OUT/retake/<shot>_<map type>_<t>.png (1920x1080), t in
// replay seconds. node banner_retake.js [scan] [delivery]
const {browser,replay,OUT:BASEOUT}=require('./scene');
const fs=require('fs');
const OUT=BASEOUT+'/retake';fs.mkdirSync(OUT,{recursive:true});
const E=process.env;
const GM="((window.__mgMaps||[])[0]||$('#map_canvas').gmap('get','map'))";
async function loaded(s){for(let i=0;i<60&&!await s.page.evaluate(()=>!!(window.MGReplay&&MGReplay.full&&MGReplay.full.length));i++)await s.settle(500);}
async function clean(s,extra=''){await s.page.evaluate(css=>{const st=document.createElement('style');
  st.textContent='#game_info,#scout_score,#mgcur{visibility:hidden!important} div:has(> .dismissButton){display:none!important}'+css;
  document.head.appendChild(st);},extra);await s.hideCursor();}
// Play from `from`, taking a still at each of `at` (replay seconds)
async function stills(s,tag,from,at){await s.page.evaluate(t=>{MGReplay.playT=t;MGReplay.speed=1;},from);
  let t=from;for(const a of at){await s.settle(Math.max(0,(a-t)*1000));t=a;await s.page.screenshot({path:`${OUT}/${tag}_${a}.png`});}}

// Target-Unknown-1 is approached from the east by UAV-2 over the first 12 s (resolution level 5 down to 1)
const SCAN={id:'scouting',target:'Target-Unknown-1',from:Number(E.SCAN_FROM||5),at:[6,7,8,9,10],zoom:Number(E.SCAN_ZOOM||17),
  pos:[0.42,0.2]};  // where the target sits in the map, as fractions of its width and height
async function scan(b){
  const s=await replay(b,'retake_scan',SCAN.id,{speed:1,seek:SCAN.from,opts:{look:'classic'}});await loaded(s);
  await clean(s,'.gm-style-iw-tc{display:none!important}');
  for(const type of ['roadmap','satellite']){
    await s.page.evaluate(([S,type,GM])=>{const m=eval(GM);m.setMapTypeId(type);m.setZoom(S.zoom);
      MGReplay.playT=S.from;MGReplay.speed=0;},[SCAN,type,GM]);await s.settle(1500);
    // Open the pop-up the way a click on the target does, then move it below the target, clear of the plane
    await s.page.evaluate(([S,GM])=>{const mk=$('#map_canvas').gmap('get','markers')[S.target];google.maps.event.trigger(mk,'click');},[SCAN,GM]);
    await s.settle(1200);
    await s.page.evaluate(([S,GM])=>{const m=eval(GM),d=m.getDiv(),mk=$('#map_canvas').gmap('get','markers')[S.target];
      const iw=$('#map_canvas').gmap('get','iw');const box=document.querySelector('.gm-style-iw-c');const h=box?box.offsetHeight:420;
      if(iw)iw.setOptions({disableAutoPan:true,pixelOffset:new google.maps.Size(0,h+80)});
      m.setCenter(mk.getPosition());m.panBy(Math.round(d.offsetWidth*(0.5-S.pos[0])),Math.round(d.offsetHeight*(0.5-S.pos[1])));},[SCAN,GM]);
    await s.settle(1500);
    await stills(s,'scan_'+type,SCAN.from,SCAN.at);
    await s.page.evaluate(()=>{const iw=$('#map_canvas').gmap('get','iw');if(iw)iw.close();});await s.settle(300);
  }
  await s.close();}

// The with-prediction delivery run with five drones added from the hub early on (nine out delivering, one short of the limit so Add Agent stays enabled), recorded with live
// PRISM estimates (record_replay.py --operator pfmadd). Stills when every estimate is in, so the Add Agent and Remove
// Agent buttons show their time and cost
const DEL={id:E.DEL_ID||'pfm-more-drones',from:Number(E.DEL_FROM||28),at:(E.DEL_AT||'30,36,60,66,90,96,120').split(',').map(Number)};
async function delivery(b){
  const s=await replay(b,'retake_delivery',DEL.id,{speed:1,seek:DEL.from,opts:{look:'modern'}});await loaded(s);await clean(s);
  await s.fit({top:30,left:30,bottom:30,right:30},0,[0,1],['agents','tasks']);
  // Drones and nearby pins in the middle of the map; the side panel scrolled down to the cost bar, score and the Add
  // Agent / Remove Agent buttons
  await s.page.evaluate(GM=>{const m=eval(GM);m.setMapTypeId('satellite');m.panBy(0,130);
    const a=document.getElementById('remove_agent')||document.getElementById('add_agent');if(a)a.scrollIntoView({block:'end'});},GM);
  await s.settle(1500);
  await stills(s,'delivery_satellite',DEL.from,DEL.at);
  await s.close();}

(async()=>{const b=await browser();const which=process.argv.slice(2);const all=!which.length;
  if(all||which.includes('scan'))await scan(b);
  if(all||which.includes('delivery'))await delivery(b);
  await b.close();console.log('done retake');})().catch(e=>{console.error(e);process.exit(1)});
