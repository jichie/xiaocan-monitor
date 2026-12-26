# 小蚕监控（Xiaochan Monitor）

<p align="center">
  <img src="docs/screenshots/hero-preview.png" alt="小蚕监控界面总览" width="100%" />
</p>

<p align="center">
  <a href="https://github.com/jichie/xiaocan-monitor/releases"><img src="https://img.shields.io/github/v/release/jichie/xiaocan-monitor?color=0EA586&style=flat-square&label=Release" alt="Latest Release" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-0EA586?style=flat-square" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.1.0-7F52FF?style=flat-square" alt="Kotlin 2.1.0" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/License-MIT-blue?style=flat-square" alt="MIT License" />
</p>

一款面向个人自用的 **小蚕惠生活 Android 监控与辅助客户端**（Kotlin + Jetpack Compose + Room + OkHttp），附带 **Windows 微信 PC 端认证头提取工具 / Agent Skill（[`skills/xiaocan-token`](skills/xiaocan-token)）**，方便在本地快速获取登录凭据并完成配置。

> **免责声明**：本项目仅供个人学习、研究与自用效率辅助，请遵守相关平台服务协议，切勿用于任何商业用途、恶意刷单或侵害他人权益的行为。使用本项目产生的任何风险由使用者自行承担。
>
> **⚠️ 频率与风控提示**：
> - 监控支持自定义刷新频率（轮询间隔），**请勿设置过快**，刷新过频容易触发平台 IP 风控 / 403 限流（建议结合需要设置合理间隔，并按需开启「Feed 推荐补充」）。
> - **推荐使用手机移动流量**运行监控；如设备已 Root，也可在设置中开启「Root 自动切网」以在风控时自动换网恢复。
> - 若不慎触发 IP 风控，**一般等待数小时后会自动解除**，期间可暂停监控或切换网络环境。

---

## ✨ 特色功能

### 1. 实时霸王餐监控与风控韧性
- **多维精准筛选**：支持自定义实付价格区间、最大距离、轮询间隔、允许平台（美团 / 饿了么 / 京东）、门店关键词黑名单，以及可选的 **Feed 推荐流补充**。
- **单选常用地址管理**：支持**关键词搜索 / GPS 定位 / IP 定位兜底**添加多个常用地点，点选即切换当前生效地址。
- **双渠道推送与去重**：支持 Android 本地通知与企业微信群机器人 Webhook 推送，内置当日去重缓存，并在仪表盘提供**实时竖轴动态时间线**（一键复制/清空日志）与**最近 200 条推送记录**抽屉回溯。
- **Token 过期监控**：自动解析 JWT 过期时间，后台持续监测并在即将过期或失效时主动提醒。
- **风控识别与 Root 自动切网**：自动识别网关 403 / WAF 拦截页；开启「Root 自动切网」后可在 IP 被风控时自动切换移动数据并驱逐旧连接池恢复采集。
- **保活与开机自启**：前台常驻服务 + 开机自动恢复 + 设置页一键引导「忽略电池优化」与 Android 14+「精确定时（闹钟和提醒）」权限。

### 2. 活动中心、自动抢单与全生命周期订单管理
- **精选活动 / 已抢订单 / 待抢队列三合一**：支持下拉刷新、按平台筛选、按实付最低 / 距离最近 / 返现最高排序。
- **自动抢单**：可独立配置自动抢单的实付金额区间、目标平台与白名单关键词，命中后自动报名并推送抢单结果到企业微信。
- **超前抢单券与红包叠加**：
  - 未开抢但处于提前 30 分钟窗口内的活动，点击抢单会自动识别并询问是否消耗**超前抢单券**。
  - **长按「抢单」按钮**可实时拉取账号红包列表，选择心仪红包叠加报名。
- **定时待抢队列**：**长按活动卡片**即可加入「待抢列表」，支持选择「准点开抢」或「提前 30 分钟用超前抢单券抢」，并支持同时绑定红包；依赖精确定时闹钟与服务器时间校准到点自动触发。
- **快捷交互与订单操作**：
  - **点按活动卡片**：一键复制门店名称，方便直接去外卖 App 搜索下单。
  - **使用延时券**：在已抢订单中查看并使用**普通延时券（每张 +1 小时）**或**当日延时券（每张 +0.5 小时）**，延长提交凭证截止时间。
  - **手动回填订单号 / 取消订单**：支持先单独回填外卖平台订单号，或二次确认后取消订单。
  - **凭证截止提醒**：已抢订单距凭证截止不足 20 分钟且未提交时自动提醒（支持选企业微信或本地通知渠道，并支持**一键发送测试提醒**）。

### 3. 一站式订单凭证抓取与自动提交（美团 / 饿了么 / 京东）
- **内置三平台订单 WebView 与完整审核链路**：从已抢订单一键打开对应外卖平台订单页，自动提取平台订单号、下单时间、实付金额与整页长截图（美团官方 `takeshot` + `html2canvas` + 原生 `PixelCopy` 逐屏拼接兜底），经签名直传腾讯云 COS 与 OCR 识别辅助提交凭证；支持手动补选**评价截图**与**店铺地址截图**，未完成订单自动仅回填单号。
- **多账号快照与隔离切号**：为美团 / 饿了么 / 京东分别保存多个登录会话快照，按平台严格隔离 Cookie / WebStorage / Service Worker，支持过期状态检测、一键快速切号与彻底清空重新登录。
- **京东外卖专属适配**：支持自动点击展开「配送骑手 / 支付方式等」折叠区，并内置三路推荐流检测（文案标题 / 容器属性 / 双列商品瀑布流网格），精准截到「实付」并自动裁掉底部商品推荐广告。

> **注意**：当前**美团**与**饿了么**的订单抓取及凭证提交流程已实测可用；**京东外卖平台的完整提交凭证流程尚未经过充分实测**，如遇适配异常欢迎提 Issue 反馈。

### 4. 每日自动任务与毫秒级权益抢券（独立于监控开关）
- **每日定时自动任务**（触发时间均可在设置页自定义到具体小时与分钟）：
  - **每日自动签到** + 自动领取每日饭票
  - **元宝乐园自动抽奖**：支持自定义每日目标次数（1–30 次），自动解析奖池与中奖名称
  - **元宝乐园待领奖励定时收取**：默认 20:05 错峰自动领取
- **会员权益定时抢券引擎**：
  - 支持 **大牌券（09:30）**、**网易云音乐会员（10:00 / 17:00 / 20:00 三场）**、**免单券（14:00）**、**返利券（09:00）** 独立开关控制。
  - 场次前自动执行服务器时间同步、RTT 网络延迟采样与连接池预热，实现毫秒级卡点触发。

### 5. 资产中心、凭据多方式导入与应用内更新
- **我的资产总览**：实时查看会员等级、脱敏 ID、可提现蚕豆、提现中金额、累计提现与近期提现记录，支持**一键发起提现**（内置 Web 提现页与客服兜底）。
- **卡券与红包明细**：按饭票 / 超前抢单券 / 延时券等分类统计，支持即将过期内联提醒与明细弹窗查看，以及可用红包分组展示。
- **三种账号凭据导入方式**：除配套的电脑端微信内存提取工具 [`skills/xiaocan-token`](skills/xiaocan-token) 外，App 设置页还支持 **一键导入 `.har` 抓包文件** 自动解析 `x-Sivir` / `X-Vayne` / `x-Teemo`，或直接手动粘贴填入。
- **GitHub Releases 自动与手动检查更新**：启动时自动静默检查新版本（内置 12 小时冷却与「忽略此版本」），亦可在 **「设置 → 系统与外观 → 检查更新」** 手动触发；自动匹配本机 CPU 架构（`arm64-v8a` / `armeabi-v7a` / `x86_64` / `universal`）直达下载。
- **「晴空青瓷」主题设计**：浅瓷画布 + 柔和描边卡片 + 青瓷主色 + 珊瑚红价格高亮，支持浅色 / 深色 / 跟随系统三种外观主题自由切换。

> **快捷操作提示**：在「活动中心」里，**点按卡片** = 复制店名，**长按卡片** = 预约定时待抢（可选超前券 + 红包），**长按「抢单」按钮** = 选择红包叠加抢单。

---

## 📱 应用界面预览

> 以下为实机运行截图（已对个人地址信息做模糊脱敏处理）。

| 监控仪表盘 | 活动列表与待抢 | 我的资产与卡券 | 偏好设置与地址管理 |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/01-dashboard.png" alt="监控仪表盘" width="210" /> | <img src="docs/screenshots/02-promo-list.png" alt="活动与订单" width="210" /> | <img src="docs/screenshots/03-mine.png" alt="我的资产" width="210" /> | <img src="docs/screenshots/04-settings.png" alt="偏好设置" width="210" /> |

---

## 🔑 配套工具：电脑端提取小蚕账号凭据（`skills/xiaocan-token`）

App 的抢单、订单查询、签到与资产管理需要配置小蚕登录认证头：
- **Token**（请求头 `x-Sivir`，三段式 JWT）
- **UserId**（请求头 `X-Vayne`）
- **SilkId**（请求头 `x-Teemo`）

仓库内置了一个 **Windows 零依赖脚本 & AI Agent Skill**（[`skills/xiaocan-token`](skills/xiaocan-token)），通过只读扫描本机微信 PC 端小程序运行时（`WeChatAppEx.exe`）内存，一键导出当前已登录账号的认证头，无需抓包、无需安装证书、不改系统代理。

### 前置条件
- **操作系统**：Windows 10 / 11
- **微信 PC 端**：微信 4.x（小程序进程为 `WeChatAppEx.exe`）
- **Python**：Python 3.8+（仅使用标准库，无需 `pip install`）
- **登录状态**：已在微信 PC 端登录本人账号，并**打开「小蚕惠生活」小程序**（在首页或「我的」页面点一下，确保触发过网络请求）

### 方式一：直接通过命令行运行（最简单）

1. 在电脑端微信打开「小蚕惠生活」小程序，随便点击刷新一次首页或「我的」页面。
2. 打开 PowerShell / 终端，运行：

```bash
python skills/xiaocan-token/scripts/extract_token.py --out .
```

3. 运行成功后，终端只输出**脱敏摘要**（不会把 Token 明文打印到控制台）：

```text
OK: saved ./xiaocan_headers.json / ./xiaocan_headers.txt | token_len=128 segs=3 | token_exp=2026-12-31 23:59:59 | Vayne=1000001 | Teemo=100000001
```

4. 在当前目录打开生成的 `xiaocan_headers.txt`（或 `xiaocan_headers.json`），将对应字段填入 App 的 **「设置 → 账号认证」** 中：

| 导出文件字段 | App 设置对应项 | 说明 |
| :--- | :--- | :--- |
| `Sivir` | **Token（x-Sivir）** | 完整三段式 JWT 字符串 |
| `Vayne` | **UserId（X-Vayne）** | 数字用户 ID |
| `Teemo` | **SilkId（x-Teemo）** | 数字蚕豆/账号标识 |

5. 配置保存后，建议立刻删除本地生成的 `xiaocan_headers.txt` / `xiaocan_headers.json`。

### 方式二：作为 AI Agent Skill 安装使用（Antigravity / Claude Code / Codex / Cursor 等）

将仓库里的 `skills/xiaocan-token` 整个文件夹复制到你的全局或项目 Skills 目录（例如 `~/.agents/skills/xiaocan-token` 或 `~/.claude/skills/xiaocan-token`）：

```powershell
# PowerShell 示例：安装到通用 Agent Skills 目录
Copy-Item -Recurse -Force ".\skills\xiaocan-token" "$HOME\.agents\skills\xiaocan-token"
```

安装完成后，只要在对话里直接说「帮我提取小蚕 token」或「导出小蚕登录态」，AI 助手就会自动调用该 Skill 并在本地生成文件（同时严格遵守不把 Token 明文回显到对话的安全规则）。

### 常见问题排查

| 提示 / 现象 | 原因与解决方法 |
| :--- | :--- |
| `NO_PROCESS` | 微信 PC 端未启动或尚未打开小程序。请先打开微信并进入「小蚕惠生活」小程序再重试。 |
| `NO_TOKEN` | 小程序刚打开尚未发起带认证头的接口请求。请在小程序内切到「我的」或下拉刷新首页后重跑；仍找不到时加上 `--process WeChatAppEx.exe,Weixin.exe`。 |
| 扫到旧 Token / 刚重新登录 | 脚本按内存频次优选；若刚切换账号，请彻底关闭小程序窗口再重新打开并刷新页面，然后再提取。 |
| 提取其他小程序请求头 | 支持通过 `--headers "x-token,userId" --name myapp` 自定义提取其他微信小程序的 `wx.request` 认证头。 |

> **安全提醒**：`xiaocan_headers.json` / `xiaocan_headers.txt` 等同于你的登录态明文，**请勿提交到 Git、不要发到群聊或截图公开**，填入 App 后即可删除。本工具仅用于读取用户本机自己登录的进程内存。

---

## 🛠️ 构建与开发

### 技术栈
- **语言**：Kotlin 2.1.0（JVM Target 17）
- **UI**：Jetpack Compose（Material 3，Compose BOM `2024.12.01`）
- **数据层**：Room 2.6（KSP）+ Jetpack DataStore Preferences
- **网络与图片**：OkHttp 4.12 + Coil Compose + 腾讯云 COS Android SDK（内置于 `app/libs/`）

### 项目结构

```text
xiaocan-monitor/
├── app/
│   ├── libs/                        # COS 上传所需 AAR 依赖
│   └── src/main/java/com/yourname/xiaocan/
│       ├── MainActivity.kt          # 主导航与底部栏
│       ├── SimpleWebActivity.kt     # 通用内置浏览器
│       ├── autoreview/              # 三平台订单抓取、长截图与自动提交凭证
│       ├── data/
│       │   ├── api/                 # 小蚕 RPC 接口、加解密、账户接口
│       │   ├── db/                  # Room 数据库（地址/历史/订单/待抢队列）
│       │   ├── model/               # 数据模型与配置项
│       │   ├── repository/          # 仓库层
│       │   └── store/               # DataStore 持久化配置
│       ├── service/                 # 前台监控服务、权益抢券引擎、每日定时任务、截止提醒
│       └── ui/                      # 晴空青瓷主题、仪表盘、活动/订单/待抢、我的、设置页
├── skills/
│   └── xiaocan-token/               # Windows 微信 PC 端认证头提取 Skill 与 Python 脚本
└── docs/
    └── screenshots/                 # 应用展示截图
```

### 直接下载安装包

前往 [GitHub Releases](https://github.com/jichie/xiaocan-monitor/releases) 下载对应架构的 APK：

| 文件名 | 适用设备 |
| :--- | :--- |
| `xiaocan-monitor-v*-arm64-v8a.apk` | **主流 64 位 Android 手机（绝大多数用户推荐）** |
| `xiaocan-monitor-v*-armeabi-v7a.apk` | 较老的 32 位 ARM Android 设备 |
| `xiaocan-monitor-v*-x86_64.apk` | Android 模拟器 / x86_64 平板 / WSA |
| `xiaocan-monitor-v*-universal.apk` | 全架构通用包（不确定设备架构时选此包） |

### 自行编译

需要 JDK 17 与 Android SDK（`compileSdk = 34`，`minSdk = 26`）：

```bash
# Debug 包
./gradlew assembleDebug

# Release 未签名包（单包，产物位于 app/build/outputs/apk/release/）
./gradlew assembleRelease

# Release 多架构分包（arm64-v8a / armeabi-v7a / x86_64 / universal）
./gradlew assembleRelease -PabiSplits
```

---

## 📄 开源协议

本项目基于 [MIT License](LICENSE) 开源。
