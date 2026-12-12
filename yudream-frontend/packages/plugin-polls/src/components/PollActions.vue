<script setup lang="ts">
import { YdButton } from '@yudream/components'
import type { PollSummary } from '../types'

defineProps<{ poll: PollSummary }>()
const emit = defineEmits<{ edit: [PollSummary], close: [PollSummary], reopen: [PollSummary], remove: [PollSummary] }>()
</script>

<template>
  <div class="flex flex-wrap gap-1">
    <YdButton size="sm" variant="ghost" @click="emit('edit', poll)">编辑</YdButton>
    <YdButton v-if="poll.status !== 'closed'" size="sm" variant="ghost" @click="emit('close', poll)">结束</YdButton>
    <YdButton v-else size="sm" variant="ghost" @click="emit('reopen', poll)">重开</YdButton>
    <YdButton size="sm" variant="ghost" @click="emit('remove', poll)">删除</YdButton>
  </div>
</template>
