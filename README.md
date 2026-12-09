# Croli 网关 · Android

把 Croli 的免费模型池接成手机上的标准 OpenAI 接口，任何 App 都能用。

Material 3 界面，APK 约 2.7 MB。

---

## 能做什么

```
你的 App（SillyTavern / ChatBox / 任何 OpenAI 客户端）
        ↓  http://127.0.0.1:18901/v1
   Croli 网关（本 App，前台服务）
        ↓  ECDSA-P256 签名
   ds.croli.net
```

- 不需要 root、不需要 Shizuku
- 不联网到除 `ds.croli.net` / `api.croli.net` / `clerk.croli.net` 以外的任何地方
- 单进程，内存约 30 MB

---

## 装

```bash
gradle :app:assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
```

需要 Android SDK（`ANDROID_HOME` 指向它）和 JDK 17+。
如果 `aapt2` 报架构不匹配（arm64 机器常见）：

```bash
gradle :app:assembleRelease -Pandroid.aapt2FromMavenOverride=$(command -v aapt2)
```

---

## 用

1. 打开 App，点「登录并注册」
2. 在弹出的页面登录 Croli 账号（WebView，走 Clerk OAuth）
3. 自动完成：换 token → 领 csk → 注册设备 → 存凭据
4. 回到主界面，点「启动网关」
5. 在别的 App 里填：

| 项 | 值 |
|---|---|
| Base URL | `http://127.0.0.1:18901/v1` |
| API Key | 任意非空字符串 |
| 模型 | `claude-opus-5.5` / `gpt-6.1-sol` / `gpt-5.6-luna` / `DeepSeek-V4.1-Flash` |

同一个 Wi-Fi 下的别的设备，把 `127.0.0.1` 换成手机的局域网 IP。

---

## 签到与积分

每天每账号可得：

| 动作 | 积分 |
|---|---|
| 每日签到 `daily_checkin` | +100 |
| 每日首聊 `ops_task_reward` | +200 |

打开 App 会自动签到（可在界面上关闭）。首聊任务要先真发一条对话，再上报事件才结算。

**两套凭据，别搞混**：

| 用途 | 凭据 | 接口 |
|---|---|---|
| 调模型 | `csk_` + 设备私钥 | `ds.croli.net/v1/messages` |
| 签到 / 积分 | `access_token`（Clerk OAuth） | `ds.croli.net/credits/v1/*` |

所以登录后 App 会把 `access_token` 一起存下来，并在成功页提供「复制 token」。

---

## 设备注册协议

```
POST api.croli.net/relay/api/device/challenge     (Bearer access_token)
  -> {"challenge":"<64位hex>","expiresIn":120}

POST api.croli.net/relay/api/device/register      (Bearer access_token)
  {
    "deviceId":    sha256(0x04||X||Y) 的 hex,
    "publicKey":   base64url(0x04||X||Y),           // 65 字节
    "challenge":   <上一步>,
    "signature":   base64url(DER(ECDSA-P256/SHA-256(<待签串>))),
    "keyStorage":  "keychain",                      // 不校验
    "machineHash": <任意 64 位 hex>,                 // 不校验
    "deviceName":  "whatever"
  }
  -> {"success":true,"deviceId":"..."}
```

**待签串**（三段 `\\n` 连接）：

```
croli-device-register
<challenge>
<machineHash>
```

前缀是 `croli-device-register`，不是 `register`。

`keyStorage` 和 `machineHash` 服务端**完全不校验内容**，给稳定值即可。

**设备与账号解耦**：注册出的设备可以配任何账号的 `csk_` 使用。

---

## 调模型的签名

签名串 6 行，`\\n` 连接、末尾不加换行：

```
<METHOD 大写>
<pathname，不含 query>
<timestamp，Unix 秒>
<nonce，16 字节 hex>
<sha256(body) hex>
<sha256(csk_) hex>
```

签名 = `base64url(DER(ECDSA-P256/SHA-256))`，四个头：

```
x-croli-device-id:   sha256(0x04 || X || Y) 的 hex
x-croli-timestamp:   Unix 秒
x-croli-nonce:       16 字节 hex
x-croli-signature:   base64url(DER(...))
```

另外必须带：

```
x-app: cli
User-Agent: claude-cli/<版本> (external, sdk-ts, agent-sdk/<版本>)
```

少了这两个头会被 `403 请将 Croli 升级到最新版本` 挡掉。

**注意**：签名只覆盖 pathname，不含 query string。

---

## 项目结构

```
app/src/main/
  java/com/croli/gateway/
    MainActivity.java    主界面（Material 3）
    LoginActivity.java   登录页（WebView + Clerk OAuth）
    Gateway.java         本地 HTTP 网关 + OpenAI/Anthropic 协议转换
    GatewayService.java  前台服务
    CroliSigner.java     ECDSA-P256 签名
    Registrar.java       设备注册
    Daily.java           签到 / 首聊 / 领取
    Creds.java           凭据存储
    Prefs.java           设置
    Lg.java              日志
    Bundled.java         构建期内置凭据（默认空）
  res/
    layout/              主界面 + 两个对话框
    values/colors.xml    Material 3 调色板
    values/themes.xml    Theme.Croli
    values-night/        深色主题
    drawable/            图标
```

---

## 已知限制

**账号有设备数量上限**（约 3 个）。满了返回 `403 account_device_limit`，
需要先删掉不用的设备。

**access_token 会过期**（24 小时）。过期后要重新登录才能再注册设备。
但 `csk_` + 已注册的设备不受影响，调模型照常。

**csk 可能被封**。返回 `403 User has been banned` 就是被封了，换账号。

**前台服务可能被杀**。国产系统的电池优化会干掉后台服务，
需要在系统设置里给本 App 关掉电池优化。

---

## 踩过的坑

| 现象 | 原因 |
|---|---|
| `403 请将 Croli 升级到最新版本` | 缺 `x-app: cli` 头或 `claude-cli` UA |
| `403 当前设备无法使用` | 设备私钥没注册，或 `device_id` 算错 |
| `403 User has been banned` | csk 被封了 |
| `443 account_device_limit` | 设备名额满了 |
| `invalid_signature` | 签名串格式不对，或签了 query string |
| App 起来但端口连不上 | 端口被占，换一个（`Gateway.DEFAULT_PORT`） |

---

## 风险提示

本项目仅供个人研究使用。多账号同机使用属于利用服务条款漏洞，有风控风险。
请遵守 Croli 的服务条款。

## License

MIT
