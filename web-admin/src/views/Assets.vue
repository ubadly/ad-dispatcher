<template>
  <div>
    <el-card>
      <div class="toolbar">
        <el-input v-model="keyword" placeholder="搜索名称 / 备注 / hash" clearable style="width: 240px" @keyup.enter="search" @clear="search" />
        <el-select v-model="typeFilter" placeholder="全部类型" clearable style="width: 120px" @change="search">
          <el-option label="图片" :value="1" />
          <el-option label="视频" :value="2" />
          <el-option label="网页" :value="3" />
        </el-select>
        <el-button @click="search">搜索</el-button>
        <el-upload
          :show-file-list="false"
          :http-request="doUpload"
          accept="image/*,video/*,.mp4,.mkv,.avi,.mov,.webm,.flv,.ts,.m4v"
          multiple
        >
          <el-button type="primary" :loading="uploading">上传图片 / 视频</el-button>
        </el-upload>
        <el-button @click="webVisible = true">添加网页素材</el-button>
        <el-button v-if="selectedIds.length" type="danger" @click="batchRemove">批量删除（{{ selectedIds.length }}）</el-button>
      </div>

      <!-- 批量上传独立进度 -->
      <div v-if="uploadQueue.length" class="upload-queue">
        <div v-for="item in uploadQueue" :key="item.uid" class="upload-item">
          <span class="upload-name">{{ item.name }}</span>
          <el-progress
            :percentage="item.percent"
            :status="item.percent === 100 ? 'success' : (item.error ? 'exception' : '')"
            :stroke-width="6"
            style="flex: 1"
          />
          <span v-if="item.error" class="upload-error">失败</span>
          <span v-else-if="item.resuming && item.percent === 0" class="upload-resume">从断点续传…</span>
          <span v-else-if="item.percent < 100" class="upload-size">{{ fmtSize((item.size || 0) * item.percent / 100) }} / {{ fmtSize(item.size) }}</span>
        </div>
      </div>

      <el-table :data="list" v-loading="loading" stripe @selection-change="onSelectionChange">
        <el-table-column type="selection" :width="isMobile ? 40 : 50" />
        <el-table-column prop="id" label="ID" :width="isMobile ? 50 : 70" />
        <el-table-column prop="name" label="名称" :min-width="isMobile ? 100 : 160" show-overflow-tooltip>
          <template #default="{ row }">
            <el-input
              v-if="row.editing"
              v-model="row.editName"
              size="small"
              @keyup.enter="saveName(row)"
              @blur="saveName(row)"
            />
            <span v-else class="name-cell" @dblclick="startEdit(row)">{{ row.name }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" :min-width="isMobile ? 80 : 140" show-overflow-tooltip>
          <template #default="{ row }">
            <el-input
              v-if="row.editing"
              v-model="row.editRemark"
              size="small"
              placeholder="备注"
              @keyup.enter="saveName(row)"
              @blur="saveName(row)"
            />
            <span v-else class="name-cell" @dblclick="startEdit(row)">{{ row.remark || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类型" :width="isMobile ? 60 : 90">
          <template #default="{ row }">
            <el-tag :type="typeTag(row.type)" size="small">{{ typeName(row.type) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="asset_hash" label="asset_hash" :min-width="isMobile ? 90 : 180" show-overflow-tooltip />
        <el-table-column label="大小" :width="isMobile ? 70 : 110">
          <template #default="{ row }">{{ fmtSize(row.file_size) }}</template>
        </el-table-column>
        <el-table-column label="预览 / 地址" :width="isMobile ? 140 : 200">
          <template #default="{ row }">
            <el-button v-if="row.type === 1" size="small" @click="previewAsset(row)">
              <el-image :src="'/api/asset/' + row.asset_hash" fit="cover" style="width: 50px; height: 32px; pointer-events: none" />
            </el-button>
            <template v-else-if="row.type === 3">
              <el-input
                v-if="row.editing"
                v-model="row.editUrl"
                size="small"
                placeholder="网页 URL"
                @keyup.enter="saveName(row)"
                @blur="saveName(row)"
              />
              <template v-else>
                <el-button link type="primary" size="small" @click="previewAsset(row)">预览网页</el-button>
                <el-tooltip :content="row.url" placement="top" :show-after="200">
                  <a :href="row.url" target="_blank" class="web-url" @click.stop>{{ shortUrl(row.url) }}</a>
                </el-tooltip>
              </template>
            </template>
            <el-button v-else size="small" @click="previewAsset(row)">播放视频</el-button>
          </template>
        </el-table-column>
        <el-table-column prop="created_at" label="创建时间" :width="isMobile ? 110 : 170">
          <template #default="{ row }">{{ fmtTime(row.created_at) }}</template>
        </el-table-column>
        <el-table-column label="操作" :width="isMobile ? 70 : 120" fixed="right">
          <template #default="{ row }">
            <el-dropdown v-if="isMobile" trigger="click" @command="(cmd) => onRowAction(cmd, row)">
              <el-button size="small" link type="primary">更多 ▾</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="rename">重命名</el-dropdown-item>
                  <el-dropdown-item command="remove" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <template v-else>
              <el-button size="small" @click="startEdit(row)">重命名</el-button>
              <el-button type="danger" size="small" @click="remove(row)">删除</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination class="pager" layout="total, prev, pager, next" :total="total" :page-size="size" :current-page="page" @current-change="onPage" />
    </el-card>

    <el-dialog v-model="webVisible" title="添加网页素材" width="420px">
      <el-form label-width="80px">
        <el-form-item label="名称"><el-input v-model="webForm.name" /></el-form-item>
        <el-form-item label="URL"><el-input v-model="webForm.url" placeholder="https://..." /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="webVisible = false">取消</el-button>
        <el-button type="primary" @click="addWeb">保存</el-button>
      </template>
    </el-dialog>

    <AssetPreview v-model="assetPreviewVisible" :asset="assetPreviewAsset" :mobile="isMobile" />
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../utils/http'
import AssetPreview from '../components/AssetPreview.vue'
import { uploadFileResumable, hasPendingUpload } from '../utils/upload'
import { useIsMobile } from '../composables/useIsMobile'

const { isMobile } = useIsMobile()

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const loading = ref(false)

const webVisible = ref(false)
const webForm = reactive({ name: '', url: '' })
const assetPreviewVisible = ref(false)
const assetPreviewAsset = ref(null)

function previewAsset(row) {
  if (!row) return
  assetPreviewAsset.value = { ...row }
  assetPreviewVisible.value = true
}

const uploading = ref(false)
const uploadingCount = ref(0)
const selectedIds = ref([])
const keyword = ref('')
const typeFilter = ref(null)
const uploadQueue = ref([])

function typeName(t) { return { 1: '图片', 2: '视频', 3: '网页' }[t] || t }
function typeTag(t) { return { 1: 'success', 2: 'warning', 3: 'info' }[t] || 'info' }
function fmtSize(n) {
  n = Number(n) || 0
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  if (n < 1024 * 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB'
  return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB'
}

function fmtTime(t) {
  if (!t) return '—'
  const d = new Date(t)
  // 移动端缩短显示（月/日 时:分），PC 完整显示。
  const pad = (x) => String(x).padStart(2, '0')
  return `${d.getMonth() + 1}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

// 超长 URL 截断显示，完整内容通过 tooltip 展示。
function shortUrl(url) {
  if (!url) return '—'
  return url.length > 30 ? url.slice(0, 30) + '…' : url
}

function onSelectionChange(rows) {
  selectedIds.value = rows.map((r) => r.id)
}

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/assets', {
      params: { page: page.value, size, keyword: keyword.value, type: typeFilter.value || '' }
    })
    list.value = data.data.list
    total.value = data.data.total
  } finally { loading.value = false }
}

function search() { page.value = 1; load() }

// 判断素材类型：优先 MIME，视频文件在部分系统上 MIME 为空，回退按扩展名。
const VIDEO_EXT = /\.(mp4|mkv|avi|mov|webm|flv|ts|m4v|3gp|wmv)$/i
function detectAssetType(file) {
  if (file.type.startsWith('video')) return 2
  if (file.type.startsWith('image')) return 1
  if (VIDEO_EXT.test(file.name || '')) return 2
  return 1
}

async function doUpload(option) {
  const file = option.file
  uploadingCount.value++
  uploading.value = true
  // 有未完成的上传时提示将从断点继续。
  const resuming = hasPendingUpload(file)
  // 必须用 reactive 包装：直接 push 普通对象后改它的属性不会触发视图更新，
  // 表现为进度条一直 0%，直到上传结束调用 load() 才突然变 100%。
  const item = reactive({ uid: file.uid, name: file.name, percent: 0, error: false, size: file.size, resuming })
  uploadQueue.value.push(item)
  try {
    // 分片上传 + 断点续传：刷新页面或断网后重新选择同一文件会从断点继续。
    const data = await uploadFileResumable(http, file, {
      type: detectAssetType(file),
      onProgress: (percent) => {
        // 最多显示 99%，服务端合并校验成功后再置 100%。
        if (percent > item.percent) item.percent = Math.min(99, percent)
      }
    })
    item.percent = 100
    item.resuming = false
    ElMessage.success(data?.deduplicated ? `${file.name} 已存在相同文件，已复用` : `${file.name} 上传成功`)
    load()
  } catch (e) {
    item.error = true
    item.resuming = false
    const msg = e?.response?.data?.msg || e?.data?.msg || e?.message || '未知错误'
    ElMessage.error(`${file.name} 上传失败：${msg}（重新选择该文件可从断点继续）`)
  } finally {
    uploadingCount.value = Math.max(0, uploadingCount.value - 1)
    uploading.value = uploadingCount.value > 0
    // 完成后延迟移除该条进度。
    setTimeout(() => {
      const idx = uploadQueue.value.findIndex((x) => x.uid === item.uid)
      if (idx >= 0) uploadQueue.value.splice(idx, 1)
    }, 2000)
  }
}

async function addWeb() {
  if (!webForm.name || !webForm.url) return ElMessage.warning('请填写名称和 URL')
  await http.post('/api/admin/assets', { name: webForm.name, type: 3, url: webForm.url })
  ElMessage.success('已添加')
  webVisible.value = false
  webForm.name = ''
  webForm.url = ''
  load()
}

async function remove(row) {
  // 先查询被哪些策略引用。
  let refPlans = []
  try {
    const refRes = await http.get(`/api/admin/assets/${row.id}/refs`)
    refPlans = refRes.data.plans || []
  } catch (e) {
    /* 查询失败继续，按无引用处理 */
  }
  let msg = `确定删除素材「${row.name}」吗？`
  if (refPlans.length > 0) {
    msg = `素材「${row.name}」被以下策略占用：\n\n${refPlans.join('\n')}\n\n删除后这些策略中的该素材也会被同步移除。确定删除？`
  }
  await ElMessageBox.confirm(msg, '删除确认', { type: 'warning', confirmButtonText: '确定删除' })
  const res = await http.delete(`/api/admin/assets/${row.id}`)
  if (res.data.referenced_count > 0) {
    ElMessage.success(`已删除，并同步清理了 ${res.data.affected_plans} 个策略中的引用`)
  } else {
    ElMessage.success('已删除')
  }
  load()
}

function startEdit(row) {
  row.editing = true
  row.editName = row.name
  row.editRemark = row.remark || ''
  row.editUrl = row.url || ''
}

// 移动端「更多」下拉菜单动作分发。
function onRowAction(cmd, row) {
  if (cmd === 'rename') startEdit(row)
  else if (cmd === 'remove') remove(row)
}

async function saveName(row) {
  if (!row.editing) return
  const newName = (row.editName || '').trim()
  const newRemark = (row.editRemark || '').trim()
  const newUrl = (row.editUrl || '').trim()
  if (!newName) {
    row.editing = false
    return
  }
  if (newName === row.name && newRemark === (row.remark || '') && newUrl === (row.url || '')) {
    row.editing = false
    return
  }
  // 网页素材必须填 URL。
  if (row.type === 3 && !newUrl) {
    ElMessage.warning('网页素材必须填写 URL')
    return
  }
  try {
    await http.put(`/api/admin/assets/${row.id}`, { name: newName, remark: newRemark, url: newUrl })
    row.name = newName
    row.remark = newRemark
    if (newUrl) row.url = newUrl
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error('保存失败')
  } finally {
    row.editing = false
  }
}

async function batchRemove() {
  // 检查被选中的素材里有哪些被策略引用。
  let refPlanSet = new Set()
  for (const id of selectedIds.value) {
    try {
      const refRes = await http.get(`/api/admin/assets/${id}/refs`)
      for (const p of (refRes.data.plans || [])) refPlanSet.add(p)
    } catch (e) { /* 忽略 */ }
  }
  let msg = `确定批量删除选中的 ${selectedIds.value.length} 个素材吗？`
  if (refPlanSet.size > 0) {
    msg = `选中的素材被以下策略占用：\n\n${[...refPlanSet].join('\n')}\n\n删除后这些策略中的对应素材也会被同步移除。确定删除？`
  }
  await ElMessageBox.confirm(msg, '批量删除确认', { type: 'warning', confirmButtonText: '确定删除' })
  const res = await http.post('/api/admin/assets/batch-delete', { ids: selectedIds.value })
  ElMessage.success(`已删除 ${res.data.deleted} 个素材，同步清理 ${res.data.affected_plans} 个策略引用`)
  load()
}

function onPage(p) { page.value = p; load() }

onMounted(load)
</script>

<style scoped>
.toolbar { display: flex; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }
.upload-queue { margin-bottom: 16px; }
.upload-item { display: flex; align-items: center; gap: 12px; margin-bottom: 8px; }
.upload-name { font-size: 12px; color: #606266; width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.upload-size { font-size: 12px; color: #909399; width: 130px; text-align: right; flex-shrink: 0; }
.upload-error { font-size: 12px; color: #f56c6c; }
.upload-resume { font-size: 12px; color: #e6a23c; width: 130px; text-align: right; flex-shrink: 0; }
.pager { margin-top: 16px; display: flex; justify-content: flex-end; }
.name-cell { cursor: pointer; }
.name-cell:hover { color: #409eff; }
.web-url { font-size: 12px; color: #409eff; text-decoration: none; word-break: break-all; }
.web-url:hover { text-decoration: underline; }
</style>

<style>
/* PC 端素材图片预览缩小一档：Element Plus 的 preview-teleported 挂到 body，需全局覆盖。 */
@media screen and (min-width: 768px) {
  .el-image-viewer__img {
    max-width: 72% !important;
    max-height: 72% !important;
    object-fit: contain !important;
  }
}
</style>
