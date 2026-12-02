// mat.chast: network-first для страниц, кэш — на случай отсутствия сети
const CACHE='matchast-v2';
const ASSETS=['./','index.html','manifest.json','icon-192.png','icon-512.png','img/bag.png','img/bolt.png','img/brief.png','img/bulb.png','img/cal_blue.png','img/cal_check.png','img/calc.png','img/chart_green.png','img/coins_big.png','img/coins_pill.png','img/doc.png','img/gear_light.png','img/gear_ring.png','img/h_barbtn.png','img/h_car.png','img/h_dots.png','img/h_food.png','img/h_home.png','img/h_market.png','img/h_pie.png','img/h_tools.png','img/hdr_cal.png','img/hdr_gear.png','img/i_car.png','img/i_food.png','img/i_home.png','img/i_market.png','img/i_tools.png','img/n_bars_off.png','img/n_bars_on.png','img/n_gear_off.png','img/n_gear_off2.png','img/n_gear_on.png','img/n_plus_off.png','img/n_plus_off2.png','img/n_plus_on.png','img/pie.png','img/pill_cal.png','img/s_cal.png','img/s_car.png','img/s_chart.png','img/s_cloud.png','img/s_coins.png','img/s_food.png','img/s_home.png','img/s_market.png','img/s_pie.png','img/s_tools.png','img/seg_all.png','img/seg_month.png','img/seg_quarter.png','img/seg_year.png','img/trend.png'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(CACHE).then(c=>c.addAll(ASSETS)).then(()=>self.skipWaiting()));});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(ks=>Promise.all(ks.filter(k=>k!==CACHE).map(k=>caches.delete(k)))).then(()=>self.clients.claim()));});
self.addEventListener('fetch',e=>{
  if(e.request.method!=='GET') return;
  e.respondWith(fetch(e.request).then(r=>{const c=r.clone();caches.open(CACHE).then(ch=>ch.put(e.request,c)).catch(()=>{});return r;}).catch(()=>caches.match(e.request)));
});
