<template>
  <div>
    <el-card>
      <el-tabs v-model="statusTab" @tab-change="load">
        <el-tab-pane label="已管理" name="1" />
        <el-tab-pane label="待审核" name="0" />
        <el-tab-pane label="已禁用" name="2" />
      </el-tabs>

      <div class="toolbar">
        <el-input
          v-model="keyword"
          clearable
          placeholder="搜索 SN / 名称 / 备注 / IP"
          style="width: 260px"
          @input="onSearchInput"
          @clear="onSearch"
          @keyup.enter="onSearch"
        />
        <el-button type="primary" size="small" :loading="listRefreshing" @click="refreshList">刷新列表</el-button>
        <el-button v-if="statusTab === '1'" type="warning" size="small" :loading="refreshing" @click="confirmRefreshAll">下发刷新状态</el-button>
      </div>

      <el-table :data="list" v-loading="loading" stripe>
        <el-table-column label="名称" :min-width="isMobile ? 110 : 140" show-overflow-tooltip>
          <template #default="{ row }">{{ row.name || '—' }}</template>
        </el-table-column>
        <el-table-column prop="sn" label="SN" :min-width="isMobile ? 110 : 160" show-overflow-tooltip />
        <el-table-column prop="group_id" label="分组" :width="isMobile ? 70 : 100">
          <template #default="{ row }">{{ groupName(row.group_id) }}</template>
        </el-table-column>
        <el-table-column label="在线状态" :width="isMobile ? 92 : 108">
          <template #default="{ row }">
            <!-- 两条链路分别展示：API（HTTP 心跳）与 MQTT（长连接）。
                 任意一条通都能下发内容，但排障时需要知道是哪条断了。 -->
            <div class="online-cell">
              <span class="online-row">
                <i class="dot" :class="row.api_online ? 'on' : 'off'" />
                <span class="online-label">API</span>
              </span>
              <span class="online-row">
                <i class="dot" :class="row.mqtt_online ? 'on' : 'off'" />
                <span class="online-label">MQTT</span>
              </span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="last_online_at" label="最后在线" :width="isMobile ? 120 : 170">
          <template #default="{ row }">{{ fmtTime(row.last_online_at) }}</template>
        </el-table-column>
        <el-table-column prop="ip" label="IP" :width="isMobile ? 100 : 130">
          <template #default="{ row }">{{ row.ip || '—' }}</template>
        </el-table-column>
        <el-table-column label="存储" :width="isMobile ? 120 : 200">
          <template #default="{ row }">缓存 {{ fmtSize(row.cache_size) }} / 可用 {{ fmtSize(row.available_storage) }}</template>
        </el-table-column>
        <el-table-column label="系统" :width="isMobile ? 70 : 100">
          <template #default="{ row }">{{ androidName(row.android_version) }}</template>
        </el-table-column>
        <el-table-column prop="app_version" label="App 版本" :width="isMobile ? 100 : 130">
          <template #default="{ row }">{{ row.app_version || '—' }}{{ row.app_version_code ? ` (${row.app_version_code})` : '' }}</template>
        </el-table-column>
        <el-table-column label="操作" :width="isMobile ? 170 : 220" fixed="right">
          <template #default="{ row }">
            <!-- 详情 / 指令 / 遥控器固定外显；编辑、通过/恢复、禁用、移出等收进更多 -->
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-button v-if="row.status === 1" size="small" @click="openCmd(row)">指令</el-button>
            <el-button v-if="row.status === 1" size="small" @click="openRemote(row)">遥控器</el-button>
            <el-dropdown trigger="click" @command="(cmd) => onRowAction(cmd, row)">
              <el-button size="small" link type="primary">更多 ▾</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item v-if="row.status === 0" command="approve">通过</el-dropdown-item>
                  <el-dropdown-item v-else-if="row.status === 1" command="edit">编辑</el-dropdown-item>
                  <el-dropdown-item v-else command="approve">恢复</el-dropdown-item>
                  <el-dropdown-item v-if="row.status !== 2" command="disable">禁用</el-dropdown-item>
                  <el-dropdown-item v-if="row.status === 1" command="remove" divided>移出管理</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        class="pager"
        layout="total, prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        @current-change="onPage"
      />
    </el-card>

    <el-dialog v-model="editVisible" title="编辑设备" width="420px">
      <el-form label-width="80px">
        <el-form-item label="名称"><el-input v-model="editForm.name" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="editForm.remark" type="textarea" /></el-form-item>
        <el-form-item label="分组">
          <el-select v-model="editForm.group_id" clearable placeholder="无分组">
            <el-option v-for="g in groups" :key="g.id" :label="g.name" :value="g.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="cmdVisible" title="远程指令" width="460px">
      <el-form label-width="90px">
        <el-form-item label="设备">{{ cmdSn }}</el-form-item>
        <el-form-item label="指令">
          <el-select v-model="cmdForm.type" placeholder="选择指令">
            <el-option label="查询设备信息" value="report_now" />
            <el-option label="切回前台" value="foreground" />
            <el-option label="输入文字" value="input_text" />
            <el-option label="切换策略" value="plan_switch" />
            <el-option label="音量调节" value="volume" />
            <el-option label="显示模式" value="scale_mode" />
            <el-option label="切换动画" value="transition" />
            <el-option label="旋转方向" value="rotation" />
            <el-option label="重启设备" value="reboot" />
            <el-option label="清除缓存" value="clear_cache" />
            <el-option label="上传运行日志" value="upload_log" />
            <el-option label="清除运行日志" value="clear_log" />
            <el-option label="版本检查" value="check_version" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'volume'" label="音量">
          <el-slider v-model="cmdForm.payload.volume" :min="0" :max="100" />
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'rotation'" label="旋转方向">
          <el-select v-model="cmdForm.payload.rotation" style="width: 160px">
            <el-option label="正常 0°" :value="0" />
            <el-option label="顺时针 90°" :value="90" />
            <el-option label="旋转 180°" :value="180" />
            <el-option label="顺时针 270°" :value="270" />
          </el-select>
          <el-switch v-model="cmdForm.payload.reset" active-text="恢复默认" style="margin-left: 12px" />
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'scale_mode'" label="显示方式">
          <el-select v-model="cmdForm.payload.scale_config.mode">
            <el-option v-for="o in scaleOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'scale_mode' && cmdForm.payload.scale_config.mode === 'ratio'" label="固定比例">
          <el-select v-model="cmdForm.payload.scale_config.preset">
            <el-option v-for="p in ratioPresets" :key="p" :label="p" :value="p" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'scale_mode' && cmdForm.payload.scale_config.mode === 'ratio' && cmdForm.payload.scale_config.preset === 'custom'" label="自定义比例">
          <el-input-number v-model="cmdForm.payload.scale_config.ratio_width" :min="1" /> :
          <el-input-number v-model="cmdForm.payload.scale_config.ratio_height" :min="1" />
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'scale_mode' && cmdForm.payload.scale_config.mode === 'pixel'" label="像素尺寸">
          <el-input-number v-model="cmdForm.payload.scale_config.width_px" :min="1" /> ×
          <el-input-number v-model="cmdForm.payload.scale_config.height_px" :min="1" />
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'scale_mode'" label="重置覆盖">
          <el-switch v-model="cmdForm.payload.reset" />
          <span class="hint">开启后清除设备级显示覆盖</span>
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'transition'" label="动画预设">
          <el-select v-model="cmdForm.payload.transition.mode" style="width: 160px">
            <el-option v-for="o in transitionOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'transition' && cmdForm.payload.transition.mode !== 'none'" label="时长(毫秒)">
          <el-input-number v-model="cmdForm.payload.transition.duration" :min="150" :max="1000" :step="50" />
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'transition'" label="重置覆盖">
          <el-switch v-model="cmdForm.payload.reset" />
          <span class="hint">开启后清除设备级切换动画覆盖</span>
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'plan_switch'" label="策略 Hash">
          <el-input v-model="cmdForm.payload.plan_hash" placeholder="留空表示自动切换最新" />
        </el-form-item>
        <el-form-item v-if="cmdForm.type === 'input_text'" label="输入文字">
          <el-input v-model="cmdForm.payload.text" type="textarea" :rows="3" placeholder="发送到当前网页素材输入框并提交" />
        </el-form-item>
      </el-form>

      <!-- 设备信息响应展示 -->
      <div v-if="cmdResult" class="cmd-result">
        <el-divider content-position="left">设备响应信息</el-divider>
        <pre>{{ cmdResult }}</pre>
      </div>

      <template #footer>
        <el-button @click="cmdVisible = false">取消</el-button>
        <el-button type="primary" @click="sendCmd">下发</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="remoteVisible" title="遥控器" :width="isMobile ? '92%' : '420px'" @closed="stopPreview">
      <div class="remote-device">设备：{{ remoteName }}（{{ remoteSn.slice(0, 6) }}）</div>
      <div v-if="previewActive" class="remote-preview">
        <img v-if="previewFrameUrl" :src="previewFrameUrl" alt="实时预览" />
        <div v-else class="preview-placeholder">{{ previewStatusText }}</div>
      </div>
      <div class="remote-preview-actions">
        <el-button v-if="!previewActive" size="small" type="primary" @click="startPreview">开始实时预览</el-button>
        <el-button v-else size="small" @click="stopPreview">关闭实时预览</el-button>
      </div>
      <div class="remote-pad">
        <el-button class="remote-key remote-up" :class="{ 'is-remote-active': remotePressed === 'up' }" :loading="remoteSending === 'up'" @click="sendRemoteKey('up')"><el-icon><Top /></el-icon></el-button>
        <el-button class="remote-key remote-left" :class="{ 'is-remote-active': remotePressed === 'left' }" :loading="remoteSending === 'left'" @click="sendRemoteKey('left')"><el-icon><Back /></el-icon></el-button>
        <el-button class="remote-key remote-ok" :class="{ 'is-remote-active': remotePressed === 'ok' }" type="primary" :loading="remoteSending === 'ok'" @click="sendRemoteKey('ok')">OK</el-button>
        <el-button class="remote-key remote-right" :class="{ 'is-remote-active': remotePressed === 'right' }" :loading="remoteSending === 'right'" @click="sendRemoteKey('right')"><el-icon><Right /></el-icon></el-button>
        <el-button class="remote-key remote-down" :class="{ 'is-remote-active': remotePressed === 'down' }" :loading="remoteSending === 'down'" @click="sendRemoteKey('down')"><el-icon><Bottom /></el-icon></el-button>
      </div>
      <div class="remote-bottom">
        <el-button class="remote-key" :class="{ 'is-remote-active': remotePressed === 'volume_down' }" :loading="remoteSending === 'volume_down'" @click="sendVolume(-10)"><el-icon><Minus /></el-icon></el-button>
        <el-button class="remote-key" :class="{ 'is-remote-active': remotePressed === 'volume_up' }" :loading="remoteSending === 'volume_up'" @click="sendVolume(10)"><el-icon><Plus /></el-icon></el-button>
        <el-button class="remote-back" :class="{ 'is-remote-active': remotePressed === 'back' }" :loading="remoteSending === 'back'" @click="sendRemoteKey('back')"><el-icon style="margin-right:4px"><Back /></el-icon>返回</el-button>
      </div>
      <template #footer>
        <el-button @click="remoteVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="设备详情" :width="isMobile ? '95%' : '720px'" class="detail-dialog">
      <div class="detail-body">
        <el-descriptions v-if="detail" :column="isMobile ? 1 : 2" border>
          <el-descriptions-item label="SN"><span class="break-word">{{ detail.sn }}</span></el-descriptions-item>
          <el-descriptions-item label="设备原名"><span class="break-word">{{ detail.original_name || detail.name || '—' }}</span></el-descriptions-item>
          <el-descriptions-item label="备注名"><span class="break-word">{{ detail.name || '—' }}</span></el-descriptions-item>
          <el-descriptions-item label="备注"><span class="break-word">{{ detail.remark || '—' }}</span></el-descriptions-item>
          <el-descriptions-item label="在线状态">
            <div class="online-cell">
              <span class="online-row">
                <i class="dot" :class="detail.api_online ? 'on' : 'off'" />
                <span class="online-label">API {{ detail.api_online ? '在线' : '离线' }}</span>
              </span>
              <span class="online-row">
                <i class="dot" :class="detail.mqtt_online ? 'on' : 'off'" />
                <span class="online-label">MQTT {{ detail.mqtt_online ? '在线' : '离线' }}</span>
              </span>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="最后在线">{{ fmtTime(detail.last_online_at) }}</el-descriptions-item>
          <el-descriptions-item label="IP">{{ detail.ip || '—' }}</el-descriptions-item>
          <el-descriptions-item label="系统">{{ androidName(detail.android_version) }}</el-descriptions-item>
          <el-descriptions-item label="App 版本">{{ detail.app_version || '—' }}{{ detail.app_version_code ? ` (${detail.app_version_code})` : '' }}</el-descriptions-item>
          <el-descriptions-item label="分组">{{ groupName(detail.group_id) }}</el-descriptions-item>
          <el-descriptions-item label="缓存占用">{{ fmtSize(detail.cache_size) }}</el-descriptions-item>
          <el-descriptions-item label="可用存储">{{ fmtSize(detail.available_storage) }}</el-descriptions-item>
          <el-descriptions-item label="总存储">{{ fmtSize(detail.total_storage) }}</el-descriptions-item>
        </el-descriptions>

        <el-divider content-position="left">实时上报数据</el-divider>
        <el-descriptions v-if="lastStatus" :column="isMobile ? 1 : 2" border>
          <el-descriptions-item label="API / MQTT">
            {{ lastStatus.api_online ? 'API 在线' : 'API 离线' }} /
            {{ lastStatus.mqtt_online ? 'MQTT 在线' : 'MQTT 离线' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.msg_id" label="上报指令 ID">
            <span class="break-word">{{ lastStatus.msg_id }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.ip" label="IP">{{ lastStatus.ip }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.network" label="网络">{{ networkName(lastStatus.network) }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.play_progress_total" label="播放进度">
            {{ lastStatus.play_progress || 0 }} / {{ lastStatus.play_progress_total }}
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.screen_width" label="屏幕分辨率">
            {{ lastStatus.screen_width }} × {{ lastStatus.screen_height }}
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.screen_density" label="屏幕密度">{{ lastStatus.screen_density }}</el-descriptions-item>
          <el-descriptions-item label="显示比例">{{ describeScaleConfig(lastStatus.scale_config) }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.android_version" label="系统版本">{{ androidName(lastStatus.android_version) }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.app_version" label="App 版本">
            {{ lastStatus.app_version }}{{ lastStatus.app_version_code ? ` (${lastStatus.app_version_code})` : '' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.cache_size" label="缓存占用">{{ fmtSize(lastStatus.cache_size) }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.available_storage" label="可用存储">{{ fmtSize(lastStatus.available_storage) }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.total_storage" label="总存储">{{ fmtSize(lastStatus.total_storage) }}</el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.current_plan_hash" label="当前策略">
            <span class="break-word">{{ lastStatus.current_plan_name || shortHash(lastStatus.current_plan_hash) }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.current_asset_hash" label="当前素材">
            <span class="break-word">{{ lastStatus.current_asset_name || shortHash(lastStatus.current_asset_hash) }}</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="lastStatus.error" label="错误">{{ lastStatus.error }}</el-descriptions-item>
        </el-descriptions>

        <el-divider v-if="capability" content-position="left">设备能力（编解码器/格式）</el-divider>
        <el-descriptions v-if="capability" :column="isMobile ? 1 : 2" border>
          <el-descriptions-item label="视频编解码器">
            <div class="cap-tags">
              <div v-for="c in capability.video_codecs" :key="c" class="cap-tag">{{ c }}</div>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="图片格式">
            <div class="cap-tags">
              <div v-for="f in capability.image_formats" :key="f" class="cap-tag">{{ f }}</div>
            </div>
          </el-descriptions-item>
        </el-descriptions>
      </div>

      <template #footer>
        <el-button :loading="detailRefreshing" @click="refreshDetail">刷新此设备</el-button>
        <el-button type="primary" @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../utils/http'
import { useIsMobile } from '../composables/useIsMobile'
import { useDevicePreview } from '../utils/useDevicePreview'
import { pollAckUntilDone } from './DevicesAck'
import { scaleOptions, ratioPresets, normalizeScaleConfig, describeScaleConfig } from '../utils/scaleConfig'
import { transitionOptions } from '../utils/transition'
import { Top, Bottom, Back, Right, Minus, Plus } from '@element-plus/icons-vue'

const { isMobile } = useIsMobile()

const loading = ref(false)
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const statusTab = ref('1')
const keyword = ref('')
let searchTimer = null
const groups = ref([])
const refreshing = ref(false)
const listRefreshing = ref(false)

const editVisible = ref(false)
const editForm = reactive({ id: 0, name: '', remark: '', group_id: null })

const cmdVisible = ref(false)
const remoteVisible = ref(false)
const remoteSn = ref('')
const remoteName = ref('')
const remoteDeviceId = ref(0)
const remoteSending = ref('')
const remotePressed = ref('')
const cmdSn = ref('')
const cmdDeviceId = ref(0)
const cmdForm = reactive({ type: 'reboot', payload: { volume: 50, plan_hash: '' } })
const cmdResult = ref('')
const detailVisible = ref(false)
const detail = ref(null)
const lastStatus = ref(null)
const capability = ref(null)
const detailRefreshing = ref(false)

// 遥控器弹窗内的实时预览：遥控器打开时连接，关闭/卸载时停止。
const preview = useDevicePreview(remoteSn)
const previewFrameUrl = preview.frameUrl
const previewStatus = preview.status
const previewActive = ref(false)
const previewStatusText = computed(() => {
  if (!previewActive.value) return '实时预览已关闭'
  switch (previewStatus.value) {
    case 'connecting': return '正在连接实时预览…'
    case 'connected': return previewFrameUrl.value ? '' : '已连接，等待画面…'
    case 'disconnected': return '预览已断开'
    case 'error': return '预览连接失败'
    default: return '实时预览未开始'
  }
})

// 拉取单台设备详情（含 last_status）。
async function fetchDetail(id) {
  const res = await http.get(`/api/admin/devices/${id}/detail`)
  detail.value = res.data.device
  const ls = res.data.last_status || {}
  lastStatus.value = ls
  capability.value = ls && typeof ls.capability === 'object' ? ls.capability : null
}

// 只刷新当前正在查看详情的设备：下发 report_now，等设备上报后重新拉详情。
async function refreshDetail() {
  if (!detail.value) return
  detailRefreshing.value = true
  try {
    if (detail.value.status === 1) {
      const res = await http.post(`/api/admin/devices/${detail.value.id}/cmd`, { type: 'report_now', payload: {} })
      const msgID = res?.data?.msg_id
      if (msgID) {
        const ack = await pollAckUntilDone(msgID, 3000)
        if (!ack.done) {
          await fetchDetail(detail.value.id)
          ElMessage.warning('设备未响应，展示的是上次状态')
          return
        }
        if (!ack.ok) {
          await fetchDetail(detail.value.id)
          ElMessage.warning('状态上报失败，展示的是上次状态')
          return
        }
      }
    }
    await fetchDetail(detail.value.id)
    ElMessage.success('已刷新')
  } catch (e) {
    ElMessage.error('刷新失败')
  } finally {
    detailRefreshing.value = false
  }
}

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/devices', { params: { status: statusTab.value, keyword: keyword.value, page: page.value, size } })
    list.value = data.data.list
    total.value = data.data.total
  } finally {
    loading.value = false
  }
}

function onSearchInput() {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(onSearch, 300)
}

function onSearch() {
  clearTimeout(searchTimer)
  page.value = 1
  load()
}

async function loadGroups() {
  const data = await http.get('/api/admin/groups')
  groups.value = data.data.list
}

function groupName(id) {
  // 分组列表可能尚未加载完成（或为空），不能直接 .find 造成渲染中断。
  const g = (groups.value || []).find((x) => x.id === id)
  return g ? g.name : '无'
}

function shortHash(h) {
  if (!h) return '—'
  return h.length > 16 ? h.slice(0, 16) + '…' : h
}

async function openDetail(row) {
  detailVisible.value = true
  detail.value = row
  lastStatus.value = null
  capability.value = null
  try {
    await fetchDetail(row.id)
  } catch (e) {
    /* 详情拉取失败仅展示基础信息 */
  }
}

// 移动端「更多」下拉菜单动作分发。
function onRowAction(cmd, row) {
  switch (cmd) {
    case 'detail': openDetail(row); break
    case 'approve': approve(row); break
    case 'edit': openEdit(row); break
    case 'disable': disable(row); break
    case 'cmd': openCmd(row); break
    case 'remote': openRemote(row); break
    case 'remove': remove(row); break
  }
}

function networkName(v) {
  if (!v) return '—'
  const map = { wifi: 'WiFi', ethernet: '有线网络', cellular: '蜂窝网络', unknown: '未知' }
  return map[v] || v
}

function fmtTime(t) { return t ? new Date(t).toLocaleString() : '-' }
function fmtSize(n) {
  n = Number(n) || 0
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  if (n < 1024 * 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB'
  return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB'
}

// android_version 可能是系统版本("4.4.4"、"16")或 API 版本号(19、37)，统一显示「安卓 X」。
const API_VERSION_MAP = {
  19: '4.4', 20: '4.4W', 21: '5.0', 22: '5.1', 23: '6.0', 24: '7.0', 25: '7.1',
  26: '8.0', 27: '8.1', 28: '9.0', 29: '10', 30: '11', 31: '12', 32: '12L',
  33: '13', 34: '14', 35: '15', 36: '16', 37: '16'
}
function androidName(v) {
  if (!v) return '—'
  const s = String(v).replace(/^android\s*/i, '')
  // 纯数字且是已知 API 版本号 → 映射为系统版本。
  if (/^\d+$/.test(s)) {
    const api = parseInt(s, 10)
    if (API_VERSION_MAP[api]) return '安卓 ' + API_VERSION_MAP[api]
  }
  return '安卓 ' + s
}

async function refreshList() {
  if (listRefreshing.value) return
  listRefreshing.value = true
  try {
    await load()
    ElMessage.success('设备列表已刷新')
  } finally {
    listRefreshing.value = false
  }
}

// 刷新状态：向所有已管理设备下发 report_now 查询，等设备上报后刷新列表。
async function confirmRefreshAll() {
  try {
    await ElMessageBox.confirm(
      '此操作会向所有已管理设备下发状态查询命令，比较慢，请慎重使用。设备本身会自动定时上传这些数据，不建议频繁使用此功能。',
      '下刷新设备状态',
      { type: 'warning', confirmButtonText: '仍然下发', cancelButtonText: '取消' }
    )
    await refreshAll()
  } catch (e) {
    // 用户取消不提示错误
  }
}

// 刷新状态：向所有已管理设备下发 report_now 查询，等设备上报后刷新列表。
async function refreshAll() {
  refreshing.value = true
  try {
    const managed = list.value.filter((d) => d.status === 1)
    const requests = await Promise.all(managed.map(async (d) => {
      try {
        const res = await http.post(`/api/admin/devices/${d.id}/cmd`, { type: 'report_now', payload: {} })
        return { id: d.id, msgID: res?.data?.msg_id || '' }
      } catch (e) {
        return { id: d.id, msgID: '' }
      }
    }))
    const results = await Promise.all(requests.map(async ({ msgID }) => {
      if (!msgID) return { responded: false }
      const ack = await pollAckUntilDone(msgID, 3000)
      return { responded: ack.done && ack.ok }
    }))
    await load()
    const notResponded = results.filter((r) => !r.responded).length
    if (notResponded > 0) ElMessage.warning(`${notResponded} 台设备未响应，展示的是上次状态`)
    else ElMessage.success('已刷新')
  } catch (e) {
    ElMessage.error('刷新失败')
  } finally {
    refreshing.value = false
  }
}

async function approve(row) {
  const name = row.name || row.remark || '未命名设备'
  const label = `设备【${name}】(${row.sn})`
  await ElMessageBox.confirm(`确定${row.status === 2 ? '恢复' : '审核通过'}${label} 吗？`, '提示', { type: 'warning' })
  await http.post(`/api/admin/devices/${row.id}/approve`)
  ElMessage.success('操作成功')
  load()
}

async function disable(row) {
  await ElMessageBox.confirm(`确定禁用设备 ${row.sn} 吗？`, '提示', { type: 'warning' })
  await http.post(`/api/admin/devices/${row.id}/disable`)
  ElMessage.success('已禁用')
  load()
}

async function remove(row) {
  await ElMessageBox.confirm(
    `确定移出设备 ${row.sn} 吗？移出后设备会立即停止播放并进入「已禁用」列表，可随时恢复。`,
    '移出管理',
    { type: 'warning' }
  )
  await http.delete(`/api/admin/devices/${row.id}`)
  ElMessage.success('已移出，设备已进入已禁用列表')
  load()
}

function openEdit(row) {
  editForm.id = row.id
  editForm.name = row.name
  editForm.remark = row.remark
  editForm.group_id = row.group_id
  editVisible.value = true
}

async function saveEdit() {
  await http.put(`/api/admin/devices/${editForm.id}`, editForm)
  ElMessage.success('已保存')
  editVisible.value = false
  load()
}

function openCmd(row) {
  cmdSn.value = row.sn
  cmdDeviceId.value = row.id
  cmdForm.type = 'reboot'
  cmdForm.payload = { volume: 50, plan_hash: '', text: '', scale_config: { mode: 'fill' }, transition: { mode: 'fade', duration: 350 }, reset: false }
  cmdResult.value = ''
  cmdVisible.value = true
}

function openRemote(row) {
  remoteSn.value = row.sn
  remoteName.value = row.name || '未命名设备'
  remoteDeviceId.value = row.id
  remoteSending.value = ''
  remotePressed.value = ''
  previewActive.value = false
  preview.stop()
  remoteVisible.value = true
}

function startPreview() {
  if (!remoteSn.value) return
  previewActive.value = true
  preview.start()
}

function stopPreview() {
  previewActive.value = false
  preview.stop()
}

async function waitCommandAck(msgId) {
  if (!msgId) return null
  for (let i = 0; i < 8; i++) {
    await new Promise((resolve) => setTimeout(resolve, 250))
    try {
      const res = await http.get('/api/admin/commands/' + encodeURIComponent(msgId) + '/ack')
      if (res.data?.done) return res.data
    } catch (e) { return null }
  }
  return null
}

async function sendRemoteCommand(type, payload, key) {
  if (!key || remoteSending.value) return
  remoteSending.value = key
  remotePressed.value = key
  try {
    const res = await http.post('/api/admin/devices/' + remoteDeviceId.value + '/cmd', { type, payload })
    const ack = await waitCommandAck(res.data?.msg_id)
    if (ack && !ack.ok) throw new Error(ack.error || '设备执行失败')
  } catch (e) {
    ElMessage.error((type === 'remote_cmd' ? '遥控' : '音量') + '指令发送失败' + (e?.message ? '：' + e.message : ''))
  } finally {
    remoteSending.value = ''
    setTimeout(() => { if (!remoteSending.value) remotePressed.value = '' }, 180)
  }
}

async function sendRemoteKey(key) {
  return sendRemoteCommand('remote_cmd', { cmd: key }, key)
}

async function sendVolume(delta) {
  const key = delta > 0 ? 'volume_up' : 'volume_down'
  return sendRemoteCommand('volume', { volume_delta: delta }, key)
}

async function sendCmd() {
  const payload = { ...cmdForm.payload }
  if (cmdForm.type !== 'volume') delete payload.volume
  if (cmdForm.type !== 'plan_switch') delete payload.plan_hash
  if (cmdForm.type !== 'input_text') delete payload.text
  if (cmdForm.type === 'scale_mode' || cmdForm.type === 'rotation' || cmdForm.type === 'transition') {
    if (cmdForm.type === 'scale_mode') payload.scale_config = normalizeScaleConfig(payload.scale_config)
    if (cmdForm.type === 'transition') {
      payload.mode = payload.transition.mode
      payload.duration = payload.transition.duration
      delete payload.transition
    }
  } else {
    delete payload.scale_config
    delete payload.transition
    delete payload.reset
  }
  if (cmdForm.type !== 'rotation') delete payload.rotation
  await http.post(`/api/admin/devices/${cmdDeviceId.value}/cmd`, { type: cmdForm.type, payload })
  ElMessage.success('指令已下发')
  // 查询设备信息指令：下发后轮询设备详情，展示设备上报的响应。
  if (cmdForm.type === 'report_now') {
    ElMessage.info('已下发查询指令，等待设备上报...')
    setTimeout(async () => {
      const res = await http.get(`/api/admin/devices/${cmdDeviceId.value}/detail`)
      cmdResult.value = JSON.stringify(res.data.last_status || res.data.device, null, 2)
    }, 2000)
  } else {
    cmdVisible.value = false
  }
}

function onPage(p) { page.value = p; load() }

onMounted(() => { load(); loadGroups() })
</script>

<style scoped>
.toolbar {
  margin-bottom: 12px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.pager { margin-top: 16px; display: flex; justify-content: flex-end; }
.cmd-result pre { background: #0e141f; color: #a3b1c6; padding: 12px; border-radius: 6px; font-size: 12px; max-height: 300px; overflow: auto; white-space: pre-wrap; word-break: break-all; }

/* 设备详情弹窗：内容滚动 + 标签换行 + 长文本断行 */
.detail-dialog :deep(.el-dialog__body) { padding-top: 8px; }
.detail-body { max-height: 60vh; overflow-y: auto; padding-right: 4px; }
/* el-descriptions 内容默认 nowrap，强制自动换行避免长内容溢出 */
.detail-body :deep(.el-descriptions__content) { white-space: normal !important; word-break: break-all; overflow-wrap: anywhere; }
.cap-tags { display: flex; flex-wrap: wrap; gap: 4px; }
.cap-tag { display: inline-block; padding: 2px 8px; background: #f0f2f5; border-radius: 4px; font-size: 12px; color: #606266; white-space: nowrap; }
.break-word { word-break: break-all; overflow-wrap: anywhere; }
.mono { font-family: monospace; font-size: 12px; }

/* 在线状态：API / MQTT 两条链路上下排两行，用圆点区分通断 */
.online-cell { display: flex; flex-direction: column; gap: 2px; line-height: 1.35; }
.online-row { display: inline-flex; align-items: center; gap: 5px; }
.online-label { font-size: 12px; color: #606266; }
.dot { width: 7px; height: 7px; border-radius: 50%; display: inline-block; flex: 0 0 auto; }
.dot.on { background: #22c55e; box-shadow: 0 0 0 2px rgba(34, 197, 94, .18); }
.dot.off { background: #c0c4cc; }

/* 遥控器：十字方向键 + OK + 返回，点击即发送 */
.remote-device { text-align: center; color: #606266; margin-bottom: 12px; word-break: break-all; }
.remote-preview {
  width: 100%;
  height: 240px;
  margin-bottom: 12px;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
  overflow: hidden;
  background: #0e141f;
  display: flex;
  align-items: center;
  justify-content: center;
}
.remote-preview img { width: 100%; height: 100%; object-fit: contain; display: block; }
.remote-preview-actions { display: flex; justify-content: center; margin-bottom: 12px; }
.preview-placeholder { color: #8a94a6; font-size: 13px; }
.remote-pad {
  display: grid;
  grid-template-columns: repeat(3, 72px);
  grid-template-rows: repeat(3, 52px);
  justify-content: center;
  gap: 8px;
  margin: 8px auto 12px;
}
.remote-key { margin: 0; font-weight: 700; transition: transform .12s ease, box-shadow .12s ease, filter .12s ease; }
.remote-key.is-remote-active, .remote-back.is-remote-active { transform: scale(.94); filter: brightness(1.16); box-shadow: 0 0 0 3px rgba(64,158,255,.28), 0 4px 12px rgba(64,158,255,.28); }
.remote-up { grid-area: 1 / 2; }
.remote-left { grid-area: 2 / 1; }
.remote-ok { grid-area: 2 / 2; }
.remote-right { grid-area: 2 / 3; }
.remote-down { grid-area: 3 / 2; }
.remote-bottom { display: flex; justify-content: center; gap: 8px; }
.remote-back { min-width: 100px; }
</style>
