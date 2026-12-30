import test from "node:test";
import assert from "node:assert/strict";
import worker, {
  MAX_BODY_BYTES,
  MAX_PEERS_PER_ROOM,
  PEER_RATE_LIMIT_MAX_REQUESTS,
  RATE_LIMIT_MAX_REQUESTS,
  ROOM_CODE_REGEX,
  ROOM_TTL_SEC,
  RoomDurableObject,
  resetRateLimiter,
  MAX_RATE_BUCKETS,
  checkIpRateLimit,
  checkPeerRateLimit,
  generateToken,
  rateBucketSizes,
} from "./worker.js";

/** Minimal in-memory SQLite-like adapter tailored to RoomDurableObject's SQL queries. */
function createMockSqlStorage() {
  let roomMeta = null;
  const peers = [];
  const signals = [];
  let nextSeq = 0;

  return {
    exec(query, ...params) {
      const q = query.replace(/\s+/g, " ").trim();
      if (q.startsWith("CREATE TABLE")) {
        return [];
      }
      if (q.startsWith("SELECT expires_at FROM room_meta")) {
        return roomMeta ? [{ expires_at: roomMeta.expires_at }] : [];
      }
      if (q.startsWith("SELECT room_code, next_octet FROM room_meta")) {
        return roomMeta ? [{ room_code: roomMeta.room_code, next_octet: roomMeta.next_octet }] : [];
      }
      if (q.startsWith("SELECT room_code FROM room_meta")) {
        return roomMeta ? [{ room_code: roomMeta.room_code }] : [];
      }
      if (q.startsWith("SELECT seq FROM room_meta")) {
        return roomMeta ? [{ seq: roomMeta.seq }] : [];
      }
      if (q.startsWith("INSERT INTO room_meta")) {
        roomMeta = {
          room_code: params[0],
          next_octet: 2,
          seq: 0,
          expires_at: params[1],
        };
        return [];
      }
      if (q.startsWith("UPDATE room_meta SET expires_at = ?")) {
        if (roomMeta) roomMeta.expires_at = params[0];
        return [];
      }
      if (q.startsWith("UPDATE room_meta SET next_octet = ?")) {
        if (roomMeta) roomMeta.next_octet = params[0];
        return [];
      }
      if (q.startsWith("UPDATE room_meta SET seq = ?")) {
        if (roomMeta) roomMeta.seq = params[0];
        return [];
      }
      if (q.startsWith("DELETE FROM room_meta")) {
        roomMeta = null;
        return [];
      }
      if (q.startsWith("DELETE FROM peers WHERE peer_id = ?")) {
        const idx = peers.findIndex((p) => p.peer_id === params[0]);
        if (idx >= 0) peers.splice(idx, 1);
        return [];
      }
      if (q.startsWith("DELETE FROM peers")) {
        peers.length = 0;
        return [];
      }
      if (q.startsWith("DELETE FROM signals WHERE from_peer = ? OR to_peer = ? OR to_peer = ?")) {
        for (let i = signals.length - 1; i >= 0; i--) {
          if (
            signals[i].from_peer === params[0] ||
            signals[i].to_peer === params[1] ||
            signals[i].to_peer === params[2]
          ) {
            signals.splice(i, 1);
          }
        }
        return [];
      }
      if (q.startsWith("DELETE FROM signals WHERE from_peer = ? OR to_peer = ?")) {
        for (let i = signals.length - 1; i >= 0; i--) {
          if (signals[i].from_peer === params[0] || signals[i].to_peer === params[1]) {
            signals.splice(i, 1);
          }
        }
        return [];
      }
      if (q.startsWith("DELETE FROM signals")) {
        signals.length = 0;
        return [];
      }
      if (q.startsWith("SELECT peer_id, virtual_ip FROM peers WHERE last_seen <= ?")) {
        return peers
          .filter((p) => p.last_seen <= params[0])
          .sort((a, b) => a.last_seen - b.last_seen)
          .map((p) => ({ peer_id: p.peer_id, virtual_ip: p.virtual_ip }));
      }
      if (q.startsWith("SELECT COUNT(*) AS cnt FROM peers")) {
        return [{ cnt: peers.length }];
      }
      if (q.startsWith("SELECT virtual_ip FROM peers")) {
        return peers.map((p) => ({ virtual_ip: p.virtual_ip }));
      }
      if (q.startsWith("SELECT peer_id, virtual_ip, mac, title_id, nat_type, has_ipv6 FROM peers WHERE token = ?")) {
        const found = peers.find((p) => p.token === params[0]);
        return found ? [found] : [];
      }
      if (q.startsWith("SELECT peer_id, virtual_ip, mac, title_id, nat_type, has_ipv6 FROM peers ORDER BY joined_at")) {
        return [...peers].sort((a, b) => a.joined_at - b.joined_at);
      }
      if (q.startsWith("SELECT peer_id FROM peers WHERE peer_id = ? OR virtual_ip = ?")) {
        const found = peers.find((p) => p.peer_id === params[0] || p.virtual_ip === params[1]);
        return found ? [{ peer_id: found.peer_id }] : [];
      }
      if (q.startsWith("INSERT INTO peers")) {
        peers.push({
          peer_id: params[0],
          virtual_ip: params[1],
          token: params[2],
          mac: params[3],
          title_id: params[4],
          nat_type: params[5],
          has_ipv6: params[6],
          joined_at: params[7],
          last_seen: params[8],
        });
        return [];
      }
      if (q.startsWith("UPDATE peers SET last_seen = ?")) {
        const found = peers.find((p) => p.peer_id === params[1]);
        if (found) found.last_seen = params[0];
        return [];
      }
      if (q.startsWith("INSERT INTO signals")) {
        nextSeq += 1;
        signals.push({
          seq: nextSeq,
          from_peer: params[0],
          to_peer: params[1],
          kind: params[2],
          sdp: params[3],
          created_at: params[4],
        });
        return [];
      }
      if (q.startsWith("SELECT COALESCE(MAX(seq), 0) AS m FROM signals")) {
        const m = signals.reduce((acc, s) => Math.max(acc, s.seq), 0);
        return [{ m }];
      }
      if (q.startsWith("SELECT seq, from_peer, to_peer, kind, sdp, created_at FROM signals")) {
        const [since, pId, vip, fromExclude] = params;
        const limitMatch = /LIMIT\s+(\d+)/i.exec(q);
        const limit = limitMatch ? Number(limitMatch[1]) : 64;
        return signals
          .filter(
            (s) =>
              s.seq > since &&
              (s.to_peer === pId || s.to_peer === vip || s.to_peer === "*") &&
              s.from_peer !== fromExclude
          )
          .slice(0, limit);
      }
      throw new Error(`Unhandled SQL in mock: ${q}`);
    },
  };
}

function createMockEnv(extraEnv = {}) {
  const rooms = new Map();
  return {
    ...extraEnv,
    _rooms: rooms,
    ROOMS: {
      idFromName(name) {
        return name;
      },
      get(id) {
        let entry = rooms.get(id);
        if (!entry) {
          let alarmAt = null;
          const ctx = {
            storage: {
              sql: createMockSqlStorage(),
              async setAlarm(ts) {
                alarmAt = ts;
              },
              async deleteAlarm() {
                alarmAt = null;
              },
              getAlarm() {
                return alarmAt;
              },
            },
          };
          const instance = new RoomDurableObject(ctx, extraEnv);
          entry = { instance, ctx };
          rooms.set(id, entry);
        }
        return {
          fetch: (req) => entry.instance.fetch(req),
        };
      },
    },
  };
}

function req(path, method = "GET", body = undefined, headers = {}) {
  const init = {
    method,
    headers: {
      "cf-connecting-ip": "203.0.113.10",
      ...headers,
    },
  };
  if (body !== undefined) {
    init.body = typeof body === "string" ? body : JSON.stringify(body);
    init.headers["content-type"] = "application/json";
  }
  return new Request(`https://worker.example${path}`, init);
}

test("room creation, join, signaling, poll, and leave lifecycle", async () => {
  resetRateLimiter();
  const env = createMockEnv();

  // Create room
  const createRes = await worker.fetch(
    req("/v1/rooms", "POST", {
      mac: "02:22:48:AA:BB:CC",
      titleId: "4D5307E6",
      natType: "cone",
      hasIpv6: true,
    }),
    env
  );
  assert.equal(createRes.status, 201);
  const created = await createRes.json();
  assert.match(created.room, ROOM_CODE_REGEX);
  assert.equal(created.virtualIp, "10.251.0.1");
  assert.equal(created.ttlSec, ROOM_TTL_SEC);
  assert.ok(Array.isArray(created.stunServers) && created.stunServers.length >= 1);
  assert.ok(created.peerId && created.token);

  // Join room as peer 2
  const joinRes = await worker.fetch(
    req(`/v1/rooms/${created.room}/join`, "POST", {
      mac: "02:22:48:11:22:33",
      titleId: "4D5307E6",
      natType: "open",
      hasIpv6: false,
    }),
    env
  );
  assert.equal(joinRes.status, 200);
  const joined = await joinRes.json();
  assert.equal(joined.virtualIp, "10.251.0.2");
  assert.equal(joined.peers.length, 1);
  assert.equal(joined.peers[0].peerId, created.peerId);
  assert.equal(joined.peers[0].virtualIp, "10.251.0.1");

  // Host sends XDP2O offer to peer 2
  const sigOffer = await worker.fetch(
    req(
      `/v1/rooms/${created.room}/signal`,
      "POST",
      { to: joined.peerId, kind: "offer", sdp: "XDP2O:AAAA" },
      { authorization: `Bearer ${created.token}` }
    ),
    env
  );
  assert.equal(sigOffer.status, 204);

  // Peer 2 polls since=0 and gets offer
  const poll1 = await worker.fetch(
    req(`/v1/rooms/${created.room}/poll?since=0`, "GET", undefined, {
      authorization: `Bearer ${joined.token}`,
    }),
    env
  );
  assert.equal(poll1.status, 200);
  const poll1Body = await poll1.json();
  assert.equal(poll1Body.seq, 1);
  assert.equal(poll1Body.signals.length, 1);
  assert.equal(poll1Body.signals[0].kind, "offer");
  assert.equal(poll1Body.signals[0].sdp, "XDP2O:AAAA");

  // Peer 2 replies with XDP2A answer
  const sigAnswer = await worker.fetch(
    req(
      `/v1/rooms/${created.room}/signal`,
      "POST",
      { to: created.peerId, kind: "answer", sdp: "XDP2A:BBBB" },
      { authorization: `Bearer ${joined.token}` }
    ),
    env
  );
  assert.equal(sigAnswer.status, 204);

  // Host polls since=0 and gets answer
  const hostPoll = await worker.fetch(
    req(`/v1/rooms/${created.room}/poll?since=0`, "GET", undefined, {
      authorization: `Bearer ${created.token}`,
    }),
    env
  );
  assert.equal(hostPoll.status, 200);
  const hostPollBody = await hostPoll.json();
  assert.equal(hostPollBody.seq, 2);
  assert.equal(hostPollBody.signals.length, 1);
  assert.equal(hostPollBody.signals[0].kind, "answer");
  assert.equal(hostPollBody.signals[0].sdp, "XDP2A:BBBB");

  // Peer 2 leaves
  const leaveRes = await worker.fetch(
    req(`/v1/rooms/${created.room}/leave`, "DELETE", undefined, {
      authorization: `Bearer ${joined.token}`,
    }),
    env
  );
  assert.equal(leaveRes.status, 204);

  // Host polls since=2 -> peers now empty, no new signals
  const hostPollAfter = await worker.fetch(
    req(`/v1/rooms/${created.room}/poll?since=2`, "GET", undefined, {
      authorization: `Bearer ${created.token}`,
    }),
    env
  );
  assert.equal(hostPollAfter.status, 200);
  const afterBody = await hostPollAfter.json();
  assert.equal(afterBody.peers.length, 0);
  assert.equal(afterBody.signals.length, 0);
});

test("guardrails: room code validation, 4KB body limit, max 16 peers, alarm TTL, and rate limit", async () => {
  resetRateLimiter();
  const env = createMockEnv();

  // Bad room codes (0/1 disallowed, too short/long, symbols, malformed % encoding)
  for (const bad of ["ABC", "AB01", "AB12", "ABCDEFGHI", "BAD!", "%ZZ"]) {
    const r = await worker.fetch(req(`/v1/rooms/${bad}/join`, "POST", {}), env);
    assert.equal(r.status, 400, `expected 400 for ${bad}`);
  }

  // Body > 4 KB rejected with 413
  const oversized = JSON.stringify({ mac: "x".repeat(MAX_BODY_BYTES + 10) });
  const bigRes = await worker.fetch(req("/v1/rooms", "POST", oversized), env);
  assert.equal(bigRes.status, 413);

  // Max 16 peers per room
  const createRes = await worker.fetch(req("/v1/rooms", "POST", { titleId: "4D5307E6" }), env);
  const { room, token } = await createRes.json();
  for (let i = 2; i <= MAX_PEERS_PER_ROOM; i++) {
    const jr = await worker.fetch(req(`/v1/rooms/${room}/join`, "POST", { mac: `02:00:00:00:00:${i}` }), env);
    assert.equal(jr.status, 200);
  }
  const overflow = await worker.fetch(req(`/v1/rooms/${room}/join`, "POST", {}), env);
  assert.equal(overflow.status, 409);

  // Alarm wipes room on TTL expiry
  const roomEntry = env._rooms.get(room);
  assert.ok(roomEntry.ctx.storage.getAlarm() > Date.now());
  await roomEntry.instance.alarm();
  const pollGone = await worker.fetch(
    req(`/v1/rooms/${room}/poll?since=0`, "GET", undefined, {
      authorization: `Bearer ${token}`,
    }),
    env
  );
  assert.equal(pollGone.status, 404);

  // Per-IP rate limit triggers 429
  resetRateLimiter();
  let limitedStatus = 200;
  for (let i = 0; i < RATE_LIMIT_MAX_REQUESTS + 2; i++) {
    const r = await worker.fetch(req("/v1/health", "GET", undefined, { "cf-connecting-ip": "198.51.100.5" }), env);
    limitedStatus = r.status;
  }
  assert.equal(limitedStatus, 429);
});

test("host leave closes room and client leave purges virtual_ip signals", async () => {
  resetRateLimiter();
  const env = createMockEnv();

  const createRes = await worker.fetch(req("/v1/rooms", "POST", { titleId: "4D5308AB" }), env);
  const host = await createRes.json();

  const join1 = await (await worker.fetch(req(`/v1/rooms/${host.room}/join`, "POST", {}), env)).json();
  assert.equal(join1.virtualIp, "10.251.0.2");

  // Send a signal addressed to join1's virtual_ip, then join1 leaves without polling.
  const sig = await worker.fetch(
    req(
      `/v1/rooms/${host.room}/signal`,
      "POST",
      { to: join1.virtualIp, kind: "offer", sdp: "XDP2O:STALE" },
      { authorization: `Bearer ${host.token}` }
    ),
    env
  );
  assert.equal(sig.status, 204);

  const leave1 = await worker.fetch(
    req(`/v1/rooms/${host.room}/leave`, "DELETE", undefined, { authorization: `Bearer ${join1.token}` }),
    env
  );
  assert.equal(leave1.status, 204);

  // A new peer joins and polls; it must never receive stale signals addressed to the old virtual_ip.
  const join2 = await (await worker.fetch(req(`/v1/rooms/${host.room}/join`, "POST", {}), env)).json();
  const poll2 = await (
    await worker.fetch(
      req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${join2.token}` }),
      env
    )
  ).json();
  assert.equal(poll2.signals.length, 0);

  // When host leaves, the room is wiped immediately so remaining clients get 404.
  const hostLeave = await worker.fetch(
    req(`/v1/rooms/${host.room}/leave`, "DELETE", undefined, { authorization: `Bearer ${host.token}` }),
    env
  );
  assert.equal(hostLeave.status, 204);

  const pollAfterHostLeft = await worker.fetch(
    req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${join2.token}` }),
    env
  );
  assert.equal(pollAfterHostLeft.status, 404);
});

test("stale peers are evicted via last_seen and >64 signals paginate without skipping", async (t) => {
  resetRateLimiter();
  let clock = Date.now();
  t.mock.method(Date, "now", () => clock);
  const env = createMockEnv();

  const host = await (await worker.fetch(req("/v1/rooms", "POST", {}), env)).json();
  const client = await (await worker.fetch(req(`/v1/rooms/${host.room}/join`, "POST", {}), env)).json();

  // Past the room TTL while only the host polls -> silent client is evicted.
  clock += 200_000;
  await worker.fetch(
    req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${host.token}` }),
    env
  );
  clock += 101_000;
  const pollHost = await (
    await worker.fetch(
      req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${host.token}` }),
      env
    )
  ).json();
  assert.equal(pollHost.peers.length, 0);

  // New room with default TTL: send 70 signals (>64 page size) and verify pagination delivers all 70.
  resetRateLimiter();
  const env2 = createMockEnv();
  const h2 = await (await worker.fetch(req("/v1/rooms", "POST", {}), env2)).json();
  const c2 = await (await worker.fetch(req(`/v1/rooms/${h2.room}/join`, "POST", {}), env2)).json();
  for (let i = 1; i <= 70; i++) {
    // Rotate per-peer limiter between bursts by resetting limiter in test.
    if (i === 50) resetRateLimiter();
    const s = await worker.fetch(
      req(
        `/v1/rooms/${h2.room}/signal`,
        "POST",
        { to: c2.peerId, kind: "candidate", sdp: `XDP2O:C${i}` },
        { authorization: `Bearer ${h2.token}` }
      ),
      env2
    );
    assert.equal(s.status, 204);
  }
  resetRateLimiter();
  const page1 = await (
    await worker.fetch(
      req(`/v1/rooms/${h2.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${c2.token}` }),
      env2
    )
  ).json();
  assert.equal(page1.signals.length, 64);
  assert.equal(page1.seq, 64);

  const page2 = await (
    await worker.fetch(
      req(`/v1/rooms/${h2.room}/poll?since=${page1.seq}`, "GET", undefined, { authorization: `Bearer ${c2.token}` }),
      env2
    )
  ).json();
  assert.equal(page2.signals.length, 6);
  assert.equal(page2.seq, 70);
  assert.equal(page2.signals[5].sdp, "XDP2O:C70");
});

test("CGNAT multiple peers on same IP do not trip rate limit while single peer is capped, and ~4KB create succeeds", async () => {
  resetRateLimiter();
  const env = createMockEnv();

  // Near-4KB payload with extra fields must not fail 413 inside /init after room injection.
  const padLen = MAX_BODY_BYTES - 40;
  const nearLimitBody = JSON.stringify({ mac: "02:22:48:AA:BB:CC", pad: "a".repeat(padLen) });
  assert.ok(Buffer.byteLength(nearLimitBody) <= MAX_BODY_BYTES);
  const bigCreate = await worker.fetch(req("/v1/rooms", "POST", nearLimitBody), env);
  assert.equal(bigCreate.status, 201);

  resetRateLimiter();
  const host = await (await worker.fetch(req("/v1/rooms", "POST", {}), env)).json();
  const c1 = await (await worker.fetch(req(`/v1/rooms/${host.room}/join`, "POST", {}), env)).json();
  const c2 = await (await worker.fetch(req(`/v1/rooms/${host.room}/join`, "POST", {}), env)).json();

  // 3 peers on the same IP doing 35 polls each (105 total > old 60 limit) all succeed.
  for (let i = 0; i < 35; i++) {
    for (const tok of [host.token, c1.token, c2.token]) {
      const r = await worker.fetch(
        req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${tok}` }),
        env
      );
      assert.equal(r.status, 200);
    }
  }

  // A single peer exceeding PEER_RATE_LIMIT_MAX_REQUESTS gets 429 without blocking another peer on the same IP.
  for (let i = 35; i < PEER_RATE_LIMIT_MAX_REQUESTS; i++) {
    const r = await worker.fetch(
      req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${host.token}` }),
      env
    );
    assert.equal(r.status, 200);
  }
  const hostCapped = await worker.fetch(
    req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${host.token}` }),
    env
  );
  assert.equal(hostCapped.status, 429);

  const c1StillOk = await worker.fetch(
    req(`/v1/rooms/${host.room}/poll?since=0`, "GET", undefined, { authorization: `Bearer ${c1.token}` }),
    env
  );
  assert.equal(c1StillOk.status, 200);
});

async function call(env, path, method, token, body) {
  resetRateLimiter();
  const headers = token ? { authorization: `Bearer ${token}` } : {};
  return worker.fetch(req(path, method, body, headers), env);
}

async function roomWithClock(t) {
  const clock = { now: Date.now() };
  t.mock.method(Date, "now", () => clock.now);
  const env = createMockEnv();
  const host = await (await call(env, "/v1/rooms", "POST", null, {})).json();
  const base = `/v1/rooms/${host.room}`;
  const join = () => call(env, `${base}/join`, "POST", null, {});
  const poll = (peer) => call(env, `${base}/poll?since=0`, "GET", peer.token);
  return { env, clock, host, base, join, poll };
}

test("absent host keeps the room until ROOM_TTL, also on /join; clients cannot renew it", async (t) => {
  const { env, clock, host, base, join, poll } = await roomWithClock(t);
  const start = clock.now;

  clock.now = start + 100_000;
  const joinRes = await join();
  assert.equal(joinRes.status, 200);
  const client = await joinRes.json();
  for (const at of [200_000, 290_000]) {
    clock.now = start + at;
    assert.equal((await poll(client)).status, 200);
  }
  const sig = await call(env, `${base}/signal`, "POST", client.token, { to: host.peerId, kind: "answer", sdp: "x" });
  assert.equal(sig.status, 204);
  assert.equal(env._rooms.get(host.room).ctx.storage.getAlarm(), start + ROOM_TTL_SEC * 1000);

  clock.now = start + ROOM_TTL_SEC * 1000 + 1;
  assert.equal((await poll(client)).status, 404);
  assert.equal((await join()).status, 404);
});

test("host that comes back before ROOM_TTL counts the TTL from then", async (t) => {
  const { clock, host, join, poll } = await roomWithClock(t);
  const client = await (await join()).json();
  clock.now += 299_000;
  assert.equal((await poll(host)).status, 200);
  clock.now += 299_000;
  assert.equal((await join()).status, 200);
  clock.now += 2_000;
  assert.equal((await poll(client)).status, 404);
});

test("full room frees only a client absent for more than 90 s, never the host", async (t) => {
  const { clock, host, join, poll } = await roomWithClock(t);
  const clients = [];
  for (let i = 2; i <= MAX_PEERS_PER_ROOM; i++) clients.push(await (await join()).json());
  const [gone, ...alive] = clients;

  clock.now += 89_000;
  for (const c of alive) await poll(c);
  assert.equal((await join()).status, 409);

  clock.now += 2_000; // host and `gone` are both silent for 91 s
  assert.equal((await join()).status, 200);
  assert.equal((await poll(gone)).status, 401);
  assert.equal((await poll(host)).status, 200);
  assert.equal((await join()).status, 409);
});

test("rate buckets only key on issued tokens and are hard capped without blocking", () => {
  resetRateLimiter();
  for (let i = 0; i < 100; i++) assert.equal(checkPeerRateLimit("junk-token", 1000), true);
  assert.equal(checkPeerRateLimit("a".repeat(4000), 1000), true);
  assert.equal(rateBucketSizes().peer, 0);

  const player = generateToken();
  assert.equal(checkPeerRateLimit(player, 1000), true);
  for (let i = 0; i < MAX_RATE_BUCKETS + 50; i++) {
    assert.equal(checkPeerRateLimit(generateToken(), 1000), true);
    assert.equal(checkIpRateLimit(`ip-${i}`, 1000), true);
  }
  assert.deepEqual(rateBucketSizes(), { ip: MAX_RATE_BUCKETS, peer: MAX_RATE_BUCKETS });
  assert.equal(checkPeerRateLimit(player, 1000), true);
  assert.equal(checkIpRateLimit("late-player", 1000), true);
  resetRateLimiter();
});
