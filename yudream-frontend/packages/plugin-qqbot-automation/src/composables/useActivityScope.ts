import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { createActivityApi } from '../api/activity-api'
import { activityError } from '../activity-types'
import { formatGroupLabel, type Option } from '../types'

const DEFAULT_SCOPE = '__connection_default__'

/** 下拉候选均来自当前连接；切换期间立即清空旧群，迟到响应不得污染新范围。 */
export function useActivityScope(sdk: YuDreamPluginSdk, allowDefault = false) {
  const api = createActivityApi(sdk)
  const connections = ref<Option[]>([])
  const groups = ref<Option[]>([])
  const connectionId = ref('')
  const selection = ref(allowDefault ? DEFAULT_SCOPE : '')
  const channelId = computed(() => selection.value === DEFAULT_SCOPE ? '' : selection.value)
  const loadingConnections = ref(false)
  const loadingGroups = ref(false)
  const loadingScope = computed(() => loadingConnections.value || loadingGroups.value)
  const scopeError = ref('')
  let generation = 0
  let connectionGeneration = 0
  let disposed = false

  const isOfficial = computed(() => connections.value.find(item => item.id === connectionId.value)?.protocol === 'official')
  const officialNotice = computed(() => isOfficial.value ? '官方 QQ 仅统计机器人实际收到的群消息，不代表成员真实未发言；成员列表需开放平台权限。群列表未出现时，请先在目标群触发机器人消息。定时播报还需允许主动推送。' : '')
  const connectionOptions = computed(() => connections.value.map(item => ({ value: item.id, label: `${item.name}（${item.protocol === 'official' ? '官方 QQ' : 'Milky'}）` })))
  const groupOptions = computed(() => [
    ...(allowDefault ? [{ value: DEFAULT_SCOPE, label: '连接默认（所有群）' }] : []),
    ...groups.value.map(item => ({ value: item.id, label: formatGroupLabel(item) })),
  ])
  const ready = computed(() => Boolean(connectionId.value && !loadingScope.value && !scopeError.value && (allowDefault || channelId.value)))

  async function initialize() {
    const current = ++connectionGeneration
    loadingConnections.value = true
    scopeError.value = ''
    try {
      const result = await api.connections()
      if (disposed || current !== connectionGeneration) return
      connections.value = result
      const selected = result.some(item => item.id === connectionId.value) ? connectionId.value : result[0]?.id || ''
      if (selected === connectionId.value && selected) await loadGroups(selected)
      else connectionId.value = selected
      if (!selected) scopeError.value = '暂无可用的 QQ 连接，请先在平台消息连接中配置 Milky 或官方 QQ。'
    }
    catch (cause) { if (!disposed && current === connectionGeneration) scopeError.value = activityError(cause, '加载 QQ 连接失败') }
    finally { if (!disposed && current === connectionGeneration) loadingConnections.value = false }
  }

  async function loadGroups(connection: string) {
    const current = ++generation
    groups.value = []
    selection.value = allowDefault ? DEFAULT_SCOPE : ''
    loadingGroups.value = false
    if (!connection) return
    loadingGroups.value = true
    scopeError.value = ''
    try {
      const result = await api.groups(connection)
      if (disposed || current !== generation) return
      groups.value = result
      if (!allowDefault) selection.value = result[0]?.id || ''
    }
    catch (cause) { if (!disposed && current === generation) scopeError.value = activityError(cause, '加载群聊列表失败') }
    finally { if (!disposed && current === generation) loadingGroups.value = false }
  }
  watch(connectionId, connection => { void loadGroups(connection) }, { flush: 'sync' })
  onMounted(initialize)
  onBeforeUnmount(() => { disposed = true; generation++; connectionGeneration++ })

  return { api, connectionId, channelId, selection, isOfficial, officialNotice, connectionOptions, groupOptions, ready, loadingScope, scopeError, initialize }
}
