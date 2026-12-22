# noDownload Remote Worker

轻量级纯 Go 远端下载与流媒体合流服务端，面向 OpenWrt / Linux 软路由（如 GL-MT3000 ARM64 / x86_64）裸跑设计：

- **零外部依赖**：单静态二进制（`CGO_ENABLED=0`），内置纯 Go MPEG-TS / fMP4 → MP4 无损合流器与 `faststart`（`moov` 前置），不依赖 `ffmpeg` 也可完整落盘可拖动的 `.mp4`。
- **低内存低闪存护航**：默认 `GOMEMLIMIT=64MiB`，分片流式写盘；支持 `--require-mount` 校验外接盘挂载，防止外接硬盘断开时误写内部 `/overlay` 或 `/tmp`。
- **100% 对齐 Android 嗅探端特性**：支持透传 `Cookie / Referer / Origin / UA`、消费 `rawM3u8Text` 防一次性 Token 失效、AES-128-CBC 解密、伪装图片头剥离、`#EXT-X-DISCONTINUITY` 插播广告过滤、音视频双轨合流、MP4 多线程 Range 断点续传。
- **远程播放与拉回本机**：内置 HTTP `Range` (`206 Partial Content`) 串流接口 `/api/v1/files/{id}/stream`，可直接供 noDownload App 经 Mesh 远程播放或多线程拉回手机相册/保险箱。

## 交叉编译

```bash
# ARM64 OpenWrt (e.g. GL-MT3000 / NanoPi)
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o dist/nodownload-worker-linux-arm64 ./cmd/nodownload-worker

# x86_64 OpenWrt / Linux
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o dist/nodownload-worker-linux-amd64 ./cmd/nodownload-worker
```

## OpenWrt 部署示例

1. 将编译好的二进制放到外接硬盘（0 内部闪存占用）：
   ```sh
   mkdir -p /tmp/mountd/disk1_part1/.nodownload_bin
   chmod +x /tmp/mountd/disk1_part1/.nodownload_bin/nodownload-worker
   ```
2. 创建 `/etc/nodownload-worker.conf`：
   ```sh
   LISTEN="0.0.0.0:9830"
   TOKEN="your-secret-token"
   OUTPUT_DIR="/tmp/mountd/disk1_part1/noDownload"
   WORK_DIR="/tmp/mountd/disk1_part1/.nodownload_work"
   REQUIRE_MOUNT="/tmp/mountd/disk1_part1"
   ```
3. 安装 `procd` 启动脚本：
   ```sh
   cp deploy/openwrt/nodownload-worker.init /etc/init.d/nodownload-worker
   chmod +x /etc/init.d/nodownload-worker
   /etc/init.d/nodownload-worker enable
   /etc/init.d/nodownload-worker start
   ```
