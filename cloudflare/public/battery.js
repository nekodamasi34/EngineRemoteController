(() => {
  const panel = $('battery-history'), hours = $('battery-hours'), chart = $('battery-chart');
  const context = chart.getContext('2d');
  const volts = v => Number.isFinite(v) ? v.toFixed(3) + ' V' : '—';
  const time = t => new Date(t).toLocaleString('ja-JP');
  const labels = {LIVE:'受信中',STALE:'受信停止',WAIT:'データ待ち',PERMISSION:'許可待ち',
    DENIED:'許可拒否',SELECT:'機器未選択',ABSENT:'未接続',ERROR:'通信エラー',OFFLINE:'更新停止'};
  const warnings = {LOW:'低電圧',HIGH:'過電圧',LOST:'通信断'};
  let next = 0, generation = 0;

  function draw({start,end,step,points}) {
    const {width,height} = chart;
    context.clearRect(0,0,width,height);
    if (!points.length) { $('battery-range').textContent = '履歴なし'; return; }
    const low = Math.min(...points.map(p => p.low)), high = Math.max(...points.map(p => p.high));
    const y = v => height - 8 - (v - low) / Math.max(0.001,high - low) * (height - 16);
    context.fillStyle = '#8294a6';
    for (let i = 0; i <= 4; i++) context.fillRect(0,7 + i * (height - 16) / 4,width,2);
    for (const p of points) {
      const x = width * (p.time + step / 2 - start) / (end - start);
      context.fillStyle = '#da873c';
      context.fillRect(x - 1,y(p.high),3,Math.max(2,y(p.low) - y(p.high)));
      context.fillStyle = '#208ce0';
      context.fillRect(x - 2,y(p.mean) - 2,5,5);
    }
    $('battery-range').textContent = time(start) + ' → ' + time(end) + '（' + step/60000 +
      '分単位） 上端 ' + volts(high) + ' / 下端 ' + volts(low);
  }

  async function history(force = false) {
    if (!panel.open || document.hidden || $('dashboard').hidden || (!force && Date.now() < next)) return;
    const id = ++generation;
    next = Date.now() + 60000;
    try {
      const data = await api('/api/battery/history?hours=' + hours.value);
      if (id === generation) draw(data);
    } catch {
      if (id === generation) {
        context.clearRect(0,0,chart.width,chart.height);
        $('battery-range').textContent = '履歴を取得できませんでした';
      }
    }
  }
  panel.addEventListener('toggle', () => history());
  hours.addEventListener('change', () => history(true));
  window.renderBattery = b => {
    $('voltage').textContent = b?.valid ? volts(b.voltage) : '—';
    $('usb-status').textContent = b ? 'Arduino ' + (labels[b.status] || '不明') +
      (warnings[b.warning] ? ' ／ 警告 ' + warnings[b.warning] : '') +
      ' ／ 最終測定 ' + (b.observedAt ? time(b.observedAt) : '—') : '測定情報なし';
    $('battery-stats').textContent = b?.valid ? '直近5秒　最低 ' + volts(b.minVoltage) +
      ' ／ 最高 ' + volts(b.maxVoltage) + ' ／ 平均 ' + volts(b.averageVoltage) : '';
    if ($('dashboard').hidden) {
      generation++;
      next = 0;
      context.clearRect(0,0,chart.width,chart.height);
      $('battery-range').textContent = '';
    } else if (current) history();
  };
})();
