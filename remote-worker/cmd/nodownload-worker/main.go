package main

import (
	"context"
	"flag"
	"log"
	"net/http"
	"os"
	"os/signal"
	"runtime/debug"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/nodownload/remote-worker/internal/server"
	"github.com/nodownload/remote-worker/internal/worker"
)

func main() {
	var (
		listenAddr         = flag.String("listen", envOrDefault("NODOWNLOAD_LISTEN", "0.0.0.0:9830"), "HTTP listen address")
		token              = flag.String("token", os.Getenv("NODOWNLOAD_TOKEN"), "Bearer token required for all API calls")
		outputDir          = flag.String("output-dir", envOrDefault("NODOWNLOAD_OUTPUT_DIR", "/tmp/mountd/disk1_part1/noDownload"), "Directory where finished videos are saved")
		workDir            = flag.String("work-dir", os.Getenv("NODOWNLOAD_WORK_DIR"), "Directory for temporary segments & metadata (defaults to sibling .nodownload_work)")
		requireMount       = flag.String("require-mount", os.Getenv("NODOWNLOAD_REQUIRE_MOUNT"), "Optional external mount point that must be mounted separately from '/'")
		m3u8Concurrency    = flag.Int("m3u8-concurrency", envIntOrDefault("NODOWNLOAD_M3U8_CONCURRENCY", 6), "Concurrent M3U8 segment downloads per task")
		mp4Threads         = flag.Int("mp4-threads", envIntOrDefault("NODOWNLOAD_MP4_THREADS", 4), "Concurrent Range threads for MP4 downloads")
		maxConcurrentTasks = flag.Int("max-tasks", envIntOrDefault("NODOWNLOAD_MAX_TASKS", 2), "Maximum simultaneous download tasks")
		ffmpegPath         = flag.String("ffmpeg", os.Getenv("NODOWNLOAD_FFMPEG"), "Optional path to ffmpeg binary")
		memLimitMB         = flag.Int64("mem-limit-mb", envInt64OrDefault("NODOWNLOAD_MEM_LIMIT_MB", 64), "Soft Go GC memory limit in MiB (0 disables)")
	)
	flag.Parse()

	if *memLimitMB > 0 {
		debug.SetMemoryLimit(*memLimitMB * 1024 * 1024)
	}

	if strings.TrimSpace(*token) == "" {
		log.Println("WARNING: --token is empty; API authentication is disabled. Set --token or NODOWNLOAD_TOKEN before exposing on a shared network.")
	}

	mgr, err := worker.NewManager(worker.Config{
		OutputDir:          *outputDir,
		WorkDir:            *workDir,
		RequireMount:       *requireMount,
		M3u8Concurrency:    *m3u8Concurrency,
		Mp4Threads:         *mp4Threads,
		MaxConcurrentTasks: *maxConcurrentTasks,
		FFmpegPath:         *ffmpegPath,
	})
	if err != nil {
		log.Fatalf("failed to initialize worker manager: %v", err)
	}
	defer mgr.Close()

	srv := &http.Server{
		Addr:              *listenAddr,
		Handler:           server.New(mgr, *token),
		ReadHeaderTimeout: 15 * time.Second,
	}

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
	go func() {
		sig := <-sigCh
		log.Printf("received signal %s, shutting down gracefully...", sig)
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = srv.Shutdown(ctx)
		mgr.Close()
	}()

	health := mgr.Health(context.Background())
	log.Printf(
		"nodownload-worker v%s (%s) listening on %s | output=%s | mountHealthy=%v | free=%dMB | pureGoRemux=true | ffmpeg=%v | memLimit=%dMiB",
		health.Version,
		health.Arch,
		*listenAddr,
		health.OutputDir,
		health.MountHealthy,
		health.FreeSpaceBytes/(1024*1024),
		health.FFmpegAvailable,
		*memLimitMB,
	)

	if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("http server error: %v", err)
	}
}

func envOrDefault(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

func envIntOrDefault(key string, fallback int) int {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
	}
	return fallback
}

func envInt64OrDefault(key string, fallback int64) int64 {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		if n, err := strconv.ParseInt(v, 10, 64); err == nil {
			return n
		}
	}
	return fallback
}
