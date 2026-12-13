/* Monet Chat — serverless signalling (no rendezvous server at all)
 *
 * WebRTC peers must exchange SDP + ICE candidates before they can talk.
 * Normally a signalling server carries that exchange. This module packs
 * the whole exchange into a single copyable string (or QR code) instead:
 *
 *   1. Initiator: createServerlessOffer()  -> send the code to the peer
 *      over any channel you already have (chat app, QR scan, file...).
 *   2. Responder: createServerlessAnswer(code) -> send the reply code back.
 *   3. Initiator: acceptServerlessAnswer(pc, replyCode) -> connected.
 *
 * ICE is gathered to completion before encoding (non-trickle), so one
 * round-trip is enough. Payloads are gzip-compressed when the platform
 * supports CompressionStream, which typically brings an offer with
 * several candidates down to a QR-friendly size.
 */

import { defaultIceServers } from './peer.js';
import { bytesToB64url, b64urlToBytes } from './crypto.js';

const PREFIX = 'MONET1.';

async function gzip(bytes) {
  if (typeof CompressionStream === 'undefined') return null;
  const stream = new Blob([bytes]).stream().pipeThrough(new CompressionStream('gzip'));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

async function gunzip(bytes) {
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

export async function encodeSignalPayload(payload) {
  const json = new TextEncoder().encode(JSON.stringify(payload));
  const gz = await gzip(json).catch(() => null);
  if (gz && gz.length < json.length) return `${PREFIX}g.${bytesToB64url(gz)}`;
  return `${PREFIX}j.${bytesToB64url(json)}`;
}

export async function decodeSignalPayload(code) {
  const text = String(code || '').trim();
  if (!text.startsWith(PREFIX)) throw new Error('不是 Monet 无服务器邀请码');
  const [kind, data] = text.slice(PREFIX.length).split('.', 2);
  const bytes = b64urlToBytes(data || '');
  const json = kind === 'g' ? await gunzip(bytes) : bytes;
  const payload = JSON.parse(new TextDecoder().decode(json));
  if (payload.v !== 1 || !payload.sdp?.type || !payload.sdp?.sdp) {
    throw new Error('邀请码内容不完整');
  }
  return payload;
}

function waitIceComplete(pc, timeoutMs = 8000) {
  if (pc.iceGatheringState === 'complete') return Promise.resolve();
  return new Promise((resolve) => {
    const timer = setTimeout(done, timeoutMs);
    function done() {
      clearTimeout(timer);
      pc.removeEventListener('icegatheringstatechange', check);
      resolve();
    }
    function check() {
      if (pc.iceGatheringState === 'complete') done();
    }
    pc.addEventListener('icegatheringstatechange', check);
  });
}

function newPeerConnection(settings) {
  return new RTCPeerConnection({
    iceServers: defaultIceServers(settings),
    bundlePolicy: 'max-bundle',
  });
}

/** Step 1 (initiator): returns { pc, channel, code } — send `code` to the peer. */
export async function createServerlessOffer({ settings = {}, profile = null } = {}) {
  const pc = newPeerConnection(settings);
  const channel = pc.createDataChannel('monet-data', { ordered: true });
  const fileChannel = pc.createDataChannel('monet-file', { ordered: true });
  const offer = await pc.createOffer();
  await pc.setLocalDescription(offer);
  await waitIceComplete(pc);
  const code = await encodeSignalPayload({
    v: 1,
    kind: 'offer',
    sdp: pc.localDescription.toJSON(),
    profile,
    ts: Date.now(),
  });
  return { pc, channel, fileChannel, code };
}

/** Step 2 (responder): returns { pc, code, remoteProfile } — send `code` back. */
export async function createServerlessAnswer(offerCode, { settings = {}, profile = null } = {}) {
  const payload = await decodeSignalPayload(offerCode);
  if (payload.kind !== 'offer') throw new Error('这不是发起方的邀请码');
  const pc = newPeerConnection(settings);
  const channels = {};
  const channelWaiters = {};
  pc.ondatachannel = (ev) => {
    channels[ev.channel.label] = ev.channel;
    channelWaiters[ev.channel.label]?.(ev.channel);
  };
  const waitChannel = (label) => channels[label]
    ? Promise.resolve(channels[label])
    : new Promise((resolve) => { channelWaiters[label] = resolve; });
  await pc.setRemoteDescription(payload.sdp);
  const answer = await pc.createAnswer();
  await pc.setLocalDescription(answer);
  await waitIceComplete(pc);
  const code = await encodeSignalPayload({
    v: 1,
    kind: 'answer',
    sdp: pc.localDescription.toJSON(),
    profile,
    ts: Date.now(),
  });
  return { pc, channel: waitChannel('monet-data'), fileChannel: waitChannel('monet-file'), code, remoteProfile: payload.profile || null };
}

/** Step 3 (initiator): feed the responder's reply code back in. */
export async function acceptServerlessAnswer(pc, answerCode) {
  const payload = await decodeSignalPayload(answerCode);
  if (payload.kind !== 'answer') throw new Error('这不是应答码');
  await pc.setRemoteDescription(payload.sdp);
  return payload.profile || null;
}
