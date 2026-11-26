<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { PdsSettings, PdsSettingsUpdate } from '../types'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  YdAlert, YdButton, YdCopyButton, YdForm, YdFormItem, YdInput, YdInputTag,
  YdLoadingOverlay, YdNumberField, YdPageHeader, YdResult, YdSelect,
  YdSettingsLayout, YdSettingsSection, YdSwitch, YdTag, useYdToast,
} from '@yudream/components'
import { createYmclApi } from '../api/ymcl-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createYmclApi(props.sdk)
const router = useRouter()
const toast = useYdToast()
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const saved = ref<PdsSettings>()
const fingerprint = ref('')
const activeSection = ref('storage')
const errors = reactive<Record<string, string>>({})
const sections = [
  { label: '资源托管', value: 'storage' },
  { label: 'MR / CF 代理', value: 'proxy' },
  { label: '抓取限制', value: 'limits' },
]
const authOptions = [
  { label: '下载令牌（已加入域的玩家）', value: 'token' },
  { label: '公开下载（允许匿名访问）', value: 'public' },
]
const form = ref<PdsSettingsUpdate>({
  enabled: false, domainId: '', driveId: '', parentFileId: 'root', folderName: 'ymcl',
  publicOrigin: '', maxObjectBytes: 1073741824, additionalSourceHosts: [], apiKey: '', clearApiKey: false,
  proxy: { enabled: true, auth: 'token', maxPending: 256, curseforgeApiKey: '', clearCurseforgeApiKey: false },
})
const dirty = computed(() => !!saved.value && fingerprint.value !== JSON.stringify(form.value))
const gatewayUrl = computed(() => saved.value?.publicOrigin
  ? `${saved.value.publicOrigin}/api/plugins/ymcl-adapter/v1/proxy` : '')

function clearErrors() {
  for (const key of Object.keys(errors)) delete errors[key]
}

function accept(value: PdsSettings) {
  saved.value = value
  form.value = {
    enabled: value.storageEnabled, domainId: value.domainId, driveId: value.driveId,
    parentFileId: value.parentFileId, folderName: value.folderName, publicOrigin: value.publicOrigin,
    maxObjectBytes: value.maxObjectBytes, additionalSourceHosts: [...value.additionalSourceHosts],
    apiKey: '', clearApiKey: false,
    proxy: {
      enabled: value.proxy.enabled, auth: value.proxy.auth, maxPending: value.proxy.maxPending,
      curseforgeApiKey: '', clearCurseforgeApiKey: false,
    },
  }
  fingerprint.value = JSON.stringify(form.value)
  clearErrors()
}

async function load() {
  if (loading.value || saving.value) return
  loading.value = true
  error.value = ''
  try { accept(await api.pdsSettings()) }
  catch (e) { error.value = e instanceof Error ? e.message : 'PDS 配置加载失败' }
  finally { loading.value = false }
}

function validate() {
  clearErrors()
  const value = form.value
  if (value.enabled) {
    if (!value.domainId.trim()) errors.domainId = '请填写阿里云 PDS 企业代码'
    if (!value.driveId.trim()) errors.driveId = '请填写目标空间 ID'
    if (!value.apiKey?.trim() && (!saved.value?.credentialConfigured || value.clearApiKey)) errors.apiKey = '启用托管前请填写 PDS API Key'
    if (!value.publicOrigin.trim()) errors.publicOrigin = '请填写启动器可访问的本站公开地址'
  }
  if (value.domainId && !/^[a-z0-9][a-z0-9-]{0,62}$/.test(value.domainId.trim())) errors.domainId = '企业代码只能包含小写字母、数字与连字符'
  if (value.publicOrigin.trim()) {
    try {
      const url = new URL(value.publicOrigin.trim())
      if (url.protocol !== 'https:' || !url.hostname || url.username || url.password || url.search || url.hash) throw new Error()
    }
    catch { errors.publicOrigin = '请输入 HTTPS 地址，不含账号、查询参数或片段' }
  }
  if (value.folderName && (value.folderName.length > 128 || /[/\\:\r\n]/.test(value.folderName) || ['.', '..'].includes(value.folderName))) errors.folderName = '填写单个目录名称，不能包含斜杠或冒号'
  if (!Number.isInteger(value.maxObjectBytes) || value.maxObjectBytes < 1 || value.maxObjectBytes > 8589934592) errors.maxObjectBytes = '请填写 1 到 8589934592 之间的字节整数'
  if (!Number.isInteger(value.proxy.maxPending) || value.proxy.maxPending < 1 || value.proxy.maxPending > 4096) errors.maxPending = '队列上限须为 1–4096 的整数'
  if (value.additionalSourceHosts.length > 64 || value.additionalSourceHosts.some(host => !/^[a-z0-9][a-z0-9.-]*\.[a-z]{2,}$/i.test(host.trim()))) errors.additionalSourceHosts = '最多 64 个完整域名，不填写协议、路径或通配符'
  if (Object.keys(errors).length) {
    activeSection.value = errors.maxObjectBytes || errors.additionalSourceHosts ? 'limits' : errors.maxPending ? 'proxy' : 'storage'
    return false
  }
  return true
}

async function save() {
  if (!saved.value || loading.value || saving.value || !validate()) return
  saving.value = true
  error.value = ''
  try {
    const value = form.value
    accept(await api.savePdsSettings({
      ...value,
      domainId: value.domainId.trim(), driveId: value.driveId.trim(),
      parentFileId: value.parentFileId.trim(), folderName: value.folderName.trim(),
      publicOrigin: value.publicOrigin.trim(),
      additionalSourceHosts: value.additionalSourceHosts.map(host => host.trim().toLowerCase()),
      apiKey: value.apiKey?.trim() || undefined,
      proxy: { ...value.proxy, curseforgeApiKey: value.proxy.curseforgeApiKey?.trim() || undefined },
    }))
    toast.success('PDS 配置已保存并生效')
  }
  catch (e) { error.value = e instanceof Error ? e.message : 'PDS 配置保存失败' }
  finally { saving.value = false }
}

onMounted(load)
onBeforeUnmount(() => {
  form.value.apiKey = ''
  form.value.proxy.curseforgeApiKey = ''
})
</script>

<template>
  <section class="min-h-full bg-card">
    <YdPageHeader title="PDS 配置" description="管理整合包资源托管与 Modrinth / CurseForge 文件缓存，保存后立即生效。">
      <YdButton variant="outline" @click="router.push('/platform/plugins/ymcl-adapter/admin/pds-cache')">查看缓存</YdButton>
      <YdButton variant="outline" @click="router.push('/platform/plugins/ymcl-adapter/admin/download-sources')">下载分发</YdButton>
      <YdButton :loading="saving" :disabled="loading || !dirty" @click="save">保存配置</YdButton>
    </YdPageHeader>
    <YdLoadingOverlay :loading="loading || saving">
      <YdResult v-if="!saved && error" status="error" title="配置加载失败" :description="error">
        <template #action><YdButton variant="outline" @click="load">重新加载</YdButton></template>
      </YdResult>
      <YdSettingsLayout v-if="saved" v-model="activeSection" :list="sections" surface width-class="max-w-[960px]">
        <template #storage>
          <YdSettingsSection title="资源托管" description="新上传的 mrpack、增量与主动镜像会自动排队同步到 PDS。">
            <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
            <div class="flex flex-wrap items-center gap-3">
              <YdTag :type="saved.enabled ? 'success' : 'info'">{{ saved.enabled ? '托管已启用' : '托管未启用' }}</YdTag>
              <span>密钥加密保存。留空保留已有密钥，更换时填写新值。</span>
            </div>
            <YdForm :model="form" layout="vertical" :disabled="saving">
              <YdFormItem field="enabled" label="启用 PDS 托管" extra="关闭后使用本地缓存或原始来源，已上传文件会保留。">
                <YdSwitch v-model="form.enabled" aria-label="启用 PDS 托管" />
              </YdFormItem>
              <div class="grid gap-x-6 md:grid-cols-2">
                <YdFormItem field="domainId" label="企业代码" :required="form.enabled" :validate-status="errors.domainId ? 'error' : undefined" :help="errors.domainId" extra="阿里云企业信息中的企业代码。">
                  <YdInput v-model="form.domainId" placeholder="例如 bj41064" :maxlength="63" aria-label="企业代码" />
                </YdFormItem>
                <YdFormItem field="driveId" label="空间 ID" :required="form.enabled" :validate-status="errors.driveId ? 'error' : undefined" :help="errors.driveId" extra="填写允许该 API Key 读写的目标空间 ID。">
                  <YdInput v-model="form.driveId" placeholder="例如 2" :maxlength="128" aria-label="空间 ID" />
                </YdFormItem>
                <YdFormItem field="parentFileId" label="父目录 ID" extra="root 表示空间根目录，也可填写已有文件夹的 ID。">
                  <YdInput v-model="form.parentFileId" placeholder="root" :maxlength="256" aria-label="父目录 ID" />
                </YdFormItem>
                <YdFormItem field="folderName" label="托管目录名称" :validate-status="errors.folderName ? 'error' : undefined" :help="errors.folderName" extra="在父目录下自动创建或复用此目录。">
                  <YdInput v-model="form.folderName" placeholder="ymcl" :maxlength="128" aria-label="托管目录名称" />
                </YdFormItem>
              </div>
              <YdFormItem field="publicOrigin" label="本站公开地址" :required="form.enabled" :validate-status="errors.publicOrigin ? 'error' : undefined" :help="errors.publicOrigin" extra="填写玩家可访问的后台站点 HTTPS 地址；部署在子路径时保留该前缀。">
                <YdInput v-model="form.publicOrigin" type="url" placeholder="https://admin.example.com" :maxlength="2048" aria-label="本站公开地址" />
              </YdFormItem>
              <YdFormItem field="apiKey" label="PDS API Key" :required="form.enabled && !saved.credentialConfigured" :validate-status="errors.apiKey ? 'error' : undefined" :help="errors.apiKey">
                <div class="grid w-full gap-3">
                  <YdInput v-model="form.apiKey" type="password" autocomplete="new-password" :disabled="form.clearApiKey" :placeholder="saved.credentialConfigured ? '已配置，留空保留；填写新值以更换' : '填写具有目标空间读写权限的 API Key'" :maxlength="8192" aria-label="PDS API Key" />
                  <div v-if="saved.credentialConfigured" class="flex items-center gap-3">
                    <YdSwitch v-model="form.clearApiKey" :disabled="!!form.apiKey" aria-label="清除已保存的 PDS API Key" />
                    <span>清除已保存的 PDS API Key（须同时关闭托管）</span>
                  </div>
                </div>
              </YdFormItem>
            </YdForm>
          </YdSettingsSection>
        </template>
        <template #proxy>
          <YdSettingsSection title="MR / CF 代理" description="首次请求使用官方源并触发后台缓存，缓存就绪后重定向到 PDS。">
            <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
            <YdTag :type="saved.proxy.active ? 'success' : 'info'">{{ saved.proxy.active ? '代理已启用' : '代理未启用' }}</YdTag>
            <YdForm :model="form.proxy" layout="vertical" :disabled="saving">
              <YdFormItem field="enabled" label="启用资源代理" extra="需要同时启用 PDS 托管。">
                <YdSwitch v-model="form.proxy.enabled" aria-label="启用资源代理" />
              </YdFormItem>
              <YdFormItem field="auth" label="下载鉴权" extra="下载分发中选择对应认证：下载令牌选「下载令牌」，公开下载选「匿名」。">
                <YdSelect v-model="form.proxy.auth" :options="authOptions" aria-label="下载鉴权" />
              </YdFormItem>
              <YdFormItem field="curseforgeApiKey" label="CurseForge API Key" extra="Modrinth 无需 Key；未配置 CF Key 时，CF 文件使用官方源。">
                <div class="grid w-full gap-3">
                  <YdInput v-model="form.proxy.curseforgeApiKey" type="password" autocomplete="new-password" :disabled="form.proxy.clearCurseforgeApiKey" :placeholder="saved.proxy.curseforgeCredentialConfigured ? '已配置，留空保留；填写新值以更换' : '填写服务端专用 CF API Key'" :maxlength="8192" aria-label="CurseForge API Key" />
                  <div v-if="saved.proxy.curseforgeCredentialConfigured" class="flex items-center gap-3">
                    <YdSwitch v-model="form.proxy.clearCurseforgeApiKey" :disabled="!!form.proxy.curseforgeApiKey" aria-label="清除已保存的 CF API Key" />
                    <span>清除已保存的 CF API Key</span>
                  </div>
                </div>
              </YdFormItem>
              <YdFormItem field="maxPending" label="缓存队列上限" :validate-status="errors.maxPending ? 'error' : undefined" :help="errors.maxPending" extra="默认 256，队列满时回退官方源。">
                <YdNumberField v-model="form.proxy.maxPending" :min="1" :max="4096" :step="1" aria-label="缓存队列上限" />
              </YdFormItem>
            </YdForm>
            <YdAlert v-if="gatewayUrl" type="info">
              <p>在「下载分发」中，为 Modrinth / CurseForge 使用此域网关基址，来源顺序设为「域网关 → 官方源」，鉴权方式与上方保持一致。</p>
              <div class="flex flex-wrap items-center gap-3">
                <code class="break-all">{{ gatewayUrl }}</code>
                <YdCopyButton :text="gatewayUrl" label="复制代理基址" @copied="toast.success('代理基址已复制')" />
              </div>
              <p>启动器需包含 MR / CF 文件网关适配；配置不会自动修改已保存的下载源链。</p>
            </YdAlert>
          </YdSettingsSection>
        </template>
        <template #limits>
          <YdSettingsSection title="抓取限制" description="控制单个缓存文件的大小与额外允许下载的来源。">
            <YdAlert v-if="error" type="error">{{ error }}</YdAlert>
            <YdForm :model="form" layout="vertical" :disabled="saving">
              <YdFormItem field="maxObjectBytes" label="单文件上限（字节）" :validate-status="errors.maxObjectBytes ? 'error' : undefined" :help="errors.maxObjectBytes" extra="默认 1073741824（1 GiB），最高 8589934592（8 GiB）。">
                <YdNumberField v-model="form.maxObjectBytes" :min="1" :max="8589934592" :step="1" aria-label="单文件上限（字节）" />
              </YdFormItem>
              <YdFormItem field="additionalSourceHosts" label="额外允许的下载域名" :validate-status="errors.additionalSourceHosts ? 'error' : undefined" :help="errors.additionalSourceHosts" extra="已内置 Modrinth、ForgeCDN、GitHub 常用资源域名。仅接受完整域名，不含协议或通配符；跳转目标也需允许。">
                <YdInputTag v-model="form.additionalSourceHosts" placeholder="输入域名后按回车，例如 downloads.example.com" aria-label="额外允许的下载域名" />
              </YdFormItem>
            </YdForm>
          </YdSettingsSection>
        </template>
      </YdSettingsLayout>
    </YdLoadingOverlay>
  </section>
</template>
