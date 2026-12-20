package mqtt

import (
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"log/slog"
	"math/rand"
	"sync"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
)

// Client 封装 MQTT broker 连接（作为后端对外转发客户端，非 broker 本身）。
type Client struct {
	log     *slog.Logger
	handler func(topic string, payload []byte) // 上行消息回调（ack/event）

	// 连接完成后自动重新订阅的主题（paho 断线重连不会恢复订阅）。
	topics    []string
	cliMu     sync.RWMutex
	cli       mqtt.Client
	cfg       Config
	stateMu   sync.RWMutex
	connected bool
	// 最近一次连接错误（供后台展示，避免配置了无效 broker 却不知道）。
	lastErr   string
	updatedAt time.Time
}

// Status 连接状态快照，供后台展示。
type Status struct {
	Configured bool      `json:"configured"` // 是否已配置 broker
	Connected  bool      `json:"connected"`  // 当前是否已连上
	Broker     string    `json:"broker"`
	Port       int       `json:"port"`
	Error      string    `json:"error"`      // 最近一次连接错误
	UpdatedAt  time.Time `json:"updated_at"` // 状态最后变化时间
}

// Status 返回当前连接状态（线程安全，可在任意时机调用）。
func (c *Client) Status() Status {
	if c == nil {
		return Status{Configured: false, Connected: false, Error: "mqtt client not initialized"}
	}
	c.cliMu.RLock()
	broker, port := c.cfg.Broker, c.cfg.Port
	c.cliMu.RUnlock()
	c.stateMu.RLock()
	defer c.stateMu.RUnlock()
	return Status{
		Configured: broker != "",
		Connected:  c.connected,
		Broker:     broker,
		Port:       port,
		Error:      c.lastErr,
		UpdatedAt:  c.updatedAt,
	}
}

// StatusInfo 以 map 形式返回状态，供 service 层适配（避免 service 依赖 mqtt 包）。
// 直接返回 Status，由调用方（main）转换成 service.MQTTStatus。
func (c *Client) StatusInfo() Status { return c.Status() }

// setError 记录最近一次连接错误。
func (c *Client) setError(msg string) {
	c.stateMu.Lock()
	c.lastErr = msg
	c.updatedAt = time.Now()
	c.stateMu.Unlock()
}

// Config MQTT 连接参数（后台可配置）。
type Config struct {
	Broker       string `json:"broker"`
	Port         int    `json:"port"`
	Username     string `json:"username"`
	Password     string `json:"password"`
	ClientPrefix string `json:"client_prefix"`
	UseTLS       bool   `json:"use_tls"`
	CACert       string `json:"ca_cert"` // PEM，可为空
}

// New 创建 MQTT 客户端。
// broker 为空表示「尚未配置」：不创建连接，等后台保存配置后由 Reconfigure 建连。
func New(cfg Config, log *slog.Logger) (*Client, error) {
	c := &Client{log: log, cfg: cfg}
	if cfg.Broker != "" {
		c.build(cfg)
	}
	return c, nil
}

// Configured 是否已配置 broker。
func (c *Client) Configured() bool {
	c.cliMu.RLock()
	defer c.cliMu.RUnlock()
	return c.cfg.Broker != ""
}

// build 按配置创建底层 paho 客户端（连接前调用，会替换 c.cli）。
func (c *Client) build(cfg Config) {
	scheme := "tcp://"
	if cfg.UseTLS {
		scheme = "ssl://"
	}
	opts := mqtt.NewClientOptions().
		AddBroker(fmt.Sprintf("%s%s:%d", scheme, cfg.Broker, cfg.Port)).
		SetClientID(buildClientID(cfg.ClientPrefix)).
		SetUsername(cfg.Username).
		SetPassword(cfg.Password).
		SetAutoReconnect(true).
		SetConnectRetry(true).
		SetConnectRetryInterval(5 * time.Second).
		SetKeepAlive(30 * time.Second).
		SetOrderMatters(true).
		SetConnectTimeout(10 * time.Second)

	if cfg.UseTLS {
		t := &tls.Config{MinVersion: tls.VersionTLS12, ServerName: cfg.Broker}
		if cfg.CACert != "" {
			pool := x509.NewCertPool()
			if !pool.AppendCertsFromPEM([]byte(cfg.CACert)) {
				c.setError("invalid MQTT CA certificate")
				return
			}
			t.RootCAs = pool
		}
		opts.SetTLSConfig(t)
	}

	// 上行消息回调：ack / event / online。
	opts.SetDefaultPublishHandler(func(_ mqtt.Client, msg mqtt.Message) {
		if c.handler != nil {
			c.handler(msg.Topic(), msg.Payload())
		}
	})
	// 每次连接成功（含断线重连）都要重新订阅：CleanSession=true 时 broker 不保留订阅。
	opts.SetOnConnectHandler(func(cli mqtt.Client) {
		c.setConnected(true)
		c.setError("")
		c.log.Info("mqtt connected", "module", "mqtt")
		c.resubscribe(cli)
	})
	opts.SetConnectionLostHandler(func(_ mqtt.Client, err error) {
		c.setConnected(false)
		if err != nil {
			c.setError("connection lost: " + err.Error())
		}
		c.log.Warn("mqtt connection lost, auto reconnecting", "module", "mqtt", "err", err)
	})

	c.cliMu.Lock()
	c.cli = mqtt.NewClient(opts)
	c.cliMu.Unlock()
}

func (c *Client) getClient() mqtt.Client {
	c.cliMu.RLock()
	defer c.cliMu.RUnlock()
	return c.cli
}

func (c *Client) setConnected(v bool) {
	c.stateMu.Lock()
	c.connected = v
	c.stateMu.Unlock()
}

// SetReconnectTopics 指定连接成功后需要订阅的主题（断线重连后自动恢复）。
func (c *Client) SetReconnectTopics(topics ...string) {
	c.cliMu.Lock()
	c.topics = append([]string(nil), topics...)
	c.cliMu.Unlock()
}

func (c *Client) resubscribe(cli mqtt.Client) {
	c.cliMu.RLock()
	topics := append([]string(nil), c.topics...)
	c.cliMu.RUnlock()
	for _, t := range topics {
		if cli == nil || !cli.IsConnectionOpen() {
			return
		}
		tok := cli.Subscribe(t, 1, nil)
		if !tok.WaitTimeout(5 * time.Second) {
			c.log.Warn("resubscribe timeout", "module", "mqtt", "topic", t)
			continue
		}
		if err := tok.Error(); err != nil {
			c.log.Warn("resubscribe failed", "module", "mqtt", "topic", t, "err", err)
		}
	}
}

// SetHandler 设置上行消息回调。
func (c *Client) SetHandler(h func(topic string, payload []byte)) {
	c.handler = h
}

// buildClientID 构造后端自己的 clientId。
// 部分 broker（EMQX / 云 MQTT）对 clientId 长度和字符有额外限制，
// 原实现 "%s-%d"（前缀 + 纳秒时间戳）会超过 23 字符并被回 identifier rejected。
// 这里固定为「前缀 + 随机 8 位十六进制」，并截断到 23 字符（MQTT 3.1.1 最小兼容长度）。
func buildClientID(prefix string) string {
	if prefix == "" {
		prefix = "ad-backend"
	}
	id := prefix + "-" + fmt.Sprintf("%08x", rand.Uint32())
	if len(id) > 23 {
		id = id[:23]
	}
	return id
}

// Subscribe 订阅主题（QoS 1）。用于订阅所有设备的 ack/event。
func (c *Client) Subscribe(topic string) error {
	cli := c.getClient()
	if cli == nil || !cli.IsConnectionOpen() {
		return fmt.Errorf("mqtt not connected")
	}
	tok := cli.Subscribe(topic, 1, nil)
	tok.Wait()
	return tok.Error()
}

// Connect 建立连接，失败返回错误（带超时，不阻塞）。
// 失败后由 paho 的 ConnectRetry 在后台持续重试，不需要调用方再管。
func (c *Client) Connect() error {
	cli := c.getClient()
	if cli == nil {
		// 未配置 broker：不是错误，等后台配置后再连。
		return fmt.Errorf("mqtt not configured")
	}
	tok := cli.Connect()
	if !tok.WaitTimeout(10 * time.Second) {
		c.setError("connect timeout")
		return fmt.Errorf("mqtt connect timeout")
	}
	if err := tok.Error(); err != nil {
		c.setError(err.Error())
		return fmt.Errorf("mqtt connect: %w", err)
	}
	c.setConnected(true)
	c.setError("")
	return nil
}

// Reconfigure 后台修改 MQTT 配置后调用：断开旧连接、按新配置重建并连接。
// 调用后无需重启进程，订阅由 SetReconnectTopics 自动恢复。
// broker 置空表示「停用 MQTT」：断开旧连接并停止重试。
func (c *Client) Reconfigure(cfg Config) error {
	old := c.getClient()
	if old != nil {
		old.Disconnect(200)
	}
	c.setConnected(false)
	c.cliMu.Lock()
	c.cfg = cfg
	if cfg.Broker == "" {
		c.cli = nil
	}
	c.cliMu.Unlock()
	if cfg.Broker == "" {
		c.setError("")
		c.log.Info("mqtt broker cleared, client disabled", "module", "mqtt")
		return nil
	}
	c.build(cfg)
	c.setError("")
	go func() {
		// ConnectRetry=true 时 Connect 内部会每 5s 重试，这里失败不会丢连接诉求。
		if err := c.Connect(); err != nil {
			c.log.Warn("mqtt reconfigure connect failed, will retry", "module", "mqtt", "err", err)
		}
	}()
	return nil
}

// IsConnected 是否已连接。
func (c *Client) IsConnected() bool {
	c.stateMu.RLock()
	v := c.connected
	c.stateMu.RUnlock()
	if v {
		return true
	}
	cli := c.getClient()
	return cli != nil && cli.IsConnectionOpen()
}

// Publish 向指定主题发布消息（QoS 1，不保留）。
func (c *Client) Publish(topic string, payload []byte) error {
	cli := c.getClient()
	if cli == nil || !cli.IsConnectionOpen() {
		return fmt.Errorf("mqtt not connected")
	}
	tok := cli.Publish(topic, 1, false, payload)
	tok.Wait()
	return tok.Error()
}

// Close 关闭连接。
func (c *Client) Close() {
	if cli := c.getClient(); cli != nil {
		cli.Disconnect(200)
	}
}
