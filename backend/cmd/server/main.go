package main

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"ad-dispatcher/backend/internal/api"
	"ad-dispatcher/backend/internal/bizlog"
	"ad-dispatcher/backend/internal/config"
	"ad-dispatcher/backend/internal/db"
	"ad-dispatcher/backend/internal/logger"
	"ad-dispatcher/backend/internal/mqtt"
	"ad-dispatcher/backend/internal/preview"
	"ad-dispatcher/backend/internal/service"
	"ad-dispatcher/backend/internal/store"
)

var app *service.App

func handleUplink(ctx context.Context, topic string, payload []byte) {
	if app == nil {
		return
	}
	h := &service.UplinkHandler{Store: app.Store, Events: app.Events, Log: nil, AckReg: app.CommandAcks}
	h.Handle(ctx, topic, payload)
}

func main() {
	cfg := config.Load()
	if err := cfg.Validate(); err != nil {
		panic("invalid configuration: " + err.Error())
	}

	log, closer, err := logger.New(cfg.LogLevel, cfg.LogDir)
	if err != nil {
		panic(err)
	}
	defer closer.Close()

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	// 数据库。
	database, err := db.Connect(ctx, cfg.DBURL, log)
	if err != nil {
		log.Error("db connect failed", "module", "db", "err", err)
		os.Exit(1)
	}
	defer database.Pool.Close()

	if err := database.Migrate(ctx, cfg.MigrationsDir); err != nil {
		log.Error("migration failed", "module", "db", "err", err)
		os.Exit(1)
	}

	st := store.New(database)
	events := bizlog.NewWriter(database)
	commandAcks := service.NewCommandAckRegistry()
	previewManager := preview.NewManager()
	previewHub := preview.NewHub()

	// MQTT（可选，连接失败不阻断 HTTP 服务，日志告警）。
	mqttCfg := loadMQTTConfig(ctx, st, cfg)
	mqttClient, err := mqtt.New(mqttCfg, log)
	if err != nil {
		log.Warn("mqtt client init failed, continue without mqtt", "module", "mqtt", "err", err)
		mqttClient = nil
	}
	if mqttClient != nil {
		// 上行消息回调：ack / event / online。
		mqttClient.SetHandler(func(topic string, payload []byte) {
			handleUplink(ctx, topic, payload)
		})
		// 连接成功（含断线重连 / 配置热更新）后自动订阅这些主题。
		mqttClient.SetReconnectTopics("device/+/ack", "device/+/event", "device/+/online")
		// 未配置 broker 时跳过连接（首次部署由管理员在后台配置）；
		// 已配置时后台按 5s 间隔持续重试，连上后自动接上，无需重启服务。
		if mqttClient.Configured() {
			go func() {
				if err := mqttClient.Connect(); err != nil {
					log.Warn("mqtt connect failed, background retry continues", "module", "mqtt", "err", err)
				}
			}()
		} else {
			log.Info("mqtt broker not configured, waiting for admin config", "module", "mqtt")
		}
	}
	if mqttClient != nil {
		defer mqttClient.Close()
	}

	app = &service.App{
		Store:       st,
		Cfg:         cfg,
		Mqtt:        mqttClient,
		Events:      events,
		CommandAcks: commandAcks,
		// 下载排队：默认并发 1（严格串行），可通过 DOWNLOAD_CONCURRENCY 或后台配置调整。
		Downloads: service.NewDownloadQueue(cfg.DownloadConcurrency, time.Duration(cfg.DownloadLeaseSec)*time.Second),
		// 后台修改 MQTT 配置后热重建连接：无需重启后端，也无需到现场操作。
		OnMQTTConfigChanged: func(raw []byte) {
			if mqttClient == nil {
				return
			}
			var mqttCfg mqtt.Config
			if err := json.Unmarshal(raw, &mqttCfg); err != nil {
				log.Warn("parse mqtt config failed", "module", "mqtt", "err", err)
				return
			}
			if mqttCfg.Broker == "" {
				mqttCfg.Broker = cfg.MQTTBroker
			}
			if mqttCfg.Port == 0 {
				mqttCfg.Port = cfg.MQTTPort
			}
			if mqttCfg.ClientPrefix == "" {
				mqttCfg.ClientPrefix = "ad-"
			}
			if err := mqttClient.Reconfigure(mqttCfg); err != nil {
				log.Warn("mqtt reconfigure failed", "module", "mqtt", "err", err)
				return
			}
			log.Info("mqtt config updated, reconnecting", "module", "mqtt")
		},
		// 后台「MQTT 状态」卡片数据源。
		MQTTStatusFn: func() service.MQTTStatus {
			if mqttClient == nil {
				return service.MQTTStatus{Configured: false, Connected: false, Error: "mqtt client not initialized"}
			}
			s := mqttClient.Status()
			return service.MQTTStatus{
				Configured: s.Configured,
				Connected:  s.Connected,
				Broker:     s.Broker,
				Port:       s.Port,
				Error:      s.Error,
				UpdatedAt:  s.UpdatedAt,
			}
		},
	}
	// 后台配置过并发数时以其为准（后台改配置即时生效，无需重启）。
	if err := app.EnsureAdminAccount(ctx); err != nil {
		log.Error("admin account initialization failed", "module", "auth", "err", err)
		os.Exit(1)
	}
	if raw, err := st.GetSetting(context.Background(), "download_concurrency"); err == nil && raw != nil {
		var n float64
		if json.Unmarshal(raw, &n) == nil && n >= 1 {
			app.Downloads.SetLimit(int(n))
		}
	}

	// 中间件依赖注入。
	mw := &api.Middleware{
		Cfg: cfg,
		App: app,
		Log: log,
		GetSecret: func(sn string) string {
			d, err := st.GetDeviceBySN(context.Background(), sn)
			if err != nil || d == nil {
				return ""
			}
			return d.Secret
		},
	}

	previewHandler := api.NewPreviewHandler(previewManager)
	// Task 2 上传回调 → Hub.Broadcast：帧成功写入内存会话后推送给在线订阅者。
	previewHandler.Broadcast = previewHub.Broadcast

	srv := &api.Server{
		Cfg:        cfg,
		App:        app,
		Log:        log,
		Mw:         mw,
		Dev:        &api.DeviceHandler{App: app},
		Admin:      &api.AdminHandler{App: app, PreviewManager: previewManager},
		Asset:      &api.AssetHandler{App: app, AssetDir: cfg.AssetDir},
		LogFile:    &api.DeviceLogHandler{App: app, Dir: cfg.DeviceLogDir},
		Preview:    previewHandler,
		PreviewHub: previewHub,
		PreviewWS:  api.NewPreviewWS(previewManager, previewHub, app),
	}

	httpSrv := &http.Server{
		Addr:              cfg.Addr,
		Handler:           srv.Routes(),
		ReadHeaderTimeout: 10 * time.Second,
	}

	go func() {
		log.Info("server started", "module", "http", "addr", cfg.Addr)
		if err := httpSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Error("server error", "module", "http", "err", err)
			stop()
		}
	}()

	<-ctx.Done()
	log.Info("shutting down", "module", "http")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = httpSrv.Shutdown(shutdownCtx)
	log.Info("server stopped", "module", "http")
}

// loadMQTTConfig 读取 MQTT 配置：优先环境变量，其次 settings 表。
func loadMQTTConfig(ctx context.Context, st *store.Store, c *config.Config) mqtt.Config {
	cfg := mqtt.Config{
		Broker:       c.MQTTBroker,
		Port:         c.MQTTPort,
		ClientPrefix: "ad-backend",
	}
	var m map[string]any
	raw, err := st.GetSetting(ctx, "mqtt")
	if err == nil && raw != nil {
		if json.Unmarshal(raw, &m) == nil {
			// broker 为空表示「沿用环境变量」，避免默认配置把 compose 里的 MQTT_BROKER 覆盖成 localhost。
			if v, ok := m["broker"].(string); ok && v != "" {
				cfg.Broker = v
			}
			if v, ok := m["port"].(float64); ok {
				cfg.Port = int(v)
			}
			if v, ok := m["username"].(string); ok {
				cfg.Username = v
			}
			if v, ok := m["password"].(string); ok {
				cfg.Password = v
			}
			if v, ok := m["client_prefix"].(string); ok {
				cfg.ClientPrefix = v
				if v, ok := m["use_tls"].(bool); ok {
					cfg.UseTLS = v
				}
				if v, ok := m["ca_cert"].(string); ok {
					cfg.CACert = v
				}
			}
		}
	}
	if v, ok := m["use_tls"].(bool); ok {
		cfg.UseTLS = v
	}
	if v, ok := m["ca_cert"].(string); ok {
		cfg.CACert = v
	}
	// 注意：这里**不做 localhost 回落**。
	// 本项目不内置 broker，broker 为空表示「还没配置」——不连接、不重试，
	// 等管理员在后台填好 MQTT 配置后由 UpdateConfig 热建连。
	if cfg.Port == 0 {
		cfg.Port = 1883
	}
	return cfg
}
