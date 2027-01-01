#!/usr/bin/env node
/* Regression checks for the optimization pass:
 * - static ECDH session key still round-trips
 * - fs1 ephemeral keys agree on both sides and differ from the static key
 * - serverless signal payload encode/decode round-trips
 * - default ICE list prefers domestic STUN endpoints
 */
import assert from 'node:assert';
import {
  createIdentity,
  deriveSessionKey,
  createEphemeral,
  deriveEphemeralKey,
  encryptJSON,
  decryptJSON,
  publicProfile,
} from '../src/crypto.js';
import { encodeSignalPayload, decodeSignalPayload } from '../src/serverless.js';
import { defaultIceServers } from '../src/peer.js';

const alice = await createIdentity({ name: 'Alice' });
const bob = await createIdentity({ name: 'Bob' });
const alicePub = publicProfile(alice);
const bobPub = publicProfile(bob);

// Static key agreement
const staticA = await deriveSessionKey(alice, bobPub);
const staticB = await deriveSessionKey(bob, alicePub);
const sealed = await encryptJSON(staticA, { t: 'msg', text: '你好' });
assert.equal((await decryptJSON(staticB, sealed.iv, sealed.ciphertext)).text, '你好');
console.log('ok static session key');

// fs1 ephemeral agreement
const ephA = await createEphemeral();
const ephB = await createEphemeral();
const fsA = await deriveEphemeralKey(alice, bobPub, ephA, ephB.pub);
const fsB = await deriveEphemeralKey(bob, alicePub, ephB, ephA.pub);
const sealedFs = await encryptJSON(fsA, { t: 'msg', text: '前向保密' });
assert.equal((await decryptJSON(fsB, sealedFs.iv, sealedFs.ciphertext)).text, '前向保密');
// Static key must not decrypt fs1 traffic (forward secrecy separation)
await assert.rejects(decryptJSON(staticB, sealedFs.iv, sealedFs.ciphertext));
// A second connection derives a different key
const ephA2 = await createEphemeral();
const ephB2 = await createEphemeral();
const fsA2 = await deriveEphemeralKey(alice, bobPub, ephA2, ephB2.pub);
await assert.rejects(decryptJSON(fsA2, sealedFs.iv, sealedFs.ciphertext));
console.log('ok fs1 ephemeral keys');

// Serverless payload round-trip
const payload = {
  v: 1,
  kind: 'offer',
  sdp: { type: 'offer', sdp: 'v=0\r\n'.repeat(200) },
  profile: alicePub,
  ts: Date.now(),
};
const code = await encodeSignalPayload(payload);
const decoded = await decodeSignalPayload(code);
assert.equal(decoded.kind, 'offer');
assert.equal(decoded.sdp.sdp, payload.sdp.sdp);
assert.equal(decoded.profile.id, alice.id);
console.log(`ok serverless payload (${code.length} chars)`);

// ICE ordering: domestic STUN before Google
const urls = defaultIceServers().flatMap((s) => [s.urls].flat());
assert.ok(urls[0].includes('miwifi'), `first ICE server should be domestic, got ${urls[0]}`);
assert.ok(urls.findIndex((u) => u.includes('google')) > urls.findIndex((u) => u.includes('bilibili')));
console.log('ok ICE ordering');

console.log('all optimization checks passed');
