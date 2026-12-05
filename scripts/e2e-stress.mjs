// P1-3: 5000-message scroll stress.
// Seeds a chat with N messages directly in IndexedDB, opens it, then pages to the top
// by scrolling (the app loads 60 older messages per scroll-to-top) and reports timing.
// Usage: BASE_URL=http://127.0.0.1:4177 node scripts/e2e-stress.mjs [count]
import { chromium } from 'playwright-core';
import fs from 'node:fs';
import path from 'node:path';

const BASE = process.env.BASE_URL || 'http://127.0.0.1:4175';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const COUNT = Number(process.argv[2] || 5000);
const OUT = path.resolve('screenshots/stress-5000.png');
const errors = [];

const browser = await chromium.launch({ executablePath: EDGE, headless: true });
const ctx = await browser.newContext({ viewport: { width: 1280, height: 860 } });
const page = await ctx.newPage();
page.on('pageerror', (e) => errors.push(e.message));
page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });

await page.goto(BASE, { waitUntil: 'domcontentloaded' });
await page.waitForSelector('#onboarding:not(.hidden)', { timeout: 15000 });
await page.fill('#ob-name', '压测用户');
await page.click('#ob-create');
await page.waitForSelector('#shell:not(.hidden)', { timeout: 20000 });
await page.waitForTimeout(800);

// Seed one chat + COUNT messages through IndexedDB.
const seeded = await page.evaluate(async (count) => {
  const db = await new Promise((res, rej) => {
    const rq = indexedDB.open('monet-chat');
    rq.onsuccess = () => res(rq.result); rq.onerror = () => rej(rq.error);
  });
  const profile = await new Promise((res) => { const r = db.transaction('profile').objectStore('profile').get('me'); r.onsuccess = () => res(r.result); });
  const me = profile?.id || 'me';
  const chatId = 'dm:stress-' + Date.now();
  const now = Date.now();
  const chat = { id: chatId, type: 'dm', name: '压测 5000 条', peerId: 'stress-peer', lastTs: now, lastText: '压测消息 ' + (count - 1), unread: 0, pending: false };
  const messages = [];
  for (let i = 0; i < count; i++) {
    messages.push({ id: 'stress-' + i, chatId, ts: now - (count - i) * 1000, from: i % 3 === 0 ? me : 'stress-peer', type: 'text', text: '压测消息 ' + i, status: 'sent' });
  }
  await new Promise((res, rej) => {
    const t = db.transaction(['chats', 'messages'], 'readwrite');
    t.objectStore('chats').put(chat);
    for (const m of messages) t.objectStore('messages').put(m);
    t.oncomplete = () => res(); t.onerror = () => rej(t.error);
  });
  return { chatId, me };
}, COUNT);
console.log('seeded', seeded.chatId, COUNT, 'messages');

await page.reload({ waitUntil: 'domcontentloaded' });
await page.waitForSelector('.chat-row', { timeout: 20000 });
await page.waitForTimeout(1000);
const t0 = Date.now();
await page.locator('.chat-row', { hasText: '压测 5000 条' }).first().click();
await page.waitForSelector('#messages .msg', { timeout: 20000 });
const firstMs = Date.now() - t0;
let shown = await page.locator('#messages .msg').count();
const initial = shown;
const perStep = [];
const tAll = Date.now();
for (let step = 0; step < 200 && shown < COUNT; step++) {
  const t = Date.now();
  await page.evaluate(() => { const box = document.getElementById('messages'); box.scrollTop = 0; box.dispatchEvent(new Event('scroll')); });
  try { await page.waitForFunction((n) => document.querySelectorAll('#messages .msg').length > n, shown, { timeout: 20000 }); } catch { break; }
  const next = await page.locator('#messages .msg').count();
  perStep.push(Date.now() - t);
  shown = next;
  if (step % 10 === 0) console.log(`step ${step}: ${shown} msgs, last ${perStep[perStep.length - 1]}ms`);
  // every 10 pages also scroll back down a page and up again so the trigger fires again
  if (step % 10 === 9) {
    await page.evaluate(() => { const box = document.getElementById('messages'); box.scrollTop += 400; });
    await page.waitForTimeout(50);
  }
}
const totalMs = Date.now() - tAll;
const lastStep = perStep.length ? perStep[perStep.length - 1] : 0;
const sorted = [...perStep].sort((a, b) => a - b);
const median = sorted.length ? sorted[Math.floor(sorted.length / 2)] : 0;
const firstText = await page.locator('#messages .msg .bubble').first().textContent();
const lastText = await page.locator('#messages .msg .bubble').last().textContent();
const boxHeight = await page.evaluate(() => document.getElementById('messages').scrollHeight);
fs.mkdirSync(path.dirname(OUT), { recursive: true });
await page.screenshot({ path: OUT });
console.log(JSON.stringify({ initial, final: shown, firstOpenMs: firstMs, pagesToTop: perStep.length, pageCostMedianMs: median, pageCostMaxMs: Math.max(...perStep), totalScrollMs: totalMs, scrollHeightPx: boxHeight, firstBubble: firstText.trim(), lastBubble: lastText.trim() }, null, 2));
console.log('ERRORS', JSON.stringify(errors));
await browser.close();
const ok = shown >= COUNT && firstMs < 3000 && errors.length === 0;
console.log(ok ? 'STRESS PASS' : 'STRESS FAIL');
process.exit(ok ? 0 : 1);
