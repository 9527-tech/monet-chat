import { chromium } from 'playwright-core';
const b=await chromium.launch({executablePath:'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',headless:true,args:['--no-sandbox']});
const c=await b.newContext({viewport:{width:1280,height:900},locale:'zh-CN'}); const p=await c.newPage();
await p.goto('http://127.0.0.1:4177/?join=D-RHXD-K6RT',{waitUntil:'domcontentloaded'});
if(await p.locator('#onboarding:not(.hidden)').count()){ await p.fill('#ob-name','Web互操作'); await p.click('#ob-create'); }
await p.waitForTimeout(6000);
const rows=p.locator('.chat-row'); if(await rows.count()) await rows.first().click();
await p.waitForTimeout(5000);
const [fc]=await Promise.all([p.waitForEvent('filechooser'), p.click('#btn-attach')]);
await fc.setFiles('assets/icon-192.png');
await p.waitForTimeout(15000);
console.log('sub',await p.locator('#chat-subtitle').textContent().catch(()=>null));
console.log('own imgs',await p.locator('.msg.out .image-attachment img').count().catch(()=>0));
await p.screenshot({path:'screenshots/web-send-image.png'}); await b.close();
