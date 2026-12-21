<img src="assets/icon.svg" width="64" height="64" alt="">

# noDownload

基于 **GeckoView + 内置 WebExtension** 的原生 Android（Kotlin + Jetpack Compose）视频嗅探与下载浏览器，聚焦 **MP4** 与 **M3U8 (HLS)** 流媒体的高命中率嗅探、并发下载、无损合流与离线播放。

## 核心特性

### 1. 内核级流媒体嗅探（GeckoView + 内置 MV2 WebExtension）
- **跨 `<iframe>` 全量拦截**：通过 [assets/sniffer/background.js](app/src/main/assets/sniffer/background.js) 监听 `webRequest.onSendHeaders` 与 `onHeadersReceived`，完整快照 `Cookie / Referer / Origin / User-Agent` 与鉴权请求头。
- **被动截获防 Token 失效**：使用 `filterResponseData` 透传读取 `#EXTM3U` 正文，避免二次请求导致一次性 Token 失效；支持**无后缀 / 混淆 MIME 的 M3U8 首包探测**（非 M3U8 立即 `disconnect()` 零开销放行）。
- **智能去重与子流折叠**：自动滤除 `< 500 KB` 贴片广告/短预览；Master Playlist 就位时自动折叠下属子视频/子音频 M3U8，按标签页独立隔离嗅探记录。

### 2. MP4 + M3U8 并发下载与防盗链对抗
- **M3U8 引擎**：协程并发拉取分片、断点续传、支持 `#EXT-X-MAP`（fMP4）、**AES-128-CBC 自动解密**（兼容显式 IV 与 `MEDIA-SEQUENCE` 默认 IV）、**伪装 PNG / JPEG / GIF 文件头加解密前后双向剥离**，以及基于 `#EXT-X-DISCONTINUITY` 的中途插播广告分片过滤。
- **HLS 音视频分轨无损合流**：解析 `#EXT-X-MEDIA:TYPE=AUDIO` 独立音轨，基于 Android 原生 `MediaExtractor + MediaMuxer` 按时间戳双轨交织写入并平滑补偿断点 PTS，无损封装为标准有声 `.mp4`。
- **MP4 引擎**：自动探测 `Range` 支持，多线程分片并发下载并持久化断点进度，不支持 `206` 时自动降级单流。
- **智能并发推荐与自定义**：实时评估当前网络类型（高速 Wi-Fi / Wi-Fi / 蜂窝 / 计费状态 / 估计下行带宽）与设备硬件（CPU 核心数、内存、省电模式），自动推荐最佳 M3U8 协程数与 MP4 线程数，亦支持手动滑块微调。

### 3. Obsidian Dark 现代移动端 UI（Jetpack Compose + Material 3）
- **单手浏览体验**：底部悬浮毛玻璃地址栏（支持滚动自动收起 / 一键展开、Chrome/Gecko UA 切换、物理回车键兼容）+ 右下角悬浮嗅探胶囊。
- **多标签页预览面板**：2 列标签卡片网格展示页面标题、域名、站点色标与各标签已嗅探视频数，支持一键新建、切换与关闭。
- **离线视频库与相册同步**：下载完成后通过 `MediaStore` 自动写入 `Movies/noDownload/` 同步至系统相册；支持异步抽帧真实视频封面（避开片头黑屏，内存 + 磁盘双缓存）与内置 Media3 ExoPlayer 离线播放。

## 技术栈

- **语言与 UI**：Kotlin 2.0、Jetpack Compose、Material 3
- **浏览器内核**：Mozilla GeckoView (`geckoview-arm64-v8a`) + 内置 Manifest V2 WebExtension
- **网络与并发**：OkHttp 4、Kotlin Coroutines、ForegroundService (`dataSync`)
- **媒体处理与播放**：Android `MediaExtractor` / `MediaMuxer` / `MediaMetadataRetriever`、AndroidX Media3 ExoPlayer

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
- **推送 `v*` 标签（如 `git tag v1.0.0 && git push origin v1.0.0`）**：自动创建 GitHub Release 并附带 `noDownload-v1.0.0-arm64-v8a-release.apk` 及 `.sha256` 校验文件。
- **自定义正式签名（可选）**：在仓库 `Settings → Secrets and variables → Actions` 配置以下 4 个 Secret 即可自动启用正式签名（未配置时默认回退 debug 签名以保证产物可直接安装）：
  - `RELEASE_KEYSTORE_BASE64`（`base64 -i release.jks | pbcopy`）
  - `RELEASE_STORE_PASSWORD`
  - `RELEASE_KEY_ALIAS`
  - `RELEASE_KEY_PASSWORD`

## 合规与免责声明

本项目仅用于技术学习与离线缓存合法公开的网页视频流，不支持也不提供任何绕过 DRM（如 Widevine）或受版权保护加密内容的能力。请遵守目标网站的服务条款及所在地区的法律法规。

## License

[MIT License](LICENSE)
