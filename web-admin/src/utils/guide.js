import { driver } from 'driver.js'
import 'driver.js/dist/driver.css'

const STORAGE_KEY = 'ad_guide_seen'
// 全局关闭标记：用户选择「全部关闭」后，所有页面教程都不再显示。
const DISABLE_KEY = 'ad_guide_disabled'

/**
 * 引导教程工具：每页独立引导，看过一次记录到 localStorage 不再自动弹出。
 * 支持一键关闭全部教程（关闭后需手动重新开启）。
 */

// 检查某页面引导是否已看过。
export function isGuideSeen(pageKey) {
  try {
    const seen = JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}')
    return !!seen[pageKey]
  } catch {
    return false
  }
}

// 标记某页面引导已看过。
export function markGuideSeen(pageKey) {
  try {
    const seen = JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}')
    seen[pageKey] = true
    localStorage.setItem(STORAGE_KEY, JSON.stringify(seen))
  } catch {
    /* ignore */
  }
}

// 是否已全局关闭全部引导。
export function isGuideDisabled() {
  try {
    return localStorage.getItem(DISABLE_KEY) === '1'
  } catch {
    return false
  }
}

// 关闭全部引导（之后所有页面不再自动弹出教程）。
export function disableAllGuides() {
  try {
    localStorage.setItem(DISABLE_KEY, '1')
  } catch {
    /* ignore */
  }
}

// 重新开启引导（清除全局关闭标记 + 全部已读记录，下次进入页面重新展示）。
export function enableAllGuides() {
  try {
    localStorage.removeItem(DISABLE_KEY)
    localStorage.removeItem(STORAGE_KEY)
  } catch {
    /* ignore */
  }
}

// 重置全部引导记录（用于「重新查看引导」按钮）。
export function resetAllGuides() {
  try {
    localStorage.removeItem(STORAGE_KEY)
  } catch {
    /* ignore */
  }
}

/**
 * 启动引导。
 * @param {string} pageKey 页面唯一标识（用于记录已看过）
 * @param {Array} steps driver.js 步骤配置
 * @param {object} options 额外 driver 配置
 */
export function startGuide(pageKey, steps, options = {}) {
  if (!steps || steps.length === 0) return
  if (isGuideDisabled()) return
  const isMobile = window.innerWidth < 768
  const d = driver({
    showProgress: true,
    allowClose: true,
    overlayClickNext: false,
    doneBtnText: '完成',
    closeBtnText: '跳过',
    nextBtnText: '下一步',
    prevBtnText: '上一步',
    progressText: '{{current}} / {{total}}',
    // 移动端适配：弹窗间距缩小、圆角、字号；PC 用默认。
    ...(isMobile
      ? {
          stagePadding: 8,
          popoverClass: 'guide-popover-mobile',
          showButtons: ['next', 'previous', 'close'],
          showProgress: false
        }
      : {}),
    ...options,
    steps,
    onPopoverRender: (popover, opts) => {
      // 注入「全部关闭」按钮：点击后所有页面教程不再显示（可在顶栏重新开启）。
      if (!popover.footerButtons || popover.footerButtons.querySelector('.guide-disable-all')) {
        if (options.onPopoverRender) options.onPopoverRender(popover, opts)
        return
      }
      const btn = document.createElement('button')
      btn.type = 'button'
      btn.className = 'guide-disable-all'
      btn.textContent = '全部关闭'
      btn.style.cssText = 'background:none;border:none;padding:0;margin-right:auto;color:#909399;cursor:pointer;font-size:12px;'
      btn.addEventListener('click', () => {
        disableAllGuides()
        d.destroy()
      })
      popover.footerButtons.prepend(btn)
      if (options.onPopoverRender) options.onPopoverRender(popover, opts)
    },
    onDestroyed: () => {
      // 无论完成还是跳过，都标记为已看过（下次不再自动弹）。
      markGuideSeen(pageKey)
      if (options.onDestroyed) options.onDestroyed()
    }
  })
  d.drive()
  return d
}
