<template>
  <div>
    <el-card>
      <div class="toolbar">
        <el-input
          v-model="keyword"
          clearable
          placeholder="搜索策略名称 / hash / 分组 / 设备"
          style="width: 280px; margin-right: 8px"
          @input="onSearchInput"
          @clear="onSearch"
          @keyup.enter="onSearch"
        />
        <el-button type="primary" @click="openCreate">新建策略</el-button>
      </div>
      <el-table :data="list" v-loading="loading" stripe>
        <el-table-column prop="id" label="ID" :width="isMobile ? 50 : 70" />
        <el-table-column prop="name" label="名称" :min-width="isMobile ? 90 : 140" show-overflow-tooltip />
        <el-table-column label="生效范围" :width="isMobile ? 70 : 120">
          <template #default="{ row }">
            <el-tag size="small" :type="['success','warning','info'][row.scope_type] || 'info'">
              {{ scopeName(row.scope_type) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="时段数" :width="isMobile ? 60 : 80">
          <template #default="{ row }">{{ (row.slots || []).length }}</template>
        </el-table-column>
        <el-table-column prop="plan_hash" label="plan_hash" :min-width="isMobile ? 90 : 160" show-overflow-tooltip />
        <el-table-column label="状态" :width="isMobile ? 60 : 80">
          <template #default="{ row }">
            <el-tag size="small" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" :width="isMobile ? 70 : 280" fixed="right">
          <template #default="{ row }">
            <el-dropdown v-if="isMobile" trigger="click" @command="(cmd) => onRowAction(cmd, row)">
              <el-button size="small" link type="primary">更多 ▾</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="detail">查看</el-dropdown-item>
                  <el-dropdown-item command="edit">编辑</el-dropdown-item>
                  <el-dropdown-item command="push">推送</el-dropdown-item>
                  <el-dropdown-item command="remove" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <template v-else>
              <el-button size="small" @click="openDetail(row)">查看</el-button>
              <el-button size="small" @click="openEdit(row)">编辑</el-button>
              <el-button type="primary" size="small" @click="push(row)">推送</el-button>
              <el-button type="danger" size="small" @click="remove(row)">删除</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="editorVisible" :title="editingId ? '编辑策略' : '新建策略'" width="860px" top="3vh">
      <el-form label-width="90px">
        <el-form-item label="名称"><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="策略默认显示">
          <el-select v-model="form.default_scale_config.mode" style="width: 160px">
            <el-option v-for="o in scaleOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-select v-if="form.default_scale_config.mode === 'ratio'" v-model="form.default_scale_config.preset" style="width: 130px; margin-left: 8px">
            <el-option v-for="p in ratioPresets" :key="p" :label="p" :value="p" />
          </el-select>
          <span v-if="form.default_scale_config.mode === 'ratio' && form.default_scale_config.preset === 'custom'" class="hint">
            <el-input-number v-model="form.default_scale_config.ratio_width" :min="1" /> :
            <el-input-number v-model="form.default_scale_config.ratio_height" :min="1" />
          </span>
          <span v-if="form.default_scale_config.mode === 'pixel'" class="hint">
            <el-input-number v-model="form.default_scale_config.width_px" :min="1" /> ×
            <el-input-number v-model="form.default_scale_config.height_px" :min="1" />
          </span>
        </el-form-item>
        <el-form-item label="策略切换动画">
          <el-select v-model="form.default_transition_mode" clearable placeholder="跟随系统配置" style="width: 160px">
            <el-option v-for="o in transitionOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-input-number
            v-if="form.default_transition_mode && form.default_transition_mode !== 'none'"
            v-model="form.default_transition_duration" :min="150" :max="1000" :step="50"
            style="margin-left: 8px" />
          <span v-if="form.default_transition_mode && form.default_transition_mode !== 'none'" class="hint">毫秒</span>
          <span class="hint" style="margin-left: 8px">本策略内素材切换的默认过渡，设备/系统配置可回退</span>
        </el-form-item>
        <el-form-item label="生效范围">
          <el-select v-model="form.scope_type" style="width: 160px">
            <el-option label="全局" :value="0" />
            <el-option label="分组" :value="1" />
            <el-option label="单设备" :value="2" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.scope_type === 1" label="分组">
          <el-select v-model="form.group_id" clearable>
            <el-option v-for="g in groups" :key="g.id" :label="g.name" :value="g.id" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.scope_type === 2" label="设备">
          <el-select v-model="form.device_id" clearable filterable>
            <el-option v-for="d in devices" :key="d.id" :label="deviceLabel(d)" :value="d.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>

        <el-divider content-position="left">时段列表（一个广告可含多个时段）</el-divider>

        <div v-for="(slot, si) in form.slots" :key="slot.__key" class="slot-box">
          <div class="slot-header">
            <span class="slot-title">时段 {{ si + 1 }}</span>
            <el-switch v-model="slot.enabled" active-text="启用" size="small" />
            <el-button size="small" type="danger" @click="removeSlot(si)">删除时段</el-button>
          </div>

          <el-form label-width="90px">
            <el-form-item label="日期规则">
              <el-select v-model="slot.date_type" style="width: 140px">
                <el-option label="每周循环" :value="0" />
                <el-option label="具体日期" :value="1" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="slot.date_type === 0" label="星期">
              <el-checkbox-group v-model="slot.weekdays">
                <el-checkbox v-for="d in weekOptions" :key="d.v" :value="d.v">{{ d.l }}</el-checkbox>
              </el-checkbox-group>
            </el-form-item>
            <el-form-item v-else label="日期">
              <el-date-picker v-model="slot.date" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" />
            </el-form-item>
            <el-form-item label="时间段">
              <el-time-picker v-model="slot.start_time" format="HH:mm" value-format="HH:mm" placeholder="开始" style="width: 130px" />
              <span style="margin: 0 8px">至</span>
              <el-time-picker v-model="slot.end_time" format="HH:mm" value-format="HH:mm" placeholder="结束" style="width: 130px" />
            </el-form-item>
            <el-form-item label="预加载">
              <el-switch v-model="slot.preload" />
              <span class="hint">开启则策略下发即下载素材，关闭则到点再下载</span>
            </el-form-item>
          </el-form>

          <el-table :data="slot.items" size="small" class="items-table">
            <el-table-column label="顺序" width="70">
              <template #default="{ $index }">
                <span
                  class="drag-handle"
                  :class="{ 'is-dragging': isDragging && dragItem?.si === si && dragItem?.index === $index }"
                  data-plan-drag
                  :data-drag-slot="si"
                  :data-drag-index="$index"
                  title="长按或拖拽调整顺序"
                  @pointerdown="onItemPointerDown(si, $index, $event)"
                  @pointermove="onItemPointerMove($event)"
                  @pointerup="onItemPointerUp($event)"
                  @pointercancel="onItemPointerUp($event)"
                >⋮⋮ {{ $index + 1 }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="70">
              <template #default="{ row }">
                <el-tag size="small" :type="['success','warning','info'][row.type-1]">{{ typeName(row.type) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="内容" min-width="180">
              <template #default="{ row }">
                <span v-if="row.type === 3" style="font-size:12px">{{ row.url }}</span>
                <span v-else style="font-size:12px">{{ assetDisplay(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="参数" width="180">
              <template #default="{ row }">
                <span v-if="row.type === 1">停留 {{ row.duration }}s · {{ scaleName(row.scale_config) }}{{ transitionName(row) ? ' · ' + transitionName(row) : '' }}</span>
                <span v-else-if="row.type === 2">音量 {{ row.volume }}{{ row.muted ? '·静音' : '' }} · {{ scaleName(row.scale_config) }}{{ transitionName(row) ? ' · ' + transitionName(row) : '' }}</span>
                <span v-else>{{ row.auto_refresh ? '刷新 ' + row.refresh_interval + 's' : '不刷新' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90">
              <template #default="{ row, $index }">
                <el-button size="small" @click="editItem(row)">设置</el-button>
                <el-button size="small" type="danger" @click="removeItem(si, $index)">删</el-button>
              </template>
            </el-table-column>
          </el-table>

          <div class="add-bar">
            <el-select v-model="slot.assetType" style="width: 120px">
              <el-option label="图片" :value="1" />
              <el-option label="视频" :value="2" />
              <el-option label="网页" :value="3" />
            </el-select>
            <el-select v-if="slot.assetType === 3" v-model="slot.webUrl" placeholder="输入网页 URL" style="width: 280px" filterable allow-create default-first-option>
              <el-option v-for="w in webAssets" :key="w.id" :label="w.name" :value="w.url" />
            </el-select>
            <el-select v-else v-model="slot.selectedAsset" placeholder="选择素材" style="width: 320px" filterable>
              <el-option v-for="a in assetsOfType(slot.assetType)" :key="a.id" :label="assetLabel(a)" :value="a.asset_hash" />
            </el-select>
            <el-button type="primary" @click="addItem(si)">添加</el-button>
          </div>
        </div>

        <el-button class="add-slot-btn" @click="addSlot">+ 添加时段</el-button>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="策略详情" :width="isMobile ? '95%' : '900px'" top="3vh" @closed="closeAssetPreview">
      <div v-if="detailLoading" v-loading="true" style="height: 200px" />
      <div v-else-if="detail" class="detail-wrap">
        <!-- 策略基本信息 -->
        <el-descriptions :column="isMobile ? 1 : 2" border size="small">
          <el-descriptions-item label="名称">{{ detail.plan.name }}</el-descriptions-item>
          <el-descriptions-item label="生效范围">{{ scopeName(detail.plan.scope_type) }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="detail.plan.enabled ? 'success' : 'info'">
              {{ detail.plan.enabled ? '启用' : '停用' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="plan_hash">
            <span class="mono">{{ detail.plan.plan_hash }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="时段数">{{ (detail.plan.slots || []).length }}</el-descriptions-item>
          <el-descriptions-item label="素材数">{{ (detail.assets || []).length }}</el-descriptions-item>
        </el-descriptions>

        <!-- 时段与素材 -->
        <el-divider content-position="left">时段与素材</el-divider>
        <div v-for="(slot, si) in detail.plan.slots" :key="si" class="slot-view">
          <div class="slot-view-head">
            <strong>时段 {{ si + 1 }}</strong>
            <span class="slot-meta">{{ dateDesc(slot) }} {{ slot.start_time }}-{{ slot.end_time }}</span>
            <el-tag size="small" :type="slot.enabled ? 'success' : 'info'">{{ slot.enabled ? '启用' : '停用' }}</el-tag>
            <el-tag v-if="slot.preload" size="small" type="warning">预加载</el-tag>
          </div>
          <el-table :data="slot.items || []" size="small">
            <el-table-column label="顺序" width="60">
              <template #default="{ $index }">{{ $index + 1 }}</template>
            </el-table-column>
            <el-table-column label="类型" width="70">
              <template #default="{ row }">
                <el-tag size="small" :type="['success','warning','info'][row.type-1]">{{ typeName(row.type) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="素材" min-width="180">
              <template #default="{ row }">
                <span v-if="row.type === 3">{{ row.url }}</span>
                <span v-else>{{ assetDisplay(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="预览" width="80">
              <template #default="{ row }">
                <el-button link type="primary" size="small" @click="previewPlanAsset(row)">预览</el-button>
              </template>
            </el-table-column>
            <el-table-column label="参数" width="150">
              <template #default="{ row }">
                <span v-if="row.type === 1">停留 {{ row.duration }}s</span>
                <span v-else-if="row.type === 2">音量 {{ row.volume }}{{ row.muted ? '·静音' : '' }}</span>
                <span v-else>{{ row.auto_refresh ? '刷新 ' + row.refresh_interval + 's' : '不刷新' }}</span>
              </template>
            </el-table-column>
          </el-table>
        </div>

        <!-- 生效设备 + 缓存情况 -->
        <el-divider content-position="left">
          生效设备（{{ (detail.devices || []).length }} 台）
        </el-divider>
        <el-empty v-if="!detail.devices || !detail.devices.length" description="该策略当前没有生效设备" :image-size="60" />
        <div v-for="dev in detail.devices" :key="dev.id" class="dev-cache-box">
          <div class="dev-cache-head">
            <span class="dev-name">{{ dev.remark || dev.name || dev.sn }}</span>
            <el-tag size="small" :type="dev.online ? 'success' : 'info'">{{ dev.online ? '在线' : '离线' }}</el-tag>
            <span class="dev-sn mono">{{ dev.sn }}</span>
            <span class="dev-progress-text">
              已缓存 {{ dev.asset_cached }} / {{ dev.asset_total }}
            </span>
            <el-progress
              class="dev-progress"
              :percentage="dev.asset_total ? Math.round(dev.asset_cached * 100 / dev.asset_total) : 0"
              :stroke-width="6"
              :status="dev.asset_cached === dev.asset_total && dev.asset_total > 0 ? 'success' : ''"
            />
          </div>
          <el-table :data="dev.items || []" size="small" class="cache-items">
            <el-table-column label="素材" min-width="160">
              <template #default="{ row }">{{ row.remark ? `${row.name}(${row.remark})` : row.name }}</template>
            </el-table-column>
            <el-table-column label="大小" width="90">
              <template #default="{ row }">{{ fmtSize(row.file_size) }}</template>
            </el-table-column>
            <el-table-column label="缓存状态" width="200">
              <template #default="{ row }">
                <!-- state: -1 未上报 0 已缓存 1 缓存中 2 已清理 -->
                <el-tag v-if="row.state === 0" size="small" type="success">已缓存</el-tag>
                <template v-else-if="row.state === 1">
                  <el-tag size="small" type="warning">缓存中</el-tag>
                  <el-progress
                    :percentage="row.progress || 0"
                    :stroke-width="5"
                    style="width: 100px; display: inline-block; margin-left: 8px; vertical-align: middle"
                  />
                </template>
                <el-tag v-else-if="row.state === 2" size="small" type="info">已清理</el-tag>
                <el-tag v-else size="small" type="info">未上报</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <template #footer>
        <el-button :loading="detailLoading" @click="reloadDetail">刷新</el-button>
        <el-button type="primary" @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <AssetPreview v-model="assetPreviewVisible" :asset="assetPreviewAsset" :mobile="isMobile" />

    <el-dialog v-model="itemVisible" title="素材参数设置" width="420px">
      <el-form label-width="100px">
        <el-form-item v-if="itemForm.type === 1" label="停留时长(秒)">
          <el-input-number v-model="itemForm.duration" :min="1" :max="3600" />
        </el-form-item>
        <el-form-item v-if="itemForm.type === 2" label="展示时长(秒)">
          <el-input-number v-model="itemForm.duration" :min="0" :max="3600" />
          <span class="hint">0 = 不限时长（一直循环）</span>
        </el-form-item>
        <el-form-item label="播放方向">
          <el-select v-model="itemForm.rotation" style="width: 160px">
            <el-option label="正常 0°" :value="0" />
            <el-option label="顺时针 90°" :value="90" />
            <el-option label="旋转 180°" :value="180" />
            <el-option label="顺时针 270°" :value="270" />
          </el-select>
          <span class="hint">竖屏或倒装电视使用</span>
        </el-form-item>
        <el-form-item label="切换动画">
          <el-select v-model="itemForm.transition" clearable placeholder="跟随上层" style="width: 160px">
            <el-option label="跟随上层" :value="''" />
            <el-option v-for="o in transitionOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-input-number
            v-if="itemForm.transition && itemForm.transition !== 'none'"
            v-model="itemForm.transition_duration" :min="150" :max="1000" :step="50"
            style="margin-left: 8px" />
          <span v-if="itemForm.transition && itemForm.transition !== 'none'" class="hint">毫秒</span>
          <span class="hint" style="margin-left: 8px">优先级：素材 > 设备 > 策略 > 系统配置</span>
        </el-form-item>
        <el-form-item v-if="itemForm.type !== 3" label="显示配置">
          <el-switch v-model="itemForm.scale_enabled" />
          <el-select v-if="itemForm.scale_enabled" v-model="itemForm.scale_config.mode" style="width: 150px; margin-left: 8px">
            <el-option v-for="o in scaleOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <el-select v-if="itemForm.scale_enabled && itemForm.scale_config.mode === 'ratio'" v-model="itemForm.scale_config.preset" style="width: 120px; margin-left: 8px">
            <el-option v-for="p in ratioPresets" :key="p" :label="p" :value="p" />
          </el-select>
          <span v-if="itemForm.scale_enabled && itemForm.scale_config.mode === 'ratio' && itemForm.scale_config.preset === 'custom'" class="hint">
            <el-input-number v-model="itemForm.scale_config.ratio_width" :min="1" /> :
            <el-input-number v-model="itemForm.scale_config.ratio_height" :min="1" />
          </span>
          <span v-if="itemForm.scale_enabled && itemForm.scale_config.mode === 'pixel'" class="hint">
            <el-input-number v-model="itemForm.scale_config.width_px" :min="1" /> ×
            <el-input-number v-model="itemForm.scale_config.height_px" :min="1" />
          </span>
        </el-form-item>
        <el-form-item v-if="itemForm.type === 2" label="音量">
          <el-slider v-model="itemForm.volume" :min="0" :max="100" />
        </el-form-item>
        <el-form-item v-if="itemForm.type === 2" label="静音">
          <el-switch v-model="itemForm.muted" />
        </el-form-item>
        <el-form-item v-if="itemForm.type === 2" label="循环播放">
          <el-switch v-model="itemForm.loop" />
        </el-form-item>
        <el-form-item v-if="itemForm.type === 3" label="展示时长(秒)">
          <el-input-number v-model="itemForm.duration" :min="0" :max="3600" />
          <span class="hint">0 = 一直停留不切换</span>
        </el-form-item>
        <el-form-item v-if="itemForm.type === 3" label="自动刷新">
          <el-switch v-model="itemForm.auto_refresh" />
        </el-form-item>
        <el-form-item v-if="itemForm.type === 3 && itemForm.auto_refresh" label="刷新间隔(秒)">
          <el-input-number v-model="itemForm.refresh_interval" :min="5" :max="3600" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="itemVisible = false">取消</el-button>
        <el-button type="primary" @click="confirmItem">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import http from '../utils/http'
import { useIsMobile } from '../composables/useIsMobile'
import { scaleOptions, ratioPresets, normalizeScaleConfig, describeScaleConfig } from '../utils/scaleConfig'
import { transitionOptions, normalizeTransition } from '../utils/transition'
import AssetPreview from '../components/AssetPreview.vue'


const { isMobile } = useIsMobile()

const list = ref([])
const loading = ref(false)
const keyword = ref('')
let searchTimer = null
const groups = ref([])
const devices = ref([])
const assets = ref([])

const editorVisible = ref(false)
const editingId = ref(0)
const form = reactive({ name: '', scope_type: 0, group_id: null, device_id: null, enabled: true, default_scale_config: { mode: 'fill' }, default_transition_mode: '', default_transition_duration: 350, slots: [] })

const itemVisible = ref(false)
const itemForm = reactive({ type: 1, duration: 8, volume: 80, muted: false, loop: true, auto_refresh: false, refresh_interval: 60, rotation: 0, transition: '', transition_duration: 350, scale_enabled: false, scale_config: { mode: 'fill' } })
const itemTarget = ref(null)

// 策略详情（含生效设备与每台设备的素材缓存情况）。
const detailVisible = ref(false)
const detailLoading = ref(false)
const detail = ref(null)
const detailId = ref(0)

const assetPreviewVisible = ref(false)
const assetPreviewAsset = ref(null)

function previewPlanAsset(row) {
  if (!row || ![1, 2, 3].includes(Number(row.type))) return
  const asset = row.type === 3
    ? { ...row, name: row.url || '网页素材' }
    : { ...row, name: assetDisplay(row) }
  assetPreviewAsset.value = asset
  assetPreviewVisible.value = true
}

function closeAssetPreview() {
  assetPreviewVisible.value = false
  assetPreviewAsset.value = null
}

async function openDetail(row) {
  detailId.value = row.id
  detailVisible.value = true
  detail.value = null
  await loadDetail()
}

async function loadDetail() {
  if (!detailId.value) return
  detailLoading.value = true
  try {
    const res = await http.get(`/api/admin/plans/${detailId.value}/detail`)
    detail.value = res.data
  } catch (e) {
    ElMessage.error('加载策略详情失败')
  } finally {
    detailLoading.value = false
  }
}

// 刷新详情（设备上报缓存有延迟，点刷新可拿到最新状态）。
function reloadDetail() {
  loadDetail()
}

function fmtSize(n) {
  n = Number(n) || 0
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  if (n < 1024 * 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB'
  return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB'
}

let keySeq = 0

const webAssets = computed(() => assets.value.filter((a) => a.type === 3))
function assetsOfType(t) {
  return assets.value.filter((a) => a.type === t)
}
// asset_hash -> 素材 的映射，用于展示「文件名(备注)」（不进入 plan_hash）。
const assetMap = computed(() => {
  const m = {}
  for (const a of assets.value) m[a.asset_hash] = a
  return m
})
function assetDisplay(item) {
  if (item.type === 3) return item.url || '(网页)'
  const a = assetMap.value[item.asset_hash]
  if (!a) return item.asset_hash
  return assetLabel(a)
}
const weekOptions = [
  { v: 1, l: '周一' }, { v: 2, l: '周二' }, { v: 3, l: '周三' },
  { v: 4, l: '周四' }, { v: 5, l: '周五' }, { v: 6, l: '周六' }, { v: 7, l: '周日' }
]

function scopeName(t) { return { 0: '全局', 1: '分组', 2: '单设备' }[t] || t }
function typeName(t) { return { 1: '图片', 2: '视频', 3: '网页' }[t] || t }
function scaleName(cfg) { return cfg ? describeScaleConfig(cfg) : '跟随默认' }
function transitionName(row) {
  if (row.transition) return describeTransition(row)
  return ''
}
function describeTransition(row) {
  const labels = { fade: '淡化', slide_left: '左滑', slide_right: '右滑', slide_up: '上滑', slide_down: '下滑', zoom: '缩放', none: '硬切' }
  const l = labels[row.transition]
  if (!l) return ''
  return row.transition === 'none' ? '硬切' : `${l}${row.transition_duration ? ' ' + row.transition_duration + 'ms' : ''}`
}

// 素材下拉显示：文件名 +（备注），如 123.png(banner大厅)。
function assetLabel(a) {
  const remark = (a.remark || '').trim()
  return remark ? `${a.name}(${remark})` : a.name
}

// 设备下拉显示：设备名（备注优先，否则 name/model）- SN缩写
function deviceLabel(d) {
  const name = d.remark || d.name || d.model || d.sn || '设备'
  const sn = (d.sn || '').slice(0, 8)
  return sn ? `${name} - ${sn}` : name
}

function newSlot() {
  return { __key: ++keySeq, date_type: 0, weekdays: [], date: '', start_time: '09:00', end_time: '18:00', preload: true, enabled: true, items: [], assetType: 1, selectedAsset: '', webUrl: '' }
}

async function load() {
  loading.value = true
  try {
    const data = await http.get('/api/admin/plans', { params: { keyword: keyword.value } })
    list.value = data.data.list
  } finally { loading.value = false }
}

function onSearchInput() {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(load, 300)
}

function onSearch() {
  clearTimeout(searchTimer)
  load()
}

async function loadRefs() {
  const [g, d, a] = await Promise.all([
    http.get('/api/admin/groups'),
    http.get('/api/admin/devices', { params: { status: 1, size: 1000 } }),
    http.get('/api/admin/assets', { params: { size: 1000 } })
  ])
  groups.value = g.data.list
  devices.value = d.data.list
  assets.value = a.data.list
}

function openCreate() {
  editingId.value = 0
  Object.assign(form, { name: '', scope_type: 0, group_id: null, device_id: null, enabled: true, default_scale_config: { mode: 'fill' }, default_transition_mode: '', default_transition_duration: 350, slots: [newSlot()] })
  editorVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  form.name = row.name
  form.scope_type = row.scope_type
  form.group_id = row.group_id
  form.device_id = row.device_id
  form.enabled = row.enabled
  form.default_scale_config = normalizeScaleConfig(row.default_scale_config || { mode: 'fill' })
  // 策略级默认过渡：后端可能返回 null（未配置）。
  form.default_transition_mode = row.default_transition?.mode || ''
  form.default_transition_duration = row.default_transition?.duration || 350
  form.slots = (row.slots || []).map((s) => ({
    ...s,
    __key: ++keySeq,
    weekdays: (s.weekdays && s.weekdays.length) ? s.weekdays : (s.date_type === 0 ? [1,2,3,4,5,6,7] : []),
    items: (s.items || []).map((it) => ({ ...it, __key: ++keySeq })),
    assetType: 1, selectedAsset: '', webUrl: ''
  }))
  if (!form.slots.length) form.slots = [newSlot()]
  editorVisible.value = true
}

function addSlot() {
  form.slots.push(newSlot())
}

function removeSlot(si) {
  if (form.slots.length <= 1) return ElMessage.warning('至少保留一个时段')
  form.slots.splice(si, 1)
}

function addItem(si) {
  const slot = form.slots[si]
  if (slot.assetType === 3) {
    if (!slot.webUrl) return ElMessage.warning('请输入网页 URL')
    slot.items.push({ type: 3, url: slot.webUrl, auto_refresh: false, refresh_interval: 60, duration: 30, __key: ++keySeq })
    slot.webUrl = ''
  } else {
    if (!slot.selectedAsset) return ElMessage.warning('请选择素材')
    const item = { type: slot.assetType, asset_hash: slot.selectedAsset, __key: ++keySeq }
    if (slot.assetType === 1) item.duration = defaultItemDuration.value
    if (slot.assetType === 2) { item.volume = 30; item.muted = true; item.loop = true; item.duration = 30 }
    item.rotation = 0
    slot.items.push(item)
    slot.selectedAsset = ''
  }
}

function editItem(row) {
  itemTarget.value = row
  Object.assign(itemForm, {
    type: row.type,
    duration: row.duration || (row.type === 1 ? defaultItemDuration.value : 8),
    volume: row.volume ?? 80,
    muted: !!row.muted,
    loop: row.loop ?? true,
    auto_refresh: !!row.auto_refresh,
    refresh_interval: row.refresh_interval || 60,
    rotation: row.rotation || 0,
    transition: row.transition || '',
    transition_duration: row.transition_duration || 350,
    scale_enabled: !!row.scale_config,
    scale_config: normalizeScaleConfig(row.scale_config || { mode: 'fill' })
  })
  itemVisible.value = true
}

function confirmItem() {
  const row = itemTarget.value
  if (row) {
    row.duration = itemForm.duration
    row.volume = itemForm.volume
    row.muted = itemForm.muted
    row.loop = itemForm.loop
    row.auto_refresh = itemForm.auto_refresh
    row.refresh_interval = itemForm.refresh_interval
    row.rotation = itemForm.rotation || 0
    // 切换动画：'' = 跟随上层；显式选择则带时长。
    if (itemForm.transition) {
      row.transition = itemForm.transition
      row.transition_duration = itemForm.transition_duration || 350
    } else {
      delete row.transition
      delete row.transition_duration
    }
    // 仅图片/视频支持显示比例；空值表示跟随设备级设置。
    if (itemForm.type === 1 || itemForm.type === 2) {
      if (itemForm.scale_enabled) row.scale_config = normalizeScaleConfig(itemForm.scale_config)
      else delete row.scale_config
    }
  }
  itemVisible.value = false
}

function removeItem(si, i) { form.slots[si].items.splice(i, 1) }
const dragItem = ref(null)
const isDragging = ref(false)
let dragPointer = null
let dragTimer = null

function onItemPointerDown(si, index, event) {
  if (event.pointerType === 'mouse' && event.button !== 0) return
  dragItem.value = { si, index }
  dragPointer = { startX: event.clientX, startY: event.clientY, pointerId: event.pointerId }
  isDragging.value = false
  clearTimeout(dragTimer)
  dragTimer = setTimeout(() => beginPointerDrag(event.currentTarget), 180)
}

function beginPointerDrag(handle) {
  if (!dragPointer || !handle) return
  isDragging.value = true
  try { handle.setPointerCapture(dragPointer.pointerId) } catch (e) { /* ignore */ }
}

function onItemPointerMove(event) {
  if (!dragPointer || !dragItem.value) return
  const distance = Math.hypot(event.clientX - dragPointer.startX, event.clientY - dragPointer.startY)
  if (!isDragging.value && distance > 8) {
    clearTimeout(dragTimer)
    beginPointerDrag(event.currentTarget)
  }
  if (!isDragging.value) return
  event.preventDefault()
  const target = document.elementFromPoint(event.clientX, event.clientY)?.closest?.('[data-plan-drag]')
  if (!target) return
  const si = Number(target.getAttribute('data-drag-slot'))
  const targetIndex = Number(target.getAttribute('data-drag-index'))
  if (!Number.isInteger(si) || !Number.isInteger(targetIndex) || si !== dragItem.value.si) return
  if (targetIndex === dragItem.value.index) return
  const arr = form.slots[si].items
  const [item] = arr.splice(dragItem.value.index, 1)
  arr.splice(targetIndex, 0, item)
  dragItem.value = { si, index: targetIndex }
}

function onItemPointerUp(event) {
  clearTimeout(dragTimer)
  try { event.currentTarget.releasePointerCapture?.(event.pointerId) } catch (e) { /* ignore */ }
  dragPointer = null
  isDragging.value = false
  dragItem.value = null
}

async function save() {
  if (!form.name) return ElMessage.warning('请输入名称')
  if (!form.slots.length) return ElMessage.warning('请至少添加一个时段')
  for (const slot of form.slots) {
    if (slot.date_type === 0 && !slot.weekdays.length) return ElMessage.warning('每周循环时段需选择至少一个星期')
    if (slot.date_type === 1 && !slot.date) return ElMessage.warning('具体日期时段需选择日期')
    if (!slot.start_time || !slot.end_time) return ElMessage.warning('请设置时段起止时间')
    if (slot.start_time >= slot.end_time) return ElMessage.warning('时段开始时间必须早于结束时间')
    if (!slot.items.length) return ElMessage.warning('每个时段需至少一个素材')
  }
  const payload = {
    name: form.name,
    scope_type: form.scope_type,
    group_id: form.scope_type === 1 ? form.group_id : null,
    device_id: form.scope_type === 2 ? form.device_id : null,
    enabled: form.enabled,
    default_scale_config: normalizeScaleConfig(form.default_scale_config || { mode: 'fill' }),
    default_transition: form.default_transition_mode
      ? normalizeTransition({ mode: form.default_transition_mode, duration: form.default_transition_duration })
      : null,
    slots: form.slots.map(({ __key, assetType, selectedAsset, webUrl, ...s }) => ({
      date_type: s.date_type,
      weekdays: s.weekdays,
      date: s.date || '',
      start_time: s.start_time,
      end_time: s.end_time,
      preload: s.preload,
      enabled: s.enabled,
      items: s.items.map(({ __key, ...it }) => it)
    }))
  }
  try {
    if (editingId.value) {
      await http.put(`/api/admin/plans/${editingId.value}`, payload)
      ElMessage.success('已更新')
    } else {
      await http.post('/api/admin/plans', payload)
      ElMessage.success('已创建')
    }
    editorVisible.value = false
    load()
  } catch (e) {
    // 冲突时拦截器 reject 的 err 带 code=400 和 data=冲突数组。
    if (e.code === 400 && Array.isArray(e.data)) {
      const details = e.data.map((c) =>
        `${c.a.plan_name}（${dateDesc(c.a)} ${c.a.start_time}-${c.a.end_time}）与 ${c.b.plan_name}（${dateDesc(c.b)} ${c.b.start_time}-${c.b.end_time}）冲突`
      ).join('\n')
      ElMessageBox.alert(details, '时间冲突，无法保存', { type: 'warning' })
    }
  }
}

function dateDesc(s) {
  return s.date_type === 1 ? s.date : '每周' + (s.weekdays || []).join(',')
}

async function push(row) {
  const res = await http.post(`/api/admin/plans/${row.id}/push`)
  const failed = res.data.failed || []
  if (failed.length) ElMessage.warning(`已推送 ${res.data.devices - failed.length} 台，${failed.length} 台失败`)
  else ElMessage.success(`已推送到 ${res.data.devices} 台设备`)
}

async function remove(row) {
  await ElMessageBox.confirm(`确定删除策略「${row.name}」吗？`, '提示', { type: 'warning' })
  await http.delete(`/api/admin/plans/${row.id}`)
  ElMessage.success('已删除')
  load()
}

// 移动端「更多」下拉菜单动作分发。
function onRowAction(cmd, row) {
  if (cmd === 'detail') openDetail(row)
  else if (cmd === 'edit') openEdit(row)
  else if (cmd === 'push') push(row)
  else if (cmd === 'remove') remove(row)
}

// 素材默认停留秒数（系统配置下发，新建素材时预填）。
const defaultItemDuration = ref(8)
async function loadDefaultDuration() {
  try {
    const res = await http.get('/api/admin/config')
    const d = res.data || {}
    if (d.default_item_duration !== undefined) defaultItemDuration.value = Number(d.default_item_duration) || 8
  } catch (e) { /* 拉取失败用默认 8 秒 */ }
}

onMounted(() => { load(); loadRefs(); loadDefaultDuration() })
</script>

<style scoped>
.toolbar { margin-bottom: 16px; }
.slot-box { border: 1px solid #e4e7ed; border-radius: 8px; padding: 12px; margin-bottom: 16px; background: #fafafa; }
.slot-header { display: flex; align-items: center; gap: 12px; margin-bottom: 12px; }
.slot-title { font-weight: 600; }
.items-table { margin-bottom: 12px; }
.drag-handle { display: inline-flex; align-items: center; gap: 4px; cursor: grab; user-select: none; touch-action: none; color: #409eff; font-weight: 600; }
.drag-handle:active, .drag-handle.is-dragging { cursor: grabbing; opacity: .65; }
.add-bar { display: flex; gap: 12px; align-items: center; }
.add-slot-btn { width: 100%; }
.hint { margin-left: 8px; font-size: 12px; color: #909399; }
.mono { font-family: monospace; font-size: 12px; }

/* 策略详情 */
.detail-wrap { max-height: 68vh; overflow-y: auto; padding-right: 4px; }
.detail-wrap :deep(.el-descriptions__content) { white-space: normal !important; word-break: break-all; overflow-wrap: anywhere; }
.plan-asset-preview { display: flex; align-items: center; justify-content: center; min-height: 320px; background: #0b1220; border-radius: 8px; overflow: hidden; }
.plan-asset-preview img { display: block; max-width: 100%; max-height: 48vh; object-fit: contain; background: #000; }
.slot-view { border: 1px solid #e4e7ed; border-radius: 8px; padding: 10px 12px; margin-bottom: 12px; background: #fafafa; }
.slot-view-head { display: flex; align-items: center; gap: 10px; margin-bottom: 8px; flex-wrap: wrap; }
.slot-meta { font-size: 12px; color: #606266; }
.dev-cache-box { border: 1px solid #e4e7ed; border-radius: 8px; padding: 10px 12px; margin-bottom: 12px; }
.dev-cache-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 8px; }
.dev-name { font-weight: 600; }
.dev-sn { color: #909399; }
.dev-progress-text { font-size: 12px; color: #606266; }
.dev-progress { width: 160px; }
.cache-items { margin-top: 4px; }
@media (max-width: 767px) {
  .dev-progress { width: 100%; }
}
</style>
