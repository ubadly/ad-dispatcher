package logger

import (
	"io"
	"log/slog"
	"os"
	"path/filepath"
	"time"
)

// New 初始化 slog 运行日志：标准输出 + 文件落地（JSON 格式，含 trace_id 等字段）。
func New(level, fileDir string) (*slog.Logger, io.Closer, error) {
	var lvl slog.Level
	switch level {
	case "debug":
		lvl = slog.LevelDebug
	case "warn":
		lvl = slog.LevelWarn
	case "error":
		lvl = slog.LevelError
	default:
		lvl = slog.LevelInfo
	}

	opts := &slog.HandlerOptions{Level: lvl}

	var closer io.Closer = nopCloser{}
	if fileDir != "" {
		if err := os.MkdirAll(fileDir, 0o755); err != nil {
			return nil, nil, err
		}
		name := filepath.Join(fileDir, time.Now().Format("2006-01-02")+".log")
		f, err := os.OpenFile(name, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
		if err != nil {
			return nil, nil, err
		}
		closer = f
	}

	var out io.Writer = os.Stdout
	if closer != nil {
		if f, ok := closer.(*os.File); ok {
			out = io.MultiWriter(os.Stdout, f)
		}
	}

	logger := slog.New(slog.NewJSONHandler(out, opts))
	slog.SetDefault(logger)
	return logger, closer, nil
}

type nopCloser struct{}

func (nopCloser) Close() error { return nil }
