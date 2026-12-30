import test from 'node:test';
import assert from 'node:assert/strict';
import dgram from 'node:dgram';
import {
  createRelayServer,
  MAGIC,
  MSG_JOIN,
  MSG_JOIN_ACK,
  MSG_DATA,
  MSG_PING,
  MSG_PONG,
  MSG_LEAVE,
  SUBNET_BROADCAST,
  GLOBAL_BROADCAST,
  MAX_PORTS_PER_MEMBER,
  MAX_RATE_BUCKETS,
} from './server.mjs';

function makeRoomBuf(room) {
  const b = Buffer.alloc(8, 0);
  b.write(room, 0, 8, 'ascii');
  return b;
}

function encodeJoin(room, macBytes, bindPort = null) {
  const buf = Buffer.alloc(bindPort === null ? 19 : 21);
  MAGIC.copy(buf, 0);
  buf[4] = MSG_JOIN;
  makeRoomBuf(room).copy(buf, 5);
  Buffer.from(macBytes).copy(buf, 13);
  if (bindPort !== null) buf.writeUInt16BE(bindPort, 19);
  return buf;
}

function encodeData(room, dstIp, srcPort, dstPort, payload) {
  const p = Buffer.from(payload);
  const buf = Buffer.alloc(21 + p.length);
  MAGIC.copy(buf, 0);
  buf[4] = MSG_DATA;
  makeRoomBuf(room).copy(buf, 5);
  buf.writeUInt32BE(dstIp >>> 0, 13);
  buf.writeUInt16BE(srcPort, 17);
  buf.writeUInt16BE(dstPort, 19);
  p.copy(buf, 21);
  return buf;
}

function encodePing(token) {
  const buf = Buffer.alloc(13);
  MAGIC.copy(buf, 0);
  buf[4] = MSG_PING;
  Buffer.from(token).copy(buf, 5, 0, 8);
  return buf;
}

function encodeLeave(room, macBytes) {
  const buf = Buffer.alloc(19);
  MAGIC.copy(buf, 0);
  buf[4] = MSG_LEAVE;
  makeRoomBuf(room).copy(buf, 5);
  Buffer.from(macBytes).copy(buf, 13);
  return buf;
}

function createClient() {
  const sock = dgram.createSocket('udp4');
  const queue = [];
  const waiters = [];
  sock.on('message', (msg, rinfo) => {
    if (waiters.length > 0) {
      const { resolve, timer } = waiters.shift();
      clearTimeout(timer);
      resolve({ msg, rinfo });
    } else {
      queue.push({ msg, rinfo });
    }
  });
  return {
    sock,
    bind() {
      return new Promise((resolve) => sock.bind(0, '127.0.0.1', resolve));
    },
    send(buf, port) {
      return new Promise((resolve, reject) =>
        sock.send(buf, port, '127.0.0.1', (err) => (err ? reject(err) : resolve())),
      );
    },
    recv(timeoutMs = 1000) {
      if (queue.length > 0) return Promise.resolve(queue.shift());
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          const idx = waiters.findIndex((w) => w.timer === timer);
          if (idx >= 0) waiters.splice(idx, 1);
          reject(new Error(`recv timeout after ${timeoutMs}ms`));
        }, timeoutMs);
        waiters.push({ resolve, reject, timer });
      });
    },
    async expectNoMessage(waitMs = 120) {
      try {
        await this.recv(waitMs);
        assert.fail('Expected no message, but received one');
      } catch (err) {
        if (!String(err.message).startsWith('recv timeout')) throw err;
      }
    },
    close() {
      return new Promise((resolve) => sock.close(resolve));
    },
  };
}

test('JOIN/ACK allocates stable virtual IPs and peer counts', async () => {
  const server = createRelayServer({ host: '127.0.0.1', port: 0 });
  const { port } = await server.start();
  const a = createClient();
  const b = createClient();
  await a.bind();
  await b.bind();
  try {
    await a.send(encodeJoin('HALO3', [0x02, 0x22, 0x48, 0x00, 0x00, 0x01]), port);
    const ackA = (await a.recv()).msg;
    assert.equal(ackA.length, 18);
    assert.equal(ackA[4], MSG_JOIN_ACK);
    const ipA = ackA.readUInt32BE(13);
    assert.equal(ipA, 0x0afa0002);
    assert.equal(ackA[17], 1);

    await b.send(encodeJoin('HALO3', [0x02, 0x22, 0x48, 0x00, 0x00, 0x02], 3074), port);
    const ackB = (await b.recv()).msg;
    const ipB = ackB.readUInt32BE(13);
    assert.equal(ipB, 0x0afa0003);
    assert.equal(ackB[17], 2);

    // Re-joining with same MAC returns the same virtual IP.
    await a.send(encodeJoin('HALO3', [0x02, 0x22, 0x48, 0x00, 0x00, 0x01], 3074), port);
    const ackA2 = (await a.recv()).msg;
    assert.equal(ackA2.readUInt32BE(13), ipA);
    assert.equal(ackA2[17], 2);
  } finally {
    await a.close();
    await b.close();
    await server.stop();
  }
});

test('multi-port NAT routing, broadcast no-echo, and unicast delivery', async () => {
  const server = createRelayServer({ host: '127.0.0.1', port: 0 });
  const { port } = await server.start();
  const aCtrl = createClient();
  const aGame = createClient();
  const bCtrl = createClient();
  const bGame = createClient();
  const bQos = createClient();
  await Promise.all([aCtrl.bind(), aGame.bind(), bCtrl.bind(), bGame.bind(), bQos.bind()]);
  try {
    const macA = [0x02, 0x22, 0x48, 0xaa, 0x00, 0x01];
    const macB = [0x02, 0x22, 0x48, 0xbb, 0x00, 0x02];

    await aCtrl.send(encodeJoin('ROOM42', macA, 0), port);
    const ipA = (await aCtrl.recv()).msg.readUInt32BE(13);
    await aGame.send(encodeJoin('ROOM42', macA, 3074), port);
    await aGame.recv();

    await bCtrl.send(encodeJoin('ROOM42', macB, 0), port);
    const ipB = (await bCtrl.recv()).msg.readUInt32BE(13);
    await bGame.send(encodeJoin('ROOM42', macB, 3074), port);
    await bGame.recv();
    await bQos.send(encodeJoin('ROOM42', macB, 13074), port);
    await bQos.recv();

    // Broadcast from A's game socket to dst_port 3074 -> reaches B's game socket, not A or B's QoS socket.
    await aGame.send(encodeData('ROOM42', GLOBAL_BROADCAST, 3074, 3074, 'hello-bcast'), port);
    const gotB = (await bGame.recv()).msg;
    assert.equal(gotB[4], MSG_DATA);
    assert.equal(gotB.readUInt32BE(13), ipA);
    assert.equal(gotB.readUInt16BE(17), 3074);
    assert.equal(gotB.readUInt16BE(19), 3074);
    assert.equal(gotB.subarray(21).toString('utf8'), 'hello-bcast');
    await aGame.expectNoMessage(80);
    await bQos.expectNoMessage(80);

    // Subnet broadcast (10.250.0.255) also reaches B.
    await aGame.send(encodeData('ROOM42', SUBNET_BROADCAST, 3074, 3074, 'subnet-bcast'), port);
    const gotB2 = (await bGame.recv()).msg;
    assert.equal(gotB2.subarray(21).toString('utf8'), 'subnet-bcast');

    // Unicast from A to B's QoS port 13074 -> routes specifically to bQos socket.
    await aGame.send(encodeData('ROOM42', ipB, 3074, 13074, 'qos-probe'), port);
    const gotQos = (await bQos.recv()).msg;
    assert.equal(gotQos.readUInt32BE(13), ipA);
    assert.equal(gotQos.readUInt16BE(19), 13074);
    assert.equal(gotQos.subarray(21).toString('utf8'), 'qos-probe');
    await bGame.expectNoMessage(80);
  } finally {
    await Promise.all([aCtrl.close(), aGame.close(), bCtrl.close(), bGame.close(), bQos.close()]);
    await server.stop();
  }
});

test('cross-room isolation prevents leakage between rooms', async () => {
  const server = createRelayServer({ host: '127.0.0.1', port: 0 });
  const { port } = await server.start();
  const a = createClient();
  const b = createClient();
  await Promise.all([a.bind(), b.bind()]);
  try {
    await a.send(encodeJoin('ALPHA1', [0x02, 0x00, 0x00, 0x00, 0x00, 0x01], 3074), port);
    await a.recv();
    await b.send(encodeJoin('BETA22', [0x02, 0x00, 0x00, 0x00, 0x00, 0x02], 3074), port);
    await b.recv();

    await a.send(encodeData('ALPHA1', GLOBAL_BROADCAST, 3074, 3074, 'secret'), port);
    await b.expectNoMessage(100);
  } finally {
    await Promise.all([a.close(), b.close()]);
    await server.stop();
  }
});

test('PING/PONG echoes 8-byte token', async () => {
  const server = createRelayServer({ host: '127.0.0.1', port: 0 });
  const { port } = await server.start();
  const c = createClient();
  await c.bind();
  try {
    const token = Buffer.from([1, 2, 3, 4, 5, 6, 7, 8]);
    await c.send(encodePing(token), port);
    const pong = (await c.recv()).msg;
    assert.equal(pong.length, 13);
    assert.equal(pong[4], MSG_PONG);
    assert.deepEqual(pong.subarray(5, 13), token);
  } finally {
    await c.close();
    await server.stop();
  }
});

test('LEAVE removes member immediately', async () => {
  const server = createRelayServer({ host: '127.0.0.1', port: 0 });
  const { port } = await server.start();
  const a = createClient();
  const b = createClient();
  await Promise.all([a.bind(), b.bind()]);
  try {
    const macA = [0x02, 0x11, 0x22, 0x33, 0x44, 0x55];
    const macB = [0x02, 0x11, 0x22, 0x33, 0x44, 0x66];
    await a.send(encodeJoin('BYE99', macA, 3074), port);
    await a.recv();
    await b.send(encodeJoin('BYE99', macB, 3074), port);
    await b.recv();
    assert.equal(server.stats().members, 2);

    await b.send(encodeLeave('BYE99', macB), port);
    // Allow UDP leave to process
    await new Promise((r) => setTimeout(r, 40));
    assert.equal(server.stats().members, 1);

    await a.send(encodeData('BYE99', GLOBAL_BROADCAST, 3074, 3074, 'after-leave'), port);
    await b.expectNoMessage(100);
  } finally {
    await Promise.all([a.close(), b.close()]);
    await server.stop();
  }
});

test('TTL expiry evicts inactive members and cleans up empty rooms', async () => {
  let fakeNow = 1_000_000;
  const server = createRelayServer({
    host: '127.0.0.1',
    port: 0,
    ttlMs: 200,
    sweepIntervalMs: 50,
    now: () => fakeNow,
  });
  const { port } = await server.start();
  const a = createClient();
  await a.bind();
  try {
    await a.send(encodeJoin('TTL01', [0x02, 0x99, 0x88, 0x77, 0x66, 0x55], 3074), port);
    await a.recv();
    assert.deepEqual(server.stats(), { rooms: 1, members: 1 });

    fakeNow += 250;
    server.sweepExpired();
    assert.deepEqual(server.stats(), { rooms: 0, members: 0 });
  } finally {
    await a.close();
    await server.stop();
  }
});

test('runtime socket error after startup is logged instead of crashing process', async () => {
  const logs = [];
  const server = createRelayServer({
    host: '127.0.0.1',
    port: 0,
    log: (line) => logs.push(line),
  });
  await server.start();
  try {
    server.socket.emit('error', new Error('simulated ENOBUFS'));
    assert.ok(logs.some((l) => l.includes('simulated ENOBUFS')));
  } finally {
    await server.stop();
  }
});

test('cross-IP LEAVE spoofing and active MAC hijacking are rejected while idle roaming succeeds', async () => {
  let fakeNow = 2_000_000;
  const server = createRelayServer({
    host: '127.0.0.1',
    port: 0,
    ttlMs: 30_000,
    now: () => fakeNow,
  });
  await server.start();
  try {
    const macA = [0x02, 0xaa, 0xbb, 0xcc, 0xdd, 0x01];
    // Legitimate join from IP 198.51.100.10.
    server.socket.emit('message', encodeJoin('SEC01', macA, 3074), {
      address: '198.51.100.10',
      port: 40001,
    });
    assert.deepEqual(server.stats(), { rooms: 1, members: 1 });

    // Spoofed LEAVE from another IP must be ignored.
    server.socket.emit('message', encodeLeave('SEC01', macA), {
      address: '203.0.113.99',
      port: 55555,
    });
    assert.deepEqual(server.stats(), { rooms: 1, members: 1 });

    // Active cross-IP JOIN with same MAC within 10s must not hijack (leaving from attacker IP still fails).
    fakeNow += 2_000;
    server.socket.emit('message', encodeJoin('SEC01', macA, 3074), {
      address: '203.0.113.99',
      port: 55556,
    });
    server.socket.emit('message', encodeLeave('SEC01', macA), {
      address: '203.0.113.99',
      port: 55556,
    });
    assert.deepEqual(server.stats(), { rooms: 1, members: 1 });

    // After >10s idle (within TTL), legitimate roaming to a new IP succeeds and can leave cleanly.
    fakeNow += 11_000;
    server.socket.emit('message', encodeJoin('SEC01', macA, 3074), {
      address: '203.0.113.50',
      port: 41000,
    });
    server.socket.emit('message', encodeLeave('SEC01', macA), {
      address: '203.0.113.50',
      port: 41000,
    });
    assert.deepEqual(server.stats(), { rooms: 0, members: 0 });
  } finally {
    await server.stop();
  }
});

const MAC_A = [0x02, 0xaa, 0xbb, 0xcc, 0xdd, 0x02];
const MAC_B = [0x02, 0xaa, 0xbb, 0xcc, 0xdd, 0x03];

// Drives the server without the network: injects datagrams and records what it sends.
async function fakeRelay(options = {}) {
  const clock = { now: 3_000_000 };
  const server = createRelayServer({ host: '127.0.0.1', port: 0, now: () => clock.now, ...options });
  await server.start();
  const sent = [];
  server.socket.send = (buf, port, address) => sent.push({ buf, to: `${address}:${port}` });
  const emit = (msg, from) => {
    const [address, port] = from.split(':');
    server.socket.emit('message', msg, { address, port: Number(port) });
  };
  const join = (mac, from, bindPort = 0) => emit(encodeJoin('CAP01', mac, bindPort), from);
  const data = (from, dstIp, srcPort, dstPort) => {
    sent.length = 0;
    emit(encodeData('CAP01', dstIp, srcPort, dstPort, 'x'), from);
    return sent.map((p) => p.to);
  };
  return { server, clock, sent, emit, join, data };
}

const IP_A = 0x0afa0002;
const IP_B = 0x0afa0003;

test('ephemeral endpoints are capped with port > 0 and port 0, and stale ones swept', async () => {
  const { server, clock, join } = await fakeRelay({ rateLimitPerSec: 10_000 });
  try {
    join(MAC_A, '198.51.100.20:40000', 3074);
    for (let i = 1; i <= 90; i++) {
      clock.now += 50;
      join(MAC_A, `198.51.100.20:${50000 + i}`, 0);
    }
    assert.deepEqual(server.endpointCounts(), { ports: 1, endpoints: 2 });
    for (let i = 1; i <= 90; i++) {
      clock.now += 50;
      join(MAC_A, `198.51.100.20:${51000 + i}`, 20000 + i);
    }
    const counts = server.endpointCounts();
    assert.equal(counts.ports, MAX_PORTS_PER_MEMBER);
    assert.ok(counts.endpoints <= MAX_PORTS_PER_MEMBER + 1, `${counts.endpoints} endpoints`);

    // Ports that stopped being refreshed expire while the member stays.
    clock.now += 20_000;
    join(MAC_A, '198.51.100.20:40000', 3074);
    clock.now += 20_000;
    join(MAC_A, '198.51.100.20:50090', 0);
    server.sweepExpired();
    assert.deepEqual(server.endpointCounts(), { ports: 1, endpoints: 2 });
  } finally {
    await server.stop();
  }
});

test('the port cap never drops a port carrying traffic', async () => {
  const { server, clock, join, data } = await fakeRelay({ rateLimitPerSec: 10_000 });
  try {
    join(MAC_A, '198.51.100.20:40000');
    join(MAC_A, '198.51.100.20:40001', 3074); // receives only
    join(MAC_A, '198.51.100.20:40002', 3075); // sends only
    join(MAC_B, '198.51.100.30:41000');
    join(MAC_B, '198.51.100.30:41001', 3074);
    data('198.51.100.20:40002', IP_B, 3075, 3074);
    data('198.51.100.30:41001', IP_A, 3074, 3074);
    for (let i = 1; i <= 90; i++) {
      clock.now += 50;
      join(MAC_A, `198.51.100.20:${51000 + i}`, 20000 + i);
    }
    assert.deepEqual(data('198.51.100.30:41001', IP_A, 3074, 3074), ['198.51.100.20:40001']);
    assert.deepEqual(data('198.51.100.30:41001', IP_A, 3074, 3075), ['198.51.100.20:40002']);
  } finally {
    await server.stop();
  }
});

test('roaming with a bound port moves every endpoint to the new IP', async () => {
  const { server, clock, emit, join, data } = await fakeRelay();
  try {
    join(MAC_A, '198.51.100.20:40000');
    join(MAC_A, '198.51.100.20:40001', 3074);
    join(MAC_B, '198.51.100.30:41000', 3074);
    clock.now += 11_000;
    join(MAC_A, '203.0.113.50:42001', 3074);
    assert.deepEqual(data('198.51.100.30:41000', IP_A, 3074, 3074), ['203.0.113.50:42001']);
    assert.deepEqual(data('198.51.100.30:41000', IP_A, 3074, 9), ['203.0.113.50:42001']);
    emit(encodeLeave('CAP01', MAC_A), '198.51.100.20:40000');
    assert.equal(server.stats().members, 2);
    // Still protected against takeover once it is active on the new IP.
    join(MAC_A, '198.51.100.20:40001', 3074);
    assert.deepEqual(data('198.51.100.30:41000', IP_A, 3074, 3074), ['203.0.113.50:42001']);
  } finally {
    await server.stop();
  }
});

test('mixed room: guest and host port numbering reach each other both ways', async () => {
  const { server, join, data } = await fakeRelay();
  try {
    // A is 0.6.0 (host ports), B is the new app (guest ports).
    join(MAC_A, '198.51.100.20:40000');
    join(MAC_A, '198.51.100.20:40001', 11000);
    join(MAC_B, '198.51.100.30:41000');
    join(MAC_B, '198.51.100.30:41001', 1000);
    assert.deepEqual(data('198.51.100.30:41001', IP_A, 1000, 1000), ['198.51.100.20:40001']);
    assert.deepEqual(data('198.51.100.20:40001', IP_B, 11000, 11000), ['198.51.100.30:41001']);
    assert.deepEqual(data('198.51.100.20:40001', GLOBAL_BROADCAST, 11000, 11000), ['198.51.100.30:41001']);
    assert.deepEqual(data('198.51.100.30:41001', GLOBAL_BROADCAST, 1000, 1000), ['198.51.100.20:40001']);
    // Outside the shifted range there is no alias: control socket.
    assert.deepEqual(data('198.51.100.30:41001', IP_A, 1000, 11024), ['198.51.100.20:40000']);
  } finally {
    await server.stop();
  }
});

test('full rate table keeps serving room members and refuses only newcomers', async () => {
  const { server, clock, emit, join, sent } = await fakeRelay();
  try {
    join(MAC_A, '198.51.100.20:40000');
    clock.now += 1_100;
    for (let i = 0; i < MAX_RATE_BUCKETS; i++) emit(encodePing([0, 0, 0, 0, 0, 0, 0, 0]), `ip-${i}:1`);
    sent.length = 0;
    emit(encodePing([0, 0, 0, 0, 0, 0, 0, 0]), 'newcomer:1');
    assert.equal(sent.length, 0);
    join(MAC_A, '198.51.100.20:40000');
    assert.equal(sent.length, 1);
    // Expired buckets make room again.
    clock.now += 1_100;
    emit(encodePing([0, 0, 0, 0, 0, 0, 0, 0]), 'newcomer:1');
    assert.equal(sent.length, 2);
  } finally {
    await server.stop();
  }
});

test('failed start cleans up listening listener on bind error', async () => {
  const occupied = dgram.createSocket('udp4');
  await new Promise((resolve) => occupied.bind(0, '127.0.0.1', resolve));
  const busyPort = occupied.address().port;
  const server = createRelayServer({ host: '127.0.0.1', port: busyPort });
  try {
    await assert.rejects(() => server.start());
    assert.equal(server.socket.listenerCount('listening'), 0);
  } finally {
    await new Promise((resolve) => occupied.close(() => resolve()));
    await server.stop().catch(() => {});
  }
});
