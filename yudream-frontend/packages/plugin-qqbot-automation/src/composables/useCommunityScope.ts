import { computed, onMounted, onScopeDispose, ref, watch } from 'vue'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { createQqbotAutomationApi } from '../api/qqbot-automation-api'
import { formatGroupLabel, type Option } from '../types'

export function useCommunityScope(sdk: YuDreamPluginSdk) {
  const api = createQqbotAutomationApi(sdk)
  const connections = ref<Option[]>([])
  const groups = ref<Option[]>([])
  const connectionId = ref('')
  const channelId = ref('')
  const scopeError = ref('')
  let generation = 0
  let disposed = false
  onScopeDispose(() => { generation++; disposed = true })
  async function loadConnections() {
    scopeError.value = ''
    try {
      const items = await api.connections()
      if (disposed) return
      connections.value = items
      connectionId.value = connections.value[0]?.id ?? ''
    } catch (e) { if (!disposed) scopeError.value = e instanceof Error ? e.message : '消息连接加载失败' }
  }
  async function loadGroups(id: string) {
    const current = ++generation
    channelId.value = ''; groups.value = []; scopeError.value = ''
    if (!id) return
    try {
      const items = await api.groups(id)
      if (current !== generation) return
      groups.value = items; channelId.value = items[0]?.id ?? ''
    } catch (e) { if (current === generation) scopeError.value = e instanceof Error ? e.message : '群聊加载失败' }
  }
  onMounted(loadConnections)
  watch(connectionId, loadGroups)
  return {
    api, connectionId, channelId, scopeError,
    retryScope: () => connections.value.length ? loadGroups(connectionId.value) : loadConnections(),
    connectionOptions: computed(() => connections.value.map(c => ({ label: c.name, value: c.id }))),
    groupOptions: computed(() => groups.value.map(g => ({ label: formatGroupLabel(g), value: g.id }))),
  }
}
