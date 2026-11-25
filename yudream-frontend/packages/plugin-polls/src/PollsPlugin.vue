<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { computed, reactive } from 'vue'
import { createPollsApi } from './api/polls-api'
import AdminPage from './pages/AdminPage.vue'
import AdminProposalsPage from './pages/AdminProposalsPage.vue'
import AdminSettingsPage from './pages/AdminSettingsPage.vue'
import ListPage from './pages/ListPage.vue'
import ProposePage from './pages/ProposePage.vue'

const props = defineProps<{ sdk: YuDreamPluginSdk, route?: { meta?: { plugin?: { component?: string } } } }>()

const model = reactive({ sdk: props.sdk, api: createPollsApi(props.sdk) })

const page = computed(() => {
  switch (props.route?.meta?.plugin?.component?.split('/').pop()) {
    case 'Propose':
      return ProposePage
    case 'Admin':
      return AdminPage
    case 'AdminProposals':
      return AdminProposalsPage
    case 'AdminSettings':
      return AdminSettingsPage
    default:
      return ListPage
  }
})
</script>

<template>
  <div class="polls-plugin">
    <component :is="page" :model="model" :route="route" />
  </div>
</template>
