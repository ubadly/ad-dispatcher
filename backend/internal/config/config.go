package config

import (
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

// Config 服务运行配置（来自环境变量）。
type Config struct {
	Addr                string
	DBURL               string
	LogLevel            string
	LogDir              string
	AssetDir            string
	DeviceLogDir        string
	DeviceSecret        string // 设备签名共享 secret
	JWTSecret           string
	JWTExpire           time.Duration
	SignTTL             time.Duration // 签名时间戳容忍窗口
	DefaultAdmin        string
	DefaultPass         string
	MigrationsDir       string
	HTTPTimeout         time.Duration
	CleanUploadTmp      bool
	MQTTBroker          string
	MQTTPort            int // 下载并发数：同一时刻允许多少台设备下载同一策略的素材（默认 1 = 严格串行）。
	DownloadConcurrency int
	// 单台设备占用下载名额的最长时间（秒），超时自动释放，防止设备崩溃后队列卡死。
	DownloadLeaseSec int
}

func Load() *Config {
	c := &Config{
		Addr:          env("ADDR", ":8080"),
		DBURL:         env("DB_URL", "postgres://postgres:postgres@localhost:5432/ad_dispatcher?sslmode=disable"),
		LogLevel:      env("LOG_LEVEL", "info"),
		LogDir:        env("LOG_DIR", "../logs"),
		AssetDir:      env("ASSET_DIR", "../assets"),
		DeviceLogDir:  env("DEVICE_LOG_DIR", "../device-logs"),
		DeviceSecret:  env("DEVICE_SECRET", ""),
		JWTSecret:     env("JWT_SECRET", ""),
		DefaultAdmin:  env("DEFAULT_ADMIN", "admin"),
		DefaultPass:   env("DEFAULT_PASSWORD", "admin123"),
		MigrationsDir: env("MIGRATIONS_DIR", "../migrations"),
		MQTTBroker:    env("MQTT_BROKER", "localhost"),
		MQTTPort:      intEnv("MQTT_PORT", 1883),
		// 默认 1：所有设备严格排队，一台下完再下一台，避免同时下载打满带宽。
		DownloadConcurrency: intEnv("DOWNLOAD_CONCURRENCY", 1),
		DownloadLeaseSec:    intEnv("DOWNLOAD_LEASE_SEC", 600),
	}
	c.JWTExpire = durEnv("JWT_EXPIRE", 24*time.Hour)
	c.SignTTL = durEnv("SIGN_TTL", 300*time.Second)
	c.HTTPTimeout = durEnv("HTTP_TIMEOUT", 15*time.Second)
	c.CleanUploadTmp = env("CLEAN_UPLOAD_TMP", "true") == "true"
	return c
}

// Validate rejects missing runtime secrets before the server accepts traffic.
// The administrator defaults are intentionally configurable for trusted internal deployments.
func (c *Config) Validate() error {
	if err := validateSecret("DEVICE_SECRET", c.DeviceSecret); err != nil {
		return err
	}
	if err := validateSecret("JWT_SECRET", c.JWTSecret); err != nil {
		return err
	}
	if strings.TrimSpace(c.DefaultAdmin) == "" {
		return fmt.Errorf("DEFAULT_ADMIN must not be empty")
	}
	return nil
}

func validateSecret(name, value string) error {
	if strings.TrimSpace(value) == "" {
		return fmt.Errorf("%s must be set", name)
	}
	return nil
}

func env(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func durEnv(k string, def time.Duration) time.Duration {
	if v := os.Getenv(k); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return time.Duration(n) * time.Second
		}
	}
	return def
}

func intEnv(k string, def int) int {
	if v := os.Getenv(k); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
	}
	return def
}
