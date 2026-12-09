// Stills and a short clip for a LinkedIn banner panel: the Moongazer (modern) look, on satellite imagery and on the
// road map, with the Explored and Hazard overlays both on, several tasks at once and ten drones. It loads the map
// once: both map types are filmed in the same page. No cursor or pop-ups. Writes to $HARIS_VIDEO_OUT/banner:
// banner_<type>.mp4 (1920x1080) and banner_<type>_<t>.png every 3 s, where <t> is the replay time in seconds.
const {browser,replay,OUT:BASEOUT}=require('./scene');
const fs=require('fs');
const OUT=BASEOUT+'/banner';fs.mkdirSync(OUT,{recursive:true});
// BANNER_ID picks the run: banner-patrols (default) is the digital twin chapter figure staged for the banner (two
// patrol loops and three search regions, tools/record_replay.py --operator banner), filmed early so the explored and
// hazard overlays are still ribbons along the routes. lenses-tasks is the operator-lens run (filmed from 16 s).
const E=process.env, ID=E.BANNER_ID||'banner-patrols', LENS=ID==='lenses-tasks';
const B={id:ID,from:Number(E.BANNER_FROM||(LENS?16:12)),secs:Number(E.BANNER_SECS||12),zoom:Number(E.BANNER_ZOOM||(LENS?16:17)),
  pan:LENS?[25,0]:[0,0],vp:LENS?{width:1280,height:720}:{width:1600,height:900},
  // Heatmap point radius in degrees (the interface uses 0.0005): smaller, the explored and hazard trails read as ribbons
  radius:Number(E.BANNER_RADIUS||(LENS?0:0.0002)),stills:[],chrome:LENS};
for(let t=0;t<B.secs;t+=3)B.stills.push(t);B.stills.push(B.secs-0.5);  // a still every 3 s and one at the end
async function film(s,type,ranges){
  await s.page.evaluate(([t,B,r])=>{const m=(window.__mgMaps||[])[0]||$('#map_canvas').gmap('get','map');const c=MGReplay.full[0].gameCentre;
    MGReplay.full[0].uiOptions.ranges=[r,true];
    m.setMapTypeId(t);m.setZoom(B.zoom);m.setCenter({lat:c.latitude,lng:c.longitude});m.panBy(...B.pan);
    MGReplay.playT=B.from;MGReplay.speed=1;},[type,B,!!ranges]);
  await s.settle(2500);
  const tag=type+(ranges?'_comms':'');let k=0;
  await s.hold(B.secs,async (f,i)=>{if(k<B.stills.length&&i>=Math.round(B.stills[k]*30)){
    await s.page.screenshot({path:`${OUT}/banner_${tag}_${B.from+B.stills[k]}.png`});k++;}});}
(async()=>{const b=await browser();
  const s=await replay(b,'banner',B.id,{speed:1,seek:B.from,opts:{look:'modern',viewport:B.vp}});
  // Over the network the recording can still be loading; wait for it (the page clock is frozen, so advance it)
  for(let i=0;i<60&&!await s.page.evaluate(()=>!!(window.MGReplay&&MGReplay.full&&MGReplay.full.length));i++)await s.settle(500);
  // In a replay the recorded uiOptions decide which overlays are drawn ([on, operator may toggle])
  await s.page.evaluate(chrome=>{const u=MGReplay.full[0].uiOptions;
    u.uncertainties=[false,true];u.ranges=[false,true];u.explored=[true,true];u.hazard=[true,true];
    // Keep the frame clean: no Google pop-ups or info windows and, for the staged run, no time boxes or lens panel
    const st=document.createElement('style');st.textContent='.gm-style-iw-c,.gm-style-iw-tc,div:has(> .dismissButton){display:none!important}'
      +(chrome?'':'#game_info{visibility:hidden!important}');document.head.appendChild(st);},B.chrome);
  if(B.radius)await s.page.evaluate(r=>{const H=MapHazardController.heatmap;for(const k in H)H[k].cfg.radius=r;},B.radius);
  await s.hideCursor();
  await film(s,'satellite');
  const n1=s.n;await film(s,'roadmap');const n2=s.n;
  // Split the frames into one clip per map type
  const {execFileSync}=require('child_process');
  for(const [t,start,count] of [['satellite',0,n1],['roadmap',n1,n2-n1]])
    execFileSync('ffmpeg',['-y','-loglevel','error','-framerate','30','-start_number',String(start),'-i',s.dir+'/%06d.jpg',
      '-frames:v',String(count),'-c:v','libx264','-preset','medium','-crf','17','-pix_fmt','yuv420p',`${OUT}/banner_${t}.mp4`]);
  await s.close();await b.close();console.log('done banner');
})().catch(e=>{console.error(e);process.exit(1)});
