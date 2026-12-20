<template>
  <div>
    <el-card>
      <div class="toolbar">
        <el-button type="primary" @click="openCreate">新增版本</el-button>
      </div>
      <el-table :data="list" v-loading="loading" stripe>
        <el-table-column prop="version_code" label="版本码" :width="isMobile ? 70 : 100" />
        <el-table-column prop="version_name" label="版本号" :width="isMobile ? 80 : 120" />
        <el-table-column prop="changelog" label="更新日志" :min-width="isMobile ? 100 : 200" show-overflow-tooltip />
        <el-table-column prop="file_size" label="大小" :width="isMobile ? 70 : 110">
          <template #default="{ row }">{{ fmtSize(row.file_size) }}</template>
        </el-table-column>
        <el-table-column label="状态" :width="isMobile ? 70 : 90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.published ? 'success' : 'info'">{{ row.published ? '已发布' : '未发布' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="created_at" label="上传时间" :width="isMobile ? 110 : 170">
          <template #default="{ row }">{{ fmtTime(row.created_at) }}</template>
        </el-table-column>
        <el-table-column label="操作" :width="isMobile ? 170 : 230" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openView(row)">查看</el-button>
            <el-button size="small" :type="row.published ? 'warning' : 'success'" @click="toggle(row)">
              {{ row.published ? '取消发布' : '发布' }}
            </el-button>
            <el-button size="small" type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="新增版本" :width="isMobile ? '95%' : '520px'">
      <el-form label-width="90px">
        <el-form-item label="版本号">
          <el-input v-model="form.version_name" placeholder="如 1.1.1" />
        </el-form-item>
        <el-form-item label="版本码">
          <el-input-number v-model="form.version_code" :min="1" style="width: 160px" />
        </el-form-item>
        <el-form-item label="更新日志">
          <el-input v-model="form.changelog" type="textarea" :rows="6" placeholder="支持多行换行" />
        </el-form-item>
        <el-form-item label="APK 文件">
          <el-upload
            drag
            :auto-upload="false"
            :show-file-list="true"
            :limit="1"
            accept=".apk"
            :on-change="onFileChange"
            :on-remove="onFileRemove"
          >
            <div class="upload-tip">
              <div>将 APK 拖拽到这里，或点击选择</div>
              <div class="upload-file">{{ apkFile ? apkFile.name : '' }}</div>
            </div>
          </el-upload>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="viewVisible" title="版本详情" :width="isMobile ? '95%' : '520px'">
      <el-form label-width="90px">
        <el-form-item label="版本号">
          <el-input :model-value="viewForm.version_name" readonly />
        </el-form-item>
        <el-form-item label="版本码">
          <el-input :model-value="viewForm.version_code" readonly />
        </el-form-item>
        <el-form-item label="更新日志">
          <el-input :model-value="viewForm.changelog" type="textarea" :rows="6" readonly />
        </el-form-item>
        <el-form-item label="APK 文件">
          <div class="upload-tip detail-file">
            <div class="file-name" :title="viewForm.file_name">{{ viewForm.file_name }}</div>
            <div class="upload-file" :title="viewForm.file_hash">{{ fmtSize(viewForm.file_size) }} · {{ shortHash(viewForm.file_hash) }}</div>
            <el-link v-if="viewForm.file_url" :href="viewForm.file_url" target="_blank" type="primary">下载 APK</el-link>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="viewVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../utils/http'
import { useIsMobile } from '../composables/useIsMobile'
import { buildVersionFormData } from '../utils/versionForm'

const { isMobile } = useIsMobile()

const list = ref([])
const loading = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const apkFile = ref(null)
const form = reactive({ version_name: '', version_code: 1, changelog: '' })
const viewVisible = ref(false)
const viewForm = reactive({ version_name: '', version_code: '', changelog: '', file_name: '', file_size: 0, file_hash: '', file_url: '' })

function shortHash(h) {
  if (!h || h.length <= 16) return h || '—'
  return h.slice(0, 8) + '…' + h.slice(-8)
}

function fmtSize(n) {
  n = Number(n) || 0
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(2) + ' MB'
}

function fmtTime(t) {
  if (!t) return '—'
  const d = new Date(t)
  const pad = (x) => String(x).padStart(2, '0')
  return `${d.getMonth() + 1}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/versions')
    list.value = data.data.list
  } finally { loading.value = false }
}

function openCreate() {
  form.version_name = ''
  form.version_code = (list.value[0]?.version_code || 0) + 1
  form.changelog = ''
  apkFile.value = null
  dialogVisible.value = true
}

function openView(row) {
  viewForm.version_name = row.version_name || ''
  viewForm.version_code = row.version_code ?? ''
  viewForm.changelog = row.changelog || ''
  viewForm.file_name = row.file_path ? row.file_path.split('/').pop() : ''
  viewForm.file_size = row.file_size || 0
  viewForm.file_hash = row.file_hash || ''
  viewForm.file_url = row.file_hash ? `/api/asset/${row.file_hash}.apk` : ''
  viewVisible.value = true
}

function onFileChange(uploadFile) {
  apkFile.value = uploadFile.raw || uploadFile
}

function onFileRemove() {
  apkFile.value = null
}

async function submit() {
  if (!form.version_name) return ElMessage.warning('请填写版本号')
  if (!apkFile.value) return ElMessage.warning('请选择 APK 文件')
  saving.value = true
  try {
    const fd = buildVersionFormData(form, apkFile.value)
    // 不手动设置 Content-Type：由浏览器自动生成 multipart boundary，避免大文件上传失败。
    await http.post('/api/admin/versions', fd, { timeout: 0 })
    ElMessage.success('上传成功')
    dialogVisible.value = false
    load()
  } finally {
    saving.value = false
  }
}

async function toggle(row) {
  await http.put(`/api/admin/versions/${row.id}/publish`, { published: !row.published })
  ElMessage.success('操作成功')
  load()
}

async function remove(row) {
  await ElMessageBox.confirm(`确定删除版本 ${row.version_name} 吗？删除后不可恢复。`, '提示', { type: 'warning' })
  await http.delete(`/api/admin/versions/${row.id}`)
  ElMessage.success('已删除')
  load()
}

onMounted(load)
</script>

<style scoped>
.toolbar { display: flex; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }
.upload-tip { padding: 12px; color: #909399; text-align: center; }
.upload-file { margin-top: 4px; color: #303133; font-size: 12px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.detail-file { width: 100%; max-width: 100%; overflow: hidden; text-align: left; }
.file-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
@media (max-width: 768px) {
  :deep(.el-dialog) { width: 95vw !important; margin-top: 4vh !important; }
  :deep(.el-form-item) { display: flex; flex-direction: column; align-items: stretch; }
  :deep(.el-form-item__label) { width: auto !important; text-align: left; padding-bottom: 4px; }
  :deep(.el-dialog__footer) { display: flex; gap: 8px; }
}
</style>
