#!/usr/bin/env node
import path from 'node:path';
import { AuthStore } from './store.js';

const dataDir = process.env.DATA_DIR || path.resolve('./data');
const store = new AuthStore(dataDir);

const [, , command, ...args] = process.argv;

function usage() {
  console.log(`Private-IM Auth Gate CLI (DATA_DIR=${dataDir})

Commands:
  add-user <username> <password> [displayName]   给私人朋友创建账号
  reset-pass <username> <newPassword>            重置指定账号密码
  list-users                                     查看全部已开通账号
  gen-invite [note]                              生成一次性邀请码 (需开启 ALLOW_INVITE_SIGNUP=true)
`);
}

try {
  switch (command) {
    case 'add-user': {
      const [username, password, ...nameParts] = args;
      if (!username || !password) {
        usage();
        process.exit(1);
      }
      const user = store.createUser({
        username,
        password,
        displayName: nameParts.join(' ') || username,
      });
      console.log('Created user:', user);
      break;
    }
    case 'reset-pass': {
      const [username, newPassword] = args;
      if (!username || !newPassword) {
        usage();
        process.exit(1);
      }
      if (!store.updatePassword(username, newPassword)) {
        console.error(`User not found: ${username}`);
        process.exit(1);
      }
      console.log(`Password updated for ${username}`);
      break;
    }
    case 'list-users': {
      console.table(store.listUsers());
      break;
    }
    case 'gen-invite': {
      const code = store.createInvite(args.join(' '));
      console.log(`Invite code: ${code}`);
      break;
    }
    default:
      usage();
      process.exit(command ? 1 : 0);
  }
} catch (err) {
  console.error('Error:', err.message);
  process.exit(1);
}
