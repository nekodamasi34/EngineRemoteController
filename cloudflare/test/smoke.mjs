// Integration check against `wrangler dev`; only a simulated local device is used.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const keys = Object.fromEntries(readFileSync(new URL('../.dev.vars', import.meta.url), 'utf8').trim().split(/\r?\n/).map(x => x.split('=')));
const base = 'http://127.0.0.1:8787';
let cookie;
async function call(path, data, role = 'operator') {
  const headers = data === undefined ? {} : {'Content-Type':'application/json',Origin:base};
  if (role === 'operator' && cookie) headers.Cookie = cookie;
  if (role === 'device') headers.Authorization = 'Bearer '+keys.DEVICE_TOKEN;
  return fetch(base+path,{method:data===undefined?'GET':'POST',headers,body:data===undefined?undefined:JSON.stringify(data)});
}
const state = {connected:true,ready:true,busy:false,status:'ローカル検証用の模擬端末',channels:Array(8).fill('OFF')};
const sessionId = crypto.randomUUID();
const poll = results => call('/api/device/poll',{deviceId:'engine-1',sessionId,state,results},'device');
const page = await call('/', undefined, 'none');
assert.equal(page.status,200);
assert.match(await page.text(),/エンジン操作/);
assert.match(page.headers.get('content-security-policy'),/frame-ancestors 'none'/);
assert.equal((await call('/api/status',undefined,'none')).status,401);
const login=await call('/api/login',{token:keys.OPERATOR_TOKEN},'none');
assert.equal(login.status,200);
cookie=login.headers.get('set-cookie').split(';')[0];
assert.equal((await poll([])).status,200);
const id=crypto.randomUUID();
const posted=await call('/api/commands',{id,action:'alarm',durationMs:1000});
assert.equal(posted.status,201,await posted.text());
const reply=await (await poll([])).json();
assert.equal(reply.command.id,id);
assert.equal((await (await poll([])).json()).command,null);
assert.equal((await poll([{id,claimId:reply.command.claimId,state:'succeeded',message:'模擬端末の検証完了'}])).status,200);
const summary=await (await call('/api/status')).json();
assert.equal(summary.commands.find(c=>c.id===id).state,'succeeded');
state.connected=false; state.ready=false; state.status='ローカル検証終了 / Bluetooth未接続';
await poll([]);
console.log('ローカルWorkers/D1: Web配信、認証、指示登録、1回の取得、結果報告、状態表示を検証しました。実機操作は行っていません。');
const viewerId=crypto.randomUUID();
assert.equal((await call('/api/camera/watch',{viewerId,mode:'detail'})).status,200);
assert.equal((await (await poll([])).json()).camera.mode,'detail');
const image=await fetch(base+'/api/device/camera/frame',{method:'POST',headers:{Authorization:'Bearer '+keys.DEVICE_TOKEN,'Content-Type':'image/jpeg','X-Captured-At':String(Date.now())},body:new Uint8Array([255,216,255,217])});
assert.equal(image.status,200,await image.text());
const latest=await call('/api/camera/frame');assert.equal(latest.status,200);assert.equal((await latest.arrayBuffer()).byteLength,4);
assert.match(latest.headers.get('cache-control'),/no-store/);
assert.equal((await call('/api/camera/frame',undefined,'none')).status,401);
assert.equal((await call('/api/camera/watch',{viewerId,mode:'off'})).status,200);
assert.equal((await (await poll([])).json()).camera.mode,'off');
console.log('ローカルWorkers/D1/R2: 監視要求、ポーリング連携、模擬JPEG上書き保存、認証付き配信、OFFを検証しました。');

const now = Date.now();
const minute = {start:Math.floor(now/60000)*60000-60000, minVoltage:8.1, maxVoltage:13,
  averageVoltage:12.7,lastVoltage:12.8,sampleCount:600};
const battery = {valid:true,connected:true,status:'LIVE',warning:'NONE',observedAt:now,voltage:12.8,
  minVoltage:12.6,maxVoltage:13,averageVoltage:12.8,sampleRateHz:10,sampleCount:50,minute};
assert.equal((await call('/api/battery/history',undefined,'none')).status,401);
for(let n=0;n<2;n++) {
  assert.equal((await call('/api/device/poll',{deviceId:'engine-1',sessionId,state,battery},'device')).status,200);
}
let snapshot;
for(let n=0;n<20;n++) {
  snapshot=(await (await call('/api/status')).json()).battery;
  if(snapshot?.observedAt===now) break;
  await new Promise(resolve=>setTimeout(resolve,100));
}
assert.equal(snapshot?.voltage,12.8);
const history=await (await call('/api/battery/history?hours=1')).json();
const points=history.points.filter(p=>p.time===minute.start);
assert.equal(points.length,1);
assert.equal(points[0].samples,600);
assert.equal(points[0].low,8.1);
console.log('ローカルWorkers/D1: 電圧の同梱、最新値、履歴認証、分集計と重複防止を検証しました。');
