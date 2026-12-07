import http from 'node:http';
import path from 'node:path';
import { AuthStore } from './store.js';
import {
  parseBasicSecret,
  signJwtHs256,
  signLiveKitToken,
  verifyJwtHs256,
} from './crypto.js';

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > 1024 * 1024) {
        reject(new Error('payload too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (chunks.length === 0) return resolve({});
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch (err) {
        reject(err);
      }
    });
    req.on('error', reject);
  });
}

function sendJson(res, status, data) {
  const body = JSON.stringify(data);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
}

function extractInviteCode(body) {
  if (typeof body.inviteCode === 'string' && body.inviteCode.trim()) {
    return body.inviteCode.trim();
  }
  const tags = body?.rec?.tags;
  if (Array.isArray(tags)) {
    for (const tag of tags) {
      if (typeof tag === 'string' && tag.startsWith('invite:')) {
        return tag.slice('invite:'.length).trim();
      }
    }
  }
  return null;
}

/**
 * Create the HTTP server handling both Tinode REST auth endpoints and LiveKit token issuing.
 */
export function createAuthGateServer(config = {}) {
  const dataDir = config.dataDir || process.env.DATA_DIR || path.resolve('./data');
  const allowInviteSignup =
    (config.allowInviteSignup ?? process.env.ALLOW_INVITE_SIGNUP) === 'true' ||
    config.allowInviteSignup === true;
  const gateJwtSecret =
    config.gateJwtSecret || process.env.GATE_JWT_SECRET || 'dev-gate-jwt-secret-change-me';
  const livekitApiKey =
    config.livekitApiKey || process.env.LIVEKIT_API_KEY || 'lk_private_key';
  const livekitApiSecret =
    config.livekitApiSecret ||
    process.env.LIVEKIT_API_SECRET ||
    'CHANGE_ME_LIVEKIT_SECRET_32_CHARS_MIN';
  const livekitWsUrl =
    config.livekitWsUrl || process.env.LIVEKIT_WS_URL || 'wss://chat.example.com';

  const store = new AuthStore(dataDir);

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');

    if (req.method === 'GET' && url.pathname === '/health') {
      return sendJson(res, 200, { ok: true, allowInviteSignup });
    }

    if (req.method !== 'POST') {
      return sendJson(res, 405, { err: 'method not allowed' });
    }

    let body;
    try {
      body = await readJsonBody(req);
    } catch {
      return sendJson(res, 400, { err: 'malformed' });
    }

    const endpoint = url.pathname.replace(/^\/+/, '') || body.endpoint || '';

    // 1. Tinode REST Auth: login (/auth)
    if (endpoint === 'auth') {
      store.reload();
      const creds = parseBasicSecret(body.secret);
      if (!creds) return sendJson(res, 200, { err: 'malformed' });
      const user = store.verifyUser(creds.username, creds.password);
      if (!user) return sendJson(res, 200, { err: 'failed' });

      const tags = [`uname:${user.username}`];
      if (user.uid) {
        return sendJson(res, 200, {
          rec: {
            uid: user.uid,
            authlvl: user.authlvl || 'auth',
            state: 'ok',
            tags,
          },
        });
      }

      // First login for an admin-provisioned account: ask Tinode to create its local record,
      // after which Tinode will call /link with the generated uid.
      return sendJson(res, 200, {
        rec: {
          authlvl: user.authlvl || 'auth',
          state: 'ok',
          tags,
        },
        newacc: {
          auth: 'JRWPA',
          anon: 'N',
          public: { fn: user.displayName || user.username },
        },
      });
    }

    // 2. Tinode REST Auth: bind Tinode uid after first-time newacc creation (/link)
    if (endpoint === 'link') {
      store.reload();
      const creds = parseBasicSecret(body.secret);
      const uid = body?.rec?.uid;
      if (!creds || !uid) return sendJson(res, 200, { err: 'malformed' });
      const linked = store.linkUid(creds.username, uid);
      if (!linked) return sendJson(res, 200, { err: 'not found' });
      return sendJson(res, 200, {
        rec: {
          uid,
          authlvl: linked.authlvl || 'auth',
          state: 'ok',
          tags: [`uname:${linked.username}`],
        },
      });
    }

    // 3. Tinode REST Auth: account creation (/add) - blocked unless invite signup is enabled
    if (endpoint === 'add') {
      store.reload();
      if (!allowInviteSignup) {
        return sendJson(res, 200, { err: 'permission denied' });
      }
      const creds = parseBasicSecret(body.secret);
      const uid = body?.rec?.uid;
      if (!creds || !uid) return sendJson(res, 200, { err: 'malformed' });
      if (store.getUser(creds.username)) {
        return sendJson(res, 200, { err: 'duplicate value' });
      }
      const inviteCode = extractInviteCode(body);
      if (!store.consumeInvite(inviteCode, creds.username)) {
        return sendJson(res, 200, { err: 'permission denied' });
      }
      const created = store.createUser({
        username: creds.username,
        password: creds.password,
        uid,
      });
      return sendJson(res, 200, {
        rec: {
          uid,
          authlvl: created.authlvl,
          state: 'ok',
          tags: [`uname:${created.username}`],
        },
      });
    }

    // 4. Tinode REST Auth: password update (/upd)
    if (endpoint === 'upd') {
      store.reload();
      const creds = parseBasicSecret(body.secret);
      if (creds) {
        const user = store.getUser(creds.username);
        if (!user) return sendJson(res, 200, { err: 'not found' });
        store.updatePassword(creds.username, creds.password);
        return sendJson(res, 200, {
          rec: { uid: user.uid, authlvl: user.authlvl || 'auth' },
        });
      }
      return sendJson(res, 200, { err: 'malformed' });
    }

    // 5. Tinode REST Auth: delete (/del)
    if (endpoint === 'del') {
      store.reload();
      const uid = body?.rec?.uid;
      if (!uid) return sendJson(res, 200, { err: 'malformed' });
      store.deleteByUid(uid);
      return sendJson(res, 200, {});
    }

    // 6. Tinode REST Auth: checkunique & rtagns
    if (endpoint === 'checkunique') {
      store.reload();
      const creds = parseBasicSecret(body.secret);
      if (!creds) return sendJson(res, 200, { err: 'malformed' });
      if (store.getUser(creds.username)) {
        return sendJson(res, 200, { err: 'duplicate value' });
      }
      return sendJson(res, 200, {});
    }

    if (endpoint === 'rtagns') {
      return sendJson(res, 200, { strarr: ['uname'] });
    }

    // 7. Client helper: issue a Gate Session JWT after verifying username + password
    if (endpoint === 'session') {
      store.reload();
      const { username, password } = body;
      const user = store.verifyUser(username, password);
      if (!user) {
        return sendJson(res, 401, { err: 'invalid credentials' });
      }
      const now = Math.floor(Date.now() / 1000);
      const token = signJwtHs256(
        {
          sub: user.username,
          name: user.displayName || user.username,
          iat: now,
          exp: now + 30 * 24 * 3600,
        },
        gateJwtSecret
      );
      return sendJson(res, 200, {
        gateToken: token,
        username: user.username,
        displayName: user.displayName || user.username,
      });
    }

    // 8. LiveKit Group Call Token Issuer (/rtc-token)
    if (endpoint === 'rtc-token') {
      store.reload();
      const { room, displayName, username, password } = body;
      if (!room || typeof room !== 'string' || !/^[a-zA-Z0-9_-]{3,64}$/.test(room)) {
        return sendJson(res, 400, { err: 'invalid room id' });
      }

      let authedUser = null;
      const authHeader = req.headers.authorization || '';
      if (authHeader.startsWith('Bearer ')) {
        const claims = verifyJwtHs256(authHeader.slice(7).trim(), gateJwtSecret);
        if (claims?.sub) {
          const u = store.getUser(claims.sub);
          if (u && !u.disabled) authedUser = u;
        }
      } else if (username && password) {
        authedUser = store.verifyUser(username, password);
      }

      if (!authedUser) {
        return sendJson(res, 401, { err: 'unauthorized' });
      }

      const token = signLiveKitToken({
        apiKey: livekitApiKey,
        apiSecret: livekitApiSecret,
        identity: authedUser.username,
        name: displayName || authedUser.displayName || authedUser.username,
        room,
      });

      return sendJson(res, 200, {
        token,
        wsUrl: livekitWsUrl,
        room,
        identity: authedUser.username,
      });
    }

    return sendJson(res, 404, { err: 'not found' });
  });

  return { server, store };
}

const isMain = process.argv[1] && path.resolve(process.argv[1]) === path.resolve(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1'));
if (isMain) {
  const port = Number(process.env.PORT || 8080);
  const { server } = createAuthGateServer();
  server.listen(port, '0.0.0.0', () => {
    console.log(`[auth-gate] listening on 0.0.0.0:${port}`);
  });
}
