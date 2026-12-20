export function buildVersionFormData(form, file) {
  const fd = new FormData()
  fd.append('file', file)
  fd.append('version_name', form.version_name || '')
  fd.append('version_code', String(form.version_code ?? 1))
  fd.append('changelog', form.changelog || '')
  return fd
}
