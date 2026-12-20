// Small UI helpers shared by views
export const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
export const $ = (sel, root = document) => root.querySelector(sel);
export const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];
export const today = () => { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); };
export const dmy = (d) => (d ? d.split('-').reverse().join('-') : '');
export const ym = (d = today()) => d.slice(0, 7);
export const go = (h) => { location.hash = h; };

export function toast(msg, ms = 2200) {
  let t = $('#toast');
  if (!t) { t = document.createElement('div'); t.id = 'toast'; document.body.appendChild(t); }
  t.textContent = msg; t.classList.add('show');
  clearTimeout(t._h); t._h = setTimeout(() => t.classList.remove('show'), ms);
}

export function confirmBox(msg, okText = 'Haan') {
  return new Promise((res) => {
    const d = document.createElement('div');
    d.className = 'modal';
    d.innerHTML = `<div class="sheet"><p>${esc(msg)}</p><div class="row end"><button class="btn ghost" data-v="0">Nahi</button><button class="btn danger" data-v="1">${esc(okText)}</button></div></div>`;
    d.onclick = (e) => { const v = e.target.dataset.v; if (v !== undefined || e.target === d) { d.remove(); res(v === '1'); } };
    document.body.appendChild(d);
  });
}

export function busy(on, msg = 'Ruko…') {
  let b = $('#busy');
  if (on) {
    if (!b) { b = document.createElement('div'); b.id = 'busy'; b.className = 'modal'; document.body.appendChild(b); }
    b.innerHTML = `<div class="sheet center"><div class="spin"></div><p>${esc(msg)}</p></div>`;
  } else if (b) b.remove();
}

// Searchable picker sheet. options: [{value,label,sub}]
export function pick(title, options, { addLabel } = {}) {
  return new Promise((res) => {
    const d = document.createElement('div');
    d.className = 'modal';
    d.innerHTML = `<div class="sheet tall"><div class="row"><b class="grow">${esc(title)}</b><button class="btn ghost sm" data-x>✕</button></div>
      <input class="inp" placeholder="Search…" autofocus>
      ${addLabel ? `<button class="btn outline full" data-add>${esc(addLabel)}</button>` : ''}
      <div class="list pick"></div></div>`;
    const list = $('.list', d); const inp = $('input', d);
    const draw = () => {
      const q = inp.value.toLowerCase();
      list.innerHTML = options.filter((o) => (o.label + ' ' + (o.sub || '')).toLowerCase().includes(q)).slice(0, 200)
        .map((o) => `<div class="li" data-v="${esc(o.value)}"><div class="grow"><div>${esc(o.label)}</div>${o.sub ? `<small>${esc(o.sub)}</small>` : ''}</div></div>`).join('') || '<p class="muted center">Kuch nahi mila</p>';
    };
    inp.oninput = draw; draw();
    d.onclick = (e) => {
      const li = e.target.closest('.li');
      if (li) { d.remove(); res(li.dataset.v); }
      else if (e.target.closest('[data-add]')) { d.remove(); res('__add__'); }
      else if (e.target === d || e.target.closest('[data-x]')) { d.remove(); res(null); }
    };
    document.body.appendChild(d);
  });
}

// ---- Native bridge (Android) with browser fallbacks ----
const A = () => window.Android;
export const isApp = () => !!window.Android;

export function scanBill(gallery = false) {
  return new Promise((res) => {
    if (A()) {
      window.__onScan = (json) => { window.__onScan = null; try { res(JSON.parse(json)); } catch { res({ ok: false, error: 'parse' }); } };
      gallery ? A().pickImage() : A().scanBill();
      return;
    }
    const inp = document.createElement('input');
    inp.type = 'file'; inp.accept = 'image/*';
    if (!gallery) inp.capture = 'environment';
    inp.onchange = async () => {
      const f = inp.files[0]; if (!f) return res({ ok: false, error: 'cancelled' });
      const url = await new Promise((r) => { const fr = new FileReader(); fr.onload = () => r(fr.result); fr.readAsDataURL(f); });
      res({ ok: true, data: { file: '', dataUrl: url, text: '', lines: [] } });
    };
    inp.click();
  });
}

export function shareFile(base64, name, mime) {
  if (A()) { A().shareFile(base64, name, mime); return; }
  const a = document.createElement('a');
  a.href = `data:${mime};base64,${base64}`; a.download = name; a.click();
}
export function shareText(text) {
  if (A()) A().shareText(text);
  else if (navigator.share) navigator.share({ text }).catch(() => {});
  else { navigator.clipboard?.writeText(text); toast('Copy ho gaya'); }
}
export const textB64 = (s) => btoa(unescape(encodeURIComponent(s)));

// make a compressed JPEG data URL (for cloud sync & display)
export function compressImage(src, maxSide = 1100, q = 0.6) {
  return new Promise((res) => {
    const img = new Image();
    img.onload = () => {
      const s = Math.min(1, maxSide / Math.max(img.width, img.height));
      const c = document.createElement('canvas');
      c.width = Math.round(img.width * s); c.height = Math.round(img.height * s);
      c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
      res(c.toDataURL('image/jpeg', q));
    };
    img.onerror = () => res('');
    img.src = src;
  });
}
