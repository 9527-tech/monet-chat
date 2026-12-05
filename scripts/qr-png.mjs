// Generates a crisp QR PNG for camera-scan tests using the Web app's bundled QRCode module.
// usage: node scripts/qr-png.mjs "<text>" <out.png> [size]
import { chromium } from 'playwright-core';
import { writeFileSync } from 'node:fs';

const [text, out, size = '600'] = process.argv.slice(2);
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const browser = await chromium.launch({ executablePath: EDGE, headless: true });
const page = await browser.newPage();
await page.goto('http://127.0.0.1:4177/');
const dataUrl = await page.evaluate(async ([t, s]) => {
  const { QRCode } = await import('/vendor/material.js');
  return QRCode.toDataURL(t, { width: Number(s), margin: 1, errorCorrectionLevel: 'M' });
}, [text, size]);
await browser.close();
writeFileSync(out, Buffer.from(dataUrl.split(',')[1], 'base64'));
console.log('wrote', out);
