import { createHmac, randomUUID } from 'node:crypto';

function iceServers(actor) {
  const urls = process.env.TURN_URLS?.split(',').map(url => url.trim());
  if (!urls) return [];
  const username = Math.floor(Date.now() / 1000 + 3600) + ':' + actor;
  const credential = createHmac('sha1', process.env.TURN_SECRET).update(username).digest('base64');
  return [{ urls, username, credential }];
}

export const mediaCodecs = [
  { kind: 'audio', mimeType: 'audio/opus', clockRate: 48000, channels: 2 },
  { kind: 'video', mimeType: 'video/VP8', clockRate: 90000 }
];

export function check(ok, status = 409, message = 'stale state') {
  if (!ok) throw Object.assign(new Error(message), { status });
}

function webRtc(router) {
  const ip = process.env.MEDIA_IP || '127.0.0.1';
  const announcedAddress = process.env.MEDIA_PUBLIC_IP || undefined;
  const portRange = { min: 41000, max: 41999 };
  return router.createWebRtcTransport({
    listenInfos: ['udp','tcp'].map(protocol => ({ protocol, ip, announcedAddress, portRange })),
    iceConsentTimeout: 15
  });
}

export class Room {
  constructor(router, transportFactory = webRtc) {
    this.router = router;
    this.transportFactory = transportFactory;
    this.members = new Map();
    this.pending = null;
    this.active = null;
  }

  close() {
    this.router.close();
    this.members.clear();
  }

  remove(member) {
    if (!member || this.members.get(member.id) !== member) return;
    this.members.delete(member.id);
    if (this.pending?.owner === member) this.stop('pending');
    if (this.active?.owner === member) this.stop('active');
    member.send?.close();
    member.recv?.close();
  }

  stop(slot) {
    const share = this[slot];
    this[slot] = null;
    share?.producer?.close();
  }

  expire(now) {
    for (const member of this.members.values()) {
      if (now - member.lastSeen > 30000) this.remove(member);
    }
    if (this.pending && this.pending.until <= now) this.stop('pending');
  }

  visible() {
    const result = [];
    for (const member of this.members.values()) {
      for (const [source, producer] of member.tracks) {
        if (!producer.closed) result.push({ source, id: producer.id, actor: member.id });
      }
    }
    if (this.active) result.push({ source: 'screen', id: this.active.producer.id, actor: this.active.owner.id });
    return result;
  }

  state(me) {
    return {
      members: Array.from(this.members.values(), m => ({ id: m.id, name: m.name, teacher: m.teacher })),
      requests: me.teacher ? Array.from(this.members.values()).filter(m => m.request)
        .map(m => ({ actor: m.id, request: m.request })) : undefined,
      request: me.request, rejected: me.rejected, hand: me.hand, handRejected: me.handRejected,
      hands: me.teacher ? [...this.members.values()].filter(m => m.hand)
        .map(m => ({ actor: m.id, hand: m.hand })) : undefined,
      allowed: [...me.allowed],
      grant: this.pending?.owner === me || me.teacher ? this.pending?.id : undefined,
      preparing: me.teacher ? this.pending?.owner.id : undefined,
      active: this.active?.id ?? null,
      producers: this.visible()
    };
  }

  async run({ actor, session, teacher, name, command: c }) {
    const now = Date.now();
    this.expire(now);
    let me = this.members.get(actor);
    if (c.action === 'join') {
      this.remove(me);
      me = { id: actor, name, session, teacher, lastSeen: now, connection: randomUUID(),
        allowed: new Set(teacher ? ['camera', 'mic'] : []), tracks: new Map(), consumers: new Map() };
      this.members.set(actor, me);
      return { connection: me.connection, rtpCapabilities: this.router.rtpCapabilities, iceServers: iceServers(actor) };
    }
    check(me && me.session === session && me.connection === c.connection, 403, 'join required');
    me.lastSeen = now;
    const target = this.members.get(c.target);
    const instructor = () => check(teacher, 403, 'teacher required');
    switch (c.action) {
      case 'state': return this.state(me);
      case 'iceServers': return { iceServers: iceServers(actor) };
      case 'leave':
        this.remove(me);
        return {};
      case 'kick':
        instructor();
        check(target && !target.teacher);
        this.remove(target);
        break;
      case 'raise':
        check(!teacher, 403);
        me.hand ??= randomUUID();
        me.handRejected = false;
        break;
      case 'withdraw':
        check(me.hand && c.hand === me.hand);
        delete me.hand;
        break;
      case 'resolveHand':
        instructor();
        check(target?.hand && target.hand === c.hand);
        check(Array.isArray(c.sources) && c.sources.every(s => ['mic','camera'].includes(s)), 400);
        delete target.hand;
        target.handRejected = !c.sources.length;
        for (const source of c.sources) target.allowed.add(source);
        break;
      case 'muteAll':
        instructor();
        for (const member of this.members.values()) {
          if (member.teacher) continue;
          member.allowed.delete('mic');
          member.tracks.get('mic')?.close();
        }
        break;
      case 'endCall':
        instructor();
        check(target && !target.teacher);
        target.allowed.clear();
        for (const producer of target.tracks.values()) producer.close();
        break;
      case 'request':
        check(!teacher && this.active?.owner !== me && this.pending?.owner !== me);
        me.request ??= randomUUID();
        me.rejected = false;
        break;
      case 'cancel':
        check(me.request && me.request === c.request);
        delete me.request;
        break;
      case 'reject':
        instructor();
        check(target?.request && target.request === c.request);
        delete target.request;
        target.rejected = true;
        break;
      case 'approve':
      case 'grant': {
        instructor();
        check(target && target !== this.active?.owner);
        if (c.action === 'approve') check(target.request && target.request === c.request);
        if (this.active) check(this.active.id === c.replace, 409, 'confirm current share');
        if (target === me) this.stop('pending');
        check(!this.pending);
        delete target.request;
        target.rejected = false;
        this.pending = { id: randomUUID(), owner: target, until: now + 60000 };
        break;
      }
      case 'stop': {
        const slot = this.pending?.id === c.grant ? 'pending' : 'active';
        const share = this[slot];
        check(share && share.id === c.grant);
        check(teacher || share.owner === me, 403);
        this.stop(slot);
        break;
      }
      case 'allow':
        instructor();
        check(target && !target.teacher && ['mic', 'camera'].includes(c.source) && typeof c.enabled === 'boolean', 400);
        if (c.enabled) target.allowed.add(c.source);
        else {
          target.allowed.delete(c.source);
          target.tracks.get(c.source)?.close();
        }
        break;
      case 'transport': {
        check(['send', 'recv'].includes(c.direction), 400);
        check(!me[c.direction]);
        const t = await this.transportFactory(this.router);
        me[c.direction] = t;
        t.on('dtlsstatechange', state => {
          if (['failed', 'closed'].includes(state)) this.remove(me);
        });
        t.on('icestatechange', state => {
          if (state === 'disconnected') this.remove(me);
        });
        return { id: t.id, iceParameters: t.iceParameters, iceCandidates: t.iceCandidates,
          dtlsParameters: t.dtlsParameters };
      }
      case 'connect': {
        check(['send', 'recv'].includes(c.direction) && me[c.direction] && c.dtlsParameters, 400);
        await me[c.direction].connect({ dtlsParameters: c.dtlsParameters });
        break;
      }
      case 'produce': {
        const share = c.source === 'screen' ? this.pending : null;
        if (c.source === 'screen') {
          check(share && share.owner === me && share.id === c.grant && !share.producer, 403, 'grant required');
        } else {
          check(me.allowed.has(c.source) && !me.tracks.has(c.source), 403, 'source not allowed');
        }
        check(me.send && c.rtpParameters, 400);
        const p = await me.send.produce({ kind: c.source === 'mic' ? 'audio' : 'video',
          rtpParameters: c.rtpParameters });
        if (share) {
          share.producer = p;
          p.observer.on('close', () => {
            if (this.pending === share) this.pending = null;
            if (this.active === share) this.active = null;
          });
        } else {
          me.tracks.set(c.source, p);
          p.observer.on('close', () => me.tracks.delete(c.source));
        }
        return { id: p.id };
      }
      case 'activate': {
        const next = this.pending;
        check(next && next.owner === me && next.id === c.grant && next.producer, 403);
        const stats = await next.producer.getStats();
        check(this.pending === next && next.until > Date.now() &&
          stats.some(s => s.type === 'inbound-rtp' && s.packetsReceived > 0), 409, 'waiting for RTP');
        this.stop('active');
        this.active = next;
        this.pending = null;
        break;
      }
      case 'consume': {
        check(this.visible().some(p => p.id === c.producerId && p.actor !== actor), 403);
        check(me.recv && c.rtpCapabilities && !me.consumers.has(c.producerId));
        const consumer = await me.recv.consume({ producerId: c.producerId, rtpCapabilities: c.rtpCapabilities, paused: true });
        me.consumers.set(c.producerId, consumer);
        consumer.observer.on('close', () => me.consumers.delete(c.producerId));
        return { id: consumer.id, producerId: consumer.producerId, kind: consumer.kind,
          rtpParameters: consumer.rtpParameters };
      }
      case 'resume': {
        const consumer = me.consumers.get(c.producerId);
        check(consumer && this.visible().some(p => p.id === c.producerId));
        await consumer.resume();
        break;
      }
      case 'unsubscribe':
        me.consumers.get(c.producerId)?.close();
        break;
      case 'unpublish':
        check(me.tracks.get(c.source)?.id === c.producerId && c.producerId);
        me.tracks.get(c.source).close();
        break;
      default: check(false, 400, 'unknown action');
    }
    return this.state(me);
  }
}
