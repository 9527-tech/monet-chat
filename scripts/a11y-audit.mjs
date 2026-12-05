// D9: accessible-name audit for the main views of the Web app.
// Visits each screen, collects every visible interactive element and reports the ones
// that have no accessible name (aria-label / aria-labelledby / text / title / label / alt).
// Usage: BASE_URL=http://127.0.0.1:4177 node scripts/a11y-audit.mjs
import { chromium } from 'playwright-core';

const BASE = process.env.BASE_URL || 'http://127.0.0.1:4175';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const browser = await chromium.launch({ executablePath: EDGE, headless: true });
const ctx = await browser.newContext({ viewport: { width: 1280, height: 860 } });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));

function nameOf(el) {
  const aria = el.getAttribute('aria-label')?.trim();
  if (aria) return aria;
  const labelled = el.getAttribute('aria-labelledby');
  if (labelled) {
    const t = labelled.split(/\s+/).map((id) => document.getElementById(id)?.textContent?.trim()).filter(Boolean).join(' ');
    if (t) return t;
  }
  const title = el.getAttribute('title')?.trim();
  if (title) return title;
  if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT') {
    const id = el.getAttribute('id');
    const lbl = (id && document.querySelector(`label[for="${id}"]`)) || el.closest('label');
    const lt = lbl?.textContent?.trim();
    if (lt) return lt;
    if (el.tagName === 'INPUT' && ['submit', 'button'].includes(el.type)) return el.value;
    const ph = el.getAttribute('placeholder')?.trim();
    if (ph) return `(placeholder) ${ph}`;
    return '';
  }
  if (el.tagName === 'IMG') return el.getAttribute('alt')?.trim() || '';
  const txt = el.textContent?.replace(/\s+/g, ' ').trim();
  if (txt) return txt;
  const svgTitle = el.querySelector('svg title')?.textContent?.trim();
  return svgTitle || '';
}

async function audit(label) {
  const missing = await page.evaluate(() => {
    const vis = (el) => { const r = el.getBoundingClientRect(); const s = getComputedStyle(el); return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none'; };
    const nameOf = (el) => {
      const aria = el.getAttribute('aria-label')?.trim(); if (aria) return aria;
      const labelled = el.getAttribute('aria-labelledby');
      if (labelled) { const t = labelled.split(/\s+/).map((id) => document.getElementById(id)?.textContent?.trim()).filter(Boolean).join(' '); if (t) return t; }
      const title = el.getAttribute('title')?.trim(); if (title) return title;
      if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT') {
        const id = el.getAttribute('id');
        const lbl = (id && document.querySelector(`label[for="${id}"]`)) || el.closest('label');
        const lt = lbl?.textContent?.trim(); if (lt) return lt;
        if (el.tagName === 'INPUT' && ['submit', 'button'].includes(el.type)) return el.value;
        const ph = el.getAttribute('placeholder')?.trim(); if (ph) return '(placeholder) ' + ph; return '';
      }
      if (el.tagName === 'IMG') return el.getAttribute('alt')?.trim() || '';
      return el.textContent?.replace(/\s+/g, ' ').trim() || el.querySelector('svg title')?.textContent?.trim() || '';
    };
    const sel = 'button, a[href], input, select, textarea, [role="button"], [role="tab"], [role="link"], [tabindex]:not([tabindex="-1"])';
    const out = [];
    for (const el of document.querySelectorAll(sel)) {
      if (!vis(el) || el.disabled) continue;
      if (el.tagName === 'INPUT' && el.type === 'hidden') continue;
      const n = nameOf(el);
      if (!n) out.push(`${el.tagName.toLowerCase()}${el.id ? '#' + el.id : ''}${el.className && typeof el.className === 'string' ? '.' + el.className.split(' ').join('.') : ''}`);
      else if (n.startsWith('(placeholder)')) out.push(`PLACEHOLDER-ONLY ${el.tagName.toLowerCase()}${el.id ? '#' + el.id : ''}: ${n}`);
    }
    return out;
  });
  console.log(`[${label}] ${missing.length ? 'MISSING ' + missing.length : 'OK'}`);
  for (const m of missing.slice(0, 12)) console.log('   -', m);
  return missing.length;
}

const report = {};
await page.goto(BASE, { waitUntil: 'domcontentloaded' });
await page.waitForSelector('#onboarding:not(.hidden)', { timeout: 15000 });
report.onboarding = await audit('onboarding');
await page.fill('#ob-name', '无障碍测试');
await page.click('#ob-create');
await page.waitForSelector('#shell:not(.hidden)', { timeout: 20000 });
await page.waitForTimeout(800);
report.shell = await audit('shell (empty)');
// settings
await page.click('#btn-settings');
await page.waitForTimeout(500);
report.settings = await audit('settings');
for (const tab of await page.locator('.settings-tab').all()) { await tab.click(); await page.waitForTimeout(200); }
report.settingsLastTab = await audit('settings (last tab)');
await page.keyboard.press('Escape');
await page.waitForTimeout(300);
// new chat (dialog)
await page.click('#btn-new');
await page.waitForTimeout(300);
await page.click('.menu-item:has-text("新对话")');
await page.waitForSelector('#invite-code', { timeout: 10000 });
report.newChatDialog = await audit('new-chat dialog');
await page.getByRole('button', { name: '完成' }).click();
await page.waitForTimeout(500);
// chat view with messages: seed a few
const chatId = await page.evaluate(async () => {
  const db = await new Promise((res) => { const r = indexedDB.open('monet-chat'); r.onsuccess = () => res(r.result); });
  const all = await new Promise((res) => { const r = db.transaction('chats').objectStore('chats').getAll(); r.onsuccess = () => res(r.result); });
  return all[0]?.id;
});
if (chatId) {
  await page.evaluate(async (id) => {
    const db = await new Promise((res) => { const r = indexedDB.open('monet-chat'); r.onsuccess = () => res(r.result); });
    const t = db.transaction('messages', 'readwrite');
    const now = Date.now();
    t.objectStore('messages').put({ id: 'a11y-1', chatId: id, ts: now - 2000, from: 'peer', fromName: '对方', type: 'text', text: '你好', status: 'sent' });
    t.objectStore('messages').put({ id: 'a11y-2', chatId: id, ts: now - 1000, from: 'me', fromName: '我', type: 'text', text: '你好，这是一条测试消息', status: 'sent' });
  }, chatId);
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('.chat-row', { timeout: 20000 });
  await page.locator('.chat-row').first().click();
  await page.waitForSelector('#messages .msg', { timeout: 10000 });
  await page.waitForTimeout(500);
  report.chatView = await audit('chat view');
  // hover a message to reveal action buttons
  await page.locator('#messages .msg').last().hover();
  await page.waitForTimeout(300);
  report.chatViewHover = await audit('chat view (hover)');
  // message context menu
  await page.locator('#messages .msg .bubble').last().click({ button: 'right' }).catch(() => {});
  await page.waitForTimeout(300);
  report.contextMenu = await audit('message context menu');
  await page.keyboard.press('Escape');
  await page.click('#btn-info').catch(() => {});
  await page.waitForTimeout(500);
  report.infoPanel = await audit('info panel');
}
console.log(JSON.stringify(report, null, 2));
console.log('ERRORS', JSON.stringify(errors));
await browser.close();
const total = Object.values(report).reduce((a, b) => a + b, 0) + errors.length;
console.log(total ? `A11Y FAIL (${total})` : 'A11Y PASS');
process.exit(total ? 1 : 0);
