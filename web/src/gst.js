// GST helpers: GSTIN / Aadhaar validation, states, tax math, amount in words

export const STATES = {
  '01': 'Jammu & Kashmir', '02': 'Himachal Pradesh', '03': 'Punjab', '04': 'Chandigarh',
  '05': 'Uttarakhand', '06': 'Haryana', '07': 'Delhi', '08': 'Rajasthan', '09': 'Uttar Pradesh',
  '10': 'Bihar', '11': 'Sikkim', '12': 'Arunachal Pradesh', '13': 'Nagaland', '14': 'Manipur',
  '15': 'Mizoram', '16': 'Tripura', '17': 'Meghalaya', '18': 'Assam', '19': 'West Bengal',
  '20': 'Jharkhand', '21': 'Odisha', '22': 'Chhattisgarh', '23': 'Madhya Pradesh', '24': 'Gujarat',
  '26': 'Dadra & Nagar Haveli and Daman & Diu', '27': 'Maharashtra', '29': 'Karnataka', '30': 'Goa',
  '31': 'Lakshadweep', '32': 'Kerala', '33': 'Tamil Nadu', '34': 'Puducherry',
  '35': 'Andaman & Nicobar Islands', '36': 'Telangana', '37': 'Andhra Pradesh', '38': 'Ladakh',
  '97': 'Other Territory',
};

export const GST_RATES = [0, 0.25, 3, 5, 12, 18, 28, 40];

const CH = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ';
export const GSTIN_RE = /^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$/;

export function gstinCheckChar(first14) {
  let sum = 0;
  for (let i = 0; i < 14; i++) {
    const v = CH.indexOf(first14[i]);
    if (v < 0) return null;
    const p = v * (i % 2 === 0 ? 1 : 2);
    sum += Math.floor(p / 36) + (p % 36);
  }
  return CH[(36 - (sum % 36)) % 36];
}

export function validGSTIN(g) {
  g = (g || '').toUpperCase().trim();
  if (!GSTIN_RE.test(g)) return false;
  if (!STATES[g.slice(0, 2)]) return false;
  return gstinCheckChar(g.slice(0, 14)) === g[14];
}

export const panFromGSTIN = (g) => (g && g.length >= 12 ? g.slice(2, 12) : '');
export const stateFromGSTIN = (g) => (g && STATES[g.slice(0, 2)] ? g.slice(0, 2) : '');

// Verhoeff checksum for Aadhaar
const vD = [[0,1,2,3,4,5,6,7,8,9],[1,2,3,4,0,6,7,8,9,5],[2,3,4,0,1,7,8,9,5,6],[3,4,0,1,2,8,9,5,6,7],[4,0,1,2,3,9,5,6,7,8],[5,9,8,7,6,0,4,3,2,1],[6,5,9,8,7,1,0,4,3,2],[7,6,5,9,8,2,1,0,4,3],[8,7,6,5,9,3,2,1,0,4],[9,8,7,6,5,4,3,2,1,0]];
const vP = [[0,1,2,3,4,5,6,7,8,9],[1,5,7,6,2,8,3,0,9,4],[5,8,0,3,7,9,6,1,4,2],[8,9,1,6,0,4,3,5,2,7],[9,4,5,3,1,2,6,8,7,0],[4,2,8,6,5,7,3,9,0,1],[2,7,9,3,8,0,6,4,1,5],[7,0,4,6,9,1,3,2,5,8]];
export function validAadhaar(a) {
  a = (a || '').replace(/\s/g, '');
  if (!/^[2-9][0-9]{11}$/.test(a)) return false;
  let c = 0;
  const d = a.split('').reverse().map(Number);
  for (let i = 0; i < d.length; i++) c = vD[c][vP[i % 8][d[i]]];
  return c === 0;
}

export const r2 = (n) => Math.round((Number(n) || 0) * 100 + Number.EPSILON) / 100;
export const num = (v) => { const n = parseFloat(String(v ?? '').replace(/,/g, '')); return isFinite(n) ? n : 0; };

// Compute invoice totals. lines: [{qty, rate, disc, gst}] ; interState: boolean
export function calcLines(lines, interState) {
  let taxable = 0, cgst = 0, sgst = 0, igst = 0;
  const out = lines.map((l) => {
    const gross = num(l.qty) * num(l.rate);
    const t = r2(gross - num(l.disc));
    const rate = num(l.gst);
    let c = 0, s = 0, i = 0;
    if (interState) i = r2((t * rate) / 100);
    else { c = r2((t * rate) / 200); s = c; }
    taxable += t; cgst += c; sgst += s; igst += i;
    return { ...l, taxable: t, cgst: c, sgst: s, igst: i, amount: r2(t + c + s + i) };
  });
  taxable = r2(taxable); cgst = r2(cgst); sgst = r2(sgst); igst = r2(igst);
  const exact = r2(taxable + cgst + sgst + igst);
  const total = Math.round(exact);
  return { lines: out, taxable, cgst, sgst, igst, tax: r2(cgst + sgst + igst), roundOff: r2(total - exact), total };
}

// Purchase rows are rate-wise summaries: [{gst, taxable}] (tax may be overridden)
export function calcRows(rows, interState) {
  let taxable = 0, cgst = 0, sgst = 0, igst = 0;
  const out = rows.map((r) => {
    const t = r2(num(r.taxable)); const rate = num(r.gst);
    let c, s, i;
    if (interState) { i = r.igst !== undefined && r.igst !== '' ? r2(num(r.igst)) : r2((t * rate) / 100); c = 0; s = 0; }
    else {
      c = r.cgst !== undefined && r.cgst !== '' ? r2(num(r.cgst)) : r2((t * rate) / 200);
      s = r.sgst !== undefined && r.sgst !== '' ? r2(num(r.sgst)) : c; i = 0;
    }
    taxable += t; cgst += c; sgst += s; igst += i;
    return { gst: rate, taxable: t, cgst: c, sgst: s, igst: i };
  });
  taxable = r2(taxable); cgst = r2(cgst); sgst = r2(sgst); igst = r2(igst);
  return { rows: out, taxable, cgst, sgst, igst, tax: r2(cgst + sgst + igst), exact: r2(taxable + cgst + sgst + igst) };
}

const ONES = ['', 'One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven', 'Eight', 'Nine', 'Ten', 'Eleven', 'Twelve', 'Thirteen', 'Fourteen', 'Fifteen', 'Sixteen', 'Seventeen', 'Eighteen', 'Nineteen'];
const TENS = ['', '', 'Twenty', 'Thirty', 'Forty', 'Fifty', 'Sixty', 'Seventy', 'Eighty', 'Ninety'];
function two(n) { return n < 20 ? ONES[n] : TENS[Math.floor(n / 10)] + (n % 10 ? ' ' + ONES[n % 10] : ''); }
function three(n) { const h = Math.floor(n / 100), r = n % 100; return (h ? ONES[h] + ' Hundred' + (r ? ' ' : '') : '') + (r ? two(r) : ''); }
export function inWords(amount) {
  amount = Math.abs(r2(amount));
  let rupees = Math.floor(amount); const paise = Math.round((amount - rupees) * 100);
  if (rupees === 0 && paise === 0) return 'Rupees Zero Only';
  const parts = [];
  const crore = Math.floor(rupees / 1e7); rupees %= 1e7;
  const lakh = Math.floor(rupees / 1e5); rupees %= 1e5;
  const thousand = Math.floor(rupees / 1000); rupees %= 1000;
  if (crore) parts.push((crore > 999 ? inWords(crore).replace(/^Rupees | Only$/g, '') : three(crore) || two(crore)) + ' Crore');
  if (lakh) parts.push(two(lakh) + ' Lakh');
  if (thousand) parts.push(two(thousand) + ' Thousand');
  if (rupees) parts.push(three(rupees));
  let s = 'Rupees ' + (parts.join(' ') || 'Zero');
  if (paise) s += ' and ' + two(paise) + ' Paise';
  return s + ' Only';
}

export function fmt(n) {
  const v = r2(n);
  return v.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}
export function fmt0(n) { return Math.round(num(n)).toLocaleString('en-IN'); }

export function snapRate(rate) {
  let best = GST_RATES[0];
  for (const r of GST_RATES) if (Math.abs(r - rate) < Math.abs(best - rate)) best = r;
  return best;
}
