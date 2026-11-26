<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import StudioPage from './StudioPage.vue'

defineProps<{ sdk: YuDreamPluginSdk }>()
</script>

<template>
  <StudioPage :sdk="sdk"/>
</template>
