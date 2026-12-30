import dgram from 'node:dgram';
import { pathToFileURL } from 'node:url';

export const MAGIC = Buffer.from('XDR1', 'ascii');
export const MSG_JOIN = 0x01;
export const MSG_JOIN_ACK = 0x02;
export const MSG_DATA = 0x03;
export const MSG_PING = 0x04;
export const MSG_PONG = 0x05;
export const MSG_LEAVE = 0x06;

export const ROOM_SIZE = 8;
export const MAC_SIZE = 6;
export const DATA_HEADER_SIZE = 21; // 4 magic + 1 type + 8 room + 4 ip + 2 srcPort + 2 dstPort
export const SUBNET_PREFIX = 0x0afa0000; // 10.250.0.0
export const SUBNET_BROADCAST = 0x0afa00ff; // 10.250.0.255
export const GLOBAL_BROADCAST = 0xffffffff; // 255.255.255.255

export const MAX_PORTS_PER_MEMBER = 64;
export const MAX_RATE_BUCKETS = 8192;
// A port that moved data this recently is in use and is not evicted to make room.
const ACTIVE_PORT_MS = 10_000;

const ROOM_REGEX = /^[A-Z0-9]{1,8}$/;

function parseRoom(buf, offset) {
  let end = offset + ROOM_SIZE;
  for (let i = offset; i < offset + ROOM_SIZE; i++) {
    if (buf[i] === 0) {
      end = i;
      for (let j = i + 1; j < offset + ROOM_SIZE; j++) {
        if (buf[j] !== 0) return null;
      }
      break;
    }
  }
  const room = buf.subarray(offset, end).toString('ascii');
  if (!ROOM_REGEX.test(room)) return null;
  return room;
}

function writeRoom(buf, offset, room) {
  buf.fill(0, offset, offset + ROOM_SIZE);
  buf.write(room, offset, ROOM_SIZE, 'ascii');
}

function macKey(buf, offset) {
  return buf.subarray(offset, offset + MAC_SIZE).toString('hex');
}

function endpointKey(rinfo) {
  return `${rinfo.address}:${rinfo.port}`;
}

// The app 0.6.0 numbers ports below 1024 as the host's (port + 10000), newer apps as
// the game's. This is the same port in the other numbering (port offset 0).
function aliasPort(port) {
  if (port > 0 && port < 1024) return port + 10_000;
  if (port >= 10_000 && port < 11_024) return port - 10_000;
  return null;
}

export function createRelayServer(options = {}) {
  const host = options.host ?? '0.0.0.0';
  const port = options.port ?? 30740;
  const ttlMs = options.ttlMs ?? 30_000;
  const sweepIntervalMs = options.sweepIntervalMs ?? Math.min(5_000, Math.max(50, Math.floor(ttlMs / 3)));
  const maxRooms = options.maxRooms ?? 256;
  const maxMembersPerRoom = options.maxMembersPerRoom ?? 16;
  const maxPayload = options.maxPayload ?? 1460;
  const rateLimitPerSec = options.rateLimitPerSec ?? 600;
  const nowFn = options.now ?? (() => Date.now());
  const log = options.log ?? (() => {});

  const socket = dgram.createSocket('udp4');

  // roomName -> { members: Map<macHex, Member>, ipToMac: Map<uint32, macHex>, endpoints: Map<epKey, macHex> }
  const rooms = new Map();
  // ip -> { windowStart, count }
  const rateBuckets = new Map();
  // ip -> number of members whose default endpoint is there
  const memberIps = new Map();
  let sweepTimer = null;

  function allowRate(address, now) {
    if (rateLimitPerSec <= 0) return true;
    let bucket = rateBuckets.get(address);
    if (!bucket || now - bucket.windowStart >= 1000) {
      // Re-inserting keeps Map order = window age: expired buckets are all at the front.
      rateBuckets.delete(address);
      for (const [ip, b] of rateBuckets) {
        if (now - b.windowStart < 1000) break;
        rateBuckets.delete(ip);
      }
      if (rateBuckets.size >= MAX_RATE_BUCKETS) {
        if (!memberIps.has(address)) return false;
        rateBuckets.delete(rateBuckets.keys().next().value);
      }
      bucket = { windowStart: now, count: 1 };
      rateBuckets.set(address, bucket);
      return true;
    }
    bucket.count += 1;
    return bucket.count <= rateLimitPerSec;
  }

  function safeSend(buf, portNum, address) {
    try {
      socket.send(buf, portNum, address, (err) => {
        if (err) {
          log(`systemlink-relay send error to ${address}:${portNum}: ${err.message}`);
        }
      });
    } catch (err) {
      log(`systemlink-relay send exception to ${address}:${portNum}: ${err.message}`);
    }
  }

  function setDefaultEndpoint(member, ep) {
    const prev = member.defaultEndpoint?.address;
    if (prev !== ep?.address) {
      if (prev !== undefined) {
        const left = memberIps.get(prev) - 1;
        if (left > 0) memberIps.set(prev, left);
        else memberIps.delete(prev);
      }
      if (ep) memberIps.set(ep.address, (memberIps.get(ep.address) ?? 0) + 1);
    }
    member.defaultEndpoint = ep;
  }

  function forgetEndpoints(room, member) {
    for (const epKey of member.endpointLastSeen.keys()) {
      if (room.endpoints.get(epKey) === member.mac) {
        room.endpoints.delete(epKey);
      }
    }
    member.endpointLastSeen.clear();
    member.ports.clear();
    setDefaultEndpoint(member, null);
  }

  function removeMember(roomName, room, mac) {
    const member = room.members.get(mac);
    if (!member) return;
    room.members.delete(mac);
    room.ipToMac.delete(member.ipv4);
    forgetEndpoints(room, member);
    if (room.members.size === 0) {
      rooms.delete(roomName);
    }
  }

  function allocateSlot(room) {
    for (let slot = 2; slot <= 254; slot++) {
      const ip = (SUBNET_PREFIX | slot) >>> 0;
      if (!room.ipToMac.has(ip)) return ip;
    }
    return 0;
  }

  function isEndpointReferenced(member, epKey) {
    if (member.defaultEndpoint && endpointKey(member.defaultEndpoint) === epKey) {
      return true;
    }
    for (const ep of member.ports.values()) {
      if (endpointKey(ep) === epKey) return true;
    }
    return false;
  }

  function dropEndpoint(room, member, epKey) {
    member.endpointLastSeen.delete(epKey);
    if (room.endpoints.get(epKey) === member.mac) {
      room.endpoints.delete(epKey);
    }
  }

  // Drops the least recently used port, preferring those that are not moving data.
  function evictPort(room, member, keepPort, now) {
    let victim = null;
    let victimActive = true;
    let victimUsedAt = Infinity;
    for (const [port, ep] of member.ports) {
      if (port === keepPort) continue;
      const active = now - ep.dataAt < ACTIVE_PORT_MS;
      if (active === victimActive ? ep.usedAt < victimUsedAt : !active) {
        victim = port;
        victimActive = active;
        victimUsedAt = ep.usedAt;
      }
    }
    if (victim === null) return;
    const epKey = endpointKey(member.ports.get(victim));
    member.ports.delete(victim);
    if (!isEndpointReferenced(member, epKey)) dropEndpoint(room, member, epKey);
  }

  function bindEndpoint(room, member, bindPort, rinfo, now, isData = false) {
    const ep = { address: rinfo.address, port: rinfo.port };
    const key = endpointKey(rinfo);
    let replacedKey = null;
    if (bindPort > 0) {
      const prev = member.ports.get(bindPort);
      if (prev) {
        const prevKey = endpointKey(prev);
        if (prevKey !== key) replacedKey = prevKey;
      }
      const dataAt = isData ? now : (prev?.dataAt ?? -Infinity);
      member.ports.set(bindPort, { ...ep, usedAt: now, dataAt });
      if (member.ports.size > MAX_PORTS_PER_MEMBER) evictPort(room, member, bindPort, now);
    }
    if (bindPort === 0 || !member.defaultEndpoint) {
      if (member.defaultEndpoint) {
        const prevDefKey = endpointKey(member.defaultEndpoint);
        if (prevDefKey !== key) replacedKey = replacedKey || prevDefKey;
      }
      setDefaultEndpoint(member, ep);
    }
    room.endpoints.set(key, member.mac);
    member.endpointLastSeen.set(key, now);

    // Drop superseded endpoint key if no port/default still points to it.
    if (replacedKey && !isEndpointReferenced(member, replacedKey)) {
      dropEndpoint(room, member, replacedKey);
    }

    // Cap ephemeral endpoints per member (e.g. one-shot QoS probe sockets).
    if (member.endpointLastSeen.size > 64) {
      const referenced = new Set(Array.from(member.ports.values(), endpointKey));
      if (member.defaultEndpoint) referenced.add(endpointKey(member.defaultEndpoint));
      for (const [epKey, seenAt] of member.endpointLastSeen.entries()) {
        if (epKey === key || referenced.has(epKey)) continue;
        if (now - seenAt > Math.min(ttlMs, 5_000) || member.endpointLastSeen.size > 64) {
          dropEndpoint(room, member, epKey);
        }
      }
    }
  }

  function findSender(room, rinfo) {
    const mac = room.endpoints.get(endpointKey(rinfo));
    if (mac) {
      return room.members.get(mac) ?? null;
    }
    // Fallback for sockets (e.g. ephemeral QoS probe) from the same IP when unambiguous.
    let match = null;
    for (const member of room.members.values()) {
      if (member.defaultEndpoint && member.defaultEndpoint.address === rinfo.address) {
        if (match) return null; // Ambiguous behind shared NAT
        match = member;
      }
    }
    return match;
  }

  function handleJoin(msg, rinfo, now) {
    if (msg.length < 19) return;
    const roomName = parseRoom(msg, 5);
    if (!roomName) return;
    const mac = macKey(msg, 13);
    const bindPort = msg.length >= 21 ? msg.readUInt16BE(19) : 0;

    let room = rooms.get(roomName);
    if (!room) {
      if (rooms.size >= maxRooms) return;
      room = { members: new Map(), ipToMac: new Map(), endpoints: new Map() };
      rooms.set(roomName, room);
    }

    let member = room.members.get(mac);
    if (!member) {
      if (room.members.size >= maxMembersPerRoom) return;
      const ipv4 = allocateSlot(room);
      if (ipv4 === 0) return;
      member = {
        mac,
        ipv4,
        ports: new Map(),
        defaultEndpoint: null,
        endpointLastSeen: new Map(),
        lastSeen: now,
      };
      room.members.set(mac, member);
      room.ipToMac.set(ipv4, mac);
    } else if (member.defaultEndpoint && member.defaultEndpoint.address !== rinfo.address) {
      // Reject active cross-IP MAC hijacking while still permitting roaming after idle.
      if (now - member.lastSeen < Math.min(ttlMs, 10_000)) return;
      // Roamed: nothing bound on the old network is reachable any more.
      forgetEndpoints(room, member);
    }

    member.lastSeen = now;
    bindEndpoint(room, member, bindPort, rinfo, now);

    const ack = Buffer.alloc(18);
    MAGIC.copy(ack, 0);
    ack[4] = MSG_JOIN_ACK;
    writeRoom(ack, 5, roomName);
    ack.writeUInt32BE(member.ipv4 >>> 0, 13);
    ack[17] = Math.min(255, room.members.size);
    safeSend(ack, rinfo.port, rinfo.address);
  }

  function targetEndpoint(target, dstPort, now) {
    const bound = target.ports.get(dstPort) ?? target.ports.get(aliasPort(dstPort));
    if (!bound) return target.defaultEndpoint;
    bound.usedAt = now;
    bound.dataAt = now;
    return bound;
  }

  function handleData(msg, rinfo, now) {
    if (msg.length < DATA_HEADER_SIZE) return;
    const payloadLen = msg.length - DATA_HEADER_SIZE;
    if (payloadLen > maxPayload) return;

    const roomName = parseRoom(msg, 5);
    if (!roomName) return;
    const room = rooms.get(roomName);
    if (!room) return;

    const sender = findSender(room, rinfo);
    if (!sender) return;

    const dstIpv4 = msg.readUInt32BE(13);
    const srcPort = msg.readUInt16BE(17);
    const dstPort = msg.readUInt16BE(19);

    sender.lastSeen = now;
    bindEndpoint(room, sender, srcPort, rinfo, now, true);

    // Rewrite bytes [13..16] to sender's virtual IPv4.
    const out = Buffer.from(msg);
    out.writeUInt32BE(sender.ipv4 >>> 0, 13);

    const isBroadcast = dstIpv4 === GLOBAL_BROADCAST || dstIpv4 === SUBNET_BROADCAST;
    if (isBroadcast) {
      for (const target of room.members.values()) {
        if (target.mac === sender.mac) continue;
        const ep = targetEndpoint(target, dstPort, now);
        if (ep) {
          safeSend(out, ep.port, ep.address);
        }
      }
      return;
    }

    const targetMac = room.ipToMac.get(dstIpv4);
    if (!targetMac) return;
    const target = room.members.get(targetMac);
    if (!target) return;
    const ep = targetEndpoint(target, dstPort, now);
    if (ep) {
      safeSend(out, ep.port, ep.address);
    }
  }

  function handlePing(msg, rinfo) {
    if (msg.length < 13) return;
    const pong = Buffer.alloc(13);
    MAGIC.copy(pong, 0);
    pong[4] = MSG_PONG;
    msg.copy(pong, 5, 5, 13);
    safeSend(pong, rinfo.port, rinfo.address);
  }

  function handleLeave(msg, rinfo) {
    if (msg.length < 19) return;
    const roomName = parseRoom(msg, 5);
    if (!roomName) return;
    const room = rooms.get(roomName);
    if (!room) return;
    const mac = macKey(msg, 13);
    const member = room.members.get(mac);
    if (!member) return;
    const fromOwnedEndpoint = room.endpoints.get(endpointKey(rinfo)) === mac;
    const fromOwnerIp = member.defaultEndpoint && member.defaultEndpoint.address === rinfo.address;
    if (!fromOwnedEndpoint && !fromOwnerIp) {
      return;
    }
    removeMember(roomName, room, mac);
  }

  function sweepExpired() {
    const now = nowFn();
    for (const [roomName, room] of rooms.entries()) {
      for (const [mac, member] of room.members.entries()) {
        if (now - member.lastSeen > ttlMs) {
          removeMember(roomName, room, mac);
          continue;
        }
        // Live sockets re-JOIN every 5 s; a port silent for a whole TTL was closed.
        for (const [port, ep] of member.ports) {
          if (now - ep.usedAt > ttlMs) member.ports.delete(port);
        }
        // Evict stale ephemeral endpoints that are no longer active port bindings.
        for (const [epKey, seenAt] of member.endpointLastSeen.entries()) {
          if (now - seenAt > ttlMs && !isEndpointReferenced(member, epKey)) {
            dropEndpoint(room, member, epKey);
          }
        }
      }
    }
    for (const [ip, bucket] of rateBuckets.entries()) {
      if (now - bucket.windowStart >= 2000) {
        rateBuckets.delete(ip);
      }
    }
  }

  socket.on('message', (msg, rinfo) => {
    const now = nowFn();
    if (!allowRate(rinfo.address, now)) return;
    if (msg.length < 5) return;
    if (msg[0] !== 0x58 || msg[1] !== 0x44 || msg[2] !== 0x52 || msg[3] !== 0x31) return;

    switch (msg[4]) {
      case MSG_JOIN:
        handleJoin(msg, rinfo, now);
        break;
      case MSG_DATA:
        handleData(msg, rinfo, now);
        break;
      case MSG_PING:
        handlePing(msg, rinfo);
        break;
      case MSG_LEAVE:
        handleLeave(msg, rinfo);
        break;
      default:
        break;
    }
  });

  let started = false;
  let startupReject = null;
  let startupOnListening = null;
  socket.on('error', (err) => {
    if (!started && startupReject) {
      const reject = startupReject;
      const onListening = startupOnListening;
      startupReject = null;
      startupOnListening = null;
      if (onListening) {
        socket.off('listening', onListening);
      }
      reject(err);
      return;
    }
    log(`systemlink-relay socket error: ${err.message}`);
  });

  return {
    socket,
    start() {
      return new Promise((resolve, reject) => {
        startupReject = reject;
        const onListening = () => {
          started = true;
          startupReject = null;
          startupOnListening = null;
          sweepTimer = setInterval(sweepExpired, sweepIntervalMs);
          if (typeof sweepTimer.unref === 'function') {
            sweepTimer.unref();
          }
          const addr = socket.address();
          log(`systemlink-relay listening on ${addr.address}:${addr.port}`);
          resolve(addr);
        };
        startupOnListening = onListening;
        socket.once('listening', onListening);
        socket.bind(port, host);
      });
    },
    stop() {
      if (sweepTimer) {
        clearInterval(sweepTimer);
        sweepTimer = null;
      }
      return new Promise((resolve) => {
        socket.close(() => resolve());
      });
    },
    address() {
      return socket.address();
    },
    stats() {
      let members = 0;
      for (const room of rooms.values()) {
        members += room.members.size;
      }
      return { rooms: rooms.size, members };
    },
    endpointCounts() {
      let ports = 0;
      let endpoints = 0;
      for (const room of rooms.values()) {
        endpoints += room.endpoints.size;
        for (const member of room.members.values()) ports += member.ports.size;
      }
      return { ports, endpoints };
    },
    sweepExpired,
  };
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
if (isMain) {
  const host = process.env.HOST || '0.0.0.0';
  const port = Number.parseInt(process.env.PORT || '30740', 10);
  const server = createRelayServer({
    host,
    port,
    log: (line) => console.log(line),
  });
  await server.start();
  const shutdown = async () => {
    await server.stop();
    process.exit(0);
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
}
