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
p.on('console', m => { if (m.type() === 'error' || /join|room|加入|DC_CLOSE|PC_CLOSE|PC_STATE|DC_STATE/.test(m.text())) console.log('[web]', m.text().slice(0, 300)); });
if (process.env.WEB_TRACE) {
  // 追踪谁关闭了 DataChannel / PeerConnection（打印调用栈），以及连接状态变化
  await p.addInitScript(() => {
    const dcp = RTCDataChannel.prototype; const dclose = dcp.close;
    dcp.close = function () { console.log('DC_CLOSE ' + this.label + ' state=' + this.readyState + '\n' + new Error().stack.split('\n').slice(1, 7).join('\n')); return dclose.call(this); };
    const pcp = RTCPeerConnection.prototype; const pclose = pcp.close;
    pcp.close = function () { console.log('PC_CLOSE state=' + this.connectionState + '\n' + new Error().stack.split('\n').slice(1, 7).join('\n')); return pclose.call(this); };
    const ods = pcp.setRemoteDescription;
    pcp.setRemoteDescription = function (d) { console.log('PC_STATE setRemote ' + d.type + ' sig=' + this.signalingState); return ods.call(this, d); };
  });
  p.on('close', () => {});
}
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
if (mode.startsWith('text')) {
  // Web 主动发一条文本：text[:消息]，默认 12 秒后发送（给对方加入留时间）
  const delay = Number(process.env.WEB_TEXT_DELAY || 12);
  const text = mode.includes(':') ? mode.slice(5) : 'hello from web';
  await p.waitForTimeout(delay * 1000);
  await p.locator('#input').fill(text);
  await p.keyboard.press('Enter');
  console.log('text sent:', text);
}
if (mode.startsWith('file')) {
  // Web 主动发一个普通文件（requiresAccept 流程）：file[:名称:字节数]，如 file:note.txt:20000
  const delay = Number(process.env.WEB_TEXT_DELAY || 30);
  const parts = mode.split(':');
  const fname = parts[1] || 'hello-from-web.txt';
  const bytes = Number(parts[2] || 20000);
  const body = Array.from({ length: bytes }, (_, i) => (i % 10) + 48).join('').slice(0, bytes);
  await p.waitForTimeout(delay * 1000);
  await p.evaluate(async ([t, n]) => {
    const dt = new DataTransfer();
    dt.items.add(new File([t], n, { type: 'text/plain' }));
    document.querySelector('#chat-view').dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
  }, [body, fname]);
  console.log('file dropped', fname, bytes);
}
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
if (mode.startsWith('webedit')) {
  // Web 编辑自己最后一条文本消息：webedit[:新文本]
  const text = mode.includes(':') ? mode.slice(8) : 'edited from web';
  await p.waitForTimeout(Number(process.env.WEB_TEXT_DELAY || 12) * 1000);
  const target = p.locator('.msg.out .bubble').last();
  await target.click({ button: 'right', timeout: 5000 }).catch((e) => console.log('right click failed', String(e.message).split('\n')[0]));
  await p.waitForTimeout(600);
  await p.evaluate(() => {
    const b = [...document.querySelectorAll('.menu-item')].find((x) => x.textContent.includes('编辑'));
    b?.click();
  });
  await p.waitForTimeout(600);
  await p.locator('#input').fill(text);
  await p.keyboard.press('Enter');
  console.log('web edited to:', text);
}
if (mode.startsWith('webdelete')) {
  // Web 删除自己最后一条消息：webdelete
  await p.waitForTimeout(Number(process.env.WEB_TEXT_DELAY || 12) * 1000);
  const target = p.locator('.msg.out .bubble').last();
  await target.click({ button: 'right', timeout: 5000 }).catch((e) => console.log('right click failed', String(e.message).split('\n')[0]));
  await p.waitForTimeout(600);
  await p.evaluate(() => {
    const b = [...document.querySelectorAll('.menu-item')].find((x) => x.textContent.includes('删除'));
    b?.click();
  });
  await p.waitForTimeout(600);
  const ok = await p.evaluate(() => {
    const b = [...document.querySelectorAll('button')].find((x) => /删除/.test(x.textContent) && x.closest('.modal, .dialog, [role=dialog]'));
    if (b) { b.click(); return true; }
    return false;
  });
  console.log('web delete confirmed:', ok);
}
if (mode.startsWith('webreply')) {
  // Web 回复最后一条对方消息并发送：webreply[:文本]
  const text = mode.includes(':') ? mode.slice(9) : 'web reply to native';
  await p.waitForTimeout(Number(process.env.WEB_TEXT_DELAY || 12) * 1000);
  const target = p.locator('.msg:not(.out) .bubble').last();
  await target.click({ button: 'right', timeout: 5000 }).catch((e) => console.log('right click failed', String(e.message).split('\n')[0]));
  await p.waitForTimeout(600);
  await p.evaluate(() => {
    const b = [...document.querySelectorAll('.menu-item')].find((x) => x.textContent.includes('回复'));
    b?.click();
  });
  await p.waitForTimeout(500);
  await p.locator('#input').fill(text);
  await p.keyboard.press('Enter');
  console.log('web reply sent:', text);
}
if (mode.startsWith('react')) {
  // Web 给最后一条对方消息加反应：react[:emoji]，默认 👍
  const emoji = mode.includes(':') ? mode.slice(6) : '👍';
  await p.waitForTimeout(Number(process.env.WEB_TEXT_DELAY || 12) * 1000);
  const target = p.locator('.msg:not(.out) .bubble').last();
  console.log('incoming bubbles:', await p.locator('.msg:not(.out)').count());
  await target.click({ button: 'right', timeout: 5000 }).catch((e) => console.log('right click failed', String(e.message).split('\n')[0]));
  await p.waitForTimeout(700);
  console.log('menu:', await p.evaluate(() => (document.querySelector('#menu-root')?.innerText || '(none)').replace(/\s+/g, ' ').slice(0, 160)));
  const item = p.locator('.menu-item', { hasText: '添加反应' }).first();
  await item.click({ force: true, timeout: 5000 }).catch(async () => {
    const okv = await p.evaluate(() => {
      const b = [...document.querySelectorAll('.menu-item')].find((x) => x.textContent.includes('添加反应'));
      if (!b) return false;
      b.click();
      return true;
    });
    console.log('menu clicked via evaluate:', okv);
  });
  await p.waitForTimeout(700);
  await p.screenshot({ path: `screenshots/web-${tag}-reaction-menu.png` });
  console.log('emoji modal:', await p.evaluate(() => document.querySelector('.emoji-modal') ? 'open' : '(none)'));
  await p.fill('.emoji-modal .emoji-query', emoji).catch(() => {});
  await p.waitForTimeout(400);
  const cell = p.locator('.emoji-modal .emoji-cell').first();
  await cell.click({ force: true, timeout: 5000 }).catch(async () => {
    const okv = await p.evaluate(() => {
      const c = document.querySelector('.emoji-modal .emoji-cell');
      if (!c) return false;
      c.click();
      return true;
    });
    console.log('emoji clicked via evaluate:', okv);
  });
  console.log('reacted', emoji, 'grid:', await p.evaluate(() => [...document.querySelectorAll('.emoji-modal .emoji-cell')].slice(0, 4).map(e => e.dataset.emoji).join('')));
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
let acceptedFiles = 0;
while (Date.now() - t0 < seconds * 1000) {
  if (process.env.WEB_AUTO_ACCEPT) {
    // Files and oversized images wait for 接收 in Web 1.4.3 — accept them so interop can be checked.
    const took = await p.evaluate(() => {
      const btns = [...document.querySelectorAll('.file-attachment button, .file-card button, .msg button')]
        .filter(b => /接收|Accept/i.test(b.innerText || ''));
      if (!btns.length) return 0;
      btns.forEach(b => b.click());
      return btns.length;
    }).catch(() => 0);
    if (took) {
      acceptedFiles += took;
      console.log('[' + Math.round((Date.now() - t0) / 1000) + 's] accepted files:', took, 'total', acceptedFiles);
      await p.waitForTimeout(1500);
      await p.screenshot({ path: `screenshots/web-${tag}-accepted.png` });
    }
  }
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
  const extra = await p.evaluate(() => 'SUB:' + (document.querySelector('#chat-subtitle')?.textContent || '') + ' TOASTS:' + [...document.querySelectorAll('.toast, #toasts > *')].map(e => e.innerText.replace(/\s+/g, ' ')).join(' / ') + ' FILES:' + [...document.querySelectorAll('.file-attachment, .file-card')].map(e => e.innerText.replace(/\s+/g, ' ').slice(0, 60)).join(' / '));
  const cur = msgs.join(' | ') + (cs ? ' || CALL: ' + cs : '') + ' || ' + extra;
  if (cur !== last) { console.log('[' + Math.round((Date.now() - t0) / 1000) + 's]', cur); last = cur; }
}
await p.screenshot({ path: `screenshots/web-${tag}.png` });
await c.close();
