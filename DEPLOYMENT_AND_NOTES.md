# PrivateIM 项目部署与操作记录（Deployment & Notes）

本文档记录 `PrivateIM`（私人朋友专用即时通讯软件）的架构选型、源码改造、`GitHub Actions`（`GitHub` 云端自动化构建）打包、`Linux`（开源操作系统）云服务器部署及手机端使用注意事项。

---

## 一、 核心架构与已改造内容

- **开源底座**：基于 `Tinode`（`tinode/chat` + `tinode/tindroid`）+ `Coturn`（`STUN/TURN` 内网穿透中继）+ `LiveKit`（2~4 人群音视频 `SFU` 转发服务器）改造。
- **通信与加密**：全链路采用 `HTTPS / WSS`（基于 `TLS` 的加密长连接）+ `WebRTC DTLS-SRTP`（音视频传输加密）。
- **私人准入控制**：通过 `auth-gate`（`Node.js` 鉴权与 `Token` 签发网关）关闭公开注册，由管理员命令行给朋友开通账号密码。
- **`Android`（安卓）客户端改造**：
  - 彻底剥离 `Google Firebase (FCM)`（谷歌推送）与 `GMS`（谷歌移动服务）依赖，无需 `google-services.json`。
  - 新增 `KeepAliveService`（前台保活服务）与 `LocalNotifier`（本地高优先级通知与来电振铃）。
  - 群聊右上角接入 `LiveKit`（`GroupCallActivity`），支持 2~4 人同时语音/视频通话；1对1 通话沿用 `Tinode` 原生 `WebRTC`。

---

## 二、 云端打包 `APK`（安卓安装包）步骤

1. 打开你的私有仓库：`https://github.com/yf-yf/private-im`
2. 进入顶部 `Actions`（自动化构建）→ 选择 `Build PrivateIM Android APK & Test Auth-Gate`（构建工作流）→ 点击右侧 `Run workflow`（手动触发工作流）。
3. 填写参数：
   - `tinode_host`（服务器域名）：填入你的真实域名（如 `chat.yourdomain.com`，**不要**带 `https://`）。
   - `allow_signup`（允许自助注册）：保持 `false`（关闭公开注册）。
   - `build_type`（构建类型）：测试选 `debug`（调试版）即可直接安装；正式签名版选 `release`（需在仓库 `Secrets`（密钥）配置签名证书）。
4. 构建完成后，在页面底部 `Artifacts`（构建产物）下载 `private-im-apk` 解压得到 `.apk`（安卓安装包）。

---

## 三、 云服务器部署步骤

### 1. 放行端口（安全组 + 系统防火墙）
- `80/tcp`、`443/tcp`（`Caddy` 自动申请 `SSL` 证书、`HTTPS/WSS` 与 `LiveKit` 信令）
- `3478/tcp`、`3478/udp`（`Coturn` `STUN/TURN` 服务）
- `49152-49352/udp`（`Coturn` 媒体流中继端口段）
- `50000-50100/udp`、`7881/tcp`（`LiveKit` 媒体流端口）

### 2. 修改 5 处配置文件
拉取代码后进入 `server/` 目录并执行 `cp .env.example .env`，同步修改以下 5 个文件中的域名、公网 `IP`（网际协议地址）与密钥（**`TURN` 密码与 `LiveKit` 密钥在各文件中必须一致**）：
1. `server/.env`：填入 `DOMAIN`、`PUBLIC_IP` 及随机密钥。
2. `server/caddy/Caddyfile`：替换 `chat.example.com` 为真实域名。
3. `server/tinode/tinode.conf`：替换 `ice_servers` 中的 `YOUR_DOMAIN_OR_IP` 与 `CHANGE_ME_TURN_PASSWORD`。
4. `server/coturn/turnserver.conf`：取消 `# external-ip=1.2.3.4` 注释并填入公网 `IP`，同步修改 `realm` 和 `user` 密码。
5. `server/livekit/livekit.yaml`：将 `keys` 下的密钥改为与 `.env` 中 `LIVEKIT_API_SECRET` 一致。

### 3. 启动容器与管理员开号
```bash
cd server
docker compose up -d
docker compose ps

# 为私人朋友创建账号
docker compose exec auth-gate node src/cli.js add-user alice "InitPass123" "Alice"
docker compose exec auth-gate node src/cli.js list-users
```

---

## 四、 甲骨文免费 `AMD` / `CentOS 7` + `xray` 共用特别说明

1. **开启 `2GB Swap`（虚拟交换内存）**：甲骨文免费 `AMD` 实例仅 `1GB` 物理内存，建议先开启 `2GB Swap` 防止 `OOM`（内存溢出）：
   ```bash
   sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
   echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
   ```
2. **双层防火墙**：除了甲骨文网页控制台 `VCN Security Lists`（虚拟云网络安全列表），还需在系统内部（`iptables` / `firewalld`）放行上述端口。
3. **`443` 端口冲突处理**：若 `xray`（代理服务）已占用 `443` 端口且前置有 `Nginx`/`Caddy`，可注释掉 `docker-compose.yml` 中的 `caddy` 服务，将 `chat.yourdomain.com` 反代规则合入现有 `Nginx`/`Caddy`。
4. **`CentOS 7` 软件源**：`CentOS 7` 已 `EOL`（停止官方维护），安装 `Docker`（容器引擎）前需先将 `yum` 源切换至 `vault.centos.org`（官方归档源）或阿里云归档镜像源。

---

## 五、 轻量云服务器选购参考

- **国内/香港轻量云（延迟低、视频流畅）**：阿里云轻量应用服务器（`2核2G` 约 38~99 元/年、`2核4G` 约 165~196 元/年，不限月流量）或腾讯云轻量应用服务器（`2核2G` 约 68~99 元/年）；国内地域绑定域名需备案，香港节点免备案。
- **海外免备案 `VPS`（虚拟专用服务器）**：甲骨文云免费 `AMD`（优先日本/新加坡/韩国）；`RackNerd`（美国西海岸 `2核2G` 约 \$28~\$36/年，支持支付宝）；`Hetzner`（`CX23` `2核4G` 约 €5.49/月，性能强但注册审核较严）。

---

## 六、 朋友手机端设置清单

1. 安装 `.apk` 后授予**通知**、**麦克风**与**摄像头**权限。
2. 在手机「系统设置 → 应用管理 → `PrivateIM` → 耗电/后台管理」中开启**允许后台运行 / 自启动 / 省电策略无限制**，确保熄屏状态下能实时收到消息与来电振铃。
