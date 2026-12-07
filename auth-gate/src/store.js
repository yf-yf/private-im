import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { hashPassword, verifyPassword } from './crypto.js';

/**
 * Lightweight atomic JSON store for private friend accounts and invite codes.
 */
export class AuthStore {
  constructor(dataDir) {
    this.dataDir = dataDir;
    this.filePath = path.join(dataDir, 'auth-store.json');
    fs.mkdirSync(dataDir, { recursive: true });
    this.state = this.#load();
  }

  #load() {
    if (!fs.existsSync(this.filePath)) {
      return { users: {}, invites: {} };
    }
    const raw = fs.readFileSync(this.filePath, 'utf8');
    const parsed = JSON.parse(raw);
    return {
      users: parsed.users || {},
      invites: parsed.invites || {},
    };
  }

  #save() {
    const tmp = `${this.filePath}.${process.pid}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(this.state, null, 2), 'utf8');
    fs.renameSync(tmp, this.filePath);
  }

  reload() {
    this.state = this.#load();
  }

  getUser(username) {
    return this.state.users[username] || null;
  }

  findUserByUid(uid) {
    if (!uid) return null;
    for (const user of Object.values(this.state.users)) {
      if (user.uid === uid) return user;
    }
    return null;
  }

  listUsers() {
    return Object.values(this.state.users).map(({ passwordHash, ...rest }) => rest);
  }

  createUser({ username, password, displayName, uid = null, authlvl = 'auth' }) {
    if (!username || !password) {
      throw new Error('username and password are required');
    }
    if (this.state.users[username]) {
      throw new Error(`user "${username}" already exists`);
    }
    const user = {
      username,
      displayName: displayName || username,
      passwordHash: hashPassword(password),
      uid,
      authlvl,
      disabled: false,
      createdAt: new Date().toISOString(),
    };
    this.state.users[username] = user;
    this.#save();
    const { passwordHash, ...safeUser } = user;
    return safeUser;
  }

  verifyUser(username, password) {
    const user = this.getUser(username);
    if (!user || user.disabled) return null;
    if (!verifyPassword(password, user.passwordHash)) return null;
    return user;
  }

  linkUid(username, uid) {
    const user = this.getUser(username);
    if (!user) return null;
    user.uid = uid;
    this.#save();
    return user;
  }

  updatePassword(username, newPassword) {
    const user = this.getUser(username);
    if (!user) return false;
    user.passwordHash = hashPassword(newPassword);
    this.#save();
    return true;
  }

  deleteByUid(uid) {
    const user = this.findUserByUid(uid);
    if (!user) return false;
    delete this.state.users[user.username];
    this.#save();
    return true;
  }

  createInvite(note = '') {
    const code = crypto.randomBytes(6).toString('hex').toUpperCase();
    this.state.invites[code] = {
      code,
      note,
      usedBy: null,
      createdAt: new Date().toISOString(),
    };
    this.#save();
    return code;
  }

  consumeInvite(code, username) {
    if (!code) return false;
    const normalized = code.trim().toUpperCase();
    const inv = this.state.invites[normalized];
    if (!inv || inv.usedBy) return false;
    inv.usedBy = username;
    inv.usedAt = new Date().toISOString();
    this.#save();
    return true;
  }
}
