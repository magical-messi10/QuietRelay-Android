# Quiet Relay

把选定的 Android 通知、短信和来电提醒转发到 iPhone 上的 [Bark](https://github.com/Finb/Bark)。如果你希望在 Apple Watch 上查看提醒，请同时检查 iPhone 的通知镜像设置。Quiet Relay 没有独立的 watchOS 客户端。

**1.4.1（44）** · Android 12 及以上 · Mochi 0.7.0 / Nothing · [从源码构建](#从源码构建)

**源码许可** · [MIT + NO CLAUDE 1.0](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md) · [安全问题反馈](SECURITY.md)

Quiet Relay 的原创部分采用 `LicenseRef-MITNC-1.0`。第 2 条对 Anthropic、关联方及条款定义的其他主体保留权利，独立用户使用工具的范围见第 2(c) 条。该许可限制特定使用者，因此本项目按源码可见（source-available）方式发布，不属于 OSI 定义的开源软件。再分发时须保留版权、许可声明及排除条款。第三方内容按各自的许可使用。

```mermaid
flowchart LR
    A["Android 应用 / 短信 / 来电通知"] --> B["Quiet Relay 本机过滤与路由"]
    B --> C["AES-256-GCM 本机加密"]
    C --> D["Bark 官方推送服务 (api.day.app/push)"]
    D --> E["iPhone 上的 Bark 解密并展示"]
    E --> F["Apple Watch（经 iOS / watchOS 通知镜像）"]
```

> **「已提交」表示 Bark 已受理请求。** 是否成功解密、显示或在手表上提醒，需要在接收端确认。当前仅支持 Bark 官方服务。

## 第一次配置

1. 在 iPhone 的 Bark 中复制官方推送链接或设备密钥，设置 AES-256-GCM 加密。密码使用 32 个可打印的 ASCII 字符，不含空格。
2. 在 Android 打开「首页 → 接收设备」，添加设备，填写名称、类型、Bark 密钥和相同的加密密码。可添加最多 8 台设备，允许同类型，每台使用独立的 Bark 密钥。
3. 勾选默认接收设备，点「完成」保存。可用「发送测试」核对接收端能否正确显示内容。
4. 在系统设置中授予通知使用权。打开「设置 → 转发规则」选择「仅锁屏」或「始终」。在「应用」中逐项核对转发范围、正文显示方式和专属设备，尤其留意短信与验证码。
5. 打开首页右上角的电源开关。收不到提醒时，先看「设置 → 转发自检」和「设置 → 后台运行」。如需重新查看配置过程，选择「设置 → 重播引导」。

## 日常使用

| 场景 | 操作与结果 |
| --- | --- |
| 只让某台设备接收某个应用 | 为应用指定专属设备。目标失效时会阻断该次转发。清空默认设备会暂停所有自动转发，包括专属路由。 |
| 更换设备凭据 | 在接收设备卡片内展开「编辑」。停用或换密后重新核对接收范围，删除前先解除专属绑定。 |
| 减少打扰 | 在「设置 → 通知过滤」配置重复、常驻、关键词和发件人过滤。双开应用能否单独识别取决于系统。 |
| 识别来电 | 在「设置 → 来电识别」按需授权。未授权电话状态时依赖拨号器通知。通话记录权限用于获取响铃事件携带的号码，不查询历史通话。通讯录权限用于本机匹配姓名。 |
| 查询转发结果 | 在首页拖动折线选时段，多设备时可按设备筛选。进入「转发记录」可继续按来源和结果筛选。汇总按自动通知去重，部分成功可同时出现在「已提交」和「异常」，测试不计量。 |

## 隐私和记录

- 通知使用权允许应用读取系统通知。标题、正文等内容在本机加密后提交至 `https://api.day.app/push`。请求中包含设备密钥、密文和初始化向量，服务端也能看到请求时间和来源 IP。
- 设备凭据由 Android Keystore 支持的密钥保护。来电、短信和识别出的敏感通知不留历史正文。符合保存条件的普通通知正文加密留在本机。请勿在 Issue、日志或测试中填写真实通知、联系人或密钥。
- 在「设置 → 记录与清理」可选择长期保存或定期清理。**搜索词和日期筛选不会缩小手动清空范围**，操作前请核对确认框。历史数据库升级到 v2 后不支持直接降级。
- 应用图标在本机匹配，无需上传应用清单或本机图标。图标地址随消息加密。接收端取图时，GitHub 能看到所请求的图标路径和请求 IP。可在「设置 → 应用图标」调整。

## 从源码构建

仓库提供源码，不含签名密钥和 APK。准备 JDK 17、Android SDK 36，配置 Android SDK 路径。在仓库根目录运行 Gradle Wrapper 9.3.0。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

macOS 和 Linux 用 `./gradlew` 替换 `.\gradlew.bat`。Debug 包输出至 `app/build/outputs/apk/debug/`。仪器测试会写入测试数据，请仅在隔离的测试模拟器中运行 `:app:connectedDebugAndroidTest`。

- 源码默认 Debug 包名为 `app.quietrelay.android.localtest`，与正式版数据独立。只在一版开启自动转发，以免重复提醒。
- `:app:assembleRelease` 生成未签名的 `app.quietrelay.android` 安装包。覆盖安装需要匹配原签名，请勿为解决签名冲突直接卸载有数据的版本。

## 第三方资源

[构建配置](app/build.gradle.kts)列出了 AndroidX Compose、Mochi 和 OkHttp 等依赖。图标索引已随源码提供，按需执行 `node tools/build-icon-index.mjs` 重新生成。

| 资源 | 用途 | 说明 |
| --- | --- | --- |
| [Mochi Compose](https://github.com/feice11/mochi-compose) | 界面、Nothing 主题和 Lucide 图标 | 0.7.0 正式版 |
| Inter | 西文与数字 | [字体许可](app/src/main/res/raw/inter_license.txt) |
| 思源黑体 CN | 中文 | [字体许可](app/src/main/assets/source_han_license.txt) |
| [Delta Icons 贡献者](https://github.com/Delta-Icons/android/tree/7b4b715ac6ee051ec795be42dc2344f26ceaa6ab) | 普通应用离线包名图标索引及接收端按需拉取图源 | [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/) |
