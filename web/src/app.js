import * as db from './db.js';
import * as sync from './sync.js';
import { $, esc } from './ui.js';
import { homeView, partiesView, partyForm, partyView, paymentForm, itemsView, itemForm } from './views-party.js';
import { salesView, saleForm, saleView, purchasesView, purchaseForm, purchaseView } from './views-bill.js';
import { reportsView, settingsView } from './views-other.js';

const routes = [
  [/^$/, homeView, 'home'],
  [/^sales$/, salesView, 'sale'],
  [/^sale\/new$/, (m, q) => saleForm(null, q), 'sale'],
  [/^sale\/([^/]+)\/edit$/, (m) => saleForm(m[1]), 'sale'],
  [/^sale\/([^/]+)$/, (m) => saleView(m[1]), 'sale'],
  [/^purchases$/, purchasesView, 'purchase'],
  [/^purchase\/new$/, (m, q) => purchaseForm(null, q), 'purchase'],
  [/^purchase\/([^/]+)\/edit$/, (m) => purchaseForm(m[1]), 'purchase'],
  [/^purchase\/([^/]+)$/, (m) => purchaseView(m[1]), 'purchase'],
  [/^parties$/, partiesView, 'party'],
  [/^party\/new$/, (m, q) => partyForm(null, q), 'party'],
  [/^party\/([^/]+)\/edit$/, (m) => partyForm(m[1]), 'party'],
  [/^party\/([^/]+)$/, (m) => partyView(m[1]), 'party'],
  [/^payment\/new$/, (m, q) => paymentForm(null, q), 'party'],
  [/^payment\/([^/]+)$/, (m) => paymentForm(m[1]), 'party'],
  [/^items$/, itemsView, 'more'],
  [/^item\/new$/, () => itemForm(null), 'more'],
  [/^item\/([^/]+)$/, (m) => itemForm(m[1]), 'more'],
  [/^reports$/, reportsView, 'report'],
  [/^settings$/, settingsView, 'more'],
];

let current = null; // { title, html, mount, live }
let formDirty = false;
export const markDirty = (v = true) => { formDirty = v; };

function parseHash() {
  const raw = location.hash.replace(/^#\/?/, '');
  const [path, qs] = raw.split('?');
  return { path, q: Object.fromEntries(new URLSearchParams(qs || '')) };
}

function render() {
  const { path, q } = parseHash();
  formDirty = false;
  for (const [re, fn, tab] of routes) {
    const m = path.match(re);
    if (!m) continue;
    const v = fn(m, q);
    current = v;
    $('#title').textContent = v.title || 'Hisaab Karo';
    $('#back').style.visibility = path ? 'visible' : 'hidden';
    const main = $('#view');
    main.innerHTML = v.html;
    main.scrollTop = 0; window.scrollTo(0, 0);
    document.querySelectorAll('nav a').forEach((a) => a.classList.toggle('on', a.dataset.tab === tab));
    document.body.classList.toggle('form', !!v.form);
    v.mount?.(main);
    return;
  }
  location.hash = '#/';
}

// re-render list screens when data changes (e.g. cloud sync), never forms
db.onChange(() => { if (current && current.live) render(); });

window.__onBack = () => {
  const m = document.querySelector('.modal');
  if (m) { m.click(); m.remove(); return true; }
  if (parseHash().path) { history.back(); return true; }
  return false;
};

function syncBadge(s) {
  const el = $('#sync');
  el.className = 'sync ' + s.state;
  el.title = s.msg;
}

async function boot() {
  document.body.innerHTML = `
    <header><button id="back" class="icon" aria-label="Back">‹</button><h1 id="title">Hisaab Karo</h1>
      <span id="sync" class="sync off"></span><a href="#/settings" class="icon" aria-label="Settings">⚙</a></header>
    <main id="view"></main>
    <nav>
      <a href="#/" data-tab="home"><i>🏠</i>Home</a>
      <a href="#/sales" data-tab="sale"><i>🧾</i>Sale</a>
      <a href="#/purchases" data-tab="purchase"><i>📷</i>Purchase</a>
      <a href="#/parties" data-tab="party"><i>👥</i>Party</a>
      <a href="#/reports" data-tab="report"><i>📊</i>GST</a>
    </nav>`;
  $('#back').onclick = () => history.back();
  $('#sync').onclick = () => { location.hash = '#/settings'; };
  await db.init();
  sync.onStatus(syncBadge);
  sync.start();
  window.addEventListener('hashchange', render);
  render();
}

boot().catch((e) => { document.body.innerHTML = '<p style="padding:20px">Error: ' + esc(e.message) + '</p>'; });
