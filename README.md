# PrivateIM — 私人朋友专用通讯软件

基于开源 **Tinode（`tinode/chat` + `tinode/tindroid`）+ LiveKit + Coturn** 深度改造：
- 聊天 + 1对1 语音/视频通话 + **2~4 人群语音/视频通话**（LiveKit SFU）
- **完全剥离 Google Firebase (FCM)**：改用 Android 前台保活服务 (`KeepAliveService`) + 本地高优先级通知与来电振铃，适配无 GMS 国产手机
- **全链路传输加密**：Caddy 自动 HTTPS/WSS TLS + WebRTC DTLS-SRTP
- **私人准入控制**：`auth-gate` 拦截公开注册，由管理员 CLI 给朋友开通账号密码（可选开启一次性邀请码）

---

## 目录结构

- `server/` — Linux 云服务器 Docker Compose 编排（PostgreSQL + Tinode + auth-gate + LiveKit + Coturn + Caddy）
- `auth-gate/` — Node.js 零依赖私人鉴权与 LiveKit 群通话 Token 签发网关
- `android-client/` — 改造版 Tindroid Android 客户端源码
- `.github/workflows/build-apk.yml` — GitHub Actions 云端自动打包 APK 工作流

---

## 一、Linux 云服务器部署（给朋友用）

### 1. 服务器安全组放行端口
- `80/tcp`, `443/tcp`（Caddy HTTPS/WSS 与 LiveKit WebSocket）
- `3478/tcp`, `3478/udp`（Coturn STUN/TURN）
- `49152-49352/udp`（Coturn 媒体中继端口段）
- `50000-50100/udp`, `7881/tcp`（LiveKit 媒体端口）

### 2. 配置环境变量与域名前置准备
将域名（如 `chat.yourdomain.com`）A 记录解析到云服务器公网 IP，然后：
```bash
cd server
cp .env.example .env
# 编辑 .env，填入域名、公网 IP 与随机密钥
# 同时同步修改：
# - server/caddy/Caddyfile 中的域名
# - server/tinode/tinode.conf 中的 ice_servers 域名/IP 与 TURN 密码
# - server/coturn/turnserver.conf 中的 external-ip、realm 与 user 密码
# - server/livekit/livekit.yaml 中的 keys 密钥
```

### 3. 启动全部容器
```bash
cd server
docker compose up -d
```

### 4. 给私人朋友开通账号
```bash
# 添加账号
docker compose exec auth-gate node src/cli.js add-user alice "InitPass123" "Alice"
docker compose exec auth-gate node src/cli.js add-user bob "InitPass456" "Bob"

# 查看已开通账号
docker compose exec auth-gate node src/cli.js list-users
```

---

## 二、GitHub Actions 云端打包 APK（无需本机装 Android Studio）

1. 在 GitHub 创建一个**私有仓库**，将本项目推送上去。
2. 打开仓库页面 **Actions → Build PrivateIM Android APK & Test Auth-Gate → Run workflow**。
3. 在 `tinode_host` 输入框填入你的服务器域名（如 `chat.yourdomain.com`），点击运行。
4. 构建完成后，在页面底部的 **Artifacts** 下载 `private-im-apk`（解压得到 `.apk`），直接发给朋友安装即可。

> **手机后台防杀提醒**：首次登录后，建议让朋友在系统设置中对本 App 开启「允许后台运行 / 自启动 / 无省电限制」，以确保后台实时消息与来电振铃稳定送达。
