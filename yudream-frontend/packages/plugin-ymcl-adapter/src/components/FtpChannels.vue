<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdForm, YdFormItem, YdInput, YdSelect, YdSettingsSection, useYdModal, useYdToast } from '@yudream/components'
import { computed, onMounted, ref } from 'vue'
import type { FtpChange, FtpState } from '../types'
import { createYmclApi } from '../api/ymcl-api'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createYmclApi(props.sdk)
const toast = useYdToast()
const modal = useYdModal()
const state = ref<FtpState>()
const busy = ref(false)
const error = ref('')
const empty = () => ({ id: '', name: '', root: '', download: '', user: '', secret: '' })
const form = ref(empty())
const options = computed(() => [
  { value: 'new', label: '新增渠道' },
  ...(state.value?.channels ?? []).map(row => ({
    value: row.id, label: row.name + (row.id === state.value?.active ? ' · 使用中' : ''),
  })),
])
function edit(id: string) {
  error.value = ''
  form.value = { ...empty(), ...state.value?.channels.find(row => row.id === id) }
}
async function load() {
  busy.value = true
  try {
    state.value = await api.ftpChannels()
    edit(state.value.active || state.value.channels[0]?.id || '')
  }
  catch (e) { error.value = e instanceof Error ? e.message : '读取渠道失败' }
  finally { busy.value = false }
}
async function change(action: FtpChange['action'], id = form.value.id) {
  if (busy.value || !state.value) return
  busy.value = true
  error.value = ''
  try {
    const fields = action === 'test' || action === 'save' ? form.value : {}
    const result = await api.changeFtp({ ...fields, action, id, revision: state.value.revision })
    if (action === 'test') {
      toast.success('上传与 HTTPS 回读校验通过，测试文件已清理')
      return
    }
    state.value = result
    edit(action === 'remove' ? result.active : form.value.id || result.channels.at(-1)?.id || '')
    toast.success(action === 'select' ? (id ? '已启用，下一次发布生效' : '已停用 FTP 分发') : '渠道已更新')
  }
  catch (e) { error.value = e instanceof Error ? e.message : '渠道操作失败' }
  finally { busy.value = false }
}
function remove() {
  const { id, name } = form.value
  modal.confirm({ title: '删除渠道', content: `删除“${name}”及保存的登录凭据？`, onConfirm: () => change('remove', id) })
}
onMounted(load)
</script>

<template>
  <YdSettingsSection title="整合包 FTP 渠道" description="公开整合包的新增和变更文件会按发布时间建目录，下载时优先使用 HTTPS 地址。受限包走授权网关。">
    <YdAlert v-if="error" title="操作失败" :description="error" />
    <YdForm v-if="state" :model="form" layout="vertical">
      <YdFormItem label="编辑渠道" :extra="state.active ? `当前使用 ${state.channels.find(row => row.id === state?.active)?.name}` : '尚未启用 FTP 分发'">
        <YdSelect :model-value="form.id || 'new'" :options="options" :disabled="busy" @update:model-value="value => edit(String(value))" />
      </YdFormItem>
      <YdFormItem label="渠道名称"><YdInput v-model="form.name" :disabled="busy" placeholder="例：虚拟空间主站" /></YdFormItem>
      <YdFormItem label="FTP 地址与目录" extra="若登录后直接进入网站的 cs 文件夹，目录填 /。">
        <YdInput v-model="form.root" :disabled="busy" placeholder="ftp://pcl.uwqq.com:21/" />
      </YdFormItem>
      <YdFormItem label="公开下载根地址"><YdInput v-model="form.download" :disabled="busy" placeholder="https://pcl.uwqq.com/cs/" /></YdFormItem>
      <YdFormItem label="FTP 用户名"><YdInput v-model="form.user" :disabled="busy" autocomplete="off" /></YdFormItem>
      <YdFormItem label="FTP 密码"><YdInput v-model="form.secret" type="password" autocomplete="new-password" :disabled="busy" :placeholder="form.id ? '留空沿用已保存密码' : '输入 FTP 密码'" /></YdFormItem>
      <div class="flex flex-wrap gap-2">
        <YdButton :disabled="busy" variant="outline" @click="change('test')">测试上传与下载</YdButton>
        <YdButton :disabled="busy" @click="change('save')">校验并保存</YdButton>
        <YdButton v-if="form.id && form.id !== state.active" :disabled="busy" variant="outline" @click="change('select')">启用已保存渠道</YdButton>
        <YdButton v-if="form.id && form.id === state.active" :disabled="busy" variant="outline" @click="change('select', '')">停用</YdButton>
        <YdButton v-else-if="form.id" :disabled="busy" variant="ghost" @click="remove">删除</YdButton>
      </div>
    </YdForm>
    <YdButton v-if="error" :disabled="busy" variant="ghost" @click="load">重新加载</YdButton>
  </YdSettingsSection>
</template>
