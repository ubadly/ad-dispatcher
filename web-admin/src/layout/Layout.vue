<template>
  <el-container class="layout">
    <!-- PC 端侧边栏（>768px 显示） -->
    <el-aside v-if="!isMobile" :width="collapsed ? '64px' : '220px'" class="aside" :class="{ 'is-collapsed': collapsed }">
      <div class="logo">
        <img class="logo-img" src="/logo.png" alt="广告播控平台" />
        <span v-if="!collapsed" class="logo-text">广告播控平台</span>
      </div>
      <div ref="menuRef" class="menu-wrap">
        <!-- 滑动高亮：跟着选中项「流」过去，而不是瞬移（Element 自带的 is-active 只换底色） -->
        <div class="menu-indicator" :style="indicatorStyle" aria-hidden="true"></div>
        <el-menu
          class="side-menu"
          :default-active="activeMenu"
          :collapse="collapsed"
          router
          background-color="#1f2a3d"
          text-color="#a3b1c6"
          active-text-color="#ffffff"
        >
          <el-menu-item index="/devices"><el-icon><Monitor /></el-icon><span>设备管理</span></el-menu-item>
          <el-menu-item index="/groups"><el-icon><Collection /></el-icon><span>分组管理</span></el-menu-item>
          <el-menu-item index="/assets"><el-icon><Picture /></el-icon><span>素材管理</span></el-menu-item>
          <el-menu-item index="/plans"><el-icon><Film /></el-icon><span>播放策略</span></el-menu-item>
          <el-menu-item index="/config"><el-icon><Setting /></el-icon><span>系统配置</span></el-menu-item>
          <el-menu-item index="/versions"><el-icon><UploadFilled /></el-icon><span>版本管理</span></el-menu-item>
          <el-menu-item index="/logs"><el-icon><Document /></el-icon><span>业务日志</span></el-menu-item>
          <el-menu-item index="/device-logs"><el-icon><Document /></el-icon><span>设备日志</span></el-menu-item>
        </el-menu>
      </div>
    </el-aside>

    <!-- 移动端抽屉导航 -->
    <el-drawer
      v-if="isMobile"
      v-model="drawerVisible"
      direction="ltr"
      size="220px"
      :with-header="false"
      append-to-body
      class="mobile-drawer"
    >
      <div class="logo">
        <img class="logo-img" src="/logo.png" alt="广告播控平台" />
        <span class="logo-text">广告播控平台</span>
      </div>
      <el-menu
        :default-active="activeMenu"
        router
        background-color="#1f2a3d"
        text-color="#a3b1c6"
        active-text-color="#ffffff"
        @select="drawerVisible = false"
      >
        <el-menu-item index="/devices"><el-icon><Monitor /></el-icon><span>设备管理</span></el-menu-item>
        <el-menu-item index="/groups"><el-icon><Collection /></el-icon><span>分组管理</span></el-menu-item>
        <el-menu-item index="/assets"><el-icon><Picture /></el-icon><span>素材管理</span></el-menu-item>
        <el-menu-item index="/plans"><el-icon><Film /></el-icon><span>播放策略</span></el-menu-item>
        <el-menu-item index="/config"><el-icon><Setting /></el-icon><span>系统配置</span></el-menu-item>
        <el-menu-item index="/versions"><el-icon><UploadFilled /></el-icon><span>版本管理</span></el-menu-item>
        <el-menu-item index="/logs"><el-icon><Document /></el-icon><span>业务日志</span></el-menu-item>
        <el-menu-item index="/device-logs"><el-icon><Document /></el-icon><span>设备日志</span></el-menu-item>
      </el-menu>
    </el-drawer>

    <el-container class="right-container">
      <el-header class="header">
        <div class="header-left">
          <el-icon v-if="isMobile" class="collapse-btn" @click="drawerVisible = true"><Menu /></el-icon>
          <el-icon v-else class="collapse-btn" @click="collapsed = !collapsed"><Fold v-if="!collapsed" /><Expand v-else /></el-icon>
          <span class="page-title">{{ route.meta.title || '' }}</span>
        </div>
        <div class="header-right">
          <a class="github-link" href="https://github.com/ubadly/ad-dispatcher" target="_blank" rel="noopener noreferrer" title="GitHub 项目地址" aria-label="GitHub 项目地址">
            <svg viewBox="0 0 16 16" width="18" height="18" fill="currentColor" aria-hidden="true"><path d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38 0-.19-.01-.82-.01-1.49-2.01.37-2.53-.49-2.69-.94-.09-.23-.48-.94-.82-1.13-.28-.15-.68-.52-.01-.53.63-.01 1.08.58 1.23.82.72 1.21 1.87.87 2.33.66.07-.52.28-.87.51-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82.64-.18 1.32-.27 2-.27.68 0 1.36.09 2 .27 1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48 0 1.07-.01 1.93-.01 2.2 0 .21.15.46.55.38A8.01 8.01 0 0 0 16 8c0-4.42-3.58-8-8-8z"/></svg>
          </a>
          <el-button link @click="toggleGuide">{{ guideDisabled ? '开启教程' : '关闭教程' }}</el-button>
          <span class="username">{{ auth.username }}</span>
          <el-button link @click="onLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main class="main">
        <!-- 页面切换：新内容从右侧淡入上浮，旧内容向左轻退，方向与菜单顺序一致 -->
        <router-view v-slot="{ Component }">
          <transition name="page" mode="out-in">
            <component :is="Component" :key="route.path" />
          </transition>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { ref, computed, watch, nextTick, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Monitor, Collection, Picture, Film, Setting, UploadFilled, Document, Fold, Expand, Menu } from '@element-plus/icons-vue'
import { useAuthStore } from '../stores/auth'
import { startGuide, isGuideSeen, isGuideDisabled, disableAllGuides, enableAllGuides } from '../utils/guide'
import { guideConfigs } from '../utils/guide-configs'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const collapsed = ref(false)
const isMobile = ref(false)
const drawerVisible = ref(false)
const guideDisabled = ref(isGuideDisabled())

const activeMenu = computed(() => route.path)

// ---- 侧边栏滑动高亮 ----
// Element 的 is-active 是直接换底色；这里用一个绝对定位的胶囊跟着选中项平移，
// 折叠/展开、窗口尺寸变化、切换菜单都会重新测量位置。
const menuRef = ref(null)
const indicatorStyle = ref({ opacity: 0 })
let indicatorFrame = 0

function syncIndicator() {
  const wrapEl = menuRef.value
  if (!wrapEl) return
  const active = wrapEl.querySelector('.el-menu-item.is-active')
  if (!active) {
    indicatorStyle.value = { opacity: 0 }
    return
  }
  // 用相对包裹容器的差值，折叠/滚动时都不会错位。
  const top = active.offsetTop
  const height = active.offsetHeight
  indicatorStyle.value = {
    transform: `translate3d(0, ${top}px, 0)`,
    height: `${height}px`,
    opacity: 1
  }
}

// 合并同一帧内的多次测量请求，避免折叠动画期间反复布局。
function scheduleSync() {
  if (indicatorFrame) return
  indicatorFrame = requestAnimationFrame(() => {
    indicatorFrame = 0
    syncIndicator()
  })
}

// 检测移动端（屏幕宽度 < 768px）。
function checkMobile() {
  isMobile.value = window.innerWidth < 768
  if (!isMobile.value) drawerVisible.value = false
  // 宽度变化会改变侧边栏宽度与菜单项高度，同步一次高亮位置。
  scheduleSync()
}
// 折叠切换有 200ms 宽度过渡，过渡期间菜单项宽度在变，结束后再校准一次。
watch(collapsed, () => {
  scheduleSync()
  setTimeout(scheduleSync, 240)
})

let menuObserver = null
onMounted(() => {
  checkMobile()
  window.addEventListener('resize', checkMobile)
  // 字体加载、菜单项增删都会改变位置，交给 ResizeObserver 兜底。
  nextTick(() => {
    const wrapEl = menuRef.value
    if (wrapEl && typeof ResizeObserver !== 'undefined') {
      menuObserver = new ResizeObserver(() => scheduleSync())
      menuObserver.observe(wrapEl)
    }
    syncIndicator()
  })
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', checkMobile)
  if (menuObserver) menuObserver.disconnect()
  if (indicatorFrame) cancelAnimationFrame(indicatorFrame)
})

// 路由变化时触发对应页面引导（首次访问自动弹出，跳过/完成后记录 localStorage）。
function triggerGuide(path) {
  if (guideDisabled.value) return
  const key = path.replace(/^\//, '').split('/')[0]
  const config = guideConfigs[key]
  if (!config) return
  if (isGuideSeen(key)) return
  // 等页面元素渲染完成再启动引导；移动端延迟稍长。
  setTimeout(() => {
    startGuide(key, config)
  }, isMobile.value ? 800 : 500)
}

// 顶栏「关闭教程 / 开启教程」：全部关闭后所有页面不再自动弹出。
function toggleGuide() {
  if (guideDisabled.value) {
    enableAllGuides()
    guideDisabled.value = false
    ElMessage.success('已开启引导教程')
    triggerGuide(route.path)
  } else {
    disableAllGuides()
    guideDisabled.value = true
    ElMessage.success('已关闭全部引导教程，可在顶栏重新开启')
  }
}

watch(() => route.path, (p) => {
  triggerGuide(p)
  // 切换菜单后高亮胶囊滑到新位置（等 DOM 的 is-active 更新完再测）。
  nextTick(scheduleSync)
}, { immediate: true })

function onLogout() {
  auth.logout()
  router.push('/login')
}
</script>

<style scoped>
.layout { height: 100%; }
.aside { background-color: #1f2a3d !important; transition: width .2s; overflow: hidden; }
/* 侧边栏顶部品牌区：图标 + 文字；折叠态只留图标 */
.logo {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 0 10px;
  color: #fff;
  font-weight: 600;
  font-size: 16px;
  background-color: #182234;
  overflow: hidden;
  white-space: nowrap;
  user-select: none;
}
.logo-img { width: 26px; height: 26px; flex: 0 0 auto; display: block; }
.logo-text { flex: 0 0 auto; letter-spacing: .5px; }
/* 强制侧边栏菜单深色背景，覆盖 el-menu 默认白底 */
/* 背景下沉到 .menu-wrap：el-menu 本身必须透明，否则会盖住下面的高亮胶囊 */
.menu-wrap { position: relative; background-color: #1f2a3d; }
.aside :deep(.el-menu) { border-right: none; background-color: transparent !important; }
.aside :deep(.el-menu-item) {
  position: relative;
  z-index: 1;
  background-color: transparent !important;
  /* 按下态：整行轻微缩进，给出「按到了」的物理反馈 */
  transition: background-color .18s ease-out, transform .12s ease-out;
}
.aside :deep(.el-menu-item:hover) { background-color: #2a3648 !important; }
.aside :deep(.el-menu-item:active) { transform: scale(.985); }

/* 滑动高亮胶囊：选中项不再换底色，而是由这条色块流过去（只动 transform，不触发重排） */
.aside :deep(.el-menu-item.is-active) { background-color: transparent !important; }
.menu-indicator {
  position: absolute;
  left: 0;
  top: 0;
  width: 100%;
  border-radius: 0 8px 8px 0;
  background: linear-gradient(90deg, #3b82f6, #2f6fe0);
  box-shadow: 0 2px 10px rgba(59, 130, 246, .35);
  transition: transform .28s cubic-bezier(.34, 1.2, .64, 1), height .2s ease-out, opacity .2s ease-out;
  pointer-events: none;
  will-change: transform;
}
/* 折叠态下胶囊贴着 64px 宽度，去掉右圆角更贴合 */
.aside.is-collapsed .menu-indicator { border-radius: 0; }

.right-container { min-width: 0; }
.header { background: #fff; border-bottom: 1px solid #e4e7ed; display: flex; align-items: center; justify-content: space-between; }
.header-left { display: flex; align-items: center; gap: 12px; }
.collapse-btn { font-size: 20px; cursor: pointer; }
.page-title { font-size: 16px; font-weight: 600; }
.header-right { display: flex; align-items: center; gap: 12px; }
.github-link { display: inline-flex; color: #606266; }
.github-link:hover { color: #409eff; }
.username { color: #606266; }
.main { background: #f5f7fa; }

/* ---- 页面切换过渡 ----
   新页面从右侧淡入并上浮，旧页面向左轻退；两层交叉不在中途留下空白窗口。
   只动 transform / opacity，避免布局重排。 */
.page-enter-active { transition: opacity .26s ease-out, transform .3s cubic-bezier(.22, .8, .28, 1); }
.page-leave-active { transition: opacity .16s ease-in, transform .18s ease-in; }
.page-enter-from { opacity: 0; transform: translate3d(14px, 6px, 0); }
.page-leave-to { opacity: 0; transform: translate3d(-10px, 0, 0); }

/* 尊重系统「减少动效」设置：只保留极短的淡入淡出 */
@media (prefers-reduced-motion: reduce) {
  .page-enter-active, .page-leave-active { transition: opacity .12s linear; }
  .page-enter-from, .page-leave-to { transform: none; }
  .menu-indicator { transition: none; }
  .aside { transition: none; }
  .aside :deep(.el-menu-item) { transition: none; }
}

/* 移动端抽屉 */
.mobile-drawer :deep(.el-drawer) { background-color: #1f2a3d !important; }
.mobile-drawer :deep(.el-drawer__body) { padding: 0; background-color: #1f2a3d !important; display: flex; flex-direction: column; }
.mobile-drawer .logo { flex-shrink: 0; }
.mobile-drawer :deep(.el-menu) { border-right: none; flex: 1; background-color: #1f2a3d !important; }
.mobile-drawer :deep(.el-menu-item) { background-color: transparent !important; }
.mobile-drawer :deep(.el-menu-item:hover) { background-color: #2a3648 !important; }
.mobile-drawer :deep(.el-menu-item.is-active) { background-color: #3b82f6 !important; }

@media (max-width: 767px) {
  .page-title { font-size: 14px; }
  .username { display: none; }
  .header { padding: 0 8px; height: 48px; }
  .main { padding: 8px; }
}
</style>
