<script setup lang="ts">
import { YdAlert, YdButton, YdCard, YdInput, YdLoadingOverlay, YdNumberField, YdPageHeader, YdPageMain, YdSelect, YdSwitch, YdTag } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { GuildSettingsView } from '../types'
import { computed, onMounted, ref } from 'vue'
import { createMcGuildApi, formatBytes } from '../api/mc-guild-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()

const api = createMcGuildApi(props.sdk)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const message = ref('')
const form = ref<GuildSettingsView | null>(null)
const leaderRanksText = ref('')
const officerRanksText = ref('')
const allowedTypesText = ref('')
const uploadRolesText = ref('')

const sortOptions = [
  { value: 'level', label: '等级' },
  { value: 'members', label: '成员数' },
  { value: 'contribution', label: '贡献' },
  { value: 'created', label: '创建时间' },
]

const roleOptions = [
  { value: 'LEADER', label: '会长' },
  { value: 'OFFICER', label: '副会长' },
  { value: 'MEMBER', label: '成员' },
]

const canSave = computed(() => form.value !== null && !saving.value)

function apply(settings: GuildSettingsView) {
  form.value = settings
  leaderRanksText.value = settings.leaderRanks.join(', ')
  officerRanksText.value = settings.officerRanks.join(', ')
  allowedTypesText.value = settings.logoAllowedTypes.join(', ')
  uploadRolesText.value = settings.logoUploadRoles.join(', ')
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    apply(await api.admin.settings())
  } catch (e) {
    error.value = e instanceof Error ? e.message : '设置加载失败'
  } finally {
    loading.value = false
  }
}

function splitList(value: string): string[] {
  return value.split(/[,，\s]+/).map(item => item.trim()).filter(Boolean)
}

async function save() {
  if (!form.value) {
    return
  }
  saving.value = true
  error.value = ''
  message.value = ''
  try {
    const payload: Partial<GuildSettingsView> = {
      ...form.value,
      leaderRanks: splitList(leaderRanksText.value),
      officerRanks: splitList(officerRanksText.value),
      logoAllowedTypes: splitList(allowedTypesText.value),
      logoUploadRoles: splitList(uploadRolesText.value),
    }
    const saved = await api.admin.saveSettings(payload) as GuildSettingsView
    apply(saved)
    message.value = '设置已保存并立即生效。'
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存失败'
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <YdPageHeader
    title="公会设置"
    description="所有术语、排序、同步周期与 LOGO 限制都在这里配置，保存后立即生效，不需要重载插件。"
  />

  <YdPageMain>
    <YdLoadingOverlay :loading="loading">
      <div v-if="form" class="mcg-page">
        <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
        <YdAlert v-if="message" type="success">{{ message }}</YdAlert>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">展示</h3>
            <label class="flex flex-col gap-1">
              <span class="mcg-meta">站点标题</span>
              <YdInput v-model="form.siteTitle" placeholder="服务器公会" />
            </label>
            <label class="flex flex-col gap-1">
              <span class="mcg-meta">默认排序</span>
              <YdSelect v-model="form.defaultSort" :options="sortOptions" />
            </label>
            <label class="flex items-center gap-2">
              <YdSwitch v-model="form.publicEnabled" />
              <span class="mcg-meta">开放公开展示（官网公用页 /guilds）</span>
            </label>
          </div>
        </YdCard>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">术语与角色映射</h3>
            <p class="mcg-hint">
              术语只影响展示；权限判定用的是「游戏内 rank → 语义角色」的映射。
              会长/副会长词表按逗号分隔，大小写不敏感，未命中的 rank 一律按成员处理。
            </p>
            <div class="mcg-toolbar">
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">会长称呼</span>
                <YdInput v-model="form.leaderTerm" placeholder="会长" />
              </label>
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">副会长称呼</span>
                <YdInput v-model="form.officerTerm" placeholder="副会长" />
              </label>
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">成员称呼</span>
                <YdInput v-model="form.memberTerm" placeholder="成员" />
              </label>
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">非成员称呼</span>
                <YdInput v-model="form.defaultRoleTerm" placeholder="访客" />
              </label>
            </div>
            <div class="mcg-toolbar">
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">视为会长的 rank（逗号分隔）</span>
                <YdInput v-model="leaderRanksText" placeholder="owner, leader, 会长" />
              </label>
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">视为副会长的 rank（逗号分隔）</span>
                <YdInput v-model="officerRanksText" placeholder="admin, officer, 副会长" />
              </label>
            </div>
            <p class="mcg-hint">
              当前术语：<YdTag v-for="(label, code) in form.terms" :key="code" class="mr-1">{{ code }} → {{ label }}</YdTag>
            </p>
          </div>
        </YdCard>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">数据同步</h3>
            <p class="mcg-hint">
              填写 PlayerGuild 导出的 JSON 地址后开启定时拉取；周期为 0 表示只允许手动同步与接口推送。
            </p>
            <label class="flex flex-col gap-1">
              <span class="mcg-meta">拉取地址</span>
              <YdInput v-model="form.sourceUrl" placeholder="https://example.com/playerguild/export.json" />
            </label>
            <label class="flex flex-col gap-1">
              <span class="mcg-meta">同步周期（分钟，0 = 关闭定时）</span>
              <YdNumberField v-model="form.syncIntervalMinutes" :min="0" :max="1440" />
            </label>
          </div>
        </YdCard>

        <YdCard>
          <div class="mcg-section">
            <h3 class="mcg-section-title">LOGO 自助上传</h3>
            <label class="flex items-center gap-2">
              <YdSwitch v-model="form.logoUploadEnabled" />
              <span class="mcg-meta">开启玩家自助上传</span>
            </label>
            <label class="flex items-center gap-2">
              <YdSwitch v-model="form.bindingApprovalRequired" />
              <span class="mcg-meta">UUID 绑定需要管理员审核（建议开启）</span>
            </label>
            <div class="mcg-toolbar">
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">体积上限（字节，当前 {{ formatBytes(form.logoMaxBytes) }}）</span>
                <YdNumberField v-model="form.logoMaxBytes" :min="10240" :max="10485760" :step="1024" />
              </label>
              <label class="flex flex-col gap-1">
                <span class="mcg-meta">落盘最长边（像素）</span>
                <YdNumberField v-model="form.logoMaxPixels" :min="64" :max="1024" :step="32" />
              </label>
            </div>
            <label class="flex flex-col gap-1">
              <span class="mcg-meta">允许的图片类型（逗号分隔）</span>
              <YdInput v-model="allowedTypesText" placeholder="image/png, image/jpeg, image/webp" />
            </label>
            <label class="flex flex-col gap-1">
              <span class="mcg-meta">允许上传的角色（LEADER / OFFICER / MEMBER）</span>
              <YdInput v-model="uploadRolesText" placeholder="LEADER, OFFICER, MEMBER" />
            </label>
            <p class="mcg-hint">
              可选角色：<YdTag v-for="role in roleOptions" :key="role.value" class="mr-1">{{ role.value }} = {{ role.label }}</YdTag>
            </p>
          </div>
        </YdCard>

        <div class="mcg-toolbar__actions">
          <YdButton type="primary" :loading="saving" :disabled="!canSave" @click="save">保存设置</YdButton>
          <YdButton :disabled="saving" @click="load">放弃修改</YdButton>
        </div>
      </div>
      <p v-else-if="!loading" class="mcg-hint">未加载到设置。</p>
    </YdLoadingOverlay>
  </YdPageMain>
</template>
