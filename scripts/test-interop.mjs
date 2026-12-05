import { chromium } from 'playwright-core';
const b=await chromium.launch({executablePath:'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',headless:true,args:['--no-sandbox']});
const c=await b.newContext({viewport:{width:1280,height:900},locale:'zh-CN'}); const p=await c.newPage();
const errs=[]; p.on('pageerror',e=>errs.push(e.message));
await p.goto('http://127.0.0.1:4177/?join=D-ZK3V-FKBL',{waitUntil:'domcontentloaded'});
if(await p.locator('#onboarding:not(.hidden)').count()){ await p.fill('#ob-name','Web互操作'); await p.click('#ob-create'); }
await p.waitForTimeout(6000);
console.log('sub1',await p.locator('#chat-subtitle').textContent().catch(()=>null));
await p.fill('#input','来自 Web 的原生互通测试'); await p.keyboard.press('Enter');
await p.waitForTimeout(4000);
console.log('sub2',await p.locator('#chat-subtitle').textContent().catch(()=>null));
console.log('msgs',(await p.locator('.msg .msg-text').allTextContents()).slice(-4));
await p.screenshot({path:'screenshots/interop-web.png'});
await p.waitForTimeout(8000);
console.log('errors',errs); await b.close();
