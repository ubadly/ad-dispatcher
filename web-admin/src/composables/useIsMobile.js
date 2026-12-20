import { ref, onMounted, onBeforeUnmount } from 'vue'

/**
 * 响应式移动端检测。
 * @returns {{ isMobile: import('vue').Ref<boolean> }}
 */
export function useIsMobile() {
  const isMobile = ref(false)
  const check = () => {
    isMobile.value = window.innerWidth < 768
  }
  onMounted(() => {
    check()
    window.addEventListener('resize', check)
  })
  onBeforeUnmount(() => {
    window.removeEventListener('resize', check)
  })
  return { isMobile }
}
