import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

test('battery view hides invalid voltage and fetches history only while visible and expanded', async () => {
  const nodes = new Map(), calls = [], bars = [];
  function $(id) {
    if (!nodes.has(id)) nodes.set(id, {
      addEventListener(name, fn) { this[name] = fn; },
      width:1440, height:360,
      getContext: () => ({clearRect() {}, fillRect(...args) { bars.push(args); }})
    });
    return nodes.get(id);
  }
  const document = {hidden:false}, window = {};
  const api = async path => {
    calls.push(path);
    return {start:0,end:3600000,step:60000,points:[{time:0,low:8,high:14,mean:12}]};
  };
  runInNewContext(readFileSync(new URL('../public/battery.js', import.meta.url),'utf8'),
    {document, window, $, api, current:{}});
  const b = {valid:true,voltage:10.8,status:'LIVE',warning:'LOW',observedAt:100};
  window.renderBattery(b);
  assert.equal($('voltage').textContent,'10.800 V');
  assert.match($('usb-status').textContent,/低電圧/);
  assert.equal(calls.length,0);
  const history = $('battery-history');
  history.open = true;
  document.hidden = true;
  await history.toggle();
  assert.equal(calls.length,0);
  document.hidden = false;
  $('battery-hours').value = '720';
  await history.toggle();
  assert.deepEqual(calls,['/api/battery/history?hours=720']);
  assert.ok(bars.some(([, , ,height]) => height > 300));
  window.renderBattery({...b,valid:false,status:'STALE',warning:'LOST'});
  assert.equal($('voltage').textContent,'—');
  assert.match($('usb-status').textContent,/通信断/);
  assert.equal(calls.length,1);
});
