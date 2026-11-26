<script setup lang="ts">
import { YdAlert, YdButton, YdInput, YdLoadingOverlay, YdPageHeader, YdPageMain, YdTag } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { MyProfile } from '../types'
import { computed, onMounted, ref } from 'vue'
import { createMcGuildApi, formatNumber, formatTime, logoAssetUrl } from '../api/mc-guild-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createMcGuildApi(props.sdk)
const loading = ref(false)
const submitting = ref(false)
const uploading = ref(false)
const error = ref('')
const message = ref('')
const profile = ref<MyProfile | null>(null)

const uuid = ref('')
const playerName = ref('')
const selectedGuildId = ref('')

const binding = computed(() => profile.value?.binding ?? null)
const bound = computed(() => binding.value?.status === 'APPROVED')
const myGuilds = computed(() => profile.value?.guilds ?? [])
const activeGuild = computed(() => myGuilds.value.find(item => item.id === selectedGuildId.value) ?? myGuilds.value[0] ?? null)

async function load() {
  loading.value = true
  error.value = ''
  try {
    profile.value = await api.me.profile()
    if (!selectedGuildId.value && profile.value.guilds.length) {
      selectedGuildId.value = profile.value.guilds[0].id
    }
    if (profile.value.binding) {
      uuid.value = profile.value.binding.playerUuid
      playerName.value = profile.value.binding.playerName
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}

async function submitBinding() {
  submitting.value = true
  error.value = ''
  message.value = ''
  try {
    await api.me.submitBinding({ playerUuid: uuid.value.trim(), playerName: playerName.value.trim() })
    message.value = '已提交绑定，管理员审核通过后即可上传公会 LOGO。'
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '提交失败'
  } finally {
    submitting.value = false
  }
}

async function onPickLogo(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) {
    return
  }
  uploading.value = true
  error.value = ''
  message.value = ''
  try {
    await api.me.uploadLogo(file, activeGuild.value?.id)
    message.value = '公会 LOGO 已更新。'
    await load()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '上传失败'
  } finally {
    uploading.value = false
    input.value = ''
  }
}

onMounted(load)
</script>

<template>
  <YdPageHeader
    title="我的公会"
    description="用 Minecraft UUID 绑定站点账号后，可以上传所属公会的 LOGO。绑定以 UUID 为锚，改名不影响归属；只允许本公会成员修改本公会 LOGO。"
  />

  <YdPageMain>
    <YdLoadingOverlay :loading="loading">
      <div class="mcg-page">
        <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
        <YdAlert v-if="message" type="success">{{ message }}</YdAlert>

        <section class="mcg-section">
          <h3 class="mcg-section-title">UUID 绑定</h3>
          <p class="mcg-hint">
            在游戏里用 <code>/whoami</code> 或服务器面板查看自己的 UUID，连同游戏内名字一起提交。
            管理员审核通过前不会生效；改过名的话请等公会数据同步后再提交。
          </p>
          <div class="mcg-toolbar">
            <YdInput v-model="uuid" allow-clear placeholder="玩家 UUID（可带横线）" />
            <YdInput v-model="playerName" allow-clear placeholder="游戏内玩家名" />
            <div class="mcg-toolbar__actions">
              <YdButton type="primary" :loading="submitting" @click="submitBinding">提交绑定</YdButton>
              <YdButton :loading="loading" @click="load">刷新</YdButton>
            </div>
          </div>
          <p v-if="binding" class="mcg-hint">
            当前状态：<YdTag :color="binding.status === 'APPROVED' ? 'green' : binding.status === 'REJECTED' ? 'red' : 'orange'">
              {{ binding.statusLabel }}
            </YdTag>
            <template v-if="binding.playerName"> · {{ binding.playerName }}</template>
            <template v-if="binding.guildId"> · 归属公会 {{ binding.guildId }}</template>
          </p>
        </section>

        <section class="mcg-section">
          <h3 class="mcg-section-title">我的公会</h3>
          <p v-if="!myGuilds.length" class="mcg-hint">
            还没有匹配的公会：确认 UUID 已绑定并通过审核，且该角色确实在某个公会的成员名单里。
          </p>
          <div v-else class="mcg-grid">
            <article v-for="guild in myGuilds" :key="guild.id" class="mcg-guild-card">
              <div class="mcg-avatar">
                <img v-if="guild.hasLogo" :src="logoAssetUrl(props.sdk, guild.logoUrl)" :alt="`${guild.name} LOGO`">
                <span v-else>{{ guild.name.slice(0, 1) }}</span>
              </div>
              <div class="flex flex-col gap-1 min-w-0">
                <h4 class="mcg-title">{{ guild.name }}</h4>
                <p class="mcg-meta">Lv.{{ guild.level }} · {{ guild.memberCount }} 人 · 贡献 {{ formatNumber(guild.contribution) }}</p>
              </div>
            </article>
          </div>
        </section>

        <section v-if="activeGuild" class="mcg-section">
          <h3 class="mcg-section-title">上传公会 LOGO</h3>
          <p class="mcg-hint">
            支持 PNG / JPEG / WebP，体积与边长由管理员在「公会设置」里限制；上传后统一压缩为 256px 内的 PNG。
            只有本公会成员（且已通过 UUID 绑定审核）可以上传。
          </p>
          <div class="mcg-logo-actions">
            <label class="inline-flex items-center gap-2">
              <input
                type="file"
                accept="image/png,image/jpeg,image/webp"
                class="hidden"
                :disabled="!bound || uploading"
                @change="onPickLogo"
              >
              <YdButton type="primary" :disabled="!bound" :loading="uploading">选择图片上传</YdButton>
            </label>
            <YdTag v-if="bound" color="green">已绑定，可上传</YdTag>
            <YdTag v-else color="orange">绑定待审核，暂不可上传</YdTag>
          </div>
          <p class="mcg-hint">最近更新时间：{{ formatTime(activeGuild.createdAt) }}（公会创建时间）</p>
        </section>

      </div>
    </YdLoadingOverlay>
  </YdPageMain>
</template>
