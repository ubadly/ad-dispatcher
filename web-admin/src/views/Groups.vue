<template>
  <el-card>
    <div class="toolbar">
      <el-input v-model="newName" placeholder="新分组名称" style="width: 240px" @keyup.enter="create" />
      <el-button type="primary" @click="create">新建分组</el-button>
    </div>
    <el-table :data="list" v-loading="loading" stripe>
      <el-table-column prop="id" label="ID" :width="isMobile ? 50 : 80" />
      <el-table-column prop="name" label="分组名称" :min-width="isMobile ? 100 : 200" show-overflow-tooltip />
      <el-table-column prop="created_at" label="创建时间" :width="isMobile ? 110 : 180">
        <template #default="{ row }">{{ fmtTime(row.created_at) }}</template>
      </el-table-column>
      <el-table-column label="操作" :width="isMobile ? 70 : 120">
        <template #default="{ row }">
          <el-dropdown v-if="isMobile" trigger="click" @command="(cmd) => onRowAction(cmd, row)">
            <el-button size="small" link type="primary">更多 ▾</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="remove">删除</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button v-else type="danger" size="small" @click="remove(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../utils/http'
import { useIsMobile } from '../composables/useIsMobile'

const { isMobile } = useIsMobile()

const list = ref([])
const loading = ref(false)
const newName = ref('')

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/groups')
    list.value = data.data.list
  } finally { loading.value = false }
}

async function create() {
  if (!newName.value.trim()) return ElMessage.warning('请输入分组名称')
  await http.post('/api/admin/groups', { name: newName.value.trim() })
  ElMessage.success('已创建')
  newName.value = ''
  load()
}

async function remove(row) {
  await ElMessageBox.confirm(`删除分组「${row.name}」？组内设备将变为无分组。`, '提示', { type: 'warning' })
  await http.delete(`/api/admin/groups/${row.id}`)
  ElMessage.success('已删除')
  load()
}

// 移动端「更多」下拉菜单动作分发。
function onRowAction(cmd, row) {
  if (cmd === 'remove') remove(row)
}

function fmtTime(t) {
  if (!t) return '—'
  const d = new Date(t)
  const pad = (x) => String(x).padStart(2, '0')
  return `${d.getMonth() + 1}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

onMounted(load)
</script>

<style scoped>
.toolbar { display: flex; gap: 12px; margin-bottom: 16px; }
</style>
