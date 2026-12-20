<template>
  <el-card v-loading="loading">
    <el-tabs>
      <el-tab-pane label="MQTT 配置">
        <!-- MQTT 连接状态：配置了无效 broker 时能立刻看到，不用等设备出问题 -->
        <div class="mqtt-status" :class="mqttStatusClass">
          <div class="mqtt-status-head">
            <span class="dot" :class="mqttStatusClass" />
            <strong>{{ mqttStatusText }}</strong>
            <el-button link type="primary" size="small" :loading="statusLoading" @click="loadMqttStatus">刷新</el-button>
          </div>
          <div class="mqtt-status-body">
            <span v-if="!mqttStatus.configured" class="hint">尚未配置 broker，设备无法接收推送与指令。填写地址后保存即可自动连接。</span>
            <template v-else>
              <span class="mono">{{ mqttStatus.broker }}:{{ mqttStatus.port }}</span>
              <span v-if="mqttStatus.error" class="err">{{ mqttStatus.error }}</span>
              <span v-if="mqttStatus.updated_at" class="hint">更新于 {{ fmtTime(mqttStatus.updated_at) }}</span>
            </template>
          </div>
        </div>

        <el-form label-width="140px" style="max-width: 560px">
          <el-form-item label="Broker 地址"><el-input v-model="cfg.mqtt.broker" /></el-form-item>
          <el-form-item label="端口"><el-input-number v-model="cfg.mqtt.port" :min="1" :max="65535" /></el-form-item>
          <el-form-item label="用户名"><el-input v-model="cfg.mqtt.username" /></el-form-item>
          <el-form-item label="密码"><el-input v-model="cfg.mqtt.password" show-password /></el-form-item>
          <el-form-item label="Client 前缀"><el-input v-model="cfg.mqtt.client_prefix" /></el-form-item>
          <el-form-item label="MQTT TLS"><el-switch v-model="cfg.mqtt.use_tls" active-text="启用" inactive-text="内网明文" /></el-form-item>
          <el-form-item v-if="cfg.mqtt.use_tls" label="CA 证书（可选）">
            <el-input v-model="cfg.mqtt.ca_cert" type="textarea" :rows="4" placeholder="留空使用系统信任根；自签名 broker 粘贴 PEM 证书" />
          </el-form-item>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="下载排队">
        <el-form label-width="180px" style="max-width: 640px">
          <el-form-item label="同时下载设备数">
            <el-input-number v-model="downloadConcurrency" :min="1" :max="100" />
            <span class="hint">1 = 严格串行（一台下完再下一台，最省带宽）</span>
          </el-form-item>
          <div class="hint-block">
            策略发布后，设备会向后端申请下载名额。默认只有 1 台设备能同时下载，
            其余设备排队等待，前一台下完立即放行下一台，避免所有设备同时拉取视频把带宽打满。
            提高数值可加快整体完成时间，但会占用更多带宽。
          </div>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="缓存参数">
        <el-form label-width="140px" style="max-width: 560px">
          <el-form-item label="缓存上限(MB)"><el-input-number v-model="cacheMaxMB" :min="1" :max="102400" /></el-form-item>
          <el-form-item label="闲置过期天数"><el-input-number v-model="cfg.cache.asset_expire_days" :min="1" :max="365" /></el-form-item>
          <el-form-item label="扫描周期(小时)"><el-input-number v-model="cfg.cache.clean_check_interval" :min="1" :max="720" /></el-form-item>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="其他参数">
        <el-form label-width="140px" style="max-width: 560px">
          <el-form-item label="心跳间隔(秒)"><el-input-number v-model="cfg.heartbeat_interval" :min="5" :max="3600" /></el-form-item>
          <el-form-item label="设置页无操作返回(秒)">
            <el-input-number v-model="cfg.settings_idle_return_seconds" :min="0" :max="86400" />
            <span class="hint">设置页无任何遥控/触摸操作超过该时长后自动返回广告播放页；0 表示不自动返回。默认 180 秒。</span>
          </el-form-item>
          <el-form-item label="版本更新地址"><el-input v-model="cfg.version_url" placeholder="/api/device/app/latest" /></el-form-item>
          <el-form-item label="默认旋转方向">
            <el-select v-model="cfg.default_rotation" style="width: 160px">
              <el-option label="正常 0°" :value="0" />
              <el-option label="顺时针 90°" :value="90" />
              <el-option label="旋转 180°" :value="180" />
              <el-option label="顺时针 270°" :value="270" />
            </el-select>
          </el-form-item>
          <el-form-item label="默认显示模式">
            <el-select v-model="cfg.default_scale_mode.mode" style="width: 160px">
              <el-option v-for="o in scaleOptions" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-if="cfg.default_scale_mode.mode === 'ratio'" v-model="cfg.default_scale_mode.preset" style="width: 140px; margin-left: 8px">
              <el-option v-for="p in ratioPresets" :key="p" :label="p" :value="p" />
            </el-select>
            <span v-if="cfg.default_scale_mode.mode === 'ratio' && cfg.default_scale_mode.preset === 'custom'" class="hint">
              <el-input-number v-model="cfg.default_scale_mode.ratio_width" :min="1" /> :
              <el-input-number v-model="cfg.default_scale_mode.ratio_height" :min="1" />
            </span>
            <span v-if="cfg.default_scale_mode.mode === 'pixel'" class="hint">
              <el-input-number v-model="cfg.default_scale_mode.width_px" :min="1" /> ×
              <el-input-number v-model="cfg.default_scale_mode.height_px" :min="1" />
            </span>
          </el-form-item>
          <el-form-item label="默认切换动画">
            <el-select v-model="cfg.default_transition.mode" style="width: 160px">
              <el-option v-for="o in transitionOptions" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-input-number
              v-if="cfg.default_transition.mode !== 'none'"
              v-model="cfg.default_transition.duration" :min="150" :max="1000" :step="50"
              style="margin-left: 8px" />
            <span v-if="cfg.default_transition.mode !== 'none'" class="hint">毫秒（150–1000）</span>
            <span class="hint" style="margin-left: 8px">素材切换时的过渡效果，素材/设备级配置可覆盖</span>
          </el-form-item>
          <el-form-item label="素材默认停留(秒)">
            <el-input-number v-model="cfg.default_item_duration" :min="1" :max="3600" />
            <span class="hint">策略编辑器新建图片/视频素材时的默认展示时长</span>
          </el-form-item>
        </el-form>
      </el-tab-pane>
      <el-tab-pane label="修改密码">
        <el-form label-width="140px" style="max-width: 560px">
          <el-form-item label="原密码"><el-input v-model="pwd.old_password" show-password /></el-form-item>
          <el-form-item label="新密码"><el-input v-model="pwd.new_password" show-password /></el-form-item>
          <el-form-item label="确认新密码"><el-input v-model="pwd.confirm" show-password /></el-form-item>
        </el-form>
      </el-tab-pane>
    </el-tabs>
    <el-button type="primary" @click="save">保存配置</el-button>
  </el-card>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import http from '../utils/http'
import { scaleOptions, ratioPresets, normalizeScaleConfig } from '../utils/scaleConfig'
import { transitionOptions, normalizeTransition } from '../utils/transition'

const loading = ref(false)
const cfg = reactive({
  mqtt: { broker: 'localhost', port: 1883, username: '', password: '', client_prefix: 'ad-', use_tls: false, ca_cert: '' },
  cache: { max_cache_size: 1073741824, asset_expire_days: 30, clean_check_interval: 6 },
  heartbeat_interval: 60,
  settings_idle_return_seconds: 180,
  version_url: '',
  download_concurrency: 1,
  default_scale_mode: { mode: 'fill' },
  default_rotation: 0,
  default_transition: { mode: 'none', duration: 350 },
  default_item_duration: 8
})
const pwd = reactive({ old_password: '', new_password: '', confirm: '' })

// ---- MQTT 连接状态 ----
const mqttStatus = reactive({ configured: false, connected: false, broker: '', port: 0, error: '', updated_at: '' })
const statusLoading = ref(false)

const mqttStatusText = computed(() => {
  if (!mqttStatus.configured) return '未配置 MQTT'
  if (mqttStatus.connected) return '已连接'
  return mqttStatus.error ? '连接失败' : '连接中…'
})
const mqttStatusClass = computed(() => {
  if (!mqttStatus.configured) return 'idle'
  if (mqttStatus.connected) return 'ok'
  return mqttStatus.error ? 'err' : 'wait'
})

async function loadMqttStatus() {
  statusLoading.value = true
  try {
    const res = await http.get('/api/admin/mqtt/status')
    Object.assign(mqttStatus, res.data || {})
  } catch (e) {
    /* 状态查询失败不影响配置编辑 */
  } finally { statusLoading.value = false }
}

function fmtTime(t) {
  if (!t) return ''
  const d = new Date(t)
  if (Number.isNaN(d.getTime())) return ''
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

// 下载并发数：1 = 严格串行（推荐，最省带宽）。
const downloadConcurrency = computed({
  get: () => Number(cfg.download_concurrency) || 1,
  set: (v) => { cfg.download_concurrency = v }
})

const cacheMaxMB = computed({
  get: () => Math.round((cfg.cache.max_cache_size || 0) / 1024 / 1024),
  set: (v) => { cfg.cache.max_cache_size = v * 1024 * 1024 }
})

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/config')
    const d = data.data || {}
    if (d.mqtt) Object.assign(cfg.mqtt, d.mqtt)
    if (d.cache) Object.assign(cfg.cache, d.cache)
    if (d.heartbeat_interval) cfg.heartbeat_interval = d.heartbeat_interval
    if (d.settings_idle_return_seconds !== undefined) cfg.settings_idle_return_seconds = Number(d.settings_idle_return_seconds) || 0
    if (d.version_url) cfg.version_url = d.version_url
    if (d.download_concurrency) cfg.download_concurrency = Number(d.download_concurrency)
    if (d.default_scale_mode) cfg.default_scale_mode = normalizeScaleConfig(d.default_scale_mode)
    if (d.default_rotation !== undefined) cfg.default_rotation = Number(d.default_rotation) || 0
    if (d.default_transition) cfg.default_transition = normalizeTransition(d.default_transition)
    if (d.default_item_duration !== undefined) cfg.default_item_duration = Number(d.default_item_duration) || 8
  } finally { loading.value = false }
}

async function save() {
  await http.put('/api/admin/config', {
    mqtt: cfg.mqtt,
    cache: cfg.cache,
    heartbeat_interval: cfg.heartbeat_interval,
    settings_idle_return_seconds: Number(cfg.settings_idle_return_seconds) || 0,
    version_url: cfg.version_url,
    download_concurrency: Number(cfg.download_concurrency) || 1,
    default_scale_mode: normalizeScaleConfig(cfg.default_scale_mode),
    default_rotation: Number(cfg.default_rotation) || 0,
    default_transition: normalizeTransition(cfg.default_transition),
    default_item_duration: Number(cfg.default_item_duration) || 8
  })
  if (pwd.new_password) {
    if (pwd.new_password !== pwd.confirm) return ElMessage.warning('两次新密码不一致')
    await http.put('/api/admin/password', { old_password: pwd.old_password, new_password: pwd.new_password })
    pwd.old_password = pwd.new_password = pwd.confirm = ''
  }
  ElMessage.success('已保存')
  // 保存后延迟刷新状态：后端正在按新配置重连，给一点建立连接的时间。
  setTimeout(loadMqttStatus, 1500)
}

onMounted(() => {
  load()
  loadMqttStatus()
})
</script>

<style scoped>
.hint { margin-left: 8px; font-size: 12px; color: #909399; }
.hint-block { margin-left: 180px; padding: 10px 12px; background: #f5f7fa; border-radius: 6px; font-size: 12px; color: #606266; line-height: 1.7; }

/* MQTT 连接状态卡片 */
.mqtt-status { max-width: 560px; margin-bottom: 18px; padding: 12px 14px; border-radius: 8px; border: 1px solid #e4e7ed; background: #fafbfc; }
.mqtt-status.ok { border-color: #b7eb8f; background: #f6ffed; }
.mqtt-status.err { border-color: #ffccc7; background: #fff2f0; }
.mqtt-status.wait { border-color: #ffe58f; background: #fffbe6; }
.mqtt-status-head { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; }
.mqtt-status-body { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; font-size: 13px; }
.mqtt-status-body .err { color: #f56c6c; word-break: break-all; }
.mono { font-family: monospace; color: #303133; }
.dot { width: 8px; height: 8px; border-radius: 50%; display: inline-block; flex: 0 0 auto; }
.dot.ok { background: #22c55e; box-shadow: 0 0 0 3px rgba(34, 197, 94, .16); }
.dot.err { background: #ef4444; box-shadow: 0 0 0 3px rgba(239, 68, 68, .16); }
.dot.wait { background: #f59e0b; box-shadow: 0 0 0 3px rgba(245, 158, 11, .16); }
.dot.idle { background: #c0c4cc; }

@media (max-width: 767px) {
  .hint-block { margin-left: 0; }
}
</style>
