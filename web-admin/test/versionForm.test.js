import { describe, expect, it } from 'vitest'
import { buildVersionFormData } from '../src/utils/versionForm'

describe('buildVersionFormData', () => {
  it('builds multipart fields and appends file', () => {
    const file = new File(['x'], 'a.apk')
    const fd = buildVersionFormData({ version_name: '1.1.1', version_code: 3, changelog: 'a\nb' }, file)
    expect(fd.get('version_name')).toBe('1.1.1')
    expect(fd.get('version_code')).toBe('3')
    expect(fd.get('changelog')).toBe('a\nb')
    expect(fd.get('file')).toBe(file)
  })
})
