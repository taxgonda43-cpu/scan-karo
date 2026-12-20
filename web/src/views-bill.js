import * as db from './db.js';
import { esc, $, $$, today, dmy, ym, go, toast, confirmBox, busy, scanBill, shareFile, compressImage, isApp } from './ui.js';
import { STATES, GST_RATES, validGSTIN, stateFromGSTIN, calcLines, calcRows, fmt, fmt0, num, r2, snapRate } from './gst.js';
import { balances } from './reports.js';
import { invoicePDF, pdfBase64 } from './pdf.js';
import { parseBill } from './ocr.js';
import { choosePartyId, quickParty, stateOptions, typeBadge } from './views-party.js';

const home = () => db.homeState();
const rateOpts = (sel) => GST_RATES.map((r) => `<option value="${r}" ${num(sel) === r ? 'selected' : ''}>${r}%</option>`).join('');
const modeOpts = (sel) => ['Cash', 'UPI', 'Bank', 'Cheque', 'Credit (udhaar)'].map((m) => `<option ${m === sel ? 'selected' : ''}>${m}</option>`).join('');

function monthFilter(id, val) {
  const opts = []; const d = new Date();
  for (let i = 0; i < 18; i++) { const x = new Date(d.getFullYear(), d.getMonth() - i, 1); const v = `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, '0')}`; opts.push(`<option value="${v}" ${v === val ? 'selected' : ''}>${x.toLocaleString('en-IN', { month: 'short', year: 'numeric' })}</option>`); }
  return `<select class="inp sm" id="${id}"><option value="">Sab mahine</option>${opts.join('')}</select>`;
}

export function nextInvoiceNo() {
  const s = db.settings(); const pre = s.invPrefix ?? 'INV-';
  let max = num(s.invStart || 1) - 1;
  for (const x of db.all('sales')) if ((x.no || '').startsWith(pre)) { const n = parseInt(x.no.slice(pre.length), 10); if (n > max) max = n; }
  return pre + (max + 1);
}

// ---------------- SALES ----------------
export function salesView() {
  return {
    title: 'Sale Bills', live: true,
    html: `<div class="tools row"><input class="inp grow" id="q" placeholder="🔍 Party / Invoice no">${monthFilter('m', ym())}</div>
      <div class="sumbar" id="sum"></div><div class="list card" id="list"></div><a class="fab" href="#/sale/new">＋</a>`,
    mount(el) {
      const draw = () => {
        const q = $('#q', el).value.toLowerCase(); const m = $('#m', el).value;
        const rows = db.all('sales').filter((s) => (!m || s.date.startsWith(m)) && ((s.partyName || 'cash') + ' ' + s.no).toLowerCase().includes(q)).sort((a, b) => (b.date + b.no).localeCompare(a.date + a.no));
        const tot = rows.reduce((a, s) => a + num(s.total), 0), due = rows.reduce((a, s) => a + (s.partyId ? num(s.total) - num(s.received) : 0), 0);
        $('#sum', el).innerHTML = `<span>${rows.length} bills</span><b>₹${fmt0(tot)}</b><span class="neg">Baaki ₹${fmt0(due)}</span>`;
        $('#list', el).innerHTML = rows.map((s) => { const bal = s.partyId ? num(s.total) - num(s.received) : 0; return `<a class="li" href="#/sale/${s.id}"><div class="grow"><div>${esc(s.partyName || 'Cash Sale')}</div><small>${esc(s.no)} · ${dmy(s.date)}</small></div><div class="r"><b>₹${fmt(s.total)}</b><br><small class="${bal > 0.5 ? 'neg' : 'ok'}">${bal > 0.5 ? 'Baaki ₹' + fmt0(bal) : 'Paid'}</small></div></a>`; }).join('') || '<p class="muted center">Koi bill nahi</p>';
      };
      $('#q', el).oninput = draw; $('#m', el).onchange = draw; draw();
    },
  };
}

export function saleForm(id, q = {}) {
  const editing = !!id;
  const src = id ? db.get('sales', id) : (q.copy ? db.get('sales', q.copy) : null);
  if (id && !src) return { title: 'Sale', html: '<p class="card">Bill nahi mila</p>' };
  const sale = src ? JSON.parse(JSON.stringify(src)) : { date: today(), partyId: q.party || null, lines: [], taxIncl: false, received: 0, mode: 'Cash' };
  if (!editing) { sale.id = undefined; sale.no = nextInvoiceNo(); sale.date = today(); if (q.copy) sale.received = 0; }
  if (!sale.lines.length) sale.lines.push({ name: '', hsn: '', qty: 1, unit: 'NOS', rate: '', disc: '', gst: 18 });
  sale.lines.forEach((l) => { if (l.inclRate !== undefined && sale.taxIncl) l.rate = l.inclRate; });
  if (!sale.pos) sale.pos = (sale.partyId && db.get('parties', sale.partyId)?.stateCode) || home();
  let calc = null;

  return {
    title: editing ? 'Bill edit ' + sale.no : 'Naya Sale Bill', form: true,
    html: `<form id="f" class="form">
      <div class="card">
        <label>Customer / Party</label><button type="button" class="inp pickbtn" id="party"></button><small id="pinfo" class="muted"></small>
        <div class="row"><div class="grow"><label>Invoice No</label><input class="inp" name="no" value="${esc(sale.no)}"></div>
        <div class="grow"><label>Date</label><input class="inp" type="date" name="date" value="${sale.date}"></div></div>
        <label>Place of supply</label><select class="inp" name="pos">${stateOptions(sale.pos)}</select>
      </div>
      <datalist id="itemlist">${db.all('items').map((i) => `<option value="${esc(i.name)}">`).join('')}</datalist>
      <datalist id="units">${['NOS', 'PCS', 'KGS', 'GMS', 'LTR', 'MTR', 'BOX', 'BAG', 'SET', 'PAC', 'DOZ', 'QTL', 'TON', 'OTH'].map((u) => `<option value="${u}">`).join('')}</datalist>
      <div id="lines"></div>
      <button type="button" class="btn outline full" id="add">＋ Item jodein</button>
      <label class="chk card"><input type="checkbox" name="taxIncl" ${sale.taxIncl ? 'checked' : ''}> Rate me GST shamil hai (MRP / inclusive rate)</label>
      <div class="card totals" id="tot"></div>
      <div class="card">
        <div class="row"><div class="grow"><label>Payment mila ₹</label><input class="inp" name="received" inputmode="decimal" value="${sale.received || ''}" placeholder="0"></div>
        <div class="grow"><label>Mode</label><select class="inp" name="mode">${modeOpts(sale.mode)}</select></div></div>
        <button type="button" class="btn ghost sm" id="full">Pura payment mila</button>
        <label>Note (bill par chhapega)</label><input class="inp" name="notes" value="${esc(sale.notes || '')}">
      </div>
      <button class="btn full big">💾 Save Bill</button>
    </form>`,
    mount(el) {
      const f = $('#f', el);
      const party = () => (sale.partyId ? db.get('parties', sale.partyId) : null);
      const showParty = () => {
        const p = party();
        $('#party', el).innerHTML = p ? `${esc(p.name)} ${typeBadge(p)}` : 'Cash Sale (bina party) – badalne ke liye dabayein';
        const b = p ? balances()[p.id] || 0 : 0;
        $('#pinfo', el).textContent = p ? [p.gstin || (p.type === 'aadhaar' ? 'Aadhaar party' : 'Unregistered'), b ? (b > 0 ? 'Purana baaki ₹' + fmt(b) : 'Advance ₹' + fmt(-b)) : ''].filter(Boolean).join(' · ') : '';
      };
      showParty();
      $('#party', el).onclick = async () => {
        const v = await choosePartyId('Customer chuniye', { allowCash: true });
        if (!v) return;
        sale.partyId = v === '__cash__' ? null : v;
        const p = party(); f.pos.value = p?.stateCode || home();
        showParty(); recalc();
      };

      const readLines = () => {
        sale.lines = $$('.line', el).map((d) => ({
          name: $('[name=n]', d).value.trim(), hsn: $('[name=h]', d).value.trim(), qty: $('[name=q]', d).value, unit: $('[name=u]', d).value.trim().toUpperCase() || 'NOS',
          rate: $('[name=r]', d).value, disc: $('[name=d]', d).value, gst: num($('[name=g]', d).value),
        }));
      };
      const drawLines = () => {
        $('#lines', el).innerHTML = sale.lines.map((l, i) => `<div class="card line" data-i="${i}">
          <div class="row"><b class="ln">${i + 1}</b><input class="inp grow" name="n" list="itemlist" placeholder="Item ka naam" value="${esc(l.name)}">${sale.lines.length > 1 ? '<button type="button" class="btn ghost sm" data-rm>✕</button>' : ''}</div>
          <div class="grid4"><div><small>Qty</small><input class="inp" name="q" inputmode="decimal" value="${esc(l.qty)}"></div>
          <div><small>Unit</small><input class="inp up" name="u" list="units" value="${esc(l.unit || 'NOS')}"></div>
          <div><small>Rate ₹</small><input class="inp" name="r" inputmode="decimal" value="${esc(l.rate)}"></div>
          <div><small>GST</small><select class="inp" name="g">${rateOpts(l.gst)}</select></div></div>
          <div class="grid4"><div><small>HSN/SAC</small><input class="inp" name="h" inputmode="numeric" value="${esc(l.hsn || '')}"></div>
          <div><small>Discount ₹</small><input class="inp" name="d" inputmode="decimal" value="${esc(l.disc || '')}"></div>
          <div class="span2 r"><small>Amount</small><b class="amt">₹0.00</b></div></div></div>`).join('');
      };
      const recalc = () => {
        readLines();
        const inter = f.pos.value !== home();
        const incl = f.taxIncl.checked;
        const lines = sale.lines.map((l) => incl ? { ...l, inclRate: l.rate, rate: num(l.rate) * 100 / (100 + num(l.gst)) } : l);
        calc = calcLines(lines, inter);
        $$('.line .amt', el).forEach((b, i) => { b.textContent = '₹' + fmt(calc.lines[i]?.amount || 0); });
        $('#tot', el).innerHTML = `<div class="row"><span class="grow">Taxable</span><span>₹${fmt(calc.taxable)}</span></div>
          ${inter ? `<div class="row"><span class="grow">IGST</span><span>₹${fmt(calc.igst)}</span></div>` : `<div class="row"><span class="grow">CGST</span><span>₹${fmt(calc.cgst)}</span></div><div class="row"><span class="grow">SGST</span><span>₹${fmt(calc.sgst)}</span></div>`}
          ${calc.roundOff ? `<div class="row"><span class="grow">Round off</span><span>${fmt(calc.roundOff)}</span></div>` : ''}
          <div class="row grand"><span class="grow">TOTAL</span><span>₹${fmt(calc.total)}</span></div>
          ${inter ? '<small class="muted">Doosre state ki supply – IGST lagega</small>' : ''}`;
      };
      drawLines(); recalc();
      $('#lines', el).addEventListener('input', recalc);
      $('#lines', el).addEventListener('change', (e) => {
        if (e.target.name === 'n') {
          const d = e.target.closest('.line'); const it = db.all('items').find((x) => x.name.toLowerCase() === e.target.value.trim().toLowerCase());
          if (it) { $('[name=h]', d).value = it.hsn || ''; $('[name=u]', d).value = it.unit || 'NOS'; if (it.rate) $('[name=r]', d).value = it.rate; $('[name=g]', d).value = String(num(it.gst)); }
        }
        recalc();
      });
      $('#lines', el).addEventListener('click', (e) => { if (e.target.closest('[data-rm]')) { readLines(); sale.lines.splice(+e.target.closest('.line').dataset.i, 1); drawLines(); recalc(); } });
      $('#add', el).onclick = () => { readLines(); const last = sale.lines[sale.lines.length - 1]; sale.lines.push({ name: '', hsn: '', qty: 1, unit: 'NOS', rate: '', disc: '', gst: last?.gst ?? 18 }); drawLines(); recalc(); $$('.line [name=n]', el).pop().focus(); };
      f.pos.onchange = recalc; f.taxIncl.onchange = recalc;
      $('#full', el).onclick = () => { recalc(); f.received.value = calc.total; };

      f.onsubmit = async (e) => {
        e.preventDefault(); recalc();
        const lines = calc.lines.filter((l) => l.name && l.amount > 0);
        if (!lines.length) { toast('Kam se kam ek item naam aur rate ke saath daaliye'); return; }
        const no = f.no.value.trim();
        if (!no) { toast('Invoice no daaliye'); return; }
        if (db.all('sales').some((x) => x.no === no && x.id !== sale.id)) { toast('Ye invoice no pehle se hai: ' + no); return; }
        const p = party();
        const exact = calcLines(lines, f.pos.value !== home());
        const doc = {
          ...sale, no, date: f.date.value, pos: f.pos.value, taxIncl: f.taxIncl.checked,
          partyName: p?.name || '', gstin: p?.type === 'reg' ? p.gstin : '', partyType: p?.type || 'cash',
          lines: exact.lines.map((l) => ({ name: l.name, hsn: l.hsn, qty: num(l.qty), unit: l.unit, rate: r2(l.rate), inclRate: l.inclRate !== undefined ? num(l.inclRate) : undefined, disc: num(l.disc), gst: num(l.gst), taxable: l.taxable, cgst: l.cgst, sgst: l.sgst, igst: l.igst, amount: l.amount })),
          taxable: exact.taxable, cgst: exact.cgst, sgst: exact.sgst, igst: exact.igst, tax: exact.tax, roundOff: exact.roundOff, total: exact.total,
          received: p ? r2(num(f.received.value)) : exact.total, mode: f.mode.value, notes: f.notes.value.trim(),
        };
        if (num(doc.received) > doc.total + 0.01) { toast('Mila hua payment bill se zyada hai – baaki Payment In se daalein'); return; }
        const saved = await db.put('sales', doc);
        // remember new items
        for (const l of doc.lines) {
          const it = db.all('items').find((x) => x.name.toLowerCase() === l.name.toLowerCase());
          if (!it) await db.put('items', { name: l.name, hsn: l.hsn, unit: l.unit, rate: doc.taxIncl ? l.inclRate : l.rate, gst: l.gst });
        }
        toast('Bill save ho gaya ✓');
        location.replace('#/sale/' + saved.id);
      };
    },
  };
}

export function saleView(id) {
  const s = db.get('sales', id);
  if (!s) return { title: 'Sale', html: '<p class="card">Bill nahi mila</p>' };
  const p = s.partyId ? db.get('parties', s.partyId) : null;
  const inter = num(s.igst) > 0;
  const bal = p ? r2(num(s.total) - num(s.received)) : 0;
  return {
    title: s.no, live: true,
    html: `<div class="card">
      <div class="row"><div class="grow"><b>${esc(s.partyName || 'Cash Sale')}</b> ${typeBadge(p)}<br><small class="muted">${esc(s.gstin || '')}</small></div><div class="r"><small>${esc(s.no)}</small><br><small>${dmy(s.date)}</small></div></div>
      <small class="muted">Place of supply: ${s.pos}-${STATES[s.pos] || ''}</small></div>
    <div class="card"><table class="tbl"><thead><tr><th>Item</th><th class="r">Qty×Rate</th><th class="r">GST</th><th class="r">Amt</th></tr></thead><tbody>
      ${s.lines.map((l) => `<tr><td>${esc(l.name)}<br><small>${esc(l.hsn || '')}</small></td><td class="r">${l.qty} ${esc(l.unit)} × ${fmt(l.rate)}</td><td class="r">${l.gst}%</td><td class="r">${fmt(l.amount)}</td></tr>`).join('')}
    </tbody></table></div>
    <div class="card totals"><div class="row"><span class="grow">Taxable</span><span>₹${fmt(s.taxable)}</span></div>
      ${inter ? `<div class="row"><span class="grow">IGST</span><span>₹${fmt(s.igst)}</span></div>` : `<div class="row"><span class="grow">CGST</span><span>₹${fmt(s.cgst)}</span></div><div class="row"><span class="grow">SGST</span><span>₹${fmt(s.sgst)}</span></div>`}
      ${num(s.roundOff) ? `<div class="row"><span class="grow">Round off</span><span>${fmt(s.roundOff)}</span></div>` : ''}
      <div class="row grand"><span class="grow">TOTAL</span><span>₹${fmt(s.total)}</span></div>
      ${p ? `<div class="row"><span class="grow">Mila (${esc(s.mode || '')})</span><span>₹${fmt(s.received || 0)}</span></div><div class="row"><b class="grow">Baaki</b><b class="${bal > 0 ? 'neg' : 'ok'}">₹${fmt(bal)}</b></div>` : ''}
    </div>
    <div class="actions wrap">
      <button class="btn" id="pdf">📄 PDF / WhatsApp share</button>
      <a class="btn outline" href="#/sale/${id}/edit">✏️ Edit</a>
      <a class="btn outline" href="#/sale/new?copy=${id}">⧉ Copy</a>
      ${p && bal > 0 ? `<a class="btn outline" href="#/payment/new?kind=in&party=${p.id}">⬇ Payment liya</a>` : ''}
      <button class="btn ghost danger" id="del">🗑 Delete</button>
    </div>`,
    mount(el) {
      $('#pdf', el).onclick = () => { busy(true, 'PDF ban raha hai…'); setTimeout(() => { try { shareFile(pdfBase64(invoicePDF(s)), `Invoice ${s.no.replace(/[\/\\]/g, '-')}.pdf`, 'application/pdf'); } finally { busy(false); } }, 30); };
      $('#del', el).onclick = async () => { if (await confirmBox(`Bill ${s.no} delete karein?`, 'Delete')) { await db.remove('sales', id); history.back(); } };
    },
  };
}

// ---------------- PURCHASES ----------------
export function purchasesView() {
  return {
    title: 'Purchase Bills', live: true,
    html: `<div class="scanhero"><a class="btn big full" href="#/purchase/new?scan=1">📷 Purchase bill ki photo kheecho</a></div>
      <div class="tools row"><input class="inp grow" id="q" placeholder="🔍 Supplier / Bill no">${monthFilter('m', ym())}</div>
      <div class="sumbar" id="sum"></div><div class="list card" id="list"></div><a class="fab" href="#/purchase/new">＋</a>`,
    mount(el) {
      const draw = () => {
        const q = $('#q', el).value.toLowerCase(); const m = $('#m', el).value;
        const rows = db.all('purchases').filter((b) => (!m || b.date.startsWith(m)) && ((b.partyName || '') + ' ' + (b.billNo || '')).toLowerCase().includes(q)).sort((a, b) => b.date.localeCompare(a.date));
        const tot = rows.reduce((a, b) => a + num(b.total), 0), itc = rows.reduce((a, b) => a + (validGSTIN(b.gstin) && b.itc !== false ? num(b.tax) : 0), 0);
        $('#sum', el).innerHTML = `<span>${rows.length} bills</span><b>₹${fmt0(tot)}</b><span class="ok">ITC ₹${fmt0(itc)}</span>`;
        $('#list', el).innerHTML = rows.map((b) => `<a class="li" href="#/purchase/${b.id}">${db.get('billimg', b.id) ? '<i class="thumb">📎</i>' : ''}<div class="grow"><div>${esc(b.partyName)}</div><small>${esc(b.billNo || '-')} · ${dmy(b.date)}</small></div><div class="r"><b>₹${fmt(b.total)}</b><br><small>GST ₹${fmt0(b.tax)}</small></div></a>`).join('') || '<p class="muted center">Koi purchase nahi</p>';
      };
      $('#q', el).oninput = draw; $('#m', el).onchange = draw; draw();
    },
  };
}

export function purchaseForm(id, q = {}) {
  const editing = !!id;
  const src = id ? db.get('purchases', id) : null;
  if (id && !src) return { title: 'Purchase', html: '<p class="card">Bill nahi mila</p>' };
  const b = src ? JSON.parse(JSON.stringify(src)) : { date: today(), partyId: q.party || null, rows: [{ gst: 18, taxable: '' }], itc: true, paid: 0, mode: 'Credit (udhaar)' };
  let imgData = editing ? db.get('billimg', id)?.data || '' : '';
  let newImage = false; let pending = null; let ocrTotal = 0;

  return {
    title: editing ? 'Purchase edit' : 'Purchase entry', form: true,
    html: `<form id="f" class="form">
      <div class="card photo" id="photo"></div>
      <div class="card">
        <label>Supplier (party)</label><button type="button" class="inp pickbtn" id="party"></button>
        <div id="pend"></div><small id="pinfo" class="muted"></small>
        <div class="row"><div class="grow"><label>Bill No</label><input class="inp" name="billNo" value="${esc(b.billNo || '')}"></div>
        <div class="grow"><label>Bill Date</label><input class="inp" type="date" name="date" value="${b.date}"></div></div>
      </div>
      <div class="card"><b>GST rate-wise amount</b><div id="rows"></div>
        <button type="button" class="btn ghost sm" id="addr">＋ Doosra GST rate</button></div>
      <div class="card totals" id="tot"></div>
      <div class="card">
        <label>Bill ka total ₹ (bill par jo likha hai)</label><input class="inp big" name="total" inputmode="decimal" value="${b.total || ''}">
        <small id="totmsg" class="muted"></small>
        <label class="chk"><input type="checkbox" name="itc" ${b.itc !== false ? 'checked' : ''}> ITC claim karna hai (GSTR-3B me aayega)</label>
        <div class="row"><div class="grow"><label>Payment diya ₹</label><input class="inp" name="paid" inputmode="decimal" value="${b.paid || ''}" placeholder="0"></div>
        <div class="grow"><label>Mode</label><select class="inp" name="mode">${modeOpts(b.mode)}</select></div></div>
        <label>Note</label><input class="inp" name="note" value="${esc(b.note || '')}">
      </div>
      <details class="card" id="ocrbox" ${b.ocrText ? '' : 'hidden'}><summary>Photo se padha gaya text</summary><pre id="ocrtext">${esc(b.ocrText || '')}</pre></details>
      <button class="btn full big">💾 Save Purchase</button>
    </form>`,
    mount(el) {
      const f = $('#f', el);
      const party = () => (b.partyId ? db.get('parties', b.partyId) : null);
      const supState = () => party()?.stateCode || stateFromGSTIN(party()?.gstin || pending?.gstin || '') || home();
      const drawPhoto = () => {
        $('#photo', el).innerHTML = imgData
          ? `<img src="${imgData}" id="img"><div class="row"><button type="button" class="btn sm outline" data-scan>📷 Dobara scan</button><button type="button" class="btn sm ghost" data-gal>🖼 Gallery</button><button type="button" class="btn sm ghost danger" data-rmimg>Hatao</button></div>`
          : `<div class="row"><button type="button" class="btn grow" data-scan>📷 Bill scan karein</button><button type="button" class="btn outline" data-gal>🖼 Gallery</button></div><small class="muted">Photo se GSTIN, bill no, date, GST aur total apne aap bhar jayega – aap bas check karke save karein.</small>`;
      };
      const showParty = () => {
        const p = party();
        $('#party', el).innerHTML = p ? `${esc(p.name)} ${typeBadge(p)}` : 'Supplier chuniye';
        $('#pend', el).innerHTML = !p && pending ? `<div class="note">Nayi party mili: <b>${esc(pending.name || '')}</b> ${esc(pending.gstin)} <button type="button" class="btn sm" id="mk">Party banayein</button><br><small>Save dabane par apne aap ban jayegi.</small></div>` : '';
        $('#pinfo', el).textContent = p ? (p.gstin || 'Unregistered – ITC nahi milega') : '';
        if (p && !validGSTIN(p.gstin)) f.itc.checked = false;
        $('#mk', el)?.addEventListener('click', async () => { const v = await quickParty({ gstin: pending.gstin, name: pending.name }); if (v) { b.partyId = v; pending = null; showParty(); recalc(); } });
      };
      const readRows = () => { b.rows = $$('.prow', el).map((d) => ({ gst: num($('[name=g]', d).value), taxable: $('[name=t]', d).value, cgst: $('[name=c]', d)?.value ?? '', sgst: $('[name=s]', d)?.value ?? '', igst: $('[name=i]', d)?.value ?? '' })); };
      const drawRows = () => {
        const inter = supState() !== home();
        $('#rows', el).innerHTML = b.rows.map((r, i) => `<div class="prow" data-i="${i}">
          <div class="grid4"><div><small>GST</small><select class="inp" name="g">${rateOpts(r.gst)}</select></div>
          <div class="span2"><small>Taxable ₹</small><input class="inp" name="t" inputmode="decimal" value="${esc(r.taxable)}"></div>
          <div class="r">${b.rows.length > 1 ? '<button type="button" class="btn ghost sm" data-rm>✕</button>' : ''}</div></div>
          <div class="grid4">${inter
            ? `<div class="span2"><small>IGST ₹</small><input class="inp" name="i" inputmode="decimal" value="${esc(r.igst ?? '')}" placeholder="auto"></div>`
            : `<div class="span2"><small>CGST ₹</small><input class="inp" name="c" inputmode="decimal" value="${esc(r.cgst ?? '')}" placeholder="auto"></div><div class="span2"><small>SGST ₹</small><input class="inp" name="s" inputmode="decimal" value="${esc(r.sgst ?? '')}" placeholder="auto"></div>`}</div></div>`).join('');
      };
      let calc = null;
      const recalc = () => {
        readRows();
        const inter = supState() !== home();
        calc = calcRows(b.rows, inter);
        $$('.prow', el).forEach((d, i) => { const r = calc.rows[i]; if (!r) return; for (const [n, k] of [['c', 'cgst'], ['s', 'sgst'], ['i', 'igst']]) { const x = $(`[name=${n}]`, d); if (x) x.placeholder = fmt(r[k]); } });
        const total = num(f.total.value) || Math.round(calc.exact);
        const ro = r2(total - calc.exact);
        $('#tot', el).innerHTML = `<div class="row"><span class="grow">Taxable</span><span>₹${fmt(calc.taxable)}</span></div>
          ${inter ? `<div class="row"><span class="grow">IGST</span><span>₹${fmt(calc.igst)}</span></div>` : `<div class="row"><span class="grow">CGST</span><span>₹${fmt(calc.cgst)}</span></div><div class="row"><span class="grow">SGST</span><span>₹${fmt(calc.sgst)}</span></div>`}
          <div class="row"><span class="grow">Round off</span><span>${fmt(ro)}</span></div><div class="row grand"><span class="grow">TOTAL</span><span>₹${fmt(total)}</span></div>`;
        f.total.placeholder = fmt(Math.round(calc.exact));
        const m = $('#totmsg', el);
        if (Math.abs(ro) > 1) { m.textContent = `⚠ Taxable + GST = ₹${fmt(calc.exact)}, total se ₹${fmt(Math.abs(ro))} ka fark hai – amount check karein`; m.className = 'err'; }
        else if (ocrTotal && Math.abs(ocrTotal - total) > 1) { m.textContent = `Photo me total ₹${fmt(ocrTotal)} dikha`; m.className = 'muted'; }
        else { m.textContent = ''; }
      };
      drawPhoto(); showParty(); drawRows(); recalc();

      const applyOcr = async (res) => {
        if (!res.ok) { if (res.error && res.error !== 'cancelled') toast('Photo nahi mili: ' + res.error); return; }
        busy(true, 'Bill padh rahe hain…');
        try {
          const d = res.data;
          const src = d.file ? '/bills/' + d.file : d.dataUrl;
          imgData = await compressImage(src); newImage = true;
          if (d.file) b.image = d.file;
          drawPhoto();
          b.ocrText = d.text || '';
          $('#ocrtext', el).textContent = b.ocrText; $('#ocrbox', el).hidden = !b.ocrText;
          if (!d.text) { toast(isApp() ? 'Text nahi padh paye – amount khud bharein' : 'Browser me auto-read nahi hota, amount khud bharein'); return; }
          const P = parseBill(d, db.settings().gstin);
          if (P.gstin) {
            const ex = db.all('parties').find((x) => x.gstin === P.gstin);
            if (ex) { b.partyId = ex.id; pending = null; } else if (!b.partyId) pending = { gstin: P.gstin, name: P.name };
          }
          if (P.billNo) f.billNo.value = P.billNo;
          if (P.date) f.date.value = P.date;
          if (P.taxable) {
            b.rows = [{ gst: P.rate || 18, taxable: P.taxable, cgst: P.cgst ? P.cgst : '', sgst: P.sgst ? P.sgst : '', igst: P.igst ? P.igst : '' }];
          }
          ocrTotal = P.total || 0;
          if (P.total) f.total.value = P.total;
          showParty(); drawRows(); recalc();
          const got = [P.gstin && 'GSTIN', P.billNo && 'Bill no', P.date && 'Date', P.taxable && 'Amount', P.total && 'Total'].filter(Boolean);
          toast(got.length ? 'Mil gaya: ' + got.join(', ') + ' – check karein' : 'Kuch fields nahi mile – khud bharein', 3500);
        } finally { busy(false); }
      };
      $('#photo', el).onclick = async (e) => {
        if (e.target.closest('[data-scan]')) applyOcr(await scanBill(false));
        else if (e.target.closest('[data-gal]')) applyOcr(await scanBill(true));
        else if (e.target.closest('[data-rmimg]')) { imgData = ''; newImage = true; b.image = ''; drawPhoto(); }
        else if (e.target.id === 'img') { const w = window.open(''); if (w) w.document.write(`<img src="${imgData}" style="width:100%">`); }
      };
      $('#party', el).onclick = async () => { const v = await choosePartyId('Supplier chuniye'); if (v) { b.partyId = v; pending = null; showParty(); drawRows(); recalc(); } };
      $('#rows', el).addEventListener('input', recalc);
      $('#rows', el).addEventListener('change', recalc);
      $('#rows', el).addEventListener('click', (e) => { if (e.target.closest('[data-rm]')) { readRows(); b.rows.splice(+e.target.closest('.prow').dataset.i, 1); drawRows(); recalc(); } });
      $('#addr', el).onclick = () => { readRows(); b.rows.push({ gst: 5, taxable: '' }); drawRows(); recalc(); };
      f.total.oninput = recalc;
      if (q.scan && !editing) setTimeout(async () => applyOcr(await scanBill(false)), 250);

      f.onsubmit = async (e) => {
        e.preventDefault(); recalc();
        if (!b.partyId && pending) {
          const s = await db.put('parties', { type: 'reg', name: pending.name || pending.gstin, gstin: pending.gstin, pan: pending.gstin.slice(2, 12), stateCode: pending.gstin.slice(0, 2), opening: 0, openingType: 'dr', qrmp: false });
          b.partyId = s.id; pending = null;
        }
        const p = party();
        if (!p) { toast('Supplier chuniye'); return; }
        if (calc.taxable <= 0) { toast('Taxable amount daaliye'); return; }
        const total = num(f.total.value) || Math.round(calc.exact);
        const doc = {
          ...b, billNo: f.billNo.value.trim(), date: f.date.value, partyName: p.name, gstin: p.type === 'reg' ? p.gstin : '', pos: home(), supplierState: p.stateCode,
          rows: calc.rows, taxable: calc.taxable, cgst: calc.cgst, sgst: calc.sgst, igst: calc.igst, tax: calc.tax,
          roundOff: r2(total - calc.exact), total: r2(total), itc: f.itc.checked && validGSTIN(p.gstin),
          paid: r2(num(f.paid.value)), mode: f.mode.value, note: f.note.value.trim(),
        };
        if (doc.billNo && db.all('purchases').some((x) => x.id !== b.id && x.partyId === p.id && x.billNo === doc.billNo)) {
          if (!(await confirmBox(`${p.name} ka bill ${doc.billNo} pehle se save hai. Phir bhi save karein?`, 'Save'))) return;
        }
        const saved = await db.put('purchases', doc);
        if (newImage) { if (imgData) await db.put('billimg', { id: saved.id, data: imgData }); else if (editing) await db.remove('billimg', saved.id); }
        toast('Purchase save ✓');
        location.replace('#/purchase/' + saved.id);
      };
    },
  };
}

export function purchaseView(id) {
  const b = db.get('purchases', id);
  if (!b) return { title: 'Purchase', html: '<p class="card">Bill nahi mila</p>' };
  const img = db.get('billimg', id)?.data;
  const inter = num(b.igst) > 0;
  return {
    title: 'Purchase ' + (b.billNo || ''), live: true,
    html: `${img ? `<div class="card photo"><img src="${img}" id="img"></div>` : ''}
    <div class="card"><div class="row"><div class="grow"><b>${esc(b.partyName)}</b><br><small class="muted">${esc(b.gstin || 'Unregistered')}</small></div><div class="r"><small>${esc(b.billNo || '-')}</small><br><small>${dmy(b.date)}</small></div></div></div>
    <div class="card"><table class="tbl"><thead><tr><th>GST</th><th class="r">Taxable</th><th class="r">${inter ? 'IGST' : 'CGST'}</th>${inter ? '' : '<th class="r">SGST</th>'}</tr></thead><tbody>
      ${(b.rows || []).map((r) => `<tr><td>${r.gst}%</td><td class="r">${fmt(r.taxable)}</td><td class="r">${fmt(inter ? r.igst : r.cgst)}</td>${inter ? '' : `<td class="r">${fmt(r.sgst)}</td>`}</tr>`).join('')}</tbody></table></div>
    <div class="card totals"><div class="row"><span class="grow">Total GST</span><span>₹${fmt(b.tax)}</span></div>
      ${num(b.roundOff) ? `<div class="row"><span class="grow">Round off</span><span>${fmt(b.roundOff)}</span></div>` : ''}
      <div class="row grand"><span class="grow">TOTAL</span><span>₹${fmt(b.total)}</span></div>
      <div class="row"><span class="grow">Diya (${esc(b.mode || '')})</span><span>₹${fmt(b.paid || 0)}</span></div>
      <div class="row"><span class="grow">ITC</span><span class="${b.itc ? 'ok' : 'neg'}">${b.itc ? 'Haan ✓' : 'Nahi'}</span></div></div>
    <div class="actions wrap"><a class="btn outline" href="#/purchase/${id}/edit">✏️ Edit</a>
      ${img ? '<button class="btn outline" id="share">📤 Photo share</button>' : ''}
      <a class="btn outline" href="#/payment/new?kind=out&party=${b.partyId}">⬆ Payment diya</a>
      <button class="btn ghost danger" id="del">🗑 Delete</button></div>`,
    mount(el) {
      $('#share', el)?.addEventListener('click', () => {
        if (isApp() && b.image && window.Android.billBase64(b.image)) window.Android.shareBill(b.image);
        else shareFile(img.split(',')[1], `Bill ${b.partyName} ${b.billNo || ''}.jpg`, 'image/jpeg');
      });
      $('#img', el)?.addEventListener('click', (e) => e.target.classList.toggle('zoom'));
      $('#del', el).onclick = async () => {
        if (!(await confirmBox('Purchase bill delete karein?', 'Delete'))) return;
        await db.remove('purchases', id); await db.remove('billimg', id);
        if (isApp() && b.image) window.Android.deleteBill(b.image);
        history.back();
      };
    },
  };
}
