import * as db from './db.js';
import { esc, $, $$, today, dmy, ym, go, toast, confirmBox, pick, shareFile, shareText } from './ui.js';
import { STATES, GST_RATES, validGSTIN, validAadhaar, stateFromGSTIN, panFromGSTIN, fmt, fmt0, num, r2 } from './gst.js';
import { balances, ledger } from './reports.js';
import { ledgerPDF, pdfBase64 } from './pdf.js';

export const stateOptions = (sel) => Object.entries(STATES).map(([c, n]) => `<option value="${c}" ${c === sel ? 'selected' : ''}>${c} - ${n}</option>`).join('');
export const typeBadge = (p) => {
  if (!p) return '<span class="badge">Cash</span>';
  if (p.type === 'reg') return `<span class="badge reg">GST${p.qrmp ? ' · QRMP' : ''}</span>`;
  if (p.type === 'aadhaar') return '<span class="badge aad">Aadhaar</span>';
  return '<span class="badge">Unreg</span>';
};
const balTxt = (b) => (b > 0.004 ? `<span class="pos">₹${fmt(b)}<small> lena</small></span>` : b < -0.004 ? `<span class="neg">₹${fmt(-b)}<small> dena</small></span>` : '<span class="muted">₹0</span>');

export async function choosePartyId(title = 'Party chuniye', { allowCash = false } = {}) {
  const bal = balances();
  const opts = db.all('parties').sort((a, b) => a.name.localeCompare(b.name)).map((p) => ({ value: p.id, label: p.name, sub: [p.gstin || (p.type === 'aadhaar' ? 'Aadhaar' : 'Unregistered'), p.phone, bal[p.id] ? '₹' + fmt(Math.abs(bal[p.id])) + (bal[p.id] > 0 ? ' lena' : ' dena') : ''].filter(Boolean).join(' · ') }));
  if (allowCash) opts.unshift({ value: '__cash__', label: 'Cash Sale (bina party)', sub: 'Walk-in customer' });
  const v = await pick(title, opts, { addLabel: '+ Nayi Party banayein' });
  if (v === '__add__') return quickParty();
  return v;
}

// Quick add party in a sheet (keeps the current form intact)
export function quickParty(pre = {}) {
  return new Promise((res) => {
    const d = document.createElement('div');
    d.className = 'modal';
    d.innerHTML = `<form class="sheet form"><b>Nayi Party</b>
      <div class="seg" id="qt"><button type="button" data-t="reg">GST</button><button type="button" data-t="unreg">Unregistered</button><button type="button" data-t="aadhaar">Aadhaar</button></div>
      <div data-s="reg"><label>GSTIN</label><input class="inp up" name="gstin" maxlength="15" value="${esc(pre.gstin || '')}"><small class="muted" id="qg"></small>
      <label class="chk"><input type="checkbox" name="qrmp"> QRMP party</label></div>
      <div data-s="aadhaar"><label>Aadhaar</label><input class="inp" name="aadhaar" inputmode="numeric" maxlength="14"></div>
      <label>Naam *</label><input class="inp" name="name" value="${esc(pre.name || '')}">
      <label>Mobile</label><input class="inp" name="phone" inputmode="tel">
      <label>State</label><select class="inp" name="stateCode">${stateOptions(stateFromGSTIN(pre.gstin || '') || db.settings().stateCode || '09')}</select>
      <div class="row end"><button type="button" class="btn ghost" data-x>Cancel</button><button class="btn">Save</button></div></form>`;
    const f = $('form', d); let type = pre.gstin || !pre.type ? 'reg' : pre.type;
    const setT = (t) => { type = t; $$('#qt button', d).forEach((b) => b.classList.toggle('on', b.dataset.t === t)); $$('[data-s]', d).forEach((x) => { x.style.display = x.dataset.s === t ? '' : 'none'; }); };
    setT(type);
    $('#qt', d).onclick = (e) => { const b = e.target.closest('button'); if (b) setT(b.dataset.t); };
    const chk = () => { const g = f.gstin.value.toUpperCase().trim(); f.gstin.value = g; $('#qg', d).textContent = g.length === 15 ? (validGSTIN(g) ? '✓ ' + STATES[g.slice(0, 2)] : '✗ GSTIN galat') : ''; if (validGSTIN(g)) f.stateCode.value = g.slice(0, 2); };
    f.gstin.oninput = chk; chk();
    d.onclick = (e) => { if (e.target === d || e.target.closest('[data-x]')) { d.remove(); res(null); } };
    f.onsubmit = async (e) => {
      e.preventDefault();
      const p = { type, name: f.name.value.trim(), phone: f.phone.value.trim(), stateCode: f.stateCode.value, opening: 0, openingType: 'dr', gstin: '', qrmp: false };
      if (!p.name) { toast('Naam daaliye'); return; }
      if (type === 'reg') {
        p.gstin = f.gstin.value.trim(); p.qrmp = f.qrmp.checked; p.pan = panFromGSTIN(p.gstin);
        if (!validGSTIN(p.gstin)) { toast('GSTIN sahi daaliye'); return; }
        const dup = db.all('parties').find((x) => x.gstin === p.gstin); if (dup) { d.remove(); res(dup.id); return; }
      }
      if (type === 'aadhaar') { p.aadhaar = f.aadhaar.value.replace(/\D/g, ''); if (p.aadhaar && !validAadhaar(p.aadhaar)) { toast('Aadhaar galat'); return; } }
      const saved = await db.put('parties', p);
      d.remove(); res(saved.id);
    };
    document.body.appendChild(d);
  });
}

// ---------------- HOME ----------------
export function homeView() {
  const s = db.settings();
  const m = ym();
  const sales = db.all('sales'), purch = db.all('purchases');
  const mSale = sales.filter((x) => x.date.startsWith(m)).reduce((a, x) => a + num(x.total), 0);
  const tSale = sales.filter((x) => x.date === today()).reduce((a, x) => a + num(x.total), 0);
  const mPur = purch.filter((x) => x.date.startsWith(m)).reduce((a, x) => a + num(x.total), 0);
  const bal = Object.values(balances());
  const rec = bal.filter((b) => b > 0).reduce((a, b) => a + b, 0), pay = -bal.filter((b) => b < 0).reduce((a, b) => a + b, 0);
  const recent = [
    ...sales.map((x) => ({ d: x.date, t: x.updatedAt, h: '#/sale/' + x.id, l: x.partyName || 'Cash Sale', s: 'Sale ' + x.no, v: x.total, c: 'pos' })),
    ...purch.map((x) => ({ d: x.date, t: x.updatedAt, h: '#/purchase/' + x.id, l: x.partyName, s: 'Purchase ' + (x.billNo || ''), v: x.total, c: 'neg' })),
    ...db.all('payments').map((x) => ({ d: x.date, t: x.updatedAt, h: '#/payment/' + x.id, l: db.get('parties', x.partyId)?.name || '', s: x.kind === 'in' ? 'Payment In' : 'Payment Out', v: x.amount, c: x.kind === 'in' ? 'pos' : 'neg' })),
  ].sort((a, b) => (b.d + b.t).localeCompare(a.d + a.t)).slice(0, 12);
  return {
    title: s.bizName || 'Hisaab Karo', live: true,
    html: `
    ${!s.bizName ? `<a class="banner" href="#/settings">👋 Pehle apni dukaan / firm ki details bharein (naam, GSTIN) →</a>` : ''}
    <div class="stats">
      <div class="stat"><small>Aaj ki Sale</small><b>₹${fmt0(tSale)}</b></div>
      <div class="stat"><small>Is mahine Sale</small><b>₹${fmt0(mSale)}</b></div>
      <div class="stat"><small>Lena hai</small><b class="pos">₹${fmt0(rec)}</b></div>
      <div class="stat"><small>Dena hai</small><b class="neg">₹${fmt0(pay)}</b></div>
    </div>
    <div class="quick">
      <a href="#/sale/new"><i>🧾</i>Sale Bill</a>
      <a href="#/purchase/new?scan=1"><i>📷</i>Purchase Scan</a>
      <a href="#/payment/new?kind=in"><i>⬇️</i>Payment In</a>
      <a href="#/payment/new?kind=out"><i>⬆️</i>Payment Out</a>
      <a href="#/party/new"><i>➕</i>Nayi Party</a>
      <a href="#/reports"><i>📊</i>GSTR-1/3B</a>
    </div>
    <div class="card"><div class="row"><b class="grow">Haal ke transactions</b><small class="muted">Purchase ₹${fmt0(mPur)} is mahine</small></div>
      <div class="list">${recent.map((r) => `<a class="li" href="${r.h}"><div class="grow"><div>${esc(r.l)}</div><small>${esc(r.s)} · ${dmy(r.d)}</small></div><b class="${r.c}">₹${fmt(r.v)}</b></a>`).join('') || '<p class="muted center">Abhi koi entry nahi. Upar se Sale Bill ya Purchase Scan karein.</p>'}</div>
    </div>`,
  };
}

// ---------------- PARTIES ----------------
export function partiesView() {
  return {
    title: 'Parties', live: true,
    html: `<div class="tools"><input class="inp" id="q" placeholder="🔍 Party search (naam / GSTIN / phone)">
      <div class="seg" id="f"><button data-f="all" class="on">Sab</button><button data-f="rec">Lena</button><button data-f="pay">Dena</button><button data-f="reg">GST</button><button data-f="unreg">Unreg</button></div></div>
      <div class="list card" id="list"></div><a class="fab" href="#/party/new">＋</a>`,
    mount(el) {
      const bal = balances(); let f = 'all';
      const draw = () => {
        const q = $('#q', el).value.toLowerCase();
        const rows = db.all('parties').filter((p) => {
          const b = bal[p.id] || 0;
          if (f === 'rec' && b <= 0) return false; if (f === 'pay' && b >= 0) return false;
          if (f === 'reg' && p.type !== 'reg') return false; if (f === 'unreg' && p.type === 'reg') return false;
          return (p.name + ' ' + (p.gstin || '') + ' ' + (p.phone || '')).toLowerCase().includes(q);
        }).sort((a, b) => a.name.localeCompare(b.name));
        $('#list', el).innerHTML = rows.map((p) => `<a class="li" href="#/party/${p.id}"><div class="grow"><div>${esc(p.name)} ${typeBadge(p)}</div><small>${esc(p.gstin || p.phone || STATES[p.stateCode] || '')}</small></div>${balTxt(bal[p.id] || 0)}</a>`).join('') || '<p class="muted center">Koi party nahi. ＋ dabakar jodein.</p>';
      };
      $('#q', el).oninput = draw;
      $('#f', el).onclick = (e) => { const b = e.target.closest('button'); if (!b) return; f = b.dataset.f; $$('#f button', el).forEach((x) => x.classList.toggle('on', x === b)); draw(); };
      draw();
    },
  };
}

export function partyForm(id, q = {}) {
  const p = id ? db.get('parties', id) : { type: 'reg', stateCode: db.settings().stateCode || '09', openingType: 'dr' };
  if (!p) return { title: 'Party', html: '<p>Party nahi mili</p>' };
  return {
    title: id ? 'Party edit' : 'Nayi Party', form: true,
    html: `<form class="card form" id="pf">
      <label>Party type</label>
      <div class="seg" id="ptype">
        <button type="button" data-t="reg">Registered (GST)</button><button type="button" data-t="unreg">Unregistered</button><button type="button" data-t="aadhaar">Aadhaar</button>
      </div>
      <div data-show="reg">
        <label>GSTIN</label><input class="inp up" name="gstin" maxlength="15" value="${esc(p.gstin || '')}" placeholder="09ABCDE1234F1Z5">
        <small id="gmsg" class="muted"></small>
        <label class="chk"><input type="checkbox" name="qrmp" ${p.qrmp ? 'checked' : ''}> QRMP scheme wali party (quarterly return)</label>
      </div>
      <div data-show="aadhaar"><label>Aadhaar number</label><input class="inp" name="aadhaar" inputmode="numeric" maxlength="14" value="${esc(p.aadhaar || '')}" placeholder="12 digit"><small id="amsg" class="muted"></small></div>
      <label>Party ka naam *</label><input class="inp" name="name" required value="${esc(p.name || q.name || '')}">
      <label>Mobile</label><input class="inp" name="phone" inputmode="tel" value="${esc(p.phone || '')}">
      <label>Address</label><textarea class="inp" name="address" rows="2">${esc(p.address || '')}</textarea>
      <label>State</label><select class="inp" name="stateCode">${stateOptions(p.stateCode)}</select>
      <div data-show="reg"><label>PAN</label><input class="inp up" name="pan" value="${esc(p.pan || '')}"></div>
      <label>Opening balance</label>
      <div class="row"><input class="inp grow" name="opening" inputmode="decimal" value="${p.opening || ''}" placeholder="0">
        <select class="inp" name="openingType"><option value="dr" ${p.openingType !== 'cr' ? 'selected' : ''}>Lena hai</option><option value="cr" ${p.openingType === 'cr' ? 'selected' : ''}>Dena hai</option></select></div>
      <button class="btn full">Save Party</button>
    </form>`,
    mount(el) {
      const f = $('#pf', el); let type = p.type || 'reg';
      const setType = (t) => { type = t; $$('#ptype button', el).forEach((b) => b.classList.toggle('on', b.dataset.t === t)); $$('[data-show]', el).forEach((d) => { d.style.display = d.dataset.show === t ? '' : 'none'; }); };
      $('#ptype', el).onclick = (e) => { const b = e.target.closest('button'); if (b) setType(b.dataset.t); };
      setType(type);
      f.gstin.oninput = () => {
        const g = f.gstin.value.toUpperCase().trim(); f.gstin.value = g;
        const m = $('#gmsg', el);
        if (g.length < 15) { m.textContent = ''; return; }
        if (validGSTIN(g)) { m.textContent = '✓ Sahi GSTIN · ' + STATES[g.slice(0, 2)]; m.className = 'ok'; f.stateCode.value = stateFromGSTIN(g); f.pan.value = panFromGSTIN(g); }
        else { m.textContent = '✗ GSTIN galat lag raha hai (check digit match nahi)'; m.className = 'err'; }
      };
      f.aadhaar.oninput = () => {
        const a = f.aadhaar.value.replace(/\D/g, '').slice(0, 12); f.aadhaar.value = a.replace(/(\d{4})(?=\d)/g, '$1 ');
        $('#amsg', el).textContent = a.length === 12 ? (validAadhaar(a) ? '✓ Sahi Aadhaar' : '✗ Aadhaar number galat') : '';
      };
      f.onsubmit = async (e) => {
        e.preventDefault();
        const d = { ...p, type, name: f.name.value.trim(), phone: f.phone.value.trim(), address: f.address.value.trim(), stateCode: f.stateCode.value, opening: num(f.opening.value), openingType: f.openingType.value };
        if (type === 'reg') {
          d.gstin = f.gstin.value.trim().toUpperCase(); d.qrmp = f.qrmp.checked; d.pan = f.pan.value.trim().toUpperCase();
          if (!validGSTIN(d.gstin)) { toast('GSTIN sahi daaliye (ya Unregistered chuniye)'); return; }
          const dup = db.all('parties').find((x) => x.gstin === d.gstin && x.id !== p.id);
          if (dup) { toast('Is GSTIN ki party pehle se hai: ' + dup.name); return; }
          delete d.aadhaar;
        } else { d.gstin = ''; d.qrmp = false; }
        if (type === 'aadhaar') { d.aadhaar = f.aadhaar.value.replace(/\D/g, ''); if (d.aadhaar && !validAadhaar(d.aadhaar)) { toast('Aadhaar number galat hai'); return; } }
        if (!d.name) { toast('Naam daaliye'); return; }
        const saved = await db.put('parties', d);
        toast('Party save ho gayi');
        if (id) history.back(); else location.replace('#/party/' + saved.id);
      };
    },
  };
}

export function partyView(id) {
  const p = db.get('parties', id);
  if (!p) return { title: 'Party', html: '<p class="card">Party nahi mili</p>' };
  return {
    title: p.name, live: true,
    html: `<div class="card">
      <div class="row"><div class="grow"><b>${esc(p.name)}</b> ${typeBadge(p)}<br><small class="muted">${esc([p.gstin, p.type === 'aadhaar' && p.aadhaar ? 'Aadhaar xxxx' + p.aadhaar.slice(-4) : '', p.phone, STATES[p.stateCode]].filter(Boolean).join(' · '))}</small></div>
      <a class="btn ghost sm" href="#/party/${id}/edit">Edit</a></div>
      <div class="bigbal" id="bb"></div>
      <div class="actions">
        <a class="btn sm" href="#/payment/new?kind=in&party=${id}">⬇ Payment In</a>
        <a class="btn sm outline" href="#/payment/new?kind=out&party=${id}">⬆ Payment Out</a>
        <a class="btn sm outline" href="#/sale/new?party=${id}">🧾 Sale</a>
        <a class="btn sm outline" href="#/purchase/new?party=${id}">📷 Purchase</a>
      </div></div>
    <div class="card"><div class="row"><b class="grow">Ledger</b>
      <input type="date" class="inp sm" id="from"><input type="date" class="inp sm" id="to"></div>
      <div id="led"></div>
      <div class="actions"><button class="btn sm" id="pdf">📄 Ledger PDF share</button><button class="btn sm outline" id="remind">💬 Payment reminder</button><button class="btn sm ghost danger" id="del">Delete</button></div>
    </div>`,
    mount(el) {
      const draw = () => {
        const L = ledger(id, $('#from', el).value || undefined, $('#to', el).value || undefined);
        const b = L.closing;
        $('#bb', el).innerHTML = b >= 0 ? `<small>Aapko lena hai</small><b class="pos">₹${fmt(b)}</b>` : `<small>Aapko dena hai</small><b class="neg">₹${fmt(-b)}</b>`;
        const bs = (v) => (v >= 0 ? fmt(v) + ' Dr' : fmt(-v) + ' Cr');
        $('#led', el).innerHTML = `<table class="tbl"><thead><tr><th>Date</th><th>Detail</th><th class="r">Debit</th><th class="r">Credit</th><th class="r">Bal</th></tr></thead><tbody>
          <tr class="b"><td></td><td>Opening</td><td></td><td></td><td class="r">${bs(L.opening)}</td></tr>
          ${L.rows.map((r) => `<tr data-h="${r.link}"><td>${dmy(r.date).slice(0, 5)}</td><td>${esc(r.type)}<br><small>${esc(r.ref || '')}</small></td><td class="r">${r.dr ? fmt(r.dr) : ''}</td><td class="r">${r.cr ? fmt(r.cr) : ''}</td><td class="r">${bs(r.bal)}</td></tr>`).join('')}
          <tr class="b"><td></td><td>Total</td><td class="r">${fmt(L.dr)}</td><td class="r">${fmt(L.cr)}</td><td class="r">${bs(L.closing)}</td></tr></tbody></table>`;
        return L;
      };
      $('#from', el).onchange = draw; $('#to', el).onchange = draw;
      draw();
      $('#led', el).onclick = (e) => { const tr = e.target.closest('tr[data-h]'); if (tr) go(tr.dataset.h); };
      $('#pdf', el).onclick = () => {
        const L = draw(); const doc = ledgerPDF(L, $('#from', el).value, $('#to', el).value);
        shareFile(pdfBase64(doc), `Ledger ${p.name}.pdf`, 'application/pdf');
      };
      $('#remind', el).onclick = () => {
        const L = ledger(id); const s = db.settings();
        if (L.closing <= 0) { toast('Is party se kuch lena baaki nahi'); return; }
        const msg = `Namaste ${p.name} ji,\n${s.bizName || ''} ki taraf se yaad dilana tha ki aapka ₹${fmt(L.closing)} baaki hai. Kripya jaldi payment kar dein.${s.upi ? '\nUPI: ' + s.upi : ''}\nDhanyavaad 🙏`;
        if (p.phone) location.href = `https://wa.me/91${p.phone.replace(/\D/g, '').slice(-10)}?text=${encodeURIComponent(msg)}`;
        else shareText(msg);
      };
      $('#del', el).onclick = async () => {
        const used = db.all('sales').some((x) => x.partyId === id) || db.all('purchases').some((x) => x.partyId === id) || db.all('payments').some((x) => x.partyId === id);
        if (used) { toast('Is party ki entries hain – pehle wo delete karein'); return; }
        if (await confirmBox('Party delete karein?', 'Delete')) { await db.remove('parties', id); history.back(); }
      };
    },
  };
}

// ---------------- PAYMENT ----------------
export function paymentForm(id, q = {}) {
  const pm = id ? db.get('payments', id) : { kind: q.kind || 'in', date: today(), partyId: q.party || '', mode: 'Cash' };
  if (!pm) return { title: 'Payment', html: '<p class="card">Entry nahi mili</p>' };
  return {
    title: pm.kind === 'in' ? 'Payment In (mila)' : 'Payment Out (diya)', form: true,
    html: `<form class="card form" id="f">
      <div class="seg" id="kind"><button type="button" data-k="in">⬇ Payment In (party ne diya)</button><button type="button" data-k="out">⬆ Payment Out (humne diya)</button></div>
      <label>Party *</label><button type="button" class="inp pickbtn" id="party">Party chuniye</button><small id="pbal" class="muted"></small>
      <label>Amount ₹ *</label><input class="inp big" name="amount" inputmode="decimal" value="${pm.amount || ''}" required>
      <div class="row"><div class="grow"><label>Date</label><input class="inp" type="date" name="date" value="${pm.date}"></div>
      <div class="grow"><label>Mode</label><select class="inp" name="mode">${['Cash', 'UPI', 'Bank', 'Cheque'].map((m) => `<option ${m === pm.mode ? 'selected' : ''}>${m}</option>`).join('')}</select></div></div>
      <label>Ref / Cheque no.</label><input class="inp" name="ref" value="${esc(pm.ref || '')}">
      <label>Note</label><input class="inp" name="note" value="${esc(pm.note || '')}">
      <button class="btn full">Save</button>
      ${id ? '<button type="button" class="btn ghost danger full" id="del">Delete</button>' : ''}
    </form>`,
    mount(el) {
      const f = $('#f', el); let kind = pm.kind; let partyId = pm.partyId;
      const setK = (k) => { kind = k; $$('#kind button', el).forEach((b) => b.classList.toggle('on', b.dataset.k === k)); };
      setK(kind);
      $('#kind', el).onclick = (e) => { const b = e.target.closest('button'); if (b) setK(b.dataset.k); };
      const showParty = () => {
        const p = db.get('parties', partyId); $('#party', el).textContent = p ? p.name : 'Party chuniye';
        const b = partyId ? balances()[partyId] || 0 : 0;
        $('#pbal', el).innerHTML = p ? (b >= 0 ? `Lena hai ₹${fmt(b)}` : `Dena hai ₹${fmt(-b)}`) : '';
      };
      showParty();
      $('#party', el).onclick = async () => { const v = await choosePartyId(); if (v) { partyId = v; showParty(); } };
      f.onsubmit = async (e) => {
        e.preventDefault();
        if (!partyId) { toast('Party chuniye'); return; }
        const amount = r2(num(f.amount.value)); if (amount <= 0) { toast('Amount daaliye'); return; }
        await db.put('payments', { ...pm, kind, partyId, amount, date: f.date.value, mode: f.mode.value, ref: f.ref.value.trim(), note: f.note.value.trim() });
        toast('Payment save'); history.back();
      };
      $('#del', el)?.addEventListener('click', async () => { if (await confirmBox('Ye payment delete karein?', 'Delete')) { await db.remove('payments', id); history.back(); } });
    },
  };
}

// ---------------- ITEMS ----------------
export function itemsView() {
  return {
    title: 'Items / Products', live: true,
    html: `<div class="tools"><input class="inp" id="q" placeholder="🔍 Item search"></div><div class="list card" id="list"></div><a class="fab" href="#/item/new">＋</a>`,
    mount(el) {
      const draw = () => {
        const q = $('#q', el).value.toLowerCase();
        $('#list', el).innerHTML = db.all('items').filter((i) => (i.name + ' ' + (i.hsn || '')).toLowerCase().includes(q)).sort((a, b) => a.name.localeCompare(b.name))
          .map((i) => `<a class="li" href="#/item/${i.id}"><div class="grow"><div>${esc(i.name)}</div><small>HSN ${esc(i.hsn || '-')} · GST ${i.gst}% · ${esc(i.unit || '')}</small></div><b>₹${fmt(i.rate || 0)}</b></a>`).join('') || '<p class="muted center">Sale bill banate waqt naye items apne aap yahan jud jayenge.</p>';
      };
      $('#q', el).oninput = draw; draw();
    },
  };
}
export function itemForm(id) {
  const it = id ? db.get('items', id) : { gst: 18, unit: 'NOS' };
  if (!it) return { title: 'Item', html: '' };
  return {
    title: id ? 'Item edit' : 'Naya Item', form: true,
    html: `<form class="card form" id="f">
      <label>Item naam *</label><input class="inp" name="name" value="${esc(it.name || '')}" required>
      <div class="row"><div class="grow"><label>HSN/SAC</label><input class="inp" name="hsn" inputmode="numeric" value="${esc(it.hsn || '')}"></div>
      <div class="grow"><label>Unit</label><input class="inp up" name="unit" value="${esc(it.unit || 'NOS')}" list="units"></div></div>
      <div class="row"><div class="grow"><label>Rate ₹</label><input class="inp" name="rate" inputmode="decimal" value="${it.rate || ''}"></div>
      <div class="grow"><label>GST %</label><select class="inp" name="gst">${GST_RATES.map((r) => `<option ${num(it.gst) === r ? 'selected' : ''}>${r}</option>`).join('')}</select></div></div>
      <button class="btn full">Save</button>${id ? '<button type="button" class="btn ghost danger full" id="del">Delete</button>' : ''}
    </form>`,
    mount(el) {
      const f = $('#f', el);
      f.onsubmit = async (e) => { e.preventDefault(); await db.put('items', { ...it, name: f.name.value.trim(), hsn: f.hsn.value.trim(), unit: f.unit.value.trim().toUpperCase(), rate: num(f.rate.value), gst: num(f.gst.value) }); history.back(); };
      $('#del', el)?.addEventListener('click', async () => { if (await confirmBox('Item delete karein?', 'Delete')) { await db.remove('items', id); history.back(); } });
    },
  };
}
