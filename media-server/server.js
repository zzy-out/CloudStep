import { createServer } from 'node:http';
import { createWorker } from 'mediasoup';
import { Room, mediaCodecs, check } from './room.js';

const secret = process.env.LMS_MEDIA_SECRET;
if (!secret || secret.length < 32) throw new Error('LMS_MEDIA_SECRET requires 32+ characters');
if (process.env.TURN_URLS && (!process.env.TURN_SECRET ||
    !process.env.TURN_URLS.split(',').every(url => /^turns?:\S+$/.test(url.trim())))) {
  throw new Error('TURN_URLS requires valid turn: or turns: URLs and TURN_SECRET');
}
const worker = await createWorker();
worker.on('died', () => process.exit(1));
const rooms = new Map();
const queues = new Map();

// Serialize each lesson independently, including cleanup and late approval requests.
async function enqueue(id, operation) {
  const task = (queues.get(id) ?? Promise.resolve()).catch(() => {}).then(operation);
  queues.set(id, task);
  try {
    return await task;
  } finally {
    if (queues.get(id) === task) queues.delete(id);
  }
}

async function run(id, body) {
  let room = rooms.get(id);
  if (body.command.action === 'end') {
    check(body.teacher === true, 403);
    room?.close();
    rooms.delete(id);
    return {};
  }
  if (!room) {
    check(body.command.action === 'join', 409, 'join required');
    room = new Room(await worker.createRouter({ mediaCodecs }));
    rooms.set(id, room);
  }
  return room.run(body);
}

setInterval(() => {
  for (const [id, room] of rooms) {
    if (queues.has(id)) continue;
    room.expire(Date.now());
    if (!room.members.size) {
      room.close();
      rooms.delete(id);
    }
  }
}, 1000).unref();

const server = createServer(async (req, res) => {
  res.setHeader('Content-Type', 'application/json');
  try {
    check(req.headers.authorization === 'Bearer ' + secret, 403, 'forbidden');
    const match = /^\/rooms\/(\d+)$/.exec(req.url);
    check((match || ['/evict','/disconnect'].includes(req.url)) && req.method === 'POST', 404, 'not found');
    let raw = '';
    req.setEncoding('utf8');
    for await (const chunk of req) {
      raw += chunk;
      check(raw.length < 65536, 413, 'request too large');
    }
    const body = JSON.parse(raw);
    if (req.url === '/evict') {
      const id = String(body.room);
      await enqueue(id, () => {
        const room = rooms.get(id);
        room?.remove(room.members.get(body.actor));
      });
      return res.end('{}');
    }
    if (req.url === '/disconnect') {
      check(body.session, 400);
      await Promise.all([...rooms.keys()].map(id => enqueue(id, () => {
        const room = rooms.get(id);
        if (!room) return;
        for (const member of room.members.values()) {
          if (member.session === body.session) room.remove(member);
        }
      })));
      return res.end('{}');
    }
    check(Number.isSafeInteger(body.actor) && body.session && body.command?.action, 400, 'invalid command');
    const result = await enqueue(match[1], () => run(match[1], body));
    res.end(JSON.stringify(result));
  } catch (err) {
    res.statusCode = err.status ?? (err instanceof SyntaxError || err instanceof TypeError ? 400 : 500);
    if (res.statusCode === 500) console.error(err);
    res.end(JSON.stringify({ error: err.status ? err.message : 'media command failed' }));
  }
});
server.listen(Number(process.env.MEDIA_PORT ?? 4090), '127.0.0.1', () => {
  console.log('mediasoup ready on', server.address().port);
});
process.on('SIGTERM', () => {
  server.close();
  worker.close();
});
