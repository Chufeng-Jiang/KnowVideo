import { createRequestScope } from './requestScope.js'
import { computed, ref, watch } from 'vue'
import { apiRequest, captureAuthSession } from './api.js'

const PAGE_SIZE = 24

export function useMediaLibrary({
  currentUser,
  demo = false,
  showMsg = () => {},
  request = apiRequest,
  captureSession = captureAuthSession,
}) {
  const list = ref([])
  const listLoading = ref(false)
  const listError = ref('')
  const searchQuery = ref('')
  const hasMore = ref(false)
  const visibleList = computed(() => {
    const query = searchQuery.value.trim().toLocaleLowerCase()
    return query
      ? list.value.filter((item) => item.filename?.toLocaleLowerCase().includes(query))
      : list.value
  })
  const requests = createRequestScope()
  let searchTimer = null
  let resetting = false
  let disposed = false

  const invalidateList = () => {
    requests.cancel()
    listLoading.value = false
  }

  const fetchList = async ({ notify = false, more = false } = {}) => {
    if (disposed || demo) return list.value
    if (more && (listLoading.value || !hasMore.value)) return list.value
    clearTimeout(searchTimer)
    invalidateList()
    if (!currentUser.value) {
      list.value = []
      hasMore.value = false
      return list.value
    }
    const pending = requests.begin()
    const userId = currentUser.value.id
    const isCurrentSession = captureSession()
    const isCurrent = () =>
      !disposed && pending.isCurrent() && currentUser.value?.id === userId && isCurrentSession()
    listLoading.value = true
    listError.value = ''
    try {
      const params = new URLSearchParams({
        limit: String(PAGE_SIZE),
        query: searchQuery.value.trim(),
      })
      if (more && list.value.length) params.set('before', String(list.value.at(-1).id))
      const response = await request('/media/list?' + params + '&_t=' + Date.now(), {
        signal: pending.signal,
      })
      if (response.status === 401) return null
      if (!response.ok) throw new Error('Failed to load the video list')
      const media = await response.json()
      if (!isCurrent()) return null
      if (!Array.isArray(media)) throw new Error('Invalid video list response')
      hasMore.value = media.length === PAGE_SIZE
      if (more) {
        const ids = new Set(list.value.map((item) => String(item.id)))
        list.value = [
          ...list.value,
          ...media.filter((item) => {
            const id = String(item.id)
            if (ids.has(id)) return false
            ids.add(id)
            return true
          }),
        ]
      } else list.value = media
      return list.value
    } catch (error) {
      if (!isCurrent() || error?.name === 'AbortError') return null
      listError.value = 'Failed to load the video library. Please try again later'
      if (notify) showMsg('Failed to load the video library. Please refresh later', true)
      return null
    } finally {
      if (isCurrent()) {
        listLoading.value = false
        pending.finish()
      }
    }
  }

  const stopSearch = watch(
    searchQuery,
    () => {
      invalidateList()
      clearTimeout(searchTimer)
      hasMore.value = false
      if (!resetting && !disposed && !demo && currentUser.value) {
        searchTimer = setTimeout(() => {
          void fetchList()
        }, 250)
      }
    },
    { flush: 'sync' },
  )

  const resetLibrary = () => {
    invalidateList()
    clearTimeout(searchTimer)
    resetting = true
    searchQuery.value = ''
    resetting = false
    list.value = []
    listError.value = ''
    hasMore.value = false
  }

  const disposeLibrary = () => {
    disposed = true
    requests.dispose()
    stopSearch()
    clearTimeout(searchTimer)
    invalidateList()
  }

  return {
    list,
    listLoading,
    listError,
    searchQuery,
    visibleList,
    hasMore,
    fetchList,
    invalidateList,
    resetLibrary,
    disposeLibrary,
  }
}
