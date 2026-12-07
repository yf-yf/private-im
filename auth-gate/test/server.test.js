import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createAuthGateServer } from '../src/server.js';
import { verifyJwtHs256 } from '../src/crypto.js';

function startTestServer(extraConfig = {}) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'auth-gate-test-'));
  const { server, store } = createAuthGateServer({
    dataDir,
    gateJwtSecret: 'test-gate-secret',
    livekitApiKey: 'lk_test_key',
    livekitApiSecret: 'lk_test_secret_32_characters_long',
    livekitWsUrl: 'wss://chat.test.local',
    ...extraConfig,
  });

  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      resolve({
        baseUrl: `http://127.0.0.1:${addr.port}`,
        store,
        close: () =>
          new Promise((done) => {
            server.close(() => {
              fs.rmSync(dataDir, { recursive: true, force: true });
              done();
            });
          }),
      });
    });
  });
}

async function postJson(url, body, headers = {}) {
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
  });
  return { status: res.status, data: await res.json() };
}

test('blocks public registration when ALLOW_INVITE_SIGNUP=false', async () => {
  const ctx = await startTestServer({ allowInviteSignup: false });
  try {
    const secret = Buffer.from('stranger:pass123').toString('base64');
    const { status, data } = await postJson(`${ctx.baseUrl}/add`, {
      endpoint: 'add',
      secret,
      rec: { uid: 'usr123' },
    });
    assert.equal(status, 200);
    assert.equal(data.err, 'permission denied');
  } finally {
    await ctx.close();
  }
});

test('supports admin-provisioned first login (newacc + link) and subsequent auth', async () => {
  const ctx = await startTestServer({ allowInviteSignup: false });
  try {
    ctx.store.createUser({
      username: 'alice',
      password: 'alice-secret-password',
      displayName: 'Alice',
    });

    const badSecret = Buffer.from('alice:wrong').toString('base64');
    const badRes = await postJson(`${ctx.baseUrl}/auth`, { secret: badSecret });
    assert.equal(badRes.data.err, 'failed');

    const goodSecret = Buffer.from('alice:alice-secret-password').toString('base64');
    const firstRes = await postJson(`${ctx.baseUrl}/auth`, { secret: goodSecret });
    assert.equal(firstRes.data.rec.authlvl, 'auth');
    assert.ok(firstRes.data.newacc);
    assert.equal(firstRes.data.newacc.public.fn, 'Alice');

    const linkRes = await postJson(`${ctx.baseUrl}/link`, {
      secret: goodSecret,
      rec: { uid: 'usrAlice01' },
    });
    assert.equal(linkRes.data.rec.uid, 'usrAlice01');

    const secondRes = await postJson(`${ctx.baseUrl}/auth`, { secret: goodSecret });
    assert.equal(secondRes.data.rec.uid, 'usrAlice01');
    assert.equal(secondRes.data.newacc, undefined);
  } finally {
    await ctx.close();
  }
});

test('supports one-time invite registration when enabled', async () => {
  const ctx = await startTestServer({ allowInviteSignup: true });
  try {
    const code = ctx.store.createInvite('Bob');
    const bobSecret = Buffer.from('bob:bob12345').toString('base64');

    const denied = await postJson(`${ctx.baseUrl}/add`, {
      secret: bobSecret,
      rec: { uid: 'usrBob01', tags: ['invite:WRONG'] },
    });
    assert.equal(denied.data.err, 'permission denied');

    const ok = await postJson(`${ctx.baseUrl}/add`, {
      secret: bobSecret,
      rec: { uid: 'usrBob01', tags: [`invite:${code}`] },
    });
    assert.equal(ok.data.rec.uid, 'usrBob01');

    const reuse = await postJson(`${ctx.baseUrl}/add`, {
      secret: Buffer.from('eve:eve12345').toString('base64'),
      rec: { uid: 'usrEve01', tags: [`invite:${code}`] },
    });
    assert.equal(reuse.data.err, 'permission denied');
  } finally {
    await ctx.close();
  }
});

test('issues valid LiveKit room JWT only for authenticated friends', async () => {
  const ctx = await startTestServer();
  try {
    ctx.store.createUser({
      username: 'charlie',
      password: 'charlie-password',
      displayName: 'Charlie',
    });

    const unauth = await postJson(`${ctx.baseUrl}/rtc-token`, { room: 'grp_friends_01' });
    assert.equal(unauth.status, 401);

    const sessionRes = await postJson(`${ctx.baseUrl}/session`, {
      username: 'charlie',
      password: 'charlie-password',
    });
    assert.equal(sessionRes.status, 200);
    assert.ok(sessionRes.data.gateToken);

    const rtcRes = await postJson(
      `${ctx.baseUrl}/rtc-token`,
      { room: 'grp_friends_01' },
      { Authorization: `Bearer ${sessionRes.data.gateToken}` }
    );
    assert.equal(rtcRes.status, 200);
    assert.equal(rtcRes.data.wsUrl, 'wss://chat.test.local');

    const claims = verifyJwtHs256(
      rtcRes.data.token,
      'lk_test_secret_32_characters_long'
    );
    assert.equal(claims.iss, 'lk_test_key');
    assert.equal(claims.sub, 'charlie');
    assert.equal(claims.video.room, 'grp_friends_01');
    assert.equal(claims.video.roomJoin, true);
  } finally {
    await ctx.close();
  }
});
