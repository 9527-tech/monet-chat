// Web 1.4.3 → 原生 Android：普通文件互通测试（requiresAccept 流程）
// 用法：node scripts/send-file-web.mjs <ROOM_CODE> [text]   （app.js 是 module，函数不可直接调用，走 drop 事件）
import { chromium } from 'playwright-core';
import fs from 'node:fs';

const base = process.env.BASE || 'http://127.0.0.1:4177';
const code = process.argv[2];
const text = process.argv[3] || 'Hello from Web 1.4.3 → native Android\n'.repeat(400); // ~20KB
const waitMs = Number(process.env.WAIT || 60000);
if (!code) { console.error('room code required'); process.exit(2); }

const b = await chromium.launch({ executablePath: 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe', headless: true, args: ['--no-sandbox'] });
const c = await b.newContext({ viewport: { width: 1280, height: 900 }, locale: 'zh-CN' });
const p = await c.newPage();
p.on('console', m => { if (m.type() === 'error' || m.type() === 'warning') console.log('[web]', m.text().slice(0, 200)); });
await p.goto(`${base}/?join=${code}`, { waitUntil: 'domcontentloaded' });
if (await p.locator('#onboarding:not(.hidden)').count()) { await p.fill('#ob-name', 'Web互操作'); await p.click('#ob-create'); }
await p.waitForTimeout(8000);
const rows = p.locator('.chat-row');
const n = await rows.count();
console.log('chat rows', n);
if (!n) { console.log((await p.evaluate(() => document.body.innerText)).slice(0, 600)); await p.screenshot({ path: 'screenshots/web-debug.png' }); await b.close(); process.exit(1); }
await rows.first().click();
await p.waitForTimeout(10000);
console.log('status', await p.evaluate(() => document.querySelector('#chat-status,#conn-status,.chat-status')?.textContent));
// 模拟把文件拖到聊天区
const res = await p.evaluate(async (t) => {
  const dt = new DataTransfer();
  dt.items.add(new File([t], 'hello-from-web.txt', { type: 'text/plain' }));
  const ev = new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt });
  document.querySelector('#chat-view').dispatchEvent(ev);
  return 'dropped';
}, text);
console.log('drop', res);
await p.waitForTimeout(3000);
console.log('file cards', await p.locator('.file-attachment').count());
await p.screenshot({ path: 'screenshots/web-file-sent.png' });
fs.writeFileSync('scripts/.web-room-code', code);
// 保持浏览器打开等待原生点“接收”
const t0 = Date.now();
let status = '';
while (Date.now() - t0 < waitMs) {
  await p.waitForTimeout(2000);
  status = await p.evaluate(() => document.querySelector('.file-attachment .status, .file-attachment .file-status')?.textContent || '');
  const txt = await p.evaluate(() => [...document.querySelectorAll('.file-attachment')].map(e => e.innerText.replace(/\s+/g, ' ')).join(' | '));
  console.log('[' + Math.round((Date.now() - t0) / 1000) + 's]', txt);
  if (/已发送|发送完成|完成|sent|delivered/.test(txt)) break;
}
await p.screenshot({ path: 'screenshots/web-file-after.png' });
await b.close();
