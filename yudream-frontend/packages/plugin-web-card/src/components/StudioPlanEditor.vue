<script setup lang="ts">
import { ref } from 'vue'
import { YdAlert, YdButton, YdCheckbox, YdForm, YdFormItem, YdIcon, YdInput, YdInputTag, YdNumberField, YdSegmented, YdSelect, YdSwitch, YdTag } from '@yudream/components'
import type { YdInputTagValue } from '@yudream/components'
import type { Option, SiteRouteRule, WorkspacePlan } from '../types'
import TemplateCodeEditor from './TemplateCodeEditor.vue'

const props = defineProps<{ plan: WorkspacePlan; existingRoutes: SiteRouteRule[]; connections: Option[]; groups: Option[]; groupError: string }>()
const section = ref<'scope' | 'fields' | 'card' | 'schedule'>('scope')
const sections = [{ label: '网址范围', value: 'scope' as const }, { label: '解析字段', value: 'fields' as const }, { label: '卡片', value: 'card' as const }, { label: '定时推送', value: 'schedule' as const }]
const fieldTypes = [
  { label: '文本', value: 'TEXT' }, { label: '链接 / 图片', value: 'URL' }, { label: '文本列表', value: 'TEXT_LIST' },
  { label: '键值列表', value: 'KEY_VALUE_LIST' }, { label: '链接列表', value: 'LINK_LIST' }, { label: '表格', value: 'TABLE' },
]
function setCrawl(enabled: boolean) {
  props.plan.job = enabled ? { sourceUrl: '', sourceType: 'RSS', enabled: true, intervalMinutes: 30, initialItemCount: 3 } : null
}
function setBinding(enabled: boolean) {
  props.plan.binding = enabled ? { connectionId: '', channelId: '', enabled: true, quietStart: '', quietEnd: '', cooldownSeconds: 0, hourlyLimit: 0 } : null
}
function setConnection(value: unknown) {
  if (!props.plan.binding) return
  props.plan.binding.connectionId = String(value || ''); props.plan.binding.channelId = ''
}
function setHosts(values: YdInputTagValue[]) {
  const hosts = values.map(value => String(typeof value === 'object' ? value.value : value).trim().toLowerCase().replace(/\.$/, ''))
  if (!hosts.some(host => props.plan.site.hosts.includes(host))) {
    delete props.plan.site.id
    delete props.plan.template.id
  }
  props.plan.site.hosts = hosts
}
</script>

<template>
  <div class="plan-editor">
    <p v-if="plan.summary" class="plan-summary">{{ plan.summary }}</p>
    <YdSegmented v-model="section" :options="sections" block size="sm" aria-label="方案编辑分区"/>
    <YdForm :model="plan" layout="vertical" class="plan-form">
      <section v-if="section === 'scope'" class="plan-section">
        <YdFormItem label="站点名称" required><YdInput v-model="plan.site.name"/></YdFormItem>
        <YdFormItem label="域名" required extra="只填域名，如 example.com；同一站点可有多个域名。"><YdInputTag :model-value="plan.site.hosts" placeholder="输入域名后按 Enter" @update:model-value="setHosts"/></YdFormItem>
        <YdFormItem label="子路径规则" required extra="{id} 匹配一层路径，* 匹配任意路径。路径区分大小写，查询参数不参与匹配。">
          <YdInput v-model="plan.rules.detailUrlPattern" placeholder="/articles/{id} 或 /docs/*"/>
        </YdFormItem>
        <YdAlert title="每种页面格式使用独立模板" description="例如 example.com/news/{id} 与 example.com/docs/* 可以分别配置解析字段和卡片。同一路径再次应用会更新对应模板。"/>
        <div v-if="existingRoutes.length" class="existing-routes">
          <strong>此站点已有 {{ existingRoutes.length }} 条路径规则</strong>
          <div class="route-tags"><YdTag v-for="route in existingRoutes" :key="route.id">{{ route.rules.detailUrlPattern }}{{ route.enabled ? '' : ' · 已停用' }}</YdTag></div>
        </div>
        <YdFormItem label="访问方式" extra="同域名的路径共用访问凭据。已有凭据会保留，可通过页面顶部的访问凭据按钮更新。"><YdSelect v-model="plan.site.accessMode" :options="[{ label: '公开访问', value: 'PUBLIC_HTTP' }, { label: '自定义 Headers', value: 'CUSTOM_HEADERS' }]"/></YdFormItem>
        <YdFormItem label="资源与重定向域名" extra="图片来自其他域名时，在这里添加精确域名。"><YdInputTag v-model="plan.site.redirectHosts" placeholder="cdn.example.com"/></YdFormItem>
      </section>

      <section v-else-if="section === 'fields'" class="plan-section">
        <YdFormItem label="详情格式"><YdSelect v-model="plan.rules.detailType" :options="[{ label: 'HTML 网页', value: 'HTML' }, { label: 'JSON 接口', value: 'JSON' }]"/></YdFormItem>
        <div v-for="(field, index) in plan.rules.fields" :key="index" class="parser-field">
          <div class="section-heading"><strong>字段 {{ index + 1 }}</strong><YdButton size="icon-sm" variant="ghost" :aria-label="`删除字段 ${index + 1}`" :disabled="plan.rules.fields.length === 1" @click="plan.rules.fields.splice(index, 1)"><YdIcon name="morph:trash-2"/></YdButton></div>
          <div class="field-grid">
            <YdFormItem label="名称" required><YdInput v-model="field.name" placeholder="title"/></YdFormItem>
            <YdFormItem label="值类型"><YdSelect v-model="field.type" :options="fieldTypes"/></YdFormItem>
          </div>
          <YdFormItem label="表达式" required><YdInput v-model="field.expression" :placeholder="plan.rules.detailType === 'JSON' ? '$.title' : 'article h1'"/></YdFormItem>
          <YdFormItem v-if="plan.rules.detailType === 'HTML'" label="属性"><YdInput v-model="field.attribute" placeholder="text / href / content"/></YdFormItem>
          <YdCheckbox v-model="field.required">必填字段</YdCheckbox>
        </div>
        <YdButton variant="outline" @click="plan.rules.fields.push({ name: '', expression: '', attribute: 'text', type: 'TEXT', required: false })"><YdIcon name="morph:plus"/>添加解析字段</YdButton>
      </section>

      <section v-else-if="section === 'card'" class="plan-section">
        <YdFormItem label="模板名称" required><YdInput v-model="plan.template.name"/></YdFormItem>
        <YdFormItem label="模板模式"><YdSelect v-model="plan.template.mode" :options="[{ label: '结构化模板', value: 'STRUCTURED' }, { label: '高级 HTML / CSS', value: 'ADVANCED' }]"/></YdFormItem>
        <YdFormItem v-if="plan.template.mode === 'STRUCTURED'" label="布局 JSON"><TemplateCodeEditor v-model="plan.template.structuredLayout" language="json" :min-height="360"/></YdFormItem>
        <template v-else>
          <YdFormItem label="HTML"><TemplateCodeEditor v-model="plan.template.html" language="html" :min-height="300"/></YdFormItem>
          <YdFormItem label="CSS"><TemplateCodeEditor v-model="plan.template.css" language="css" :min-height="240"/></YdFormItem>
        </template>
      </section>

      <section v-else class="plan-section">
        <YdFormItem label="定时采集" extra="群聊中的即时链接回复无需开启。"><YdSwitch :model-value="Boolean(plan.job)" @update:model-value="setCrawl(Boolean($event))"/></YdFormItem>
        <template v-if="plan.job">
          <YdFormItem label="采集入口" required><YdInput v-model="plan.job.sourceUrl" placeholder="https://example.com/feed.xml"/></YdFormItem>
          <YdFormItem label="入口格式"><YdSelect v-model="plan.job.sourceType" :options="['RSS', 'SITEMAP', 'HTML', 'JSON'].map(value => ({ label: value, value }))"/></YdFormItem>
          <div class="field-grid">
            <YdFormItem label="间隔（分钟）"><YdNumberField v-model="plan.job.intervalMinutes" :min="1"/></YdFormItem>
            <YdFormItem label="首次采集条数"><YdNumberField v-model="plan.job.initialItemCount" :min="1" :max="50"/></YdFormItem>
          </div>
          <YdFormItem v-if="plan.job.sourceType === 'HTML'" label="列表链接选择器"><YdInput v-model="plan.rules.listExpression" placeholder="article a[href]"/></YdFormItem>
          <YdFormItem v-if="plan.job.sourceType === 'JSON'" label="列表 JSONPath"><YdInput v-model="plan.rules.jsonItemsPath" placeholder="$.items[*].url"/></YdFormItem>
        </template>
        <YdFormItem label="定时推送目标" extra="仅用于采集任务主动推送，群聊链接会直接回复原群。"><YdSwitch :model-value="Boolean(plan.binding)" @update:model-value="setBinding(Boolean($event))"/></YdFormItem>
        <template v-if="plan.binding">
          <YdFormItem label="消息连接" required><YdSelect :model-value="plan.binding.connectionId" :options="connections.map(value => ({ label: value.name, value: value.id }))" placeholder="选择连接" @update:model-value="setConnection"/></YdFormItem>
          <YdAlert v-if="groupError" variant="destructive" title="无法加载目标群" :description="groupError"/>
          <YdFormItem label="目标群" required><YdSelect v-model="plan.binding.channelId" :options="groups.map(value => ({ label: value.name, value: value.id }))" :disabled="!plan.binding.connectionId" placeholder="选择目标群"/></YdFormItem>
          <YdFormItem label="启用目标"><YdSwitch v-model="plan.binding.enabled"/></YdFormItem>
        </template>
      </section>
    </YdForm>
  </div>
</template>

<style scoped>
.plan-editor,.plan-section{display:flex;flex-direction:column;gap:var(--yd-content-gap,16px);min-width:0}
.plan-summary{margin:0;color:var(--color-text-2);line-height:1.7;overflow-wrap:anywhere}
.plan-form{min-width:0}.field-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px}
.section-heading{display:flex;align-items:center;justify-content:space-between;gap:12px}
.parser-field{border-bottom:1px solid var(--color-border-2);padding-bottom:16px;min-width:0}
.existing-routes{display:grid;gap:8px;font-size:13px}.route-tags{display:flex;flex-wrap:wrap;gap:6px;overflow-wrap:anywhere}
@media(max-width:480px){.field-grid{grid-template-columns:minmax(0,1fr)}}
</style>
