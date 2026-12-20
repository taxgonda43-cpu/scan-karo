import { jsPDF } from 'jspdf';
import autoTable from 'jspdf-autotable';
import { fmt, inWords, STATES, num } from './gst.js';
import * as db from './db.js';

const dmy = (d) => (d ? d.split('-').reverse().join('-') : '');
const st = (c) => (c ? `${c}-${STATES[c] || ''}` : '');
const TEAL = [15, 118, 110];

function header(doc, title) {
  const s = db.settings();
  const W = doc.internal.pageSize.getWidth();
  doc.setFont('helvetica', 'bold'); doc.setFontSize(15); doc.setTextColor(...TEAL);
  doc.text(s.bizName || 'My Business', 14, 16);
  doc.setFont('helvetica', 'normal'); doc.setFontSize(9); doc.setTextColor(60);
  let y = 21;
  const addr = doc.splitTextToSize(s.address || '', 120);
  doc.text(addr, 14, y); y += addr.length * 4;
  const meta = [s.gstin ? 'GSTIN: ' + s.gstin : '', s.phone ? 'Ph: ' + s.phone : '', s.email || ''].filter(Boolean).join('   ');
  if (meta) { doc.text(meta, 14, y); y += 4; }
  doc.setFont('helvetica', 'bold'); doc.setFontSize(12); doc.setTextColor(0);
  doc.text(title, W - 14, 16, { align: 'right' });
  doc.setDrawColor(...TEAL); doc.setLineWidth(0.6); doc.line(14, y + 1, W - 14, y + 1);
  return y + 6;
}

export function invoicePDF(sale) {
  const s = db.settings();
  const doc = new jsPDF({ unit: 'mm', format: 'a4' });
  const W = doc.internal.pageSize.getWidth();
  const title = s.gstin ? 'TAX INVOICE' : 'BILL OF SUPPLY';
  let y = header(doc, title);
  doc.setFontSize(9); doc.setFont('helvetica', 'bold'); doc.text('Bill To', 14, y);
  doc.text('Invoice No: ' + (sale.no || ''), W - 14, y, { align: 'right' });
  doc.setFont('helvetica', 'normal');
  const party = sale.partyId ? db.get('parties', sale.partyId) : null;
  const billTo = [sale.partyName || 'Cash Sale', party?.address || '', sale.gstin ? 'GSTIN: ' + sale.gstin : '',
    party?.type === 'aadhaar' && party?.aadhaar ? 'Aadhaar: XXXX XXXX ' + party.aadhaar.replace(/\s/g, '').slice(-4) : '',
    party?.phone ? 'Ph: ' + party.phone : ''].filter(Boolean);
  const bt = billTo.flatMap((l) => doc.splitTextToSize(l, 110));
  doc.text(bt, 14, y + 5);
  doc.text('Date: ' + dmy(sale.date), W - 14, y + 5, { align: 'right' });
  doc.text('Place of Supply: ' + st(sale.pos), W - 14, y + 10, { align: 'right' });
  y += 6 + bt.length * 4 + 3;

  const inter = num(sale.igst) > 0 || (sale.pos && sale.pos !== db.homeState());
  const head = ['#', 'Item', 'HSN', 'Qty', 'Rate', 'Taxable', 'GST%', inter ? 'IGST' : 'CGST+SGST', 'Amount'];
  const body = (sale.lines || []).map((l, i) => [i + 1, l.name, l.hsn || '', `${l.qty} ${l.unit || ''}`, fmt(l.rate), fmt(l.taxable), l.gst + '%', fmt(inter ? l.igst : num(l.cgst) + num(l.sgst)), fmt(l.amount)]);
  autoTable(doc, {
    startY: y, head: [head], body, theme: 'grid',
    styles: { fontSize: 8.5, cellPadding: 1.6 }, headStyles: { fillColor: TEAL },
    columnStyles: { 0: { cellWidth: 7 }, 3: { halign: 'right' }, 4: { halign: 'right' }, 5: { halign: 'right' }, 6: { halign: 'center' }, 7: { halign: 'right' }, 8: { halign: 'right' } },
  });
  y = doc.lastAutoTable.finalY + 4;

  const tot = [['Taxable Amount', fmt(sale.taxable)]];
  if (inter) tot.push(['IGST', fmt(sale.igst)]);
  else { tot.push(['CGST', fmt(sale.cgst)]); tot.push(['SGST', fmt(sale.sgst)]); }
  if (num(sale.roundOff)) tot.push(['Round Off', fmt(sale.roundOff)]);
  tot.push(['TOTAL (Rs.)', fmt(sale.total)]);
  if (num(sale.received)) { tot.push(['Received', fmt(sale.received)]); tot.push(['Balance', fmt(num(sale.total) - num(sale.received))]); }
  autoTable(doc, {
    startY: y, body: tot, theme: 'plain', margin: { left: W - 84 }, tableWidth: 70,
    styles: { fontSize: 9, cellPadding: 1.2 }, columnStyles: { 1: { halign: 'right' } },
    didParseCell: (d) => { if (d.row.raw[0].startsWith('TOTAL')) { d.cell.styles.fontStyle = 'bold'; d.cell.styles.fontSize = 10.5; } },
  });
  let y2 = doc.lastAutoTable.finalY + 4;
  doc.setFontSize(8.5); doc.setFont('helvetica', 'bold');
  doc.text(doc.splitTextToSize('Amount in words: ' + inWords(sale.total), W - 28), 14, y2);
  y2 += 9;
  doc.setFont('helvetica', 'normal');
  const foot = [];
  if (s.bank) foot.push('Bank: ' + s.bank);
  if (s.upi) foot.push('UPI: ' + s.upi);
  if (sale.notes) foot.push('Note: ' + sale.notes);
  if (s.terms) foot.push(s.terms);
  const ft = foot.flatMap((l) => doc.splitTextToSize(l, 115));
  doc.text(ft, 14, y2);
  const sy = Math.max(y2 + ft.length * 4 + 6, y2 + 14);
  doc.setFont('helvetica', 'bold');
  doc.text('For ' + (s.bizName || ''), W - 14, sy, { align: 'right' });
  doc.setFont('helvetica', 'normal');
  doc.text('Authorised Signatory', W - 14, sy + 14, { align: 'right' });
  return doc;
}

export function ledgerPDF(L, from, to) {
  const doc = new jsPDF({ unit: 'mm', format: 'a4' });
  let y = header(doc, 'PARTY LEDGER');
  const p = L.party || {};
  doc.setFontSize(10); doc.setFont('helvetica', 'bold'); doc.text(p.name || '', 14, y);
  doc.setFont('helvetica', 'normal'); doc.setFontSize(8.5);
  const sub = [p.gstin ? 'GSTIN: ' + p.gstin : '', p.phone ? 'Ph: ' + p.phone : '', `Period: ${from ? dmy(from) : 'Start'} to ${to ? dmy(to) : 'Today'}`].filter(Boolean).join('   ');
  doc.text(sub, 14, y + 5);
  const bal = (v) => (v >= 0 ? fmt(v) + ' Dr' : fmt(-v) + ' Cr');
  const body = [['', 'Opening Balance', '', '', '', bal(L.opening)], ...L.rows.map((r) => [dmy(r.date), r.type, r.ref || '', r.dr ? fmt(r.dr) : '', r.cr ? fmt(r.cr) : '', bal(r.bal)])];
  body.push(['', 'Total', '', fmt(L.dr), fmt(L.cr), bal(L.closing)]);
  autoTable(doc, {
    startY: y + 9, head: [['Date', 'Particulars', 'Ref', 'Debit', 'Credit', 'Balance']], body, theme: 'grid',
    styles: { fontSize: 8.5, cellPadding: 1.5 }, headStyles: { fillColor: TEAL },
    columnStyles: { 3: { halign: 'right' }, 4: { halign: 'right' }, 5: { halign: 'right' } },
    didParseCell: (d) => { if (d.section === 'body' && (d.row.index === 0 || d.row.index === body.length - 1)) d.cell.styles.fontStyle = 'bold'; },
  });
  const yy = doc.lastAutoTable.finalY + 6;
  doc.setFont('helvetica', 'bold'); doc.setFontSize(10);
  doc.text(L.closing >= 0 ? `Balance receivable: Rs. ${fmt(L.closing)}` : `Balance payable: Rs. ${fmt(-L.closing)}`, 14, yy);
  return doc;
}

export function tablePDF(title, sections) {
  // sections: [{ title, head:[], body:[[]] }]
  const doc = new jsPDF({ unit: 'mm', format: 'a4', orientation: 'landscape' });
  let y = header(doc, title);
  for (const sec of sections) {
    if (y > 180) { doc.addPage(); y = 14; }
    doc.setFont('helvetica', 'bold'); doc.setFontSize(10); doc.setTextColor(0); doc.text(sec.title, 14, y);
    autoTable(doc, {
      startY: y + 2, head: [sec.head], body: sec.body.length ? sec.body : [[{ content: 'No entries', colSpan: sec.head.length }]],
      theme: 'grid', styles: { fontSize: 8, cellPadding: 1.3 }, headStyles: { fillColor: TEAL },
    });
    y = doc.lastAutoTable.finalY + 8;
  }
  return doc;
}

export function pdfBase64(doc) { return doc.output('datauristring').split(',')[1]; }
