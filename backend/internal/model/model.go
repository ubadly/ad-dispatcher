package model

import "time"

// 设备状态
const (
	DevicePending  = 0 // 待审核
	DeviceManaged  = 1 // 已管理
	DeviceDisabled = 2 // 禁用
	DeviceRemoved  = 3 // 移出
)

// 素材类型
const (
	AssetImage = 1
	AssetVideo = 2
	AssetWeb   = 3
)

// 策略生效范围
const (
	ScopeGlobal = 0
	ScopeGroup  = 1
	ScopeDevice = 2
)

type Group struct {
	ID        int64     `json:"id"`
	Name      string    `json:"name"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`
}

type Device struct {
	ID               int64      `json:"id"`
	SN               string     `json:"sn"`
	Name             string     `json:"name"`
	OriginalName     string     `json:"original_name"`
	Remark           string     `json:"remark"`
	NameEdited       bool       `json:"name_edited"`
	GroupID          *int64     `json:"group_id"`
	Status           int        `json:"status"`
	Secret           string     `json:"-"`
	Online           bool       `json:"online"`      // 历史字段：API 或 MQTT 任一在线即为 true
	APIOnline        bool       `json:"api_online"`  // 最近一次 HTTP 请求成功（心跳 / bootstrap）
	MQTTOnline       bool       `json:"mqtt_online"` // MQTT 连接是否在线（broker 遗嘱 + 终端声明）
	LastOnlineAt     *time.Time `json:"last_online_at"`
	IP               string     `json:"ip"`
	PublicIP         string     `json:"public_ip"`
	WifiInfo         string     `json:"wifi_info"`
	TotalStorage     int64      `json:"total_storage"`
	AvailableStorage int64      `json:"available_storage"`
	CacheSize        int64      `json:"cache_size"`
	AndroidVersion   string     `json:"android_version"`
	AppVersion       string     `json:"app_version"`
	AppVersionCode   int        `json:"app_version_code"`
	ScreenWidth      int        `json:"screen_width"`
	ScreenHeight     int        `json:"screen_height"`
	ScreenDensity    float32    `json:"screen_density"`
	Manufacturer     string     `json:"manufacturer"` // 厂商，如 Xiaomi
	Brand            string     `json:"brand"`        // 品牌，如 Redmi
	NetworkType      string     `json:"network_type"` // wifi / ethernet / cellular
	CpuModel         string     `json:"cpu_model"`    // CPU 型号
	CpuCores         int        `json:"cpu_cores"`    // CPU 核心数
	TotalRAM         int64      `json:"total_ram"`    // 总内存（字节）
	LastStatus       []byte     `json:"-"`
	CreatedAt        time.Time  `json:"created_at"`
	UpdatedAt        time.Time  `json:"updated_at"`
}

type Asset struct {
	ID         int64     `json:"id"`
	Name       string    `json:"name"`
	Remark     string    `json:"remark"`
	Type       int       `json:"type"`
	AssetHash  string    `json:"asset_hash"`
	FileExt    string    `json:"file_ext"`
	FileSize   int64     `json:"file_size"`
	DurationMs int64     `json:"duration_ms"`
	URL        string    `json:"url,omitempty"`
	Mime       string    `json:"mime"`
	CreatedAt  time.Time `json:"created_at"`
	UpdatedAt  time.Time `json:"updated_at"`
}

// PlanItem 素材队列单项（策略 items_json 内元素）。
type PlanItem struct {
	Type            int    `json:"type"`
	AssetHash       string `json:"asset_hash,omitempty"`
	URL             string `json:"url,omitempty"`
	Duration        int    `json:"duration,omitempty"`
	Volume          int    `json:"volume,omitempty"`
	Muted           bool   `json:"muted,omitempty"`
	Loop            bool   `json:"loop,omitempty"`
	AutoRefresh     bool   `json:"auto_refresh,omitempty"`
	RefreshInterval int    `json:"refresh_interval,omitempty"`
	// Rotation 播放方向：0=正常 90/180/270 顺时针旋转。
	Rotation        int    `json:"rotation,omitempty"`
	// ScaleConfig 素材统一显示配置；nil 表示未配置，按优先级回退。
	ScaleConfig *ScaleConfig `json:"scale_config,omitempty"`
	// Transition 素材切换过渡动画预设；"" 表示未配置，按优先级回退。
	// 可为 none/fade/slide_left/slide_right/slide_up/slide_down/zoom，none=显式硬切。
	Transition string `json:"transition,omitempty"`
	// TransitionDuration 素材级过渡时长（毫秒）；0 表示未配置，跟随上层。
	TransitionDuration int `json:"transition_duration,omitempty"`
}

type Plan struct {
	ID                 int64        `json:"id"`
	DefaultScaleConfig *ScaleConfig `json:"default_scale_config,omitempty"`
	// DefaultTransition 策略级默认过渡动画；nil 表示未配置。
	DefaultTransition *Transition `json:"default_transition,omitempty"`
	Name               string       `json:"name"`
	ScopeType          int          `json:"scope_type"`
	GroupID            *int64       `json:"group_id"`
	DeviceID           *int64       `json:"device_id"`
	Slots              []PlanSlot   `json:"slots"`
	PlanHash           string       `json:"plan_hash"`
	Enabled            bool         `json:"enabled"`
	CreatedAt          time.Time    `json:"created_at"`
	UpdatedAt          time.Time    `json:"updated_at"`
}

// PlanSlot 播放策略的单个时段（一个广告可含多个时段）。
type PlanSlot struct {
	ID        int64      `json:"id"`
	PlanID    int64      `json:"plan_id"`
	DateType  int        `json:"date_type"`  // 0=每周循环 1=具体日期
	Weekdays  []int      `json:"weekdays"`   // date_type=0 时：1=周一 … 7=周日
	Date      string     `json:"date"`       // date_type=1 时 "2006-01-02"
	StartTime string     `json:"start_time"` // "HH:MM"
	EndTime   string     `json:"end_time"`   // "HH:MM"，必须 > start_time
	Items     []PlanItem `json:"items"`
	Preload   bool       `json:"preload"`
	Enabled   bool       `json:"enabled"`
	CreatedAt time.Time  `json:"created_at"`
	UpdatedAt time.Time  `json:"updated_at"`
}

type Version struct {
	ID          int64     `json:"id"`
	VersionCode int       `json:"version_code"`
	VersionName string    `json:"version_name"`
	FilePath    string    `json:"file_path"`
	FileSize    int64     `json:"file_size"`
	FileHash    string    `json:"file_hash"`
	Changelog   string    `json:"changelog"`
	Published   bool      `json:"published"`
	Deleted     bool      `json:"deleted,omitempty"`
	DeletedAt   time.Time `json:"deleted_at,omitempty"`
	CreatedAt   time.Time `json:"created_at"`
}

// DeviceCache 设备本地缓存的一条素材记录（终端上报）。
type DeviceCache struct {
	AssetHash   string    `json:"asset_hash"`
	FileSize    int64     `json:"file_size"`
	State       int       `json:"state"` // 0=已缓存 1=下载中 2=已清理
	LastSeenAt  time.Time `json:"last_seen_at"`
	AssetName   string    `json:"asset_name"`
	AssetRemark string    `json:"asset_remark"`
	AssetType   int       `json:"asset_type"`
	// 下载进度（0-100），state=1 时有效。
	Progress int `json:"progress"`
}

// DeviceLogUpload 设备运行日志上传记录。
type DeviceLogUpload struct {
	ID          int64     `json:"id"`
	DeviceID    int64     `json:"device_id"`
	SN          string    `json:"sn"`
	CreatedAt   time.Time `json:"created_at"`
	FileName    string    `json:"file_name"`
	FilePath    string    `json:"file_path,omitempty"`
	FileSize    int64     `json:"file_size"`
	SHA256      string    `json:"sha256"`
	AppVersion  string    `json:"app_version"`
	Mime        string    `json:"mime"`
}

type BusinessLog struct {
	ID        int64          `json:"id"`
	CreatedAt time.Time      `json:"created_at"`
	TraceID   string         `json:"trace_id"`
	SN        string         `json:"sn"`
	Operator  string         `json:"operator"`
	EventType string         `json:"event_type"`
	Content   string         `json:"content"`
	Extra     map[string]any `json:"extra"`
	Success   bool           `json:"success"`
}
