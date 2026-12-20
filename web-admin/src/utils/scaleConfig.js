export const scaleOptions = [
  { value: 'fill', label: '全屏铺满' },
  { value: 'fit', label: '等比例缩放' },
  { value: 'ratio', label: '固定比例' },
  { value: 'pixel', label: '自定义像素' }
]

export const ratioPresets = ['16:9', '4:3', '1:1', 'custom']

function ratioOf(preset) {
  if (preset === '16:9') return [16, 9]
  if (preset === '4:3') return [4, 3]
  if (preset === '1:1') return [1, 1]
  return [0, 0]
}

export function normalizeScaleConfig(raw) {
  const cfg = raw && typeof raw === 'object' ? { ...raw } : {}
  const mode = cfg.mode || 'fill'
  if (mode === 'fill' || mode === 'fit') return { mode }
  if (mode === 'ratio') {
    const preset = cfg.preset || '16:9'
    if (preset !== 'custom') {
      const [w, h] = ratioOf(preset)
      return { mode, preset, ratio_width: w, ratio_height: h }
    }
    return {
      mode,
      preset: 'custom',
      ratio_width: Number(cfg.ratio_width) || 0,
      ratio_height: Number(cfg.ratio_height) || 0
    }
  }
  if (mode === 'pixel') {
    return {
      mode,
      width_px: Number(cfg.width_px) || 0,
      height_px: Number(cfg.height_px) || 0
    }
  }
  return { mode: 'fill' }
}

export function describeScaleConfig(cfg) {
  if (!cfg) return '默认'
  if (cfg.mode === 'fit') return '等比例缩放'
  if (cfg.mode === 'ratio') return `固定比例 ${cfg.preset === 'custom' ? `${cfg.ratio_width}:${cfg.ratio_height}` : cfg.preset}`
  if (cfg.mode === 'pixel') return `像素 ${cfg.width_px}×${cfg.height_px}`
  return '全屏铺满'
}
