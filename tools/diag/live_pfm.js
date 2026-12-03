// Temporary diagnostic: plays a PFM scenario on the live demo with Google Maps blocked (no key use) and logs the
// completion estimate and state-fetch latency every 10 s.
const { chromium } = require('playwright');
(async () => {
  const host = process.env.HOST || 'https://haris-moongazer.fly.dev';
  const b = await chromium.launch();
  const p = await b.newPage({ viewport: { width: 1400, height: 900 } });
  // One map load per run; the Maps quota is small
  let lat = [], n = 0;
  p.on('requestfinished', rq => { if (rq.url().includes('state.json')) { n++; lat.push(rq.timing().responseEnd); } });
  await p.goto(host + '/play?look=classic&scenario=' + (process.env.SCEN || 'PFM_SFV.json'), { timeout: 90000 });
  console.log('URL', p.url());
  p.on('console', m => { if (m.type() === 'error') console.log('CONSOLE', m.text().slice(0, 160)); });
  await p.waitForTimeout(4000);
  try { await p.click('text=Start Scenario', { timeout: 8000 }); } catch (e) { console.log('no start button'); }
  for (let i = 0; i < +(process.env.SECS || 200) / 10; i++) {
    lat = []; n = 0;
    await p.waitForTimeout(10000);
    const t = await p.evaluate(() => [document.getElementById('bounded_prediction_text')?.innerText,
      document.getElementById('bounded_prediction_circle')?.className, document.getElementById('add_agent')?.innerText,
      (document.body.innerText.match(/Sim Time: [0-9:]+/) || [])[0]]);
    lat.sort((a, c) => a - c);
    console.log(`${(i + 1) * 10}s fetches=${n} p50=${Math.round(lat[lat.length >> 1] || -1)}ms p95=${Math.round(lat[Math.floor(lat.length * .95)] || -1)}ms`, JSON.stringify(t));
  }
  await p.screenshot({ path: 'live.png' });
  await b.close();
})();
