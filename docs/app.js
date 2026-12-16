'use strict';
const $ = id => document.getElementById(id);
const URL_RE = /^https:\/\/[A-Za-z0-9.-]+\.(firebaseio\.com|firebasedatabase\.app)$/;
const CODE_RE = /^[A-Za-z0-9]{32,64}$/;
let pair = localStorage.getItem('pair');
let config = {}, apps = [], loaded = false, dirty = false, busy = false, version = 0;

const base = () => { const [url, code] = pair.split('|'); return `${url}/families/${code}`; };
const say = text => { $('msg').textContent = text; };

function parsePair(text) {
  const [url = '', code = ''] = text.trim().split('|');
  const clean = url.trim().replace(/\/+$/, '');
  return URL_RE.test(clean) && CODE_RE.test(code.trim()) ? `${clean}|${code.trim()}` : null;
}

async function api(path, options) {
  const res = await fetch(`${base()}${path}.json`, { cache: 'no-store', ...options });
  if (!res.ok) throw new Error(res.status === 401 ? 'الصلاحيات مرفوضة: تأكد من قواعد Firebase' : `خطأ ${res.status}`);
  return res.json();
}

async function saveConfig(changes) {
  if (!loaded) return say('انتظر حتى يتم الاتصال');
  const next = { ...config, ...changes };
  busy = true;
  version++;
  try {
    await api('/config', { method: 'PUT', body: JSON.stringify(next) });
    config = next;
    say('');
  } catch (e) {
    say('ما انحفظ: ' + e.message);
  }
  busy = false;
  render();
}

async function refresh() {
  if (!pair || busy) return;
  const started = version, current = pair;
  try {
    const data = (await api('')) || {};
    // تجاهل الرد القديم إذا صار حفظ أثناء الطلب
    if (started !== version || current !== pair) return;
    config = data.config || {};
    const list = Object.values(data.apps || {}).sort((a, b) => a.n.localeCompare(b.n, 'ar'));
    const changed = JSON.stringify(list) !== JSON.stringify(apps);
    apps = list;
    const first = !loaded;
    loaded = true;
    say('');
    renderStatus(data.status);
    render(changed || first);
  } catch (e) {
    say('تعذر الاتصال: ' + e.message);
  }
}

function renderStatus(s) {
  if (!s) return;
  $('device').textContent = s.device || 'جهاز الطفل';
  const ago = Math.max(0, Math.round((Date.now() - s.lastSeen) / 1000));
  const seen = ago < 60 ? '🟢 متصل الآن' : `⚪ آخر ظهور: ${new Date(s.lastSeen).toLocaleString('ar-SA')}`;
  const diag = [
    s.service === false ? '❌ خدمة الحماية متوقفة' : s.service ? '✅ الخدمة تعمل' : '',
    s.admin === false ? '❌ مدير الجهاز غير مفعل' : s.admin ? '✅ مدير الجهاز مفعل' : '',
    s.batteryExempt === false ? '⚠️ غير مستثنى من توفير البطارية' : '',
    s.paused ? `⏸️ القيود متوقفة مؤقتاً (${Math.ceil((s.pauseRemainingSec || 0) / 60)} دقيقة)` : '',
    s.lastError ? `آخر خطأ: ${s.lastError}` : ''
  ].filter(Boolean).join(' • ');
  $('status').textContent = `${seen} • استخدام اليوم: ${s.usedMin || 0} دقيقة${s.locked ? ' • الشاشة مقفلة' : ''}${diag ? ' • ' + diag : ''}`;
}

function render(appsToo = true) {
  $('lockBtn').textContent = config.locked ? '🔓 فتح الجهاز' : '🔒 قفل الجهاز الآن';
  $('lockBtn').classList.toggle('locked', !!config.locked);
  if (!dirty) {
    $('limit').value = config.limitMin || 0;
    $('bedStart').value = config.bedStart || '';
    $('bedEnd').value = config.bedEnd || '';
    $('blockSettings').checked = !!config.blockSettings;
  }
  if (appsToo) renderApps();
  else document.querySelectorAll('#apps input').forEach(i => { i.checked = (config.blocked || []).includes(i.value); });
}

function renderApps() {
  const q = $('search').value.trim().toLowerCase();
  const blocked = new Set(config.blocked || []);
  $('apps').replaceChildren(...apps.filter(a => a.n.toLowerCase().includes(q)).map(a => {
    const row = document.createElement('label');
    row.className = 'row';
    const name = document.createElement('span');
    name.textContent = a.n;
    const box = document.createElement('input');
    box.type = 'checkbox';
    box.value = a.p;
    box.checked = blocked.has(a.p);
    box.onchange = () => {
      const set = new Set(config.blocked || []);
      box.checked ? set.add(a.p) : set.delete(a.p);
      saveConfig({ blocked: [...set] });
    };
    row.append(name, box);
    return row;
  }));
  if (!apps.length) $('apps').textContent = 'تظهر هنا بعد ربط جهاز الطفل.';
}

function show() {
  $('setup').hidden = !!pair;
  $('app').hidden = !pair;
  if (pair) {
    $('pair').textContent = pair;
    refresh();
  }
}

$('start').onclick = () => {
  const url = $('url').value.trim().replace(/\/+$/, '');
  const old = $('old').value.trim();
  const code = [...crypto.getRandomValues(new Uint8Array(20))].map(b => b.toString(16).padStart(2, '0')).join('');
  const next = parsePair(old || `${url}|${code}`);
  if (!next) return say('تأكد من الرابط أو رمز الربط');
  pair = next;
  localStorage.setItem('pair', pair);
  say('');
  show();
};
$('lockBtn').onclick = () => saveConfig({ locked: !config.locked });
['limit', 'bedStart', 'bedEnd', 'blockSettings'].forEach(id => { $(id).oninput = () => { dirty = true; }; });
$('save').onclick = () => {
  dirty = false;
  saveConfig({
    limitMin: Math.max(0, Math.min(1440, parseInt($('limit').value, 10) || 0)),
    bedStart: $('bedStart').value,
    bedEnd: $('bedEnd').value,
    blockSettings: $('blockSettings').checked
  });
};
$('noBed').onclick = () => { dirty = false; saveConfig({ bedStart: '', bedEnd: '' }); };
$('search').oninput = renderApps;
$('copy').onclick = () => navigator.clipboard.writeText(pair).then(() => say('تم النسخ ✅'));
$('logout').onclick = () => {
  if (!confirm('احتفظ برمز الربط قبل الخروج. متأكد؟')) return;
  localStorage.removeItem('pair');
  location.reload();
};

if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js');
show();
setInterval(() => { if (!document.hidden) refresh(); }, 4000);
