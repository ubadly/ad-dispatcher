// 素材切换过渡动画预设（与终端 Transition.java、后端 NormalizeTransition 保持一致）。
export const transitionOptions = [
  { value: 'none', label: '硬切（无动画）' },
  { value: 'fade', label: '淡化' },
  { value: 'slide_left', label: '左滑推入' },
  { value: 'slide_right', label: '右滑推入' },
  { value: 'slide_up', label: '上滑推入' },
  { value: 'slide_down', label: '下滑推入' },
  { value: 'zoom', label: '缩放渐显' }
]

const TRANSITION_MODES = transitionOptions.map((o) => o.value)

export const TRANSITION_MIN_DURATION = 150
export const TRANSITION_MAX_DURATION = 1000
export const TRANSITION_DEFAULT_DURATION = 350

export function transitionLabel(mode) {
  const hit = transitionOptions.find((o) => o.value === mode)
  return hit ? hit.label : '跟随上层'
}

/**
 * 规范化过渡动画配置：mode 非法回落 none；duration 钳制 [150,1000]。
 * raw 为空/无 mode 视为未配置，返回 null（表示跟随上层）。
 */
export function normalizeTransition(raw) {
  if (!raw || typeof raw !== 'object' || !TRANSITION_MODES.includes(raw.mode)) return null
  let duration = Number(raw.duration) || TRANSITION_DEFAULT_DURATION
  if (duration < TRANSITION_MIN_DURATION) duration = TRANSITION_MIN_DURATION
  if (duration > TRANSITION_MAX_DURATION) duration = TRANSITION_MAX_DURATION
  return { mode: raw.mode, duration }
}

/** 描述过渡动画（素材参数列显示用）；未配置返回空串。 */
export function describeTransition(raw) {
  if (!raw || !TRANSITION_MODES.includes(raw.mode)) return ''
  if (raw.mode === 'none') return '硬切'
  const label = transitionLabel(raw.mode)
  return raw.duration ? `${label} ${raw.duration}ms` : label
}
