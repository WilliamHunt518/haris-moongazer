// Stills and a short clip for a LinkedIn banner panel: the Moongazer (modern) look, on satellite imagery and on the
// road map, with the Explored and Hazard overlays both on, several search areas at once and ten drones, some
// flocking. It plays the lens-loop run (replay lenses-tasks) and loads the map once: both map types are filmed in
// the same page. No cursor or pop-ups. Writes to $HARIS_VIDEO_OUT/banner: banner_<type>.mp4 (1920x1080) and
// banner_<type>_<t>.png at a few moments, where <t> is the replay time in seconds.
const {browser,replay,OUT:BASEOUT}=require('./scene');
const fs=require('fs');
const OUT=BASEOUT+'/banner';fs.mkdirSync(OUT,{recursive:true});
// From 16 s the explored and hazard areas have built up and the idle drones flock in the middle; panned so the search areas sit in the middle of the map
const B={id:'lenses-tasks',from:Number(process.env.BANNER_FROM||16),secs:12,zoom:16,pan:[25,0],stills:[0,3,6,9,11.5]};
async function film(s,type){
  await s.page.evaluate(([t,B])=>{const m=(window.__mgMaps||[])[0]||$('#map_canvas').gmap('get','map');const c=MGReplay.full[0].gameCentre;
    m.setMapTypeId(t);m.setZoom(B.zoom);m.setCenter({lat:c.latitude,lng:c.longitude});m.panBy(...B.pan);
    MGReplay.playT=B.from;MGReplay.speed=1;},[type,B]);
  await s.settle(2500);
  const n0=s.n;let k=0;
  await s.hold(B.secs,async (f,i)=>{if(k<B.stills.length&&i>=Math.round(B.stills[k]*30)){
    await s.page.screenshot({path:`${OUT}/banner_${type}_${B.from+B.stills[k]}.png`});k++;}});
  return n0;}
(async()=>{const b=await browser();
  const s=await replay(b,'banner',B.id,{speed:1,seek:B.from,opts:{look:'modern',viewport:{width:1280,height:720}}});
  // Over the network the recording can still be loading; wait for it (the page clock is frozen, so advance it)
  for(let i=0;i<60&&!await s.page.evaluate(()=>!!(window.MGReplay&&MGReplay.full&&MGReplay.full.length));i++)await s.settle(500);
  // In a replay the recorded uiOptions decide which overlays are drawn ([on, operator may toggle])
  await s.page.evaluate(()=>{const u=MGReplay.full[0].uiOptions;
    u.uncertainties=[false,true];u.ranges=[false,true];u.explored=[true,true];u.hazard=[true,true];
    // Keep the frame clean: no Google pop-ups or info windows
    const st=document.createElement('style');st.textContent='.gm-style-iw-c,.gm-style-iw-tc,div:has(> .dismissButton){display:none!important}';document.head.appendChild(st);});
  await s.hideCursor();
  await film(s,'satellite');
  const n1=s.n;await film(s,'roadmap');
  // Split the frames into one clip per map type
  const {execFileSync}=require('child_process');
  for(const [t,start,count] of [['satellite',0,n1],['roadmap',n1,s.n-n1]])
    execFileSync('ffmpeg',['-y','-loglevel','error','-framerate','30','-start_number',String(start),'-i',s.dir+'/%06d.jpg',
      '-frames:v',String(count),'-c:v','libx264','-preset','medium','-crf','17','-pix_fmt','yuv420p',`${OUT}/banner_${t}.mp4`]);
  await s.close();await b.close();console.log('done banner');
})().catch(e=>{console.error(e);process.exit(1)});
