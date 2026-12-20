import { describe, expect, it } from 'vitest'
import { normalizeScaleConfig, describeScaleConfig } from '../src/utils/scaleConfig'

describe('scaleConfig', () => {
  it('normalizes preset ratio and drops conflicting fields', () => {
    expect(normalizeScaleConfig({ mode: 'ratio', preset: '16:9', ratio_width: 4, ratio_height: 3 }))
      .toEqual({ mode: 'ratio', preset: '16:9', ratio_width: 16, ratio_height: 9 })
  })

  it('normalizes custom ratio and pixel', () => {
    expect(normalizeScaleConfig({ mode: 'ratio', preset: 'custom', ratio_width: 3, ratio_height: 4 }))
      .toEqual({ mode: 'ratio', preset: 'custom', ratio_width: 3, ratio_height: 4 })
    expect(normalizeScaleConfig({ mode: 'pixel', width_px: 1920, height_px: 1080 }))
      .toEqual({ mode: 'pixel', width_px: 1920, height_px: 1080 })
  })

  it('describes configs', () => {
    expect(describeScaleConfig({ mode: 'fill' })).toBe('全屏铺满')
    expect(describeScaleConfig({ mode: 'ratio', preset: '16:9' })).toBe('固定比例 16:9')
    expect(describeScaleConfig({ mode: 'pixel', width_px: 1920, height_px: 1080 })).toBe('像素 1920×1080')
  })
})
