import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Option } from '../types'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { createLifeStateApi } from '../api/life-state-api'

export function useLifeStateScope(sdk: YuDreamPluginSdk) {
  const api = createLifeStateApi(sdk), route = useRoute()
  const connectionId = ref(''), channelId = ref('')
  const connections = ref<Option[]>([]), groups = ref<Option[]>([])
  const error = ref(''), catalogLoading = ref(false), groupsLoading = ref(false)
  const loading = computed(() => catalogLoading.value || groupsLoading.value)
  let catalogRequest = 0, groupRequest = 0, disposed = false
  const causeText = (cause: unknown) => cause instanceof Error ? cause.message : '读取机器人或群聊失败'
  const connectionOptions = computed(() => connections.value.map(row => ({ label: row.name, value: row.id })))
  const groupOptions = computed(() => groups.value.map(row => ({ label: `${row.name}（${row.id}）`, value: row.id })))
  const ready = computed(() => !!(connectionId.value && channelId.value))

  async function loadConnections() {
    const request = ++catalogRequest
    catalogLoading.value = true; error.value = ''
    try {
      const result = await api.connections()
      if (disposed || request !== catalogRequest) return
      connections.value = result
      const requested = typeof route.query.connectionId === 'string' ? route.query.connectionId : ''
      if (!connectionId.value && result.some(item => item.id === requested)) connectionId.value = requested
    }
    catch (cause) { if (!disposed && request === catalogRequest) error.value = causeText(cause) }
    finally { if (!disposed && request === catalogRequest) catalogLoading.value = false }
  }
  async function loadGroups() {
    const request = ++groupRequest, connection = connectionId.value
    channelId.value = ''; groups.value = []; error.value = ''
    groupsLoading.value = false
    if (!connection) return
    groupsLoading.value = true
    try {
      const result = await api.groups(connection)
      if (disposed || request !== groupRequest) return
      groups.value = result
      const requested = typeof route.query.channelId === 'string' && route.query.connectionId === connection ? route.query.channelId : ''
      if (result.some(item => item.id === requested)) channelId.value = requested
    }
    catch (cause) { if (!disposed && request === groupRequest) error.value = causeText(cause) }
    finally { if (!disposed && request === groupRequest) groupsLoading.value = false }
  }
  async function retry() {
    if (connectionId.value) await loadGroups()
    else await loadConnections()
  }
  watch(connectionId, loadGroups, { flush: 'sync' })
  onMounted(loadConnections)
  onUnmounted(() => { disposed = true; catalogRequest++; groupRequest++ })
  return { api, connectionId, channelId, connectionOptions, groupOptions, ready, error, loading, retry }
}
