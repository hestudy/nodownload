<img src="assets/icon.svg" width="64" height="64" alt="">

# noDownload

基于 **GeckoView + 内置 WebExtension** 的原生 Android（Kotlin + Jetpack Compose）视频嗅探与下载浏览器，聚焦 **MP4** 与 **M3U8 (HLS)** 流媒体的高命中率嗅探、并发下载、无损合流与离线播放。

## 核心特性

### 1. 内核级流媒体嗅探（GeckoView + 内置 MV2 WebExtension）
- **跨 `<iframe>` 全量拦截**：通过 [assets/sniffer/background.js](app/src/main/assets/sniffer/background.js) 监听 `webRequest.onSendHeaders` 与 `onHeadersReceived`，完整快照 `Cookie / Referer / Origin / User-Agent` 与鉴权请求头。
- **被动截获防 Token 失效**：使用 `filterResponseData` 透传读取 `#EXTM3U` 正文，避免二次请求导致一次性 Token 失效；支持**无后缀 / 混淆 MIME 的 M3U8 首包探测**（非 M3U8 立即 `disconnect()` 零开销放行）。
- **智能去重、切集分组、直播识别与在线试播**：自动滤除 `< 500 KB` 贴片广告/短预览；Master Playlist 就位时自动折叠下属子流；同域名切集自动区分「当前页 / 历史页」并支持一键清空，实时直播流自动标注；**待下载列表支持一键在线流式预览播放**（复用完整防盗链 Header，试看确认后直接下载）。
- **网页兼容性与流畅浏览**：`webRequest` 阻塞监听精确排除 CSS/字体/脚本/图片消除无样式闪烁（FOUC），配合 `coverUntilFirstPaint` 暗色首帧遮罩；默认原生一致的 Gecko/Firefox 移动版 UA（支持一键切换 Chrome UA）；内置唤端协议拦截（`intent://` 自动提取 `browser_fallback_url`）、网页全屏自动横屏、原生 JS 弹窗与 `<select>` 下拉框、长按链接菜单、切 Tab 零重载保活，以及非无痕标签页冷重启自动恢复与起始页「最近访问」历史联想。

### 2. MP4 + M3U8 并发下载与防盗链对抗
- **M3U8 引擎**：协程并发拉取分片、本地缓存 `playlist.m3u8` 防一次性 Token 重试失效、5 次指数退避抗弱网重试、支持 `#EXT-X-MAP`（fMP4）、**AES-128-CBC 自动解密**（兼容显式 IV 与 `MEDIA-SEQUENCE` 默认 IV）、**伪装 PNG / JPEG / GIF 文件头加解密前后双向剥离**，以及基于 `#EXT-X-DISCONTINUITY` 的中途插播广告分片过滤。
- **HLS 音视频分轨无损合流**：解析 `#EXT-X-MEDIA:TYPE=AUDIO` 独立音轨，基于 Android 原生 `MediaExtractor + MediaMuxer` 按时间戳双轨交织写入并平滑补偿断点 PTS，无损封装为标准有声 `.mp4`。
- **MP4 引擎**：自动探测 `Range` 支持，多线程分片并发下载并原子持久化断点进度（失败/改并发数不丢进度 + 块内自动重试），不支持多块时单流模式同样支持 `Range` 断点续传。
- **智能并发推荐与下载健壮性**：实时评估当前网络与设备硬件推荐最佳 M3U8 协程数与 MP4 线程数（支持滑块自定义）；内置纯函数下载状态机防并发竞态、重复任务自动去重、入队前磁盘空间预检、启动自动清理孤儿临时分片目录，以及下载页电池优化引导。

### 3. Obsidian Dark 现代移动端 UI（Jetpack Compose + Material 3）
- **无遮挡单手浏览体验**：底部紧凑停靠地址栏（紧贴视口下方 0 像素遮挡网页，支持滚动防抖自动收起、软键盘自动避让、一键清空与复制网址），嗅探到视频时在底栏内嵌高亮渐变下载按钮（`↓ N`）。
- **多标签页预览面板**：2 列标签卡片网格展示页面标题、域名、站点色标与各标签已嗅探视频数，支持普通 / 无痕标签一键新建、切换与关闭。
- **离线视频库与增强播放器**：下载完成后通过 `MediaStore` 自动写入 `Movies/noDownload/` 同步至系统相册；支持真实视频封面抽帧与内置 Media3 ExoPlayer 离线播放（支持防息屏常亮、音频焦点/拔耳机自动暂停、一键横屏全屏）。

### 4. 私密保险箱与无痕浏览
- **无痕标签页与脱敏下载**：基于 GeckoView `usePrivateMode(true)` 隔离 Cookie 与浏览历史；无痕标签嗅探的视频默认走私密加密通道，前台通知栏自动脱敏隐藏标题，且不写入系统相册与公共下载列表。
- **隐蔽入口与双重认证**：长按或连点 5 次「离线视频库」标题呼出保险箱；支持系统生物识别（指纹/面容）与 6 位 PIN 码（PBKDF2-HMAC-SHA256），并可选配**伪装诱饵密码**（输入诱饵 PIN 展示空保险箱）。
- **整文件硬件绑定加密存储**：通过 `AndroidKeyStore` 硬件主密钥封装 256 位数据密钥；视频采用 `AES-256-CTR` 整文件加密（`.enc`，支持任意字节偏移随机 Seek），索引与缩略图采用 `AES-256-GCM` 加密；支持从离线库一键隐藏入库（同步删除相册公开副本）与一键移出恢复。
- **零临时文件安全播放与防泄密**：自定义 Media3 `EncryptedFileDataSource` 实现纯内存流式解密播放；进入保险箱或无痕浏览时动态启用 `FLAG_SECURE` 禁止系统截屏与多任务预览泄露，切后台自动上锁并清空内存缓存，清单强制禁用系统云备份（`allowBackup="false"`）。

### 5. 视频帧预览与 24 帧交互式故事板
- **渐进式 A+B 帧预览引擎**：后台异步生成 `4×6`（24 帧）雪碧图缓存，拖动进度条直接裁切绘制实现 60fps 零延迟跟手预览；雪碧图就绪前自动通过单线程常驻 `RealtimeFrameExtractor` 实时抽帧兜底。
- **密文零落盘抽帧**：通过自定义 `EncryptedMediaDataSource`（`android.media.MediaDataSource`）直接对保险箱 `.enc` 视频流式抽帧，生成的雪碧图经 `AES-256-GCM` 加密存为 `.senc`，磁盘全程不落明文。
- **升级版全屏播放器 HUD**：自定义进度条 + 跟手悬浮帧预览气泡、倍速切换（`0.75x ~ 2.0x`）、±10 秒快进/快退，以及一键展开的 **24 帧全片故事板**（点击任意关键帧精准跳转）。
- **卡片长按多帧巡览**：离线视频库与私密保险箱中的任意视频卡片均支持长按开启多帧循环预览（`多帧巡览` / `密文巡览`），轻点直接播放。

### 6. 检查更新与内置自更新
- **GitHub Releases 自动与手动检查**：支持启动静默检查（6 小时节流 + 跳过此版本记忆）及从起始页版本胶囊 / 底部「更多」菜单手动实时检查更新。
- **应用内断点下载与 SHA-256 校验**：支持应用内拉取对应 ABI 的最新 Release APK（含 HTTP `Range` 断点续传、实时进度与后台下载），下载完成后自动核对远端 SHA-256 摘要，校验失败即刻清除损坏文件。
- **一键拉起系统安装器**：通过 `FileProvider` 安全授权拉起系统覆盖安装，首次缺失「安装未知应用」权限时自动引导授权并在返回应用后自动续接安装。

### 7. 本机抓取 + 软路由远端下载、LuCI 与 Web 控制台
- **零依赖纯 Go 软路由服务（`remote-worker/`）**：`CGO_ENABLED=0` 静态单二进制（~6.8 MB，常驻内存 ~6–15 MB，适配 OpenWrt ARM64 / x86_64 裸跑），内置纯 Go MPEG-TS / fMP4 → MP4 无损合流与 `faststart` 元数据前置，无需 `ffmpeg` 即可完整复刻防盗链 Header、`rawM3u8Text` 防一次性 Token 失效、AES-128 解密、伪装图片头剥离、插播广告过滤与双轨合流；支持外接盘挂载护栏（`--require-mount`）防写爆内部闪存。
- **App 全链路集成**：支持在设置页配置软路由 Mesh / 局域网地址与 Bearer Token 并一键连通性测试；嗅探弹窗一键切换「本机下载 / 推给软路由」（无痕标签页默认锁定本机私密下载）；下载页新增「软路由」实时任务视图（源站 403 支持一键回退本机下载）；视频库新增「软路由库」支持经 Mesh 直接远程串流播放及一键多线程拉回相册或私密保险箱。
- **远端私密空间（零明文、零密钥落软路由）**：支持将视频直接按本机一致的 `NDVLT001`（AES-256-CTR）整文件加密落盘到软路由隐藏目录 `.nodownload_vault/`，元信息与标题经 AES-256-GCM 加密，密钥由 6 位 PIN + 软路由公开盐值通过 `PBKDF2-HMAC-SHA256` 跨设备派生、仅驻留内存用后即焚；私密任务与文件在公开列表、Samba 与 Web 控制台完全不可见，App 解锁私密空间后支持经 HTTP `Range` 在手机内存中实时流式解密播放（含拖动与 `FLAG_SECURE`）及零明文拉回本机保险箱。
- **原生 LuCI 插件 + 内置 Web 控制台**：提供 OpenWrt 原生 LuCI 插件（`服务 → noDownload`，标准 UCI 配置、保存即重载、实时日志）与内嵌于 Go 二进制的零外链 Web 控制台（支持在线播放与手动提交任务）。

## 技术栈

- **语言与 UI**：Kotlin 2.0、Jetpack Compose、Material 3
- **浏览器内核**：Mozilla GeckoView (`geckoview-arm64-v8a`) + 内置 Manifest V2 WebExtension
- **网络与并发**：OkHttp 4、Kotlin Coroutines、ForegroundService (`dataSync`)
- **媒体处理与播放**：Android `MediaExtractor` / `MediaMuxer` / `MediaMetadataRetriever` / `MediaDataSource`、AndroidX Media3 ExoPlayer
- **安全与隐私**：`AndroidKeyStore`、`AES-256-CTR` / `AES-256-GCM`、`PBKDF2WithHmacSHA256`、AndroidX `BiometricPrompt`、`FLAG_SECURE`

## 本地构建与测试

环境要求：JDK 17、Android SDK 35。

```bash
# 运行全部单元测试
./gradlew testDebugUnitTest

# 编译 Debug APK（产物：app/build/outputs/apk/debug/app-debug.apk）
./gradlew assembleDebug

# 编译压缩裁剪后的 Release APK（产物：app/build/outputs/apk/release/app-release.apk）
./gradlew assembleRelease
```

## GitHub Actions 自动构建 Release APK

仓库已内置 [.github/workflows/release-apk.yml](.github/workflows/release-apk.yml)：

- **每次推送 `main` / PR / 手动触发**：自动运行全部单元测试并构建 Release APK，上传至 Actions Artifacts（保留 30 天）。
- **推送 `v*` 标签（如 `git tag v1.6.0 && git push origin v1.6.0`）**：自动创建 GitHub Release 并附带 `noDownload-v1.6.0-arm64-v8a-release.apk`（含 `.sha256`）、`nodownload-worker-v1.6.0-linux-arm64` / `amd64` 软路由二进制与 OpenWrt LuCI 部署包。
- **自定义正式签名（可选）**：在仓库 `Settings → Secrets and variables → Actions` 配置以下 4 个 Secret 即可自动启用正式签名（未配置时默认回退 debug 签名以保证产物可直接安装）：
  - `RELEASE_KEYSTORE_BASE64`（`base64 -i release.jks | pbcopy`）
  - `RELEASE_STORE_PASSWORD`
  - `RELEASE_KEY_ALIAS`
  - `RELEASE_KEY_PASSWORD`

## 合规与免责声明

本项目仅用于技术学习与离线缓存合法公开的网页视频流，不支持也不提供任何绕过 DRM（如 Widevine）或受版权保护加密内容的能力。请遵守目标网站的服务条款及所在地区的法律法规。

## License

[MIT License](LICENSE)
