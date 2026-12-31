import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';

const password = process.env.LMS_ADMIN_PASSWORD;
assert.ok(password, 'Set LMS_ADMIN_PASSWORD for the isolated test database');
const base = 'http://127.0.0.1:' + (process.env.LMS_PORT ?? 8080) + '/api';

async function api(path, token, data, status = 200, method = 'POST') {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  const response = await fetch(base + path, { method, headers, body: JSON.stringify(data) });
  const body = await response.text();
  assert.equal(response.status, status, path + ' ' + (data?.action ?? '') + ' HTTP ' + response.status);
  return body && JSON.parse(body);
}

const { token: admin } = await api('/login', null, { username: 'admin', password });
const user = async role => {
  const username = role + randomBytes(6).toString('hex');
  const password = randomBytes(18).toString('hex');
  const { id } = await api('/users', admin, { username, password, role });
  const { token } = await api('/login', null, { username, password });
  return { id, token, username };
};
const teacher = await user('TEACHER');
const alice = await user('STUDENT');
const bob = await user('STUDENT');
const guest = await user('STUDENT');
const { id } = await api('/classes', teacher.token, { name: '联调班', teacher: teacher.id });
const enroll = student => api('/classes/' + id + '/students', teacher.token, { username: student.username });
await enroll(alice);
await enroll(alice);
await enroll(bob);
const start = '/classes/' + id + '/lessons';
await api(start, alice.token, {}, 403);
const lesson = await api(start, teacher.token, {});
assert.deepEqual(await api(start, teacher.token, {}), lesson);
if (process.env.LMS_TEST_CAPACITY === '1') {
  for (let i = 2; i < 30; i++) await enroll(await user('STUDENT'));
  await enroll(alice);
  await api('/classes/' + id + '/students', teacher.token, { username: guest.username }, 409);
  console.log('PASS 30-seat enrollment limit');
}
assert.ok((await api('/classes', alice.token, undefined, 200, 'GET')).some(c => c.lesson === lesson.id));
const path = '/lessons/' + lesson.id + '/media';
const command = (u, action, data = {}, status = 200) =>
  api(path, u.token, { action, connection: u.connection, ...data }, status);
await command(guest, 'join', {}, 403);
await api(path, admin, { action: 'join' }, 403);
console.log('PASS login, membership, role checks, idempotent lesson start');
for (const u of [teacher, alice, bob]) {
  const joined = await command(u, 'join');
  u.connection = joined.connection;
  u.rtpCapabilities = joined.rtpCapabilities;
  assert.ok(joined.rtpCapabilities.codecs.some(c => c.mimeType === 'video/VP8'));
}
const transport = await command(alice, 'transport', { direction: 'send' });
assert.ok(transport.iceCandidates.length && transport.dtlsParameters.fingerprints.length);
await command(alice, 'grant', { teacher: true, target: alice.id }, 403);
await command(alice, 'produce', { source: 'screen' }, 403);
const { request } = await command(alice, 'request');
assert.equal((await command(alice, 'request')).request, request);
await command(teacher, 'reject', { target: alice.id, request });
assert.equal((await command(alice, 'state')).rejected, true);
const retry = await command(alice, 'request');
await command(teacher, 'approve', { target: alice.id, request }, 409);
const { grant } = await command(teacher, 'approve', { target: alice.id, request: retry.request });
assert.equal((await command(alice, 'state')).grant, grant);
assert.ok(!(await command(bob, 'state')).grant);
await command(teacher, 'grant', { target: bob.id }, 409);
await command(bob, 'transport', { direction: 'recv' });
const screen = await command(alice, 'produce', {
  grant, source: 'screen', rtpParameters: {
    codecs: [{ mimeType: 'video/VP8', clockRate: 90000, payloadType: 96 }],
    encodings: [{ ssrc: 102 }]
  }
});
await command(alice, 'activate', { grant }, 409);
await command(bob, 'consume', { producerId: screen.id, rtpCapabilities: bob.rtpCapabilities }, 403);
await command(teacher, 'stop', { grant });
await command(alice, 'produce', { grant, source: 'screen' }, 403);
const responses = await Promise.all([alice, bob].map(u => fetch(base + path, {
  method: 'POST', headers: { Authorization: 'Bearer ' + teacher.token, 'Content-Type': 'application/json' },
  body: JSON.stringify({ action: 'grant', connection: teacher.connection, target: u.id })
})));
assert.deepEqual(responses.map(r => r.status).sort(), [200, 409]);
await command(teacher, 'allow', { target: alice.id, source: 'mic', enabled: true });
assert.deepEqual((await command(alice, 'state')).allowed, ['mic']);
const mic = await command(alice, 'produce', {
  source: 'mic', rtpParameters: {
    codecs: [{ mimeType: 'audio/opus', clockRate: 48000, channels: 2, payloadType: 111 }],
    encodings: [{ ssrc: 103 }]
  }
});
const subscription = { producerId: mic.id, rtpCapabilities: bob.rtpCapabilities };
assert.equal((await command(bob, 'consume', subscription)).kind, 'audio');
await command(bob, 'resume', { producerId: mic.id });
await command(teacher, 'allow', { target: alice.id, source: 'mic', enabled: false });
await command(bob, 'consume', subscription, 403);
await command(alice, 'end', {}, 403);
await command(teacher, 'end');
await command(bob, 'join', {}, 410);
await api('/logout', alice.token, {});
await command(alice, 'join', {}, 401);
console.log('PASS WebRTC transport, approval race, revocation, end and logout');
