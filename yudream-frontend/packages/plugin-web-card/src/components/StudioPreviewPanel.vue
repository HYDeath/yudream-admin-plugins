<script setup lang="ts">
import { YdAlert, YdButton, YdCode, YdEmpty, YdFormItem, YdIcon, YdInput, YdLoadingOverlay, YdTag } from '@yudream/components'
defineProps<{ image: string; url: string; error: string; loading: boolean; current: boolean; fields: Record<string, unknown> }>()
defineEmits<{ 'update:url': [value: string]; render: [] }>()
</script>

<template>
  <section class="preview-panel">
    <YdFormItem label="测试网址" extra="输入具体详情页地址，使用当前方案抓取、解析并生成卡片。">
      <div class="preview-toolbar"><YdInput :model-value="url" type="url" placeholder="https://example.com/articles/123" @update:model-value="$emit('update:url', String($event))" @keyup.enter="$emit('render')"/><YdButton :disabled="loading || !url.trim()" @click="$emit('render')"><YdIcon name="morph:play"/>{{ loading ? '渲染中' : '预览' }}</YdButton></div>
    </YdFormItem>
    <YdAlert v-if="error" variant="destructive" title="无法渲染此链接" :description="error"/>
    <YdAlert v-if="image && !current" title="上次成功的预览" description="网址或方案已修改，请重新预览以查看当前结果。"/>
    <YdLoadingOverlay :loading="loading" text="正在抓取并渲染卡片">
      <div class="preview-surface">
        <img v-if="image" :src="image" alt="网站卡片渲染预览">
        <YdEmpty v-else :illustration="error ? 'error' : 'empty'" :title="error ? '预览未完成' : '查看真实网页生成的卡片'" description="输入匹配子路径规则的详情页链接后点击预览。"/>
      </div>
    </YdLoadingOverlay>
    <YdTag v-if="image && current">当前方案的预览</YdTag>
    <YdCode v-if="Object.keys(fields).length" :code="JSON.stringify(fields, null, 2)" language="json" title="解析字段" :line-numbers="false"/>
  </section>
</template>

<style scoped>
.preview-panel{display:flex;flex-direction:column;gap:16px;min-width:0}.preview-toolbar{display:flex;gap:8px;width:100%;min-width:0}.preview-toolbar>:first-child{flex:1;min-width:0}
.preview-surface{display:grid;place-items:center;min-height:260px;padding:16px;background:var(--color-fill-1);border:1px solid var(--color-border-2);border-radius:var(--yd-surface-radius)}
.preview-surface img{display:block;max-width:100%;height:auto;object-fit:contain}
@media(max-width:480px){.preview-toolbar{flex-direction:column}.preview-surface{padding:8px}}
</style>
