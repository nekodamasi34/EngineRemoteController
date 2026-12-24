const minute = 60000;
const retention = 30 * 86400000;
const voltage = n => Number.isFinite(n) && n >= 0 && n <= 27.73;
const links = ['SELECT','ABSENT','PERMISSION','DENIED','ERROR','WAIT','LIVE','STALE'];
const connected = ['WAIT','LIVE','STALE'];

function stats(s, max) {
  return Number.isInteger(s.sampleCount) && s.sampleCount > 0 && s.sampleCount <= max &&
    [s.minVoltage, s.maxVoltage, s.averageVoltage].every(voltage) &&
    s.minVoltage <= s.averageVoltage + 1e-9 && s.averageVoltage <= s.maxVoltage + 1e-9;
}

function validate(b, now) {
  if (!b || typeof b !== 'object' || new TextEncoder().encode(JSON.stringify(b)).length > 1024 ||
      !links.includes(b.status) || b.connected !== connected.includes(b.status) ||
      b.valid !== (b.status === 'LIVE') || !['LOW','HIGH','LOST','NONE'].includes(b.warning) ||
      !Number.isFinite(b.sampleRateHz) || b.sampleRateHz < 0 || b.sampleRateHz > 100 ||
      (b.observedAt != null && (!Number.isSafeInteger(b.observedAt) || b.observedAt < now - retention || b.observedAt > now + 5000)) ||
      (b.sampleCount === 0 ? [b.minVoltage,b.maxVoltage,b.averageVoltage].some(x => x != null) : !stats(b, 500))) return false;
  if (b.valid) return voltage(b.voltage) && b.sampleCount > 0 && b.voltage >= b.minVoltage &&
    b.voltage <= b.maxVoltage && b.observedAt != null && b.warning !== 'LOST';
  return b.voltage == null && ['LOST','NONE'].includes(b.warning);
}

export async function saveBattery(env, b, now) {
  if (!validate(b, now)) return;
  const {minute: m, voltage, minVoltage, maxVoltage, averageVoltage, sampleRateHz, sampleCount,
    observedAt, valid, connected, warning, status} = b;
  const payload = JSON.stringify({voltage,minVoltage,maxVoltage,averageVoltage,sampleRateHz,
    sampleCount,observedAt,valid,connected,warning,status});
  const queries = [env.DB.prepare(`INSERT INTO battery_latest(device_id,received_at,payload) VALUES(?,?,?)
    ON CONFLICT(device_id) DO UPDATE SET received_at=excluded.received_at,payload=excluded.payload
    WHERE excluded.received_at >= battery_latest.received_at`).bind(env.DEVICE_ID, now, payload)];
  if (m && Number.isSafeInteger(m.start) && m.start % minute === 0 && m.start >= now - 3 * minute &&
      m.start + minute <= now + 5000 && stats(m, 6000) && Number.isFinite(m.lastVoltage) &&
      m.lastVoltage >= m.minVoltage && m.lastVoltage <= m.maxVoltage) {
    queries.push(env.DB.prepare(`INSERT OR IGNORE INTO battery_minutes
      (device_id,minute,low,high,mean,last,samples) VALUES(?,?,?,?,?,?,?)`)
      .bind(env.DEVICE_ID,m.start,m.minVoltage,m.maxVoltage,m.averageVoltage,m.lastVoltage,m.sampleCount));
  }
  await env.DB.batch(queries);
}

export async function latestBattery(env, lastSeen, now) {
  if (!lastSeen) return null;
  const row = await env.DB.prepare('SELECT payload FROM battery_latest WHERE device_id=? AND received_at=?')
    .bind(env.DEVICE_ID, lastSeen).first();
  if (!row) return null;
  const b = JSON.parse(row.payload);
  // Android checks the three-second serial timeout. Allow for the five-second uplink cadence.
  if (now - lastSeen >= 10000 || (b.valid && (lastSeen - b.observedAt >= 3000 || now - b.observedAt >= 10000)))
    return {...b,valid:false,connected:false,voltage:null,warning:'NONE',status:'OFFLINE'};
  return b;
}

export async function batteryHistory(env, url, fail) {
  const range = url.searchParams.get('hours') ?? '1';
  if (!['1','6','24','168','720'].includes(range)) fail(400,'表示期間が不正です');
  const step = Math.ceil(Number(range) * 60 / 720) * minute;
  const end = Math.floor(Date.now() / minute) * minute;
  const start = end - Number(range) * 3600000;
  const {results} = await env.DB.prepare(`SELECT CAST((minute-?)/? AS INTEGER)*?+? AS time,
    MIN(low) AS low, MAX(high) AS high, SUM(mean*samples)/SUM(samples) AS mean,
    SUM(samples) AS samples FROM battery_minutes
    WHERE device_id=? AND minute>=? AND minute<? GROUP BY time ORDER BY time LIMIT 720`)
    .bind(start,step,step,start,env.DEVICE_ID,start,end).all();
  return {start,end,step,points:results};
}

export async function cleanupBattery(env, now) {
  await env.DB.batch([env.DB.prepare(`DELETE FROM battery_minutes WHERE rowid IN
    (SELECT rowid FROM battery_minutes WHERE minute<? ORDER BY minute LIMIT 100)`).bind(now - retention),
    env.DB.prepare('DELETE FROM battery_latest WHERE received_at<?').bind(now - retention)]);
}
