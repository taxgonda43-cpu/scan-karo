import * as db from './db.js';
import * as sync from './sync.js';
import { esc, $, $$, today, ym, toast, confirmBox, busy, shareFile, textB64, dmy } from './ui.js';
import { STATES, validGSTIN, stateFromGSTIN, fmt, num } from './gst.js';
import { periodRange, gstr1, gstr3b, gstr1CSV, registerCSV, B2CL_LIMIT } from './reports.js';
import { tablePDF, pdfBase64 } from './pdf.js';
import { stateOptions } from './views-party.js';

const stName = (c) => STATES[c] || '';

function periodOptions(kind, sel) {
  const out = []; const d = new Date();
  if (kind === 'quarter') {
    let fy = d.getMonth() >= 3 ? d.getFullYear() : d.getFullYear() - 1;
    let q = Math.floor(((d.getMonth() + 9) % 12) / 3) + 1;
    for (let i = 0; i < 8; i++) {
      const v = `${fy}-Q${q}`; const lbl = ['Apr-Jun', 'Jul-Sep', 'Oct-Dec', 'Jan-Mar'][q - 1] + ' ' + (q === 4 ? fy + 1 : fy) + ` (FY ${fy}-${String(fy + 1).slice(2)})`;
      out.push(`<option value="${v}" ${v === sel ? 'selected' : ''}>${lbl}</option>`);
      q--; if (q === 0) { q = 4; fy--; }
    }
  } else {
    for (let i = 0; i < 18; i++) { const x = new Date(d.getFullYear(), d.getMonth() - i, 1); const v = `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, '0')}`; out.push(`<option value="${v}" ${v === sel ? 'selected' : ''}>${x.toLocaleString('en-IN', { month: 'long', year: 'numeric' })}</option>`); }
  }
  return out.join('');
}
function defaultQuarter() { const d = new Date(); const fy = d.getMonth() >= 3 ? d.getFullYear() : d.getFullYear() - 1; return `${fy}-Q${Math.floor(((d.getMonth() + 9) % 12) / 3) + 1}`; }

const tbl = (head, rows, right = []) => `<div class="scroll"><table class="tbl"><thead><tr>${head.map((h, i) => `<th class="${right.includes(i) ? 'r' : ''}">${h}</th>`).join('')}</tr></thead><tbody>${rows.length ? rows.map((r) => `<tr>${r.map((c, i) => `<td class="${right.includes(i) ? 'r' : ''}">${c}</td>`).join('')}</tr>`).join('') : `<tr><td colspan="${head.length}" class="muted center">Koi entry nahi</td></tr>`}</tbody></table></div>`;

export function reportsView() {
  const s = db.settings();
  const kind0 = sessionStorage.getItem('hk_pk') || (s.filing === 'qrmp' ? 'quarter' : 'month');
  return {
    title: 'GST Reports',
    html: `<div class="card">
      <div class="seg" id="kind"><button data-k="month">Mahina</button><button data-k="quarter">Quarter (QRMP)</button></div>
      <select class="inp" id="per"></select>
      <div class="seg" id="tab"><button data-t="g1">GSTR-1</button><button data-t="g3">GSTR-3B</button><button data-t="sr">Sale reg.</button><button data-t="pr">Purchase reg.</button></div></div>
      <div id="out"></div>
      <div class="actions"><button class="btn" id="pdf">📄 PDF share</button><button class="btn outline" id="csv">📊 Excel (CSV)</button></div>
      ${!validGSTIN(s.gstin) ? '<p class="note">Settings me apna GSTIN daaliye, tab state (CGST/SGST vs IGST) sahi niklega.</p>' : ''}`,
    mount(el) {
      let kind = kind0, tab = sessionStorage.getItem('hk_tab') || 'g1', last = null;
      const setSeg = (id, attr, v) => $$(`#${id} button`, el).forEach((b) => b.classList.toggle('on', b.dataset[attr] === v));
      const fillPer = () => { $('#per', el).innerHTML = periodOptions(kind, kind === 'quarter' ? defaultQuarter() : ym()); };
      const draw = () => {
        setSeg('kind', 'k', kind); setSeg('tab', 't', tab);
        const range = periodRange(kind, $('#per', el).value);
        const out = $('#out', el);
        if (tab === 'g1') {
          const g = gstr1(range); last = { g, range };
          const T = g.totals;
          out.innerHTML = `
          ${s.filing === 'qrmp' && kind === 'month' ? '<p class="note">QRMP: mahine 1 aur 2 me sirf B2B invoices IFF me daalein (optional). Baaki sab quarter ke GSTR-1 me.</p>' : ''}
          <div class="card"><b>Summary</b>${tbl(['Section', 'Taxable', 'IGST', 'CGST', 'SGST'], [
            [`B2B (${T.b2b.invoices} inv)`, fmt(T.b2b.taxable), fmt(T.b2b.igst), fmt(T.b2b.cgst), fmt(T.b2b.sgst)],
            [`B2CL (> ₹${B2CL_LIMIT / 1000}k inter-state)`, fmt(T.b2cl.taxable), fmt(T.b2cl.igst), '0.00', '0.00'],
            ['B2CS', fmt(T.b2cs.taxable), fmt(T.b2cs.igst), fmt(T.b2cs.cgst), fmt(T.b2cs.sgst)],
            ['Nil rated', fmt(g.nil), '', '', ''],
          ], [1, 2, 3, 4])}</div>
          <div class="card"><b>4A – B2B invoices</b>${tbl(['GSTIN / Party', 'Inv', 'Date', 'Rate', 'Taxable', 'Tax'], g.b2b.map((r) => [`${esc(r.gstin)}<br><small>${esc(r.name)}${r.qrmp ? ' · QRMP' : ''}</small>`, esc(r.no), dmy(r.date).slice(0, 5), r.rate + '%', fmt(r.taxable), fmt(r.igst + r.cgst + r.sgst)]), [4, 5])}</div>
          <div class="card"><b>5 – B2CL</b>${tbl(['Inv', 'POS', 'Rate', 'Taxable', 'IGST'], g.b2cl.map((r) => [esc(r.no), r.pos, r.rate + '%', fmt(r.taxable), fmt(r.igst)]), [3, 4])}</div>
          <div class="card"><b>7 – B2CS</b>${tbl(['POS', 'Rate', 'Taxable', 'IGST', 'CGST', 'SGST'], g.b2cs.map((r) => [`${r.pos}-${esc(stName(r.pos))}`, r.rate + '%', fmt(r.taxable), fmt(r.igst), fmt(r.cgst), fmt(r.sgst)]), [2, 3, 4, 5])}</div>
          <div class="card"><b>12 – HSN (B2B)</b>${tbl(['HSN', 'UQC', 'Qty', 'Rate', 'Taxable', 'Tax'], g.hsnB2B.map((h) => [esc(h.hsn || '—'), esc(h.unit), h.qty, h.rate + '%', fmt(h.taxable), fmt(h.igst + h.cgst + h.sgst)]), [2, 4, 5])}
            <b>12 – HSN (B2C)</b>${tbl(['HSN', 'UQC', 'Qty', 'Rate', 'Taxable', 'Tax'], g.hsnB2C.map((h) => [esc(h.hsn || '—'), esc(h.unit), h.qty, h.rate + '%', fmt(h.taxable), fmt(h.igst + h.cgst + h.sgst)]), [2, 4, 5])}
            ${[...g.hsnB2B, ...g.hsnB2C].some((h) => !h.hsn) ? '<small class="err">Kuch items me HSN khaali hai – Items me HSN bharein</small>' : ''}</div>
          <div class="card"><b>13 – Documents issued</b>${tbl(['From', 'To', 'Total', 'Cancelled'], g.docs.map((d) => [esc(d.from), esc(d.to), d.total, d.cancelled]))}</div>`;
        } else if (tab === 'g3') {
          const r = gstr3b(range); last = { r, range };
          const o = r.outward, i = r.itc, c = r.set.cash;
          out.innerHTML = `
          <div class="card"><b>3.1 Outward supplies</b>${tbl(['', 'Taxable', 'IGST', 'CGST', 'SGST'], [
            ['(a) Taxable', fmt(o.taxable), fmt(o.igst), fmt(o.cgst), fmt(o.sgst)],
            ['(c) Nil / exempt', fmt(r.nil), '', '', ''],
          ], [1, 2, 3, 4])}</div>
          <div class="card"><b>3.2 Inter-state to unregistered</b>${tbl(['POS', 'Taxable', 'IGST'], r.interUnreg.map((u) => [`${u.pos}-${esc(stName(u.pos))}`, fmt(u.taxable), fmt(u.igst)]), [1, 2])}</div>
          <div class="card"><b>4 Eligible ITC (A5 – all other ITC)</b>${tbl(['', 'IGST', 'CGST', 'SGST'], [['ITC', fmt(i.igst), fmt(i.cgst), fmt(i.sgst)]], [1, 2, 3])}
            <small class="muted">Sirf registered supplier ke bills jinme ITC ✓ hai. Unregistered / ITC-nahi wale bills ka GST ₹${fmt(r.ineligible)}. GSTR-2B se milan zaroor karein.</small></div>
          <div class="card"><b>Tax payable (ITC set-off ke baad)</b>${tbl(['', 'IGST', 'CGST', 'SGST'], [
            ['Output tax', fmt(o.igst), fmt(o.cgst), fmt(o.sgst)], ['ITC', fmt(i.igst), fmt(i.cgst), fmt(i.sgst)],
            ['<b>Cash me bharna</b>', `<b>${fmt(c.igst)}</b>`, `<b>${fmt(c.cgst)}</b>`, `<b>${fmt(c.sgst)}</b>`],
            ['ITC aage jayega', fmt(r.set.carry.igst), fmt(r.set.carry.cgst), fmt(r.set.carry.sgst)],
          ], [1, 2, 3])}<div class="row grand"><span class="grow">Kul cash payable</span><span>₹${fmt(r.set.totalCash)}</span></div>
          ${s.filing === 'qrmp' && kind === 'month' ? '<small class="muted">QRMP: mahine 1 & 2 ke liye ye PMT-06 challan ka andaza hai.</small>' : ''}</div>`;
        } else {
          const isS = tab === 'sr';
          const rows = (isS ? db.all('sales') : db.all('purchases')).filter((x) => x.date >= range.from && x.date <= range.to).sort((a, b) => a.date.localeCompare(b.date));
          last = { rows, range, isS };
          const tot = (k) => fmt(rows.reduce((a, x) => a + num(x[k]), 0));
          out.innerHTML = `<div class="card">${tbl(['Date', isS ? 'Inv / Party' : 'Bill / Supplier', 'Taxable', 'GST', 'Total'],
            [...rows.map((x) => [dmy(x.date).slice(0, 5), `${esc(isS ? x.no : x.billNo || '-')}<br><small>${esc(x.partyName || 'Cash')}</small>`, fmt(x.taxable), fmt(x.tax), fmt(x.total)]), ['', '<b>Total</b>', `<b>${tot('taxable')}</b>`, `<b>${tot('tax')}</b>`, `<b>${tot('total')}</b>`]], [2, 3, 4])}</div>`;
        }
      };
      $('#kind', el).onclick = (e) => { const b = e.target.closest('button'); if (!b) return; kind = b.dataset.k; sessionStorage.setItem('hk_pk', kind); fillPer(); draw(); };
      $('#tab', el).onclick = (e) => { const b = e.target.closest('button'); if (!b) return; tab = b.dataset.t; sessionStorage.setItem('hk_tab', tab); draw(); };
      $('#per', el).onchange = draw;
      fillPer(); draw();

      const label = () => $('#per', el).selectedOptions[0]?.textContent || '';
      $('#csv', el).onclick = () => {
        const range = periodRange(kind, $('#per', el).value);
        let csv, name;
        if (tab === 'g1') { csv = gstr1CSV(gstr1(range), stName); name = 'GSTR1'; }
        else if (tab === 'g3') {
          const r = gstr3b(range);
          csv = '\ufeff' + [['GSTR-3B', label()], [], ['Section', 'Taxable', 'IGST', 'CGST', 'SGST'], ['3.1(a)', r.outward.taxable, r.outward.igst, r.outward.cgst, r.outward.sgst], ['3.1(c) Nil/Exempt', r.nil], [], ['3.2 POS', 'Taxable', 'IGST'], ...r.interUnreg.map((u) => [u.pos + '-' + stName(u.pos), u.taxable, u.igst]), [], ['4(A)(5) ITC', '', r.itc.igst, r.itc.cgst, r.itc.sgst], ['Cash payable', '', r.set.cash.igst, r.set.cash.cgst, r.set.cash.sgst]].map((a) => a.join(',')).join('\n');
          name = 'GSTR3B';
        } else { csv = registerCSV(tab === 'sr' ? 'sales' : 'purchases', range); name = tab === 'sr' ? 'Sale Register' : 'Purchase Register'; }
        shareFile(textB64(csv), `${name} ${label().replace(/[^A-Za-z0-9 -]/g, '')}.csv`, 'text/csv');
      };
      $('#pdf', el).onclick = () => {
        busy(true, 'PDF ban raha hai…');
        setTimeout(() => {
          try {
            const range = periodRange(kind, $('#per', el).value);
            let doc, name;
            if (tab === 'g1') {
              const g = gstr1(range);
              doc = tablePDF('GSTR-1  ' + label(), [
                { title: '4A - B2B', head: ['GSTIN', 'Party', 'Invoice', 'Date', 'Value', 'POS', 'Rate', 'Taxable', 'IGST', 'CGST', 'SGST'], body: g.b2b.map((r) => [r.gstin, r.name, r.no, dmy(r.date), fmt(r.value), r.pos, r.rate, fmt(r.taxable), fmt(r.igst), fmt(r.cgst), fmt(r.sgst)]) },
                { title: '5 - B2CL', head: ['Invoice', 'Date', 'Value', 'POS', 'Rate', 'Taxable', 'IGST'], body: g.b2cl.map((r) => [r.no, dmy(r.date), fmt(r.value), r.pos, r.rate, fmt(r.taxable), fmt(r.igst)]) },
                { title: '7 - B2CS', head: ['POS', 'Rate', 'Taxable', 'IGST', 'CGST', 'SGST'], body: g.b2cs.map((r) => [r.pos + '-' + stName(r.pos), r.rate, fmt(r.taxable), fmt(r.igst), fmt(r.cgst), fmt(r.sgst)]) },
                { title: '12 - HSN (B2B)', head: ['HSN', 'Description', 'UQC', 'Qty', 'Value', 'Rate', 'Taxable', 'IGST', 'CGST', 'SGST'], body: g.hsnB2B.map((h) => [h.hsn, h.desc, h.unit, h.qty, fmt(h.value), h.rate, fmt(h.taxable), fmt(h.igst), fmt(h.cgst), fmt(h.sgst)]) },
                { title: '12 - HSN (B2C)', head: ['HSN', 'Description', 'UQC', 'Qty', 'Value', 'Rate', 'Taxable', 'IGST', 'CGST', 'SGST'], body: g.hsnB2C.map((h) => [h.hsn, h.desc, h.unit, h.qty, fmt(h.value), h.rate, fmt(h.taxable), fmt(h.igst), fmt(h.cgst), fmt(h.sgst)]) },
                { title: '13 - Documents', head: ['Nature', 'From', 'To', 'Total', 'Cancelled'], body: g.docs.map((d) => [d.nature, d.from, d.to, d.total, d.cancelled]) },
              ]);
              name = 'GSTR1';
            } else if (tab === 'g3') {
              const r = gstr3b(range);
              doc = tablePDF('GSTR-3B  ' + label(), [
                { title: '3.1 Outward supplies', head: ['', 'Taxable', 'IGST', 'CGST', 'SGST'], body: [['(a) Taxable', fmt(r.outward.taxable), fmt(r.outward.igst), fmt(r.outward.cgst), fmt(r.outward.sgst)], ['(c) Nil/Exempt', fmt(r.nil), '', '', '']] },
                { title: '3.2 Inter-state to unregistered', head: ['POS', 'Taxable', 'IGST'], body: r.interUnreg.map((u) => [u.pos + '-' + stName(u.pos), fmt(u.taxable), fmt(u.igst)]) },
                { title: '4 Eligible ITC', head: ['', 'IGST', 'CGST', 'SGST'], body: [['(A)(5) All other ITC', fmt(r.itc.igst), fmt(r.itc.cgst), fmt(r.itc.sgst)]] },
                { title: 'Payment of tax', head: ['', 'IGST', 'CGST', 'SGST', 'Total'], body: [['Cash payable', fmt(r.set.cash.igst), fmt(r.set.cash.cgst), fmt(r.set.cash.sgst), fmt(r.set.totalCash)], ['ITC carried forward', fmt(r.set.carry.igst), fmt(r.set.carry.cgst), fmt(r.set.carry.sgst), '']] },
              ]);
              name = 'GSTR3B';
            } else {
              const isS = tab === 'sr';
              const rows = (isS ? db.all('sales') : db.all('purchases')).filter((x) => x.date >= range.from && x.date <= range.to).sort((a, b) => a.date.localeCompare(b.date));
              doc = tablePDF((isS ? 'Sale Register  ' : 'Purchase Register  ') + label(), [{ title: '', head: ['Date', isS ? 'Invoice' : 'Bill', 'Party', 'GSTIN', 'Taxable', 'CGST', 'SGST', 'IGST', 'Total'], body: rows.map((x) => [dmy(x.date), isS ? x.no : x.billNo, x.partyName || 'Cash', x.gstin || '', fmt(x.taxable), fmt(x.cgst), fmt(x.sgst), fmt(x.igst), fmt(x.total)]) }]);
              name = isS ? 'Sale Register' : 'Purchase Register';
            }
            shareFile(pdfBase64(doc), `${name} ${label().replace(/[^A-Za-z0-9 -]/g, '')}.pdf`, 'application/pdf');
          } finally { busy(false); }
        }, 30);
      };
    },
  };
}

const RULES = `rules_version = '2';
service cloud.firestore {
  match /databases/{database}/documents {
    match /users/{uid}/{document=**} {
      allow read, write: if request.auth != null && request.auth.uid == uid;
    }
  }
}`;

export function settingsView() {
  const s = db.settings();
  const cfg = db.local.get('fbConfig');
  return {
    title: 'Settings', form: true,
    html: `<form class="card form" id="biz"><b>🏪 Business details</b>
      <label>Firm / Dukaan ka naam</label><input class="inp" name="bizName" value="${esc(s.bizName || '')}">
      <label>GSTIN</label><input class="inp up" name="gstin" maxlength="15" value="${esc(s.gstin || '')}"><small id="gm" class="muted"></small>
      <label>State</label><select class="inp" name="stateCode">${stateOptions(s.stateCode || '09')}</select>
      <label>Return filing</label><select class="inp" name="filing"><option value="monthly" ${s.filing !== 'qrmp' ? 'selected' : ''}>Monthly</option><option value="qrmp" ${s.filing === 'qrmp' ? 'selected' : ''}>QRMP (quarterly)</option></select>
      <label>Address</label><textarea class="inp" name="address" rows="2">${esc(s.address || '')}</textarea>
      <div class="row"><div class="grow"><label>Mobile</label><input class="inp" name="phone" value="${esc(s.phone || '')}"></div><div class="grow"><label>Email</label><input class="inp" name="email" value="${esc(s.email || '')}"></div></div>
      <div class="row"><div class="grow"><label>Invoice prefix</label><input class="inp" name="invPrefix" value="${esc(s.invPrefix ?? 'INV-')}"></div><div class="grow"><label>Shuru number</label><input class="inp" name="invStart" inputmode="numeric" value="${esc(s.invStart || 1)}"></div></div>
      <label>Bank details (bill par)</label><input class="inp" name="bank" value="${esc(s.bank || '')}" placeholder="SBI A/c 1234… IFSC SBIN000…">
      <label>UPI ID</label><input class="inp" name="upi" value="${esc(s.upi || '')}">
      <label>Terms (bill ke neeche)</label><input class="inp" name="terms" value="${esc(s.terms || '')}">
      <button class="btn full">Save</button></form>

    <div class="card"><a class="li" href="#/items"><div class="grow">📦 Items / Products (HSN, rate, GST)</div>›</a></div>

    <div class="card form"><b>☁️ Cloud sync (phone + office dono me same data)</b>
      <p class="muted" id="sst">${esc(sync.status.msg)}</p>
      <div id="loginbox" ${cfg ? '' : 'hidden'}>
        <label>Email</label><input class="inp" id="em" type="email" autocomplete="username">
        <label>Password</label><input class="inp" id="pw" type="password" autocomplete="current-password">
        <div class="row"><button class="btn grow" id="li">Login</button><button class="btn outline grow" id="su">Naya account</button></div>
      </div>
      <div class="row" id="inbox" hidden><button class="btn grow" id="now">🔄 Abhi sync</button><button class="btn ghost" id="lo">Logout</button></div>
      <details ${cfg ? '' : 'open'}><summary>Firebase setup (ek baar)</summary>
        <ol class="small">
          <li>console.firebase.google.com par jaake <b>Add project</b> banayein (free Spark plan).</li>
          <li><b>Build → Authentication → Get started → Email/Password</b> ON karein.</li>
          <li><b>Build → Firestore Database → Create database</b> (production mode, location asia-south1).</li>
          <li>Firestore → <b>Rules</b> me ye paste karke Publish karein: <pre>${esc(RULES)}</pre><button type="button" class="btn sm ghost" id="cprules">Rules copy</button></li>
          <li>Project settings → <b>Your apps → Web (&lt;/&gt;)</b> app banayein, jo <code>firebaseConfig</code> dikhe use neeche paste karein.</li>
        </ol>
        <textarea class="inp" id="cfg" rows="5" placeholder='const firebaseConfig = { apiKey: "...", authDomain: "...", projectId: "...", ... };'>${cfg ? esc(JSON.stringify(cfg, null, 1)) : ''}</textarea>
        <div class="row"><button class="btn grow" id="savecfg">Config save</button>${cfg ? '<button class="btn ghost danger" id="rmcfg">Hatao</button>' : ''}</div>
      </details>
    </div>

    <div class="card form"><b>💾 Backup</b>
      <div class="row"><button class="btn outline grow" id="exp">Backup file banayein</button><label class="btn outline grow">Restore<input type="file" id="imp" accept="application/json,.json" hidden></label></div>
      <small class="muted">Backup me bill photos bhi hoti hain. Cloud sync ON ho to alag backup zaroori nahi.</small></div>
    <p class="center muted small">Hisaab Karo v1.0</p>`,
    mount(el) {
      const f = $('#biz', el);
      const chk = () => { const g = f.gstin.value.toUpperCase().trim(); f.gstin.value = g; $('#gm', el).textContent = g.length === 15 ? (validGSTIN(g) ? '✓ ' + STATES[g.slice(0, 2)] : '✗ GSTIN galat') : ''; if (validGSTIN(g)) f.stateCode.value = stateFromGSTIN(g); };
      f.gstin.oninput = chk; chk();
      f.onsubmit = async (e) => {
        e.preventDefault();
        const d = Object.fromEntries(new FormData(f).entries());
        if (d.gstin && !validGSTIN(d.gstin)) { toast('GSTIN galat hai'); return; }
        await db.saveSettings(d); toast('Save ho gaya ✓');
      };
      const st = (x) => {
        $('#sst', el).textContent = x.msg;
        const inn = sync.isLoggedIn();
        $('#loginbox', el).hidden = inn || !db.local.get('fbConfig'); $('#inbox', el).hidden = !inn;
      };
      const off = sync.onStatus(st); st(sync.status);
      window.addEventListener('hashchange', off, { once: true });
      $('#cprules', el).onclick = () => { navigator.clipboard?.writeText(RULES).then(() => toast('Copy ho gaya')).catch(() => toast('Lamba dabakar copy karein')); };
      $('#savecfg', el).onclick = async () => {
        try { const c = sync.parseConfig($('#cfg', el).value); if (!c) { toast('Config paste karein'); return; } db.local.set('fbConfig', c); await sync.start(); toast('Config save – ab login karein'); $('#loginbox', el).hidden = false; }
        catch (e) { toast('Config galat: ' + e.message, 4000); }
      };
      $('#rmcfg', el)?.addEventListener('click', async () => { if (await confirmBox('Cloud config hatayein? (Phone ka data rahega)', 'Hatao')) { await sync.logout().catch(() => {}); db.local.set('fbConfig', null); location.reload(); } });
      const doLogin = async (create) => {
        const em = $('#em', el).value.trim(), pw = $('#pw', el).value;
        if (!em || !pw) { toast('Email aur password daaliye'); return; }
        busy(true, 'Login…');
        try { await sync.login(em, pw, create); toast('Login ho gaya – sync shuru'); } catch (e) { toast(e.message, 4000); } finally { busy(false); }
      };
      $('#li', el).onclick = () => doLogin(false);
      $('#su', el).onclick = () => doLogin(true);
      $('#now', el).onclick = () => { sync.syncNow(); toast('Sync…'); };
      $('#lo', el).onclick = async () => { await sync.logout(); };
      $('#exp', el).onclick = () => {
        const data = JSON.stringify({ app: 'hisaab-karo', v: 1, at: new Date().toISOString(), rows: db.allRaw() });
        shareFile(textB64(data), `HisaabKaro backup ${today()}.json`, 'application/json');
      };
      $('#imp', el).onchange = async (e) => {
        const file = e.target.files[0]; if (!file) return;
        try {
          const j = JSON.parse(await file.text());
          if (j.app !== 'hisaab-karo' || !Array.isArray(j.rows)) throw new Error('Ye Hisaab Karo backup nahi hai');
          if (!(await confirmBox(`Backup (${j.rows.length} entries, ${j.at?.slice(0, 10)}) restore karein? Naye data ko overwrite nahi karega.`, 'Restore'))) return;
          busy(true, 'Restore…');
          let n = 0;
          for (const r of j.rows) {
            const cur = db.all(r.col, true).find((x) => x.id === r.doc.id);
            if (!cur || (cur.updatedAt || 0) < (r.doc.updatedAt || 0)) { await db.put(r.col, { ...r.doc }); n++; }
          }
          toast(n + ' entries restore hui');
          location.hash = '#/';
        } catch (err) { toast(err.message, 4000); } finally { busy(false); }
      };
    },
  };
}
