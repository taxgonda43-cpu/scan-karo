// Ledger, GSTR-1 and GSTR-3B computations
import * as db from './db.js';
import { r2, num, validGSTIN } from './gst.js';

export const B2CL_LIMIT = 100000; // inter-state B2C invoice value above which B2CL applies

export function periodRange(kind, ym) {
  // kind: 'month' -> ym='2026-12'; 'quarter' -> ym='2026-Q3' (Oct-Dec)
  if (kind === 'quarter') {
    const [y, q] = ym.split('-Q'); const qi = +q; // Q1 Apr-Jun ... Q4 Jan-Mar (FY based)
    const startM = [4, 7, 10, 1][qi - 1]; const yr = qi === 4 ? +y + 1 : +y;
    const from = `${yr}-${String(startM).padStart(2, '0')}-01`;
    const endM = startM + 2; const last = new Date(yr, endM, 0).getDate();
    return { from, to: `${yr}-${String(endM).padStart(2, '0')}-${last}` };
  }
  const [y, m] = ym.split('-').map(Number);
  return { from: `${ym}-01`, to: `${ym}-${String(new Date(y, m, 0).getDate()).padStart(2, '0')}` };
}
const inRange = (d, r) => d >= r.from && d <= r.to;

export function partyKind(p) {
  if (!p) return 'unreg';
  if (p.type === 'reg' && validGSTIN(p.gstin)) return 'reg';
  return 'unreg';
}

// ---------- Ledger ----------
export function ledger(partyId, from = '0000-00-00', to = '9999-99-99') {
  const p = db.get('parties', partyId);
  const rows = [];
  for (const s of db.all('sales')) if (s.partyId === partyId) {
    rows.push({ date: s.date, type: 'Sale', ref: s.no, dr: s.total, cr: 0, link: '#/sale/' + s.id });
    if (num(s.received) > 0) rows.push({ date: s.date, type: 'Received (' + (s.mode || 'Cash') + ')', ref: s.no, dr: 0, cr: num(s.received), link: '#/sale/' + s.id });
  }
  for (const b of db.all('purchases')) if (b.partyId === partyId) {
    rows.push({ date: b.date, type: 'Purchase', ref: b.billNo, dr: 0, cr: b.total, link: '#/purchase/' + b.id });
    if (num(b.paid) > 0) rows.push({ date: b.date, type: 'Paid (' + (b.mode || 'Cash') + ')', ref: b.billNo, dr: num(b.paid), cr: 0, link: '#/purchase/' + b.id });
  }
  for (const pm of db.all('payments')) if (pm.partyId === partyId) {
    const isIn = pm.kind === 'in';
    rows.push({ date: pm.date, type: (isIn ? 'Payment In' : 'Payment Out') + ' (' + (pm.mode || 'Cash') + ')', ref: pm.ref || '', dr: isIn ? 0 : num(pm.amount), cr: isIn ? num(pm.amount) : 0, link: '#/payment/' + pm.id });
  }
  rows.sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : 0));
  let bal = p ? (p.openingType === 'cr' ? -num(p.opening) : num(p.opening)) : 0;
  const out = [];
  let opening = bal;
  for (const r of rows) {
    if (r.date < from) { bal = r2(bal + r.dr - r.cr); opening = bal; continue; }
    if (r.date > to) continue;
    bal = r2(bal + r.dr - r.cr);
    out.push({ ...r, bal });
  }
  return { party: p, opening: r2(opening), rows: out, closing: r2(bal), dr: r2(out.reduce((a, r) => a + r.dr, 0)), cr: r2(out.reduce((a, r) => a + r.cr, 0)) };
}

export function balances() {
  const m = {};
  for (const p of db.all('parties')) m[p.id] = p.openingType === 'cr' ? -num(p.opening) : num(p.opening);
  const add = (id, v) => { if (id && id in m) m[id] = r2(m[id] + v); };
  for (const s of db.all('sales')) add(s.partyId, num(s.total) - num(s.received));
  for (const b of db.all('purchases')) add(b.partyId, -num(b.total) + num(b.paid));
  for (const pm of db.all('payments')) add(pm.partyId, pm.kind === 'in' ? -num(pm.amount) : num(pm.amount));
  return m; // +ve = to receive, -ve = to pay
}

// ---------- GSTR-1 ----------
export function gstr1(range) {
  const st = db.settings();
  const home = db.homeState();
  const sales = db.all('sales').filter((s) => inRange(s.date, range)).sort((a, b) => (a.date + a.no).localeCompare(b.date + b.no));
  const b2b = [], b2cl = [], b2csMap = {}, hsnB2B = {}, hsnB2C = {};
  let nil = 0;
  for (const s of sales) {
    const party = s.partyId ? db.get('parties', s.partyId) : null;
    const gstin = (s.gstin || party?.gstin || '').toUpperCase();
    const isReg = validGSTIN(gstin) && (s.partyType || party?.type) === 'reg';
    const pos = s.pos || home;
    const inter = pos !== home;
    const byRate = {};
    for (const l of s.lines || []) {
      const k = num(l.gst);
      const b = byRate[k] || (byRate[k] = { rate: k, taxable: 0, igst: 0, cgst: 0, sgst: 0 });
      b.taxable = r2(b.taxable + num(l.taxable)); b.igst = r2(b.igst + num(l.igst)); b.cgst = r2(b.cgst + num(l.cgst)); b.sgst = r2(b.sgst + num(l.sgst));
      if (k === 0) nil = r2(nil + num(l.taxable));
      const H = isReg ? hsnB2B : hsnB2C;
      const hk = (l.hsn || 'NA') + '|' + k + '|' + (l.unit || 'NOS');
      const h = H[hk] || (H[hk] = { hsn: l.hsn || '', desc: l.name || '', unit: l.unit || 'NOS', rate: k, qty: 0, value: 0, taxable: 0, igst: 0, cgst: 0, sgst: 0 });
      h.qty = r2(h.qty + num(l.qty)); h.taxable = r2(h.taxable + num(l.taxable)); h.igst = r2(h.igst + num(l.igst)); h.cgst = r2(h.cgst + num(l.cgst)); h.sgst = r2(h.sgst + num(l.sgst));
      h.value = r2(h.value + num(l.amount));
    }
    for (const b of Object.values(byRate)) {
      const base = { no: s.no, date: s.date, value: s.total, pos, ...b };
      if (isReg) b2b.push({ gstin, name: s.partyName || party?.name || '', qrmp: !!party?.qrmp, rc: 'N', ...base });
      else if (inter && num(s.total) > B2CL_LIMIT) b2cl.push({ name: s.partyName || '', ...base });
      else if (b.rate > 0) {
        const k = pos + '|' + b.rate;
        const c = b2csMap[k] || (b2csMap[k] = { pos, rate: b.rate, taxable: 0, igst: 0, cgst: 0, sgst: 0 });
        c.taxable = r2(c.taxable + b.taxable); c.igst = r2(c.igst + b.igst); c.cgst = r2(c.cgst + b.cgst); c.sgst = r2(c.sgst + b.sgst);
      }
    }
  }
  const nos = sales.map((s) => s.no).filter(Boolean);
  const docs = nos.length ? [{ nature: 'Invoices for outward supply', from: nos[0], to: nos[nos.length - 1], total: nos.length, cancelled: 0 }] : [];
  const sum = (arr, k) => r2(arr.reduce((a, x) => a + num(x[k]), 0));
  const b2cs = Object.values(b2csMap);
  return {
    range, home, b2b, b2cl, b2cs, nil,
    hsnB2B: Object.values(hsnB2B), hsnB2C: Object.values(hsnB2C), docs,
    totals: {
      b2b: { taxable: sum(b2b, 'taxable'), igst: sum(b2b, 'igst'), cgst: sum(b2b, 'cgst'), sgst: sum(b2b, 'sgst'), invoices: new Set(b2b.map((x) => x.no)).size },
      b2cl: { taxable: sum(b2cl, 'taxable'), igst: sum(b2cl, 'igst') },
      b2cs: { taxable: sum(b2cs, 'taxable'), igst: sum(b2cs, 'igst'), cgst: sum(b2cs, 'cgst'), sgst: sum(b2cs, 'sgst') },
    },
  };
}

// ---------- GSTR-3B ----------
export function gstr3b(range) {
  const st = db.settings();
  const home = db.homeState();
  const o = { taxable: 0, igst: 0, cgst: 0, sgst: 0 };
  let nil = 0;
  const interUnreg = {};
  for (const s of db.all('sales').filter((s) => inRange(s.date, range))) {
    const party = s.partyId ? db.get('parties', s.partyId) : null;
    const isReg = validGSTIN(s.gstin || party?.gstin) && (s.partyType || party?.type) === 'reg';
    const pos = s.pos || home;
    for (const l of s.lines || []) {
      if (num(l.gst) === 0) { nil = r2(nil + num(l.taxable)); continue; }
      o.taxable = r2(o.taxable + num(l.taxable)); o.igst = r2(o.igst + num(l.igst)); o.cgst = r2(o.cgst + num(l.cgst)); o.sgst = r2(o.sgst + num(l.sgst));
      if (!isReg && pos !== home) {
        const u = interUnreg[pos] || (interUnreg[pos] = { pos, taxable: 0, igst: 0 });
        u.taxable = r2(u.taxable + num(l.taxable)); u.igst = r2(u.igst + num(l.igst));
      }
    }
  }
  const itc = { igst: 0, cgst: 0, sgst: 0 };
  let inwardTaxable = 0, ineligible = 0;
  for (const b of db.all('purchases').filter((b) => inRange(b.date, range))) {
    inwardTaxable = r2(inwardTaxable + num(b.taxable));
    if (!validGSTIN(b.gstin) || b.itc === false) { ineligible = r2(ineligible + num(b.tax)); continue; }
    itc.igst = r2(itc.igst + num(b.igst)); itc.cgst = r2(itc.cgst + num(b.cgst)); itc.sgst = r2(itc.sgst + num(b.sgst));
  }
  return { range, outward: o, nil, interUnreg: Object.values(interUnreg), itc, inwardTaxable, ineligible, set: setoff(o, itc) };
}

// ITC set-off order (IGST credit first: IGST -> CGST -> SGST; CGST credit: CGST -> IGST; SGST credit: SGST -> IGST)
export function setoff(out, itc) {
  const liab = { igst: num(out.igst), cgst: num(out.cgst), sgst: num(out.sgst) };
  const cr = { igst: num(itc.igst), cgst: num(itc.cgst), sgst: num(itc.sgst) };
  const used = (from, to) => { const u = Math.min(cr[from], liab[to]); cr[from] = r2(cr[from] - u); liab[to] = r2(liab[to] - u); };
  used('igst', 'igst'); used('igst', 'cgst'); used('igst', 'sgst');
  used('cgst', 'cgst'); used('cgst', 'igst');
  used('sgst', 'sgst'); used('sgst', 'igst');
  return { cash: liab, carry: cr, totalCash: r2(liab.igst + liab.cgst + liab.sgst) };
}

// ---------- CSV ----------
function csvRow(a) { return a.map((v) => { const s = v == null ? '' : String(v); return /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s; }).join(','); }
const dmy = (d) => (d ? d.split('-').reverse().join('-') : '');

export function gstr1CSV(g, stateName) {
  const L = [];
  L.push(csvRow(['GSTR-1', `${dmy(g.range.from)} to ${dmy(g.range.to)}`]));
  L.push('', csvRow(['B2B']), csvRow(['GSTIN of Recipient', 'Receiver Name', 'Invoice Number', 'Invoice date', 'Invoice Value', 'Place Of Supply', 'Reverse Charge', 'Invoice Type', 'Rate', 'Taxable Value', 'Integrated Tax', 'Central Tax', 'State/UT Tax', 'Recipient QRMP']));
  for (const r of g.b2b) L.push(csvRow([r.gstin, r.name, r.no, dmy(r.date), r.value, `${r.pos}-${stateName(r.pos)}`, 'N', 'Regular B2B', r.rate, r.taxable, r.igst, r.cgst, r.sgst, r.qrmp ? 'Y' : 'N']));
  L.push('', csvRow(['B2CL']), csvRow(['Invoice Number', 'Invoice date', 'Invoice Value', 'Place Of Supply', 'Rate', 'Taxable Value', 'Integrated Tax']));
  for (const r of g.b2cl) L.push(csvRow([r.no, dmy(r.date), r.value, `${r.pos}-${stateName(r.pos)}`, r.rate, r.taxable, r.igst]));
  L.push('', csvRow(['B2CS']), csvRow(['Type', 'Place Of Supply', 'Rate', 'Taxable Value', 'Integrated Tax', 'Central Tax', 'State/UT Tax']));
  for (const r of g.b2cs) L.push(csvRow(['OE', `${r.pos}-${stateName(r.pos)}`, r.rate, r.taxable, r.igst, r.cgst, r.sgst]));
  L.push('', csvRow(['Nil rated / Exempt taxable value', g.nil]));
  for (const [title, arr] of [['HSN Summary - B2B', g.hsnB2B], ['HSN Summary - B2C', g.hsnB2C]]) {
    L.push('', csvRow([title]), csvRow(['HSN', 'Description', 'UQC', 'Total Quantity', 'Total Value', 'Rate', 'Taxable Value', 'Integrated Tax', 'Central Tax', 'State/UT Tax']));
    for (const h of arr) L.push(csvRow([h.hsn, h.desc, h.unit, h.qty, h.value, h.rate, h.taxable, h.igst, h.cgst, h.sgst]));
  }
  L.push('', csvRow(['Documents Issued']), csvRow(['Nature of Document', 'Sr. No. From', 'Sr. No. To', 'Total Number', 'Cancelled']));
  for (const d of g.docs) L.push(csvRow([d.nature, d.from, d.to, d.total, d.cancelled]));
  return '\ufeff' + L.join('\n');
}

export function registerCSV(kind, range) {
  const L = [];
  if (kind === 'sales') {
    L.push(csvRow(['Date', 'Invoice No', 'Party', 'GSTIN', 'POS', 'Taxable', 'CGST', 'SGST', 'IGST', 'Round Off', 'Total', 'Received']));
    for (const s of db.all('sales').filter((s) => inRange(s.date, range)).sort((a, b) => a.date.localeCompare(b.date)))
      L.push(csvRow([dmy(s.date), s.no, s.partyName, s.gstin, s.pos, s.taxable, s.cgst, s.sgst, s.igst, s.roundOff, s.total, s.received || 0]));
  } else {
    L.push(csvRow(['Date', 'Bill No', 'Supplier', 'GSTIN', 'Taxable', 'CGST', 'SGST', 'IGST', 'Total', 'Paid', 'ITC']));
    for (const b of db.all('purchases').filter((b) => inRange(b.date, range)).sort((a, b) => a.date.localeCompare(b.date)))
      L.push(csvRow([dmy(b.date), b.billNo, b.partyName, b.gstin, b.taxable, b.cgst, b.sgst, b.igst, b.total, b.paid || 0, validGSTIN(b.gstin) && b.itc !== false ? 'Yes' : 'No']));
  }
  return '\ufeff' + L.join('\n');
}
