const el = selector => document.querySelector(selector);
el('#query').addEventListener('submit', async event => {
  event.preventDefault();
  const token = el('#key').value.trim();
  el('#key').value = '';
  el('main').hidden = true;
  el('tbody').replaceChildren();
  el('button').disabled = true;
  el('#state').textContent = '正在读取…';
  try {
    const res = await fetch('/v1/quality', {
      headers: { Authorization: 'Bearer ' + token }, redirect: 'error', cache: 'no-store',
    });
    if (res.status === 401) {
      el('#state').textContent = '请核对只读令牌。';
      return;
    }
    if (!res.ok) throw Error();
    const { samples } = await res.json();
    if (!samples.length) {
      el('#state').textContent = '近 7 天暂无试播记录。请在手机上完成一批检测后同步。';
      return;
    }
    let good = 0, count = 0, passes = 0;
    for (const s of samples) {
      count += s.samples;
      passes += s.passes;
      if (s.ok) good++;
      const tr = el('tbody').insertRow();
      for (const value of [s.id.slice(0, 12), s.ok ? '可播' : '未通过',
        s.passes + ' / ' + s.samples, s.ok ? s.firstMs + ' ms' : '—',
        s.ok ? s.width + ' × ' + s.height : '—', new Date(s.time).toLocaleString('zh-CN')]) {
        tr.insertCell().textContent = value;
      }
      tr.cells[1].className = s.ok ? 'good' : 'miss';
    }
    const metrics = [samples.length, good, (100 * passes / count).toFixed(1) + '%'];
    document.querySelectorAll('strong').forEach((node, i) => node.textContent = metrics[i]);
    el('#state').textContent = '共 ' + count + ' 次试播，按最近试播时间排列。刷新页面可清除显示。';
    el('main').hidden = false;
  } catch {
    el('#state').textContent = '暂时无法读取，请稍后重试。';
  } finally {
    el('button').disabled = false;
  }
});
