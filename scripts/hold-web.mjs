// 让 Web 1.4.3 停在某个房间 N 秒（用于原生→Web 测试），结束后打印最后几条消息和截图
// 用法：node scripts/hold-web.mjs <ROOM_CODE> [seconds] [tag]
// 使用持久化浏览器目录，这样多次运行复用同一个 Web 身份（原生端不会出现重复会话）。
import { chromium } from 'playwright-core';
const base = process.env.BASE || 'http://127.0.0.1:4177';
const code = process.argv[2];
const seconds = Number(process.argv[3] || 60);
const tag = process.argv[4] || 'hold';
if (!code) { console.error('room code required'); process.exit(2); }
const WEB_PROFILE = process.env.WEB_PROFILE || 'C:\\Users\\Administrator\\AppData\\Local\\Temp\\monet-web-profile';
const c = await chromium.launchPersistentContext(WEB_PROFILE, {
  executablePath: 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe', headless: true,
  viewport: { width: 1280, height: 900 }, locale: 'zh-CN', permissions: ['microphone', 'camera'],
  args: ['--no-sandbox', '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required']
});
const p = c.pages()[0] || await c.newPage();
p.on('console', m => { if (m.type() === 'error' || /join|room|加入/.test(m.text())) console.log('[web]', m.text().slice(0, 200)); });
await p.goto(`${base}/?join=${code}`, { waitUntil: 'domcontentloaded' });
try { await p.locator('#ob-create').waitFor({ state: 'visible', timeout: 6000 }); } catch {}
if (await p.locator('#ob-create').isVisible().catch(() => false)) { await p.fill('#ob-name', 'Web互操作'); await p.click('#ob-create'); }
await p.waitForTimeout(8000);
const rows = p.locator('.chat-row');
console.log('chat rows', await rows.count());
if (!(await rows.count())) {
  console.log('toasts', await p.evaluate(() => [...document.querySelectorAll('.toast, #toasts > *')].map(e => e.innerText).join(' | ')));
  console.log((await p.evaluate(() => document.querySelector('#chat-view')?.innerText || document.body.innerText)).slice(0, 400));
}
if (await rows.count()) await rows.first().click();
const mode = process.argv[5] || '';
if (mode === 'voice') {
  // 模拟按住 #btn-mic 录音 3 秒后松开发送
  await p.waitForTimeout(12000);
  const mic = p.locator('#btn-mic');
  const box = await mic.boundingBox();
  if (box) {
    const x = box.x + box.width / 2, y = box.y + box.height / 2;
    await p.mouse.move(x, y); await p.mouse.down(); await p.waitForTimeout(3000);
    await p.screenshot({ path: `screenshots/web-${tag}-rec.png` });
    await p.mouse.up();
    console.log('voice released');
  } else console.log('no #btn-mic');
}
if (mode === 'call' || mode === 'video') {
  // Web 主动呼叫原生：点击 #btn-call（语音）或 #btn-video（视频）。按钮在对方离线时 disabled，先等待其可用。
  await p.waitForTimeout(6000);
  const sel = mode === 'video' ? '#btn-video' : '#btn-call';
  const btn = p.locator(sel).first();
  for (let i = 0; i < 15; i++) {
    const dis = await btn.evaluate((b) => b.disabled).catch(() => true);
    if (!dis) break;
    if (i % 5 === 0) console.log('call button disabled, subtitle:', await p.evaluate(() => document.querySelector('#chat-subtitle')?.textContent));
    await p.waitForTimeout(2000);
  }
  try { await btn.click({ timeout: 5000 }); console.log('clicked', sel); }
  catch (e) {
    console.log('click failed, forcing:', String(e.message).split('\n')[0]);
    await p.evaluate((s) => { const b = document.querySelector(s); if (b) { b.disabled = false; b.click(); } }, sel);
  }
  await p.waitForTimeout(2500);
  console.log('after click', sel, 'url:', p.url(), 'call-root:', await p.evaluate(() => document.querySelector('#call-root')?.className), '| toasts:', await p.evaluate(() => [...document.querySelectorAll('.toast, #toasts > *')].map(e => e.innerText).join(' | ')));
}
let accepted = false;
const callState = async () => p.evaluate(() => {
  const r = document.querySelector('#call-root');
  if (!r || r.classList.contains('hidden')) return '';
  return r.innerText.replace(/\s+/g, ' ').slice(0, 160);
});
const t0 = Date.now();
let last = '';
while (Date.now() - t0 < seconds * 1000) {
  if (mode === 'accept' && !accepted) {
    const acc = p.locator('#call-root [data-call-act="accept"]');
    if (await acc.count()) {
      try {
        await acc.first().click({ timeout: 3000, force: true });
        accepted = true;
        console.log('[' + Math.round((Date.now() - t0) / 1000) + 's] accepted incoming call');
        await p.screenshot({ path: `screenshots/web-${tag}-incoming.png` });
      } catch (e) {
        await p.evaluate(() => document.querySelector('#call-root [data-call-act="accept"]')?.click());
        accepted = true;
        console.log('[' + Math.round((Date.now() - t0) / 1000) + 's] accepted incoming call (evaluate) after: ' + String(e.message).split('\n')[0]);
      }
    }
  }
  await p.waitForTimeout(2000);
  const msgs = await p.evaluate(() => [...document.querySelectorAll('.msg')].map(e => e.className.replace('msg', '').trim() + ':' + e.innerText.replace(/\s+/g, ' ').slice(0, 80)).slice(-6));
  const cs = await callState();
  const cur = msgs.join(' | ') + (cs ? ' || CALL: ' + cs : '');
  if (cur !== last) { console.log('[' + Math.round((Date.now() - t0) / 1000) + 's]', cur); last = cur; }
}
await p.screenshot({ path: `screenshots/web-${tag}.png` });
await c.close();
