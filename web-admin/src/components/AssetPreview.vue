<template>
  <el-dialog
    :model-value="modelValue"
    :title="titleText"
    :width="dialogWidth"
    top="5vh"
    destroy-on-close
    @update:model-value="$emit('update:modelValue', $event)"
    @closed="onClosed"
  >
    <div class="asset-preview" :class="`asset-preview-${assetType}`">
      <img
        v-if="assetType === 1"
        :src="assetUrl"
        :alt="assetName || '素材预览'"
        @error="imageError = true"
      >
      <video
        v-else-if="assetType === 2"
        ref="videoEl"
        :src="assetUrl"
        controls
        playsinline
        preload="metadata"
        @error="onVideoError"
      >
        当前浏览器不支持该视频格式，请下载原始素材查看。
      </video>
      <iframe
        v-else-if="assetType === 3 && assetUrl"
        :src="assetUrl"
        :title="assetName || '网页素材预览'"
        sandbox="allow-scripts allow-forms allow-popups"
        referrerpolicy="no-referrer"
      />
      <div v-else class="asset-preview-empty">暂无可预览内容</div>
    </div>

    <el-alert v-if="imageError" type="error" :closable="false" show-icon>
      图片真实文件加载失败，请检查素材文件是否存在。
    </el-alert>
    <el-alert v-if="videoError" type="warning" :closable="false" show-icon>
      原始视频无法直接解码，已尝试兼容转码预览；如仍失败，请下载原始素材或重新上传 H.264/AAC 格式。
    </el-alert>
    <div v-if="assetType === 3" class="asset-preview-link">
      <span>{{ assetUrl }}</span>
      <el-button link type="primary" @click="openExternal">新窗口打开</el-button>
    </div>
  </el-dialog>
</template>

<script setup>
import { computed, nextTick, ref, watch } from 'vue'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  asset: { type: Object, default: null },
  title: { type: String, default: '' },
  mobile: { type: Boolean, default: false }
})
const emit = defineEmits(['update:modelValue'])

const videoEl = ref(null)
const imageError = ref(false)
const videoError = ref(false)
const videoFallback = ref(false)

const assetType = computed(() => Number(props.asset?.type) || 0)
const assetName = computed(() => props.asset?.name || '')
const assetUrl = computed(() => {
  const asset = props.asset || {}
  if (asset.type === 3) return asset.url || ''
  if (!asset.asset_hash) return ''
  // 图片和视频默认读取真实 hash 文件；浏览器无法解码时再回退到后端兼容转码。
  if (asset.type === 2 && videoFallback.value) {
    const token = encodeURIComponent(localStorage.getItem('token') || '')
    return `/api/admin/assets/${encodeURIComponent(asset.asset_hash)}/preview.mp4?token=${token}`
  }
  return `/api/asset/${encodeURIComponent(asset.asset_hash)}`
})
const titleText = computed(() => props.title || `${assetType.value === 1 ? '图片' : assetType.value === 2 ? '视频' : '网页'}素材预览${assetName.value ? ` - ${assetName.value}` : ''}`)
const dialogWidth = computed(() => assetType.value === 2 ? '720px' : (props.mobile ? '92%' : '640px'))

watch(() => props.modelValue, (visible) => {
  if (visible) {
    imageError.value = false
    videoError.value = false
    videoFallback.value = false
    nextTick(() => {
      const el = videoEl.value
      if (!el) return
      el.load()
      const p = el.play()
      if (p && typeof p.catch === 'function') p.catch(() => {})
    })
  }
})

function onVideoError() {
  if (!videoFallback.value && assetType.value === 2) {
    videoFallback.value = true
    videoError.value = false
    nextTick(() => videoEl.value?.load())
    return
  }
  videoError.value = true
}

function onClosed() {
  const el = videoEl.value
  if (el) {
    try { el.pause() } catch (e) { /* ignore */ }
    try { el.removeAttribute('src'); el.load() } catch (e) { /* ignore */ }
  }
  emit('update:modelValue', false)
}

function openExternal() {
  if (assetUrl.value) window.open(assetUrl.value, '_blank', 'noopener,noreferrer')
}
</script>

<style scoped>
.asset-preview {
  min-height: 320px;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  border-radius: 8px;
  background: #0b1220;
}
.asset-preview img,
.asset-preview video {
  display: block;
  max-width: 100%;
  max-height: 68vh;
  object-fit: contain;
  background: #000;
}
.asset-preview video { width: 100%; min-height: 320px; }
.asset-preview iframe { width: 100%; height: 68vh; min-height: 420px; border: 0; background: #fff; }
.asset-preview-empty { color: #909399; padding: 48px 16px; }
.asset-preview-link { display: flex; align-items: center; gap: 8px; margin-top: 12px; color: #606266; font-size: 12px; word-break: break-all; }
.asset-preview-link span { flex: 1; }
</style>
