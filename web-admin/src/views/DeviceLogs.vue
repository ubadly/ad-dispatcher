<template>
  <div class="device-logs">
    <div class="toolbar">
      <el-select v-model="deviceId" filterable clearable placeholder="选择设备" style="width: 280px">
        <el-option v-for="d in devices" :key="d.id" :label="`${d.remark || d.name || d.sn} - ${d.sn}`" :value="d.id" />
      </el-select>
      <el-button type="primary" :disabled="!deviceId" :loading="refreshing" @click="refreshLatest">刷新最新日志</el-button>
      <el-button :disabled="!deviceId" @click="clearLogs">清除设备日志</el-button>
    </div>

    <el-table :data="list" v-loading="loading" stripe size="small">
      <el-table-column label="上传时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.created_at) }}</template>
      </el-table-column>
      <el-table-column prop="sn" label="SN" min-width="180" />
      <el-table-column prop="file_name" label="文件" min-width="220" />
      <el-table-column label="大小" width="100">
        <template #default="{ row }">{{ fmtSize(row.file_size) }}</template>
      </el-table-column>
      <el-table-column prop="app_version" label="App 版本" width="100" />
      <el-table-column label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="download(row)">下载</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div class="pager">
      <el-pagination
        background
        layout="total, sizes, prev, pager, next"
        :total="total"
        v-model:current-page="page"
        v-model:page-size="size"
        :page-sizes="[10, 20, 50]"
        @current-change="load"
        @size-change="load"
      />
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../utils/http'
import { pollAckUntilDone } from './DevicesAck'

const devices = ref([])
const deviceId = ref(null)
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const refreshing = ref(false)

function fmtTime(v) {
  if (!v) return '—'
  const d = new Date(v)
  return Number.isNaN(d.getTime()) ? String(v) : d.toLocaleString()
}
function fmtSize(n) {
  n = Number(n) || 0
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(1) + ' MB'
}

async function loadDevices() {
  const res = await http.get('/api/admin/devices', { params: { status: 1, size: 1000 } })
  devices.value = res.data.list || []
  if (!deviceId.value && devices.value.length) deviceId.value = devices.value[0].id
  load()
}

async function load() {
  if (!deviceId.value) return
  loading.value = true
  try {
    const res = await http.get(`/api/admin/devices/${deviceId.value}/logs`, {
      params: { page: page.value, size: size.value }
    })
    list.value = res.data.list || []
    total.value = res.data.total || 0
  } finally {
    loading.value = false
  }
}

async function sendCommand(type) {
  const res = await http.post(`/api/admin/devices/${deviceId.value}/cmd`, { type, payload: {} })
  const msgID = res?.data?.msg_id
  if (!msgID) return true
  const ack = await pollAckUntilDone(msgID, 10000)
  return ack.done && ack.ok
}

async function refreshLatest() {
  if (!deviceId.value) return
  refreshing.value = true
  try {
    const ok = await sendCommand('upload_log')
    if (!ok) {
      ElMessage.warning('设备未在超时时间内完成日志上传')
    } else {
      ElMessage.success('已获取最新日志')
    }
    await load()
  } catch (e) {
    ElMessage.error('刷新日志失败')
  } finally {
    refreshing.value = false
  }
}

async function clearLogs() {
  if (!deviceId.value) return
  await ElMessageBox.confirm('确定清除设备本地运行日志吗？已上传到后台的历史记录不会被删除。', '提示', { type: 'warning' })
  try {
    const ok = await sendCommand('clear_log')
    ElMessage[ok ? 'success' : 'warning'](ok ? '设备日志已清除' : '设备未响应')
  } catch (e) {
    ElMessage.error('清除失败')
  }
}

function download(row) {
  const token = encodeURIComponent(localStorage.getItem('token') || '')
  window.open(`/api/admin/device-logs/${row.id}/download?token=${token}`, '_blank')
}

onMounted(loadDevices)
</script>

<style scoped>
.toolbar { display: flex; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }
.pager { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
