-- 0001_init.sql 初始表结构（最终形态）
-- 开发阶段单一迁移：直接建出完整表结构，不含任何历史数据平移逻辑。
-- 重建数据库只需 DROP SCHEMA public CASCADE; CREATE SCHEMA public; 后重启后端。

-- 分组
CREATE TABLE IF NOT EXISTS groups (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(128) UNIQUE NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 设备
CREATE TABLE IF NOT EXISTS devices (
    id BIGSERIAL PRIMARY KEY,
    sn VARCHAR(64) UNIQUE NOT NULL,
    name VARCHAR(128) NOT NULL DEFAULT '',
    original_name VARCHAR(128) NOT NULL DEFAULT '',
    name_edited BOOLEAN NOT NULL DEFAULT false,
    remark VARCHAR(512) NOT NULL DEFAULT '',
    group_id BIGINT REFERENCES groups(id) ON DELETE SET NULL,
    status SMALLINT NOT NULL DEFAULT 0,          -- 0=待审核 1=已管理 2=已禁用 3=已移出
    secret VARCHAR(128) NOT NULL DEFAULT '',
    online BOOLEAN NOT NULL DEFAULT false,
    last_online_at TIMESTAMPTZ,
    ip VARCHAR(64) NOT NULL DEFAULT '',
    public_ip VARCHAR(64) NOT NULL DEFAULT '',   -- 出口 IP（经反代后的公网 IP）
    wifi_info VARCHAR(256) NOT NULL DEFAULT '',
    total_storage BIGINT NOT NULL DEFAULT 0,
    available_storage BIGINT NOT NULL DEFAULT 0,
    cache_size BIGINT NOT NULL DEFAULT 0,
    android_version VARCHAR(32) NOT NULL DEFAULT '',
    app_version VARCHAR(32) NOT NULL DEFAULT '',
    app_version_code INT NOT NULL DEFAULT 0,
    -- 屏幕
    screen_width INT NOT NULL DEFAULT 0,
    screen_height INT NOT NULL DEFAULT 0,
    screen_density REAL NOT NULL DEFAULT 0,
    -- 硬件/网络
    manufacturer VARCHAR(64) NOT NULL DEFAULT '',
    brand VARCHAR(64) NOT NULL DEFAULT '',
    network_type VARCHAR(16) NOT NULL DEFAULT '',  -- wifi / ethernet / cellular
    cpu_model VARCHAR(128) NOT NULL DEFAULT '',
    cpu_cores INT NOT NULL DEFAULT 0,
    total_ram BIGINT NOT NULL DEFAULT 0,
    -- 两条独立链路的状态：
    -- api_online：终端最近一次成功调用 HTTP 接口（心跳 / bootstrap）的时间判定
    -- mqtt_online：终端 MQTT 连接状态（由 broker 的遗嘱消息 + 终端在线声明维护）
    api_online BOOLEAN NOT NULL DEFAULT false,
    mqtt_online BOOLEAN NOT NULL DEFAULT false,
    mqtt_seen_at TIMESTAMPTZ,                      -- 最近一次 MQTT 在线声明时间
    last_status JSONB,                             -- 完整状态上报原始 JSON
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_devices_status ON devices(status);
CREATE INDEX IF NOT EXISTS idx_devices_group ON devices(group_id);
CREATE INDEX IF NOT EXISTS idx_devices_mqtt_online ON devices(mqtt_online);

-- 素材（图片/视频/网页）
CREATE TABLE IF NOT EXISTS assets (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(256) NOT NULL,
    remark VARCHAR(512) NOT NULL DEFAULT '',
    type SMALLINT NOT NULL,                        -- 1=图片 2=视频 3=网页
    asset_hash VARCHAR(64) NOT NULL DEFAULT '',    -- SHA-256，文件去重/缓存键
    file_ext VARCHAR(16) NOT NULL DEFAULT '',
    file_size BIGINT NOT NULL DEFAULT 0,
    duration_ms BIGINT NOT NULL DEFAULT 0,
    url TEXT NOT NULL DEFAULT '',                  -- 网页素材 URL
    mime VARCHAR(64) NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_assets_hash ON assets(asset_hash);
CREATE INDEX IF NOT EXISTS idx_assets_type ON assets(type);

-- 播放策略（主表，时段在 plan_slots）
CREATE TABLE IF NOT EXISTS plans (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    scope_type SMALLINT NOT NULL DEFAULT 0,        -- 0=全局 1=分组 2=单设备
    group_id BIGINT REFERENCES groups(id) ON DELETE SET NULL,
    device_id BIGINT REFERENCES devices(id) ON DELETE SET NULL,
    plan_hash VARCHAR(64) NOT NULL DEFAULT '',
    default_scale_config JSONB,
    default_transition JSONB,
    enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_plans_scope ON plans(scope_type);
CREATE INDEX IF NOT EXISTS idx_plans_hash ON plans(plan_hash);

-- 策略时段（一个策略可含多个时段）
CREATE TABLE IF NOT EXISTS plan_slots (
    id BIGSERIAL PRIMARY KEY,
    plan_id BIGINT NOT NULL REFERENCES plans(id) ON DELETE CASCADE,
    date_type SMALLINT NOT NULL DEFAULT 0,          -- 0=每周循环 1=具体日期
    weekdays JSONB NOT NULL DEFAULT '[1,2,3,4,5,6,7]', -- date_type=0：1=周一 … 7=周日
    date VARCHAR(10) NOT NULL DEFAULT '',           -- date_type=1："YYYY-MM-DD"
    start_time VARCHAR(5) NOT NULL DEFAULT '00:00',
    end_time VARCHAR(5) NOT NULL DEFAULT '23:59',
    items_json JSONB NOT NULL DEFAULT '[]',
    preload BOOLEAN NOT NULL DEFAULT true,
    enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_plan_slots_plan ON plan_slots(plan_id);

-- 终端本地缓存清单（设备上报）
CREATE TABLE IF NOT EXISTS device_caches (
    id BIGSERIAL PRIMARY KEY,
    device_id BIGINT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    asset_hash VARCHAR(64) NOT NULL,
    file_size BIGINT NOT NULL DEFAULT 0,
    state SMALLINT NOT NULL DEFAULT 0,              -- 0=已缓存 1=下载中 2=已清理
    progress SMALLINT NOT NULL DEFAULT 0,           -- 0-100，state=1 时有效
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (device_id, asset_hash)
);
CREATE INDEX IF NOT EXISTS idx_device_caches_device ON device_caches(device_id);
CREATE INDEX IF NOT EXISTS idx_device_caches_hash ON device_caches(asset_hash);
CREATE INDEX IF NOT EXISTS idx_device_caches_state ON device_caches(state);

-- APK 版本
CREATE TABLE IF NOT EXISTS versions (
    id BIGSERIAL PRIMARY KEY,
    version_code INT NOT NULL,
    version_name VARCHAR(32) NOT NULL,
    file_path VARCHAR(256) NOT NULL DEFAULT '',
    file_size BIGINT NOT NULL DEFAULT 0,
    file_hash VARCHAR(64) NOT NULL DEFAULT '',
    changelog TEXT NOT NULL DEFAULT '',
    published BOOLEAN NOT NULL DEFAULT false,
    deleted BOOLEAN NOT NULL DEFAULT false,
    deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 系统配置（MQTT / 缓存参数 / 素材域名等，JSONB 存任意结构）
CREATE TABLE IF NOT EXISTS settings (
    id BIGSERIAL PRIMARY KEY,
    key VARCHAR(64) UNIQUE NOT NULL,
    value JSONB NOT NULL DEFAULT '{}',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 业务事件日志
CREATE TABLE IF NOT EXISTS business_logs (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    trace_id VARCHAR(64) NOT NULL DEFAULT '',
    sn VARCHAR(64) NOT NULL DEFAULT '',
    operator VARCHAR(64) NOT NULL DEFAULT '',
    event_type VARCHAR(32) NOT NULL,
    content TEXT NOT NULL DEFAULT '',
    extra JSONB NOT NULL DEFAULT '{}',
    success BOOLEAN NOT NULL DEFAULT true
);
CREATE INDEX IF NOT EXISTS idx_business_logs_created ON business_logs(created_at);
CREATE INDEX IF NOT EXISTS idx_business_logs_type ON business_logs(event_type);
CREATE INDEX IF NOT EXISTS idx_business_logs_sn ON business_logs(sn);

-- 设备运行日志上传记录：与素材缓存、业务日志完全独立。
CREATE TABLE IF NOT EXISTS device_log_uploads (
    id BIGSERIAL PRIMARY KEY,
    device_id BIGINT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    sn VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    file_path VARCHAR(256) NOT NULL,
    file_name VARCHAR(256) NOT NULL DEFAULT '',
    file_size BIGINT NOT NULL DEFAULT 0,
    sha256 VARCHAR(64) NOT NULL DEFAULT '',
    app_version VARCHAR(64) NOT NULL DEFAULT '',
    mime VARCHAR(64) NOT NULL DEFAULT 'application/zip'
);
CREATE INDEX IF NOT EXISTS idx_device_log_uploads_device_created
    ON device_log_uploads(device_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_device_log_uploads_sn_created
    ON device_log_uploads(sn, created_at DESC);

-- 默认系统配置（后台可改；仅在缺失时插入，不覆盖已有值）
-- mqtt.broker 留空：表示沿用后端环境变量 MQTT_BROKER（compose 里是服务名 mqtt），
-- 填成 localhost 会让容器内连接自己而非 broker 服务。
INSERT INTO settings (key, value) VALUES
    ('mqtt', '{"broker":"","port":1883,"username":"","password":"","client_prefix":"ad-"}'::jsonb),
    ('cache', '{"max_cache_size":1073741824,"asset_expire_days":30,"clean_check_interval":6}'::jsonb),
    ('heartbeat_interval', '60'::jsonb),
    ('settings_idle_return_seconds', '180'::jsonb),
    ('version_url', '""'::jsonb),
    ('download_concurrency', '1'::jsonb),
    ('default_scale_mode', '{"mode":"fill"}'::jsonb),
    ('default_rotation', '0'::jsonb),
    ('default_transition', '{"mode":"none","duration":350}'::jsonb),
    ('default_item_duration', '8'::jsonb)
ON CONFLICT (key) DO NOTHING;
