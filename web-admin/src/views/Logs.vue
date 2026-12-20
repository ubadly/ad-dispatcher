<template>
  <el-card>
    <el-form inline>
      <el-form-item label="设备 SN">
        <el-input v-model="query.sn" placeholder="SN" clearable style="width: 180px" />
      </el-form-item>
      <el-form-item label="事件类型">
        <el-select v-model="query.event_type" clearable placeholder="全部" style="width: 180px">
          <el-option v-for="t in eventTypes" :key="t" :label="t" :value="t" />
        </el-select>
      </el-form-item>
      <el-form-item label="是否成功">
        <el-select v-model="query.success" clearable placeholder="全部" style="width: 120px">
          <el-option label="成功" value="true" />
          <el-option label="失败" value="false" />
        </el-select>
      </el-form-item>
      <el-form-item label="时间范围">
        <el-date-picker v-model="range" type="datetimerange" range-separator="至" start-placeholder="开始" end-placeholder="结束" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="exportCsv">导出 CSV</el-button>
      </el-form-item>
    </el-form>

    <el-table :data="list" v-loading="loading" stripe>
      <el-table-column prop="id" label="ID" :width="isMobile ? 50 : 80" />
      <el-table-column prop="created_at" label="时间" :width="isMobile ? 110 : 170">
        <template #default="{ row }">{{ fmtTime(row.created_at) }}</template>
      </el-table-column>
      <el-table-column prop="event_type" label="事件类型" :width="isMobile ? 100 : 150">
        <template #default="{ row }">
          <el-tag size="small">{{ row.event_type }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="sn" label="设备 SN" :width="isMobile ? 90 : 170" show-overflow-tooltip />
      <el-table-column prop="operator" label="操作者" :width="isMobile ? 70 : 110" />
      <el-table-column prop="content" label="内容" :min-width="isMobile ? 100 : 200" show-overflow-tooltip />
      <el-table-column label="结果" :width="isMobile ? 60 : 80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.success ? 'success' : 'danger'">{{ row.success ? '成功' : '失败' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="trace_id" label="Trace ID" :width="isMobile ? 90 : 150" show-overflow-tooltip />
    </el-table>

    <el-pagination class="pager" layout="total, prev, pager, next" :total="total" :page-size="size" :current-page="page" @current-change="onPage" />
  </el-card>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import axios from 'axios'
import http from '../utils/http'
import { useIsMobile } from '../composables/useIsMobile'

const { isMobile } = useIsMobile()

const eventTypes = [
  'device_register','device_approve','device_disable','device_online','device_offline',
  'asset_upload','asset_delete','asset_download','plan_create','plan_update','plan_push',
  'cmd_send','cmd_ack','cache_clean','cache_report_error','version_check','version_download','play_error',
  'slot_activate','login','config_change'
]

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const loading = ref(false)
const range = ref(null)
const query = reactive({ sn: '', event_type: '', success: '' })

function buildParams() {
  const params = { page: page.value, size }
  if (query.sn) params.sn = query.sn
  if (query.event_type) params.event_type = query.event_type
  if (query.success !== '') params.success = query.success
  if (range.value && range.value.length === 2) {
    params.from = range.value[0].toISOString()
    params.to = range.value[1].toISOString()
  }
  return params
}

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/logs', { params: buildParams() })
    list.value = data.data.list
    total.value = data.data.total
  } finally { loading.value = false }
}

function search() { page.value = 1; load() }
function onPage(p) { page.value = p; load() }

function fmtTime(t) {
  if (!t) return '—'
  const d = new Date(t)
  const pad = (x) => String(x).padStart(2, '0')
  return `${d.getMonth() + 1}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

async function exportCsv() {
  const params = buildParams()
  delete params.page
  delete params.size
  const token = localStorage.getItem('token')
  const res = await axios.get('/api/admin/logs/export', {
    params,
    responseType: 'blob',
    headers: token ? { Authorization: `Bearer ${token}` } : {}
  })
  const url = URL.createObjectURL(new Blob([res.data]))
  const a = document.createElement('a')
  a.href = url
  a.download = 'business_logs.csv'
  a.click()
  URL.revokeObjectURL(url)
}

onMounted(load)
</script>

<style scoped>
.pager { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
