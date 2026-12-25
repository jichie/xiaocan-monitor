---
name: xiaocan-token
description: 从本机微信小程序(小蚕惠生活)的运行进程内存中提取登录认证头 x-Sivir(token)/X-Vayne(userId)/x-Teemo(silkId) 等值并写入本地文件。当用户提到提取小蚕token、小程序认证头、silkId、登录态、写小蚕签到/自动化脚本需要凭据时使用；也可用 --headers 参数提取其他小程序的自定义认证头。
---

# 小蚕惠生活 token 提取

从本机已登录的微信小程序进程内存中提取认证头，写入当前目录的
`xiaocan_headers.json` / `xiaocan_headers.txt`。

## 前提（缺一不可）

- Windows + 微信 4.x（小程序运行时进程名 `WeChatAppEx.exe`）
- 目标账号已在微信里登录过**小蚕惠生活**小程序
- 小程序当前是打开状态（至少停留在任一页面，保证触发过接口请求）
- Python 3.8+（仅标准库）

## 快速开始

```bash
python "<skill目录>/scripts/extract_token.py" --out .
```

`<skill目录>` 即本 SKILL.md 所在目录。脚本会：

1. 自动找到所有 `WeChatAppEx.exe` 进程并扫描私有内存
2. 按 header 名抓值：`Sivir`(token,取完整JWT) / `Vayne`(userId) / `Teemo`(silkId) / `Session-Id` / `Nami` / `Ashe`
3. 把结果写入 `--out` 目录（默认当前目录），**stdout 只输出摘要（长度/过期时间/非敏感字段），不回显 token 本身**

成功输出形如：

```
OK: saved ./xiaocan_headers.json / ./xiaocan_headers.txt | token_len=128 segs=3 | token_exp=2026-12-31 23:59:59 | Vayne=1000001 | Teemo=100000001
```

让用户直接打开 `xiaocan_headers.txt` 复制值，**不要试图把 token 全文贴进对话**（客户端脱敏会把值弄坏，出现过 `...` 截断问题）。

## 常见失败

| 现象 | 处理 |
|---|---|
| `NO_PROCESS` | 微信没开或小程序没打开；先在微信里打开小蚕惠生活再跑 |
| `NO_TOKEN` | 小程序打开但没发过请求：进首页/个人页逛一下再重跑；仍不行加 `--process WeChatAppEx.exe,Weixin.exe` |
| token 过期（对照 `token_exp`） | 保持小程序打开重跑即可拿到新值 |
| 提取到旧值 | 脚本按出现频次选值；若账号重新登录过，先关掉小程序再重开，触发新 token 后再跑 |

## 提取其他小程序的认证头

方法本身不限于小蚕：只要小程序给 `wx.request` 注入自定义头，就能按头名抓。例如：

```bash
python "<skill目录>/scripts/extract_token.py" --headers "x-token,userId" --name myapp
```

前提是知道小程序代码里用的 header 名（抓包或反编译 wxapkg 可得）。

## 安全

- 输出文件等于登录态明文，提醒用户：不进 git、不发群、用完可删
- 本方法只读本机、本用户、自己登录的进程内存，不改系统设置不碰网络
