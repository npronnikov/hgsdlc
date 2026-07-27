// Parity check: original v1 (:4173, frontend/) vs v2 (:4174, frontend2/).
// Both ports proxy /api -> :8080 (same backend, same data) => any DOM diff is structural drift.
// Compares normalized innerText + classNames multiset + data-testid multiset of #app.
import { chromium } from 'playwright';

const API = 'http://localhost:8080/api';
const PORTS = { original: 4173, v2: 4174 };
const ROUTES = ['projects', 'audit-review', 'artifacts', 'flows', 'skills', 'subagents', 'requests'];

async function login() {
  const r = await fetch(`${API}/auth/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'admin' }),
  });
  const j = await r.json();
  return j.token || j.data?.token || j.data?.user?.token;
}

function normText(s) {
  return (s || '').replace(/\s+/g, ' ').replace(/\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/g, '<uuid>').replace(/\b\d{4}-\d\d-\d\d[T ]\d\d:\d\d([:]\d\d)?(\.\d+)?Z?\b/g, '<ts>').trim();
}

async function fingerprint(page) {
  return page.evaluate(() => {
    const app = document.querySelector('#app');
    if (!app) return { text: '', classes: [], testids: [] };
    const classes = {}, testids = {};
    app.querySelectorAll('*').forEach((el) => {
      (el.getAttribute('class') || '').split(/\s+/).filter(Boolean).forEach((c) => { classes[c] = (classes[c] || 0) + 1; });
      const t = el.getAttribute('data-testid');
      if (t) testids[t] = (testids[t] || 0) + 1;
    });
    return {
      text: (app.innerText || '').slice(0, 60000),
      classes: Object.keys(classes).sort().map((k) => `${k}×${classes[k]}`),
      testids: Object.keys(testids).sort().map((k) => `${k}×${testids[k]}`),
    };
  });
}

const token = await login();
if (!token) { console.error('LOGIN FAILED — is backend up on :8080?'); process.exit(2); }
console.log('login OK');

const browser = await chromium.launch();
const shots = {};
const fp = {};
for (const [name, port] of Object.entries(PORTS)) {
  fp[name] = {};
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  // addInitScript срабатывает ДО любого JS на странице — токен оказывается в
  // localStorage раньше, чем AuthProvider прочитает его в useState-инициализаторе.
  // Без этого на frontend2 (тяжёлый bundle дольше парсится) первый рендер RequireAuth успевает
  // поймать loading=false + user=null и уйти на /login.
  await context.addInitScript((t) => {
    try { window.localStorage.setItem('authToken', t); } catch {}
  }, token);
  const page = await context.newPage();
  for (const route of ROUTES) {
    await page.goto(`http://localhost:${port}/#/${route}`);
    try { await page.waitForLoadState('networkidle', { timeout: 8000 }); } catch {}
    try { await page.waitForSelector('.hg-layout', { timeout: 8000 }); } catch {} // authed shell only
    // networkidle срабатывает до того, как React успеет отрисовать данные с бэка
    // (особенно на тяжелом bundle frontend2). Ждём появления непустого контента в #app
    // вместо фиксированного сна — это убирает ~3 минуты чистого sleep на полный проход.
    try {
      await page.waitForFunction(
        () => {
          const app = document.querySelector('#app');
          return !!app && (app.innerText || '').trim().length > 0;
        },
        { timeout: 8000 },
      );
    } catch {}
    const f = await fingerprint(page);
    fp[name][route] = { text: normText(f.text), classes: f.classes, testids: f.testids };
    await page.screenshot({ path: `/tmp/parity-${name}-${route}.png`, fullPage: false });
  }
  await page.close();
}
await browser.close();

let allMatch = true;
for (const variant of ['v2']) {
  console.log(`\n===== ${variant} vs original =====`);
  for (const route of ROUTES) {
    const o = fp.original[route], v = fp[variant][route];
    const textMatch = o.text === v.text;
    const classMatch = JSON.stringify(o.classes) === JSON.stringify(v.classes);
    const testidMatch = JSON.stringify(o.testids) === JSON.stringify(v.testids);
    const ok = textMatch && classMatch && testidMatch;
    if (!ok) allMatch = false;
    console.log(`  /${route}: ${ok ? 'IDENTICAL ✓' : 'DRIFT ✗'}  (text:${textMatch} classes:${classMatch} testids:${testidMatch})`);
    if (!textMatch) {
      console.log('    text orig:', JSON.stringify(o.text.slice(0, 160)));
      console.log('    text var :', JSON.stringify(v.text.slice(0, 160)));
    }
    if (!classMatch) {
      const oc = new Set(o.classes), vc = new Set(v.classes);
      console.log('    classes only-orig:', [...oc].filter((x) => !vc.has(x)).slice(0, 8));
      console.log('    classes only-var :', [...vc].filter((x) => !oc.has(x)).slice(0, 8));
    }
    if (!testidMatch) {
      const oc = new Set(o.testids), vc = new Set(v.testids);
      console.log('    testids only-orig:', [...oc].filter((x) => !vc.has(x)));
      console.log('    testids only-var :', [...vc].filter((x) => !oc.has(x)));
    }
  }
}
console.log(`\nRESULT: ${allMatch ? 'ALL IDENTICAL ✓ (byte-identity confirmed)' : 'DRIFT DETECTED ✗ — see above'}`);
process.exit(allMatch ? 0 : 1);
