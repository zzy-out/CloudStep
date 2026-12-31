import assert from 'node:assert/strict';
import { test } from 'node:test';
import { once } from 'node:events';
import { createWorker } from 'mediasoup';
import { Room, mediaCodecs } from './room.js';

async function join(room, actor) {
  const identity = { actor, session: 's' + actor, name: 'u' + actor, teacher: actor === 1 };
  const { connection } = await room.run({ ...identity, command: { action: 'join' } });
  return (action, params = {}) => room.run({ ...identity, command: { action, connection, ...params } });
}

test('single-use grants, stale requests and independent media permissions', async () => {
  const room = new Room({});
  const teacher = await join(room, 1);
  const alice = await join(room, 2);
  const bob = await join(room, 3);
  await assert.rejects(alice('grant', { target: 2 }), { status: 403 });
  const { request } = await alice('request');
  assert.equal((await alice('request')).request, request);
  await alice('cancel', { request });
  await assert.rejects(teacher('approve', { target: 2, request }), { status: 409 });
  const { grant } = await teacher('grant', { target: 2 });
  await assert.rejects(teacher('grant', { target: 3 }), { status: 409 });
  await assert.rejects(bob('stop', { grant }), { status: 403 });
  await assert.rejects(alice('produce', { source: 'mic' }), { status: 403 });
  await teacher('stop', { grant });
  await assert.rejects(alice('produce', { source: 'screen', grant }), { status: 403 });
  await teacher('grant', { target: 2 });
  await join(room, 2);
  await assert.rejects(alice('state'), { status: 403 });
  assert.equal((await teacher('state')).grant, undefined);
  room.expire(Date.now() + 31000);
  assert.equal(room.members.size, 0);
});

test('native Worker forwards RTP only after activation and closes the consumer on revocation',
  { timeout: 10000 }, async t => {
    const worker = await createWorker();
    t.after(() => worker.close());
    const router = await worker.createRouter({ mediaCodecs });
    const room = new Room(router, r => r.createDirectTransport());
    const teacher = await join(room, 1);
    const alice = await join(room, 2);
    const bob = await join(room, 3);
    const { grant } = await teacher('grant', { target: 2 });
    await alice('transport', { direction: 'send' });
    await bob('transport', { direction: 'recv' });
    const rtpParameters = {
      codecs: [{ mimeType: 'video/VP8', clockRate: 90000, payloadType: 96 }],
      encodings: [{ ssrc: 42 }]
    };
    const { id } = await alice('produce', { source: 'screen', grant, rtpParameters });
    const subscribe = () => bob('consume', { producerId: id, rtpCapabilities: router.rtpCapabilities });
    await assert.rejects(subscribe(), { status: 403 });
    await assert.rejects(alice('activate', { grant }), { status: 409 });
    const producer = room.pending.producer;
    // Synthetic RTP with a VP8 keyframe header. No browser or camera is required.
    function send(n) {
      const packet = Buffer.from('80e00001000000000000002a100000009d012a400140010000', 'hex');
      packet.writeUInt16BE(n, 2);
      packet.writeUInt32BE(n * 3000, 4);
      producer.send(packet);
    }
    send(1);
    send(2);
    await alice('activate', { grant });
    await subscribe();
    const abandoned = room.members.get(3).consumers.get(id);
    await bob('unsubscribe', { producerId: id });
    assert.ok(abandoned.closed);
    assert.ok(!producer.closed);
    await subscribe();
    const consumer = room.members.get(3).consumers.get(id);
    await bob('resume', { producerId: id });
    const packet = once(consumer, 'rtp', { signal: AbortSignal.timeout(2500) });
    send(3);
    send(4);
    const [received] = await packet;
    assert.ok(received.length > 12);
    const second = await teacher('grant', { target: 3, replace: grant });
    await bob('stop', { grant: second.grant });
    assert.equal((await teacher('state')).active, grant);
    const takeover = await teacher('grant', { target: 1, replace: grant });
    await teacher('transport', { direction: 'send' });
    const replacement = await teacher('produce', { source: 'screen', grant: takeover.grant,
      rtpParameters: { ...rtpParameters, encodings: [{ ssrc: 43 }] } });
    assert.equal((await bob('state')).producers[0].id, id);
    const next = room.pending.producer;
    next.send(Buffer.from('80e00001000000000000002b100000009d012a400140010000', 'hex'));
    next.send(Buffer.from('80e0000200000bb80000002b100000009d012a400140010000', 'hex'));
    const stopped = once(consumer, 'producerclose', { signal: AbortSignal.timeout(2500) });
    await teacher('activate', { grant: takeover.grant });
    await stopped;
    assert.ok(consumer.closed && producer.closed);
    await assert.rejects(teacher('stop', { grant }), { status: 409 });
    assert.deepEqual((await bob('state')).producers.map(p => p.id), [replacement.id]);
    await teacher('stop', { grant: takeover.grant });
    assert.ok(next.closed);
    await assert.rejects(subscribe(), { status: 403 });
    await assert.rejects(alice('produce', { source: 'screen', grant, rtpParameters }), { status: 403 });
    room.close();
  });

test('one native Worker delivers teacher audio and video to thirty students', { timeout: 15000 }, async t => {
  const worker = await createWorker();
  t.after(() => worker.close());
  const router = await worker.createRouter({ mediaCodecs });
  const room = new Room(router, r => r.createDirectTransport());
  const teacher = await join(room, 1);
  await teacher('transport', { direction: 'send' });
  const audio = await teacher('produce', { source: 'mic', rtpParameters: {
    codecs: [{ mimeType: 'audio/opus', payloadType: 111, clockRate: 48000, channels: 2 }],
    encodings: [{ ssrc: 41 }]
  } });
  const video = await teacher('produce', { source: 'camera', rtpParameters: {
    codecs: [{ mimeType: 'video/VP8', payloadType: 96, clockRate: 90000 }],
    encodings: [{ ssrc: 42 }]
  } });
  const consumers = [];
  for (let actor = 2; actor <= 31; actor++) {
    const student = await join(room, actor);
    await student('transport', { direction: 'recv' });
    for (const producerId of [audio.id,video.id]) {
      await student('consume', { producerId, rtpCapabilities: router.rtpCapabilities });
      await student('resume', { producerId });
      consumers.push(room.members.get(actor).consumers.get(producerId));
    }
  }
  const tracks = room.members.get(1).tracks;
  const receipts = consumers.map(c => once(c, 'rtp', { signal: AbortSignal.timeout(4000) }));
  for (let n = 1; n <= 4; n++) {
    const a = Buffer.from('806f00010000000000000029f8fffe', 'hex');
    const v = Buffer.from('80e00001000000000000002a100000009d012a400140010000', 'hex');
    a.writeUInt16BE(n, 2);
    v.writeUInt16BE(n, 2);
    a.writeUInt32BE(n * 960, 4);
    v.writeUInt32BE(n * 3000, 4);
    tracks.get('mic').send(a);
    tracks.get('camera').send(v);
  }
  assert.equal((await Promise.all(receipts)).length, 60);
  room.close();
});
