<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { YdAgentWorkbench, YdAlert, YdButton, YdEmpty, YdFormItem, YdIcon, YdInput, YdLoadingOverlay, YdModal, YdPageHeader, YdPagination, YdSegmented, YdTag, YdTextarea } from '@yudream/components'
import type { YdAgentSession } from '@yudream/components'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import StudioPlanEditor from '../components/StudioPlanEditor.vue'
import StudioPreviewPanel from '../components/StudioPreviewPanel.vue'
import { useWebCardStudio } from '../composables/use-web-card-studio'

const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const {
  activeId, agentSessions, messages, harness, sessionPage, sessionSize, sessionTotal, pending, draft, appliedPlan, dirty,
  busy, loading, sending, saving, applying, rejecting, stopping, error, connections, groups, groupError,
  credentialSite, credentialText, savingSecrets, existingRoutes, siteContextError,
  preview, previewUrl, previewError, previewing, previewFields, previewCurrent, panelView, mobileView,
  load, selectSession, createSession, removeSession, updateSession, changeSessionPage, saveProposal, send, retryMessage, stop, renderPreview, apply, reject, saveSecrets,
} = useWebCardStudio(props.sdk)
const secretOpen = ref(false), renameOpen = ref(false), renameId = ref(''), renameTitle = ref('')
const canConfigureSecrets = computed(() => Boolean(credentialSite.value))
const mobileOptions = computed(() => [
  { label: 'Agent 对话', value: 'chat' as const }, { label: pending.value ? '待审方案' : '方案', value: 'design' as const }, { label: '卡片预览', value: 'preview' as const },
])
const panelOptions = [{ label: '方案编辑', value: 'design' as const }, { label: '卡片预览', value: 'preview' as const }]
function renameSession(session: YdAgentSession) {
  if (busy.value) return
  renameId.value = session.id; renameTitle.value = session.title; renameOpen.value = true
}
async function confirmRename() {
  if (await updateSession(renameId.value, { title: renameTitle.value })) renameOpen.value = false
}
async function confirmSecrets() {
  if (await saveSecrets()) secretOpen.value = false
}
watch(secretOpen, open => { if (!open) credentialText.value = '' })
watch(mobileView, view => { if (view !== 'chat') panelView.value = view })
</script>

<template>
  <section class="studio-shell">
    <YdPageHeader title="网站卡片工作台" description="和 Agent 一起设计网站卡片，为同一域名的不同子路径配置独立规则。">
      <div class="header-actions">
        <a href="/platform/plugins/web-card/admin/sites">站点与解析</a>
        <a href="/platform/plugins/web-card/admin/templates">卡片模板</a>
        <a href="/platform/plugins/web-card/admin/jobs">定时任务</a>
        <YdButton variant="outline" :disabled="busy || !canConfigureSecrets" :title="canConfigureSecrets ? '更新当前站点的访问凭据' : '生成已有站点的方案或应用新站点后可配置凭据'" @click="secretOpen = true"><YdIcon name="morph:key-round"/>访问凭据</YdButton>
      </div>
    </YdPageHeader>
    <YdAlert v-if="error" variant="destructive" title="工作台加载失败" :description="error"><YdButton variant="outline" :disabled="loading" @click="load">重试</YdButton></YdAlert>
    <YdSegmented v-model="mobileView" class="mobile-switcher" :options="mobileOptions" block aria-label="工作台视图"/>
    <div class="studio-grid" :class="`view-${mobileView}`">
      <div class="conversation-pane">
        <YdLoadingOverlay :loading="loading" class="workbench-loading">
          <YdAgentWorkbench
            class="studio-agent"
            :sessions="agentSessions"
            :session-id="activeId"
            :messages="messages"
            :harness="harness"
            :available-modes="['plan']"
            mode="plan"
            :disabled="(busy && !sending) || stopping || !activeId"
            :suggestions="['为 https://example.com/news/123 设计新闻卡片', '同一网站的 /docs/* 使用独立的文档卡片', '调整标题、摘要和封面排版']"
            placeholder="粘贴具体网址，描述要提取的内容和卡片样式…"
            @send="send"
            @stop="stop"
            @retry="retryMessage"
            @update:session-id="selectSession"
            @session-create="createSession"
            @session-remove="removeSession"
            @session-rename="renameSession"
            @session-pin="session => updateSession(session.id, { pinned: !session.pinned })"
          >
            <template #empty><p class="workspace-hint">可以分别设计 /news/{id} 和 /docs/*。方案经你审阅、应用后保存为草稿。</p></template>
            <template #composer-before>
              <YdAlert v-if="!activeId && !loading" title="选择或创建一个会话" description="使用会话列表中的“新建会话”开始设计网站卡片。"/>
              <p v-if="sending" class="workspace-hint" role="status">正在生成可审阅方案，配置在应用前不会生效。</p>
            </template>
            <template #header-actions><YdTag v-if="pending">待审方案</YdTag></template>
          </YdAgentWorkbench>
        </YdLoadingOverlay>
        <YdPagination v-if="sessionTotal > sessionSize" :page="sessionPage" :size="sessionSize" :total="sessionTotal" :disabled="busy" @page-change="changeSessionPage"/>
      </div>
      <aside class="inspector-pane" aria-label="网站卡片方案与预览">
        <div class="inspector-heading"><YdSegmented v-model="panelView" :options="panelOptions" aria-label="方案和预览"/><YdTag v-if="draft">{{ dirty ? '未保存修改' : '等待应用' }}</YdTag></div>
        <div class="inspector-content">
          <YdAlert v-if="siteContextError" variant="destructive" title="无法读取已有路径规则" :description="siteContextError"/>
          <YdLoadingOverlay v-if="panelView === 'design' && draft" :loading="busy" text="正在处理方案">
            <StudioPlanEditor :plan="draft" :existing-routes="existingRoutes" :connections="connections" :groups="groups" :group-error="groupError"/>
          </YdLoadingOverlay>
          <YdEmpty v-else-if="panelView === 'design'" :illustration="appliedPlan ? 'success' : 'empty'" :title="appliedPlan ? '方案已保存为草稿' : '在这里审阅 Agent 的方案'" :description="appliedPlan ? '可继续对话调整方案，或进入卡片模板预览并发布。' : '发送具体网址和需求后，可编辑子路径、解析字段与卡片样式。'">
            <a v-if="appliedPlan" href="/platform/plugins/web-card/admin/templates">管理卡片模板</a>
          </YdEmpty>
          <StudioPreviewPanel v-else v-model:url="previewUrl" :image="preview" :error="previewError" :loading="previewing" :current="previewCurrent" :fields="previewFields" @render="renderPreview"/>
        </div>
        <div v-if="pending" class="proposal-actions">
          <YdButton variant="ghost" :disabled="busy" @click="reject">{{ rejecting ? '放弃中' : '放弃' }}</YdButton>
          <YdButton variant="outline" :disabled="busy || !dirty" @click="saveProposal()"><YdIcon name="morph:save"/>{{ saving ? '保存中' : '保存修改' }}</YdButton>
          <YdButton :disabled="busy || !draft || Boolean(siteContextError)" @click="apply"><YdIcon name="morph:check"/>{{ applying ? '应用中' : '应用方案' }}</YdButton>
        </div>
      </aside>
    </div>
    <YdModal v-model="renameOpen" title="重命名会话" :confirm-button-disabled="busy || !renameTitle.trim() || renameTitle.length > 100" @confirm="confirmRename">
      <YdFormItem label="会话名称" required><YdInput v-model="renameTitle" :maxlength="100" @keyup.enter="confirmRename"/></YdFormItem>
    </YdModal>
    <YdModal v-model="secretOpen" title="站点访问凭据" description="凭据直接写入安全存储，不会发送给 Agent。同一站点的所有子路径共用这些凭据。" :confirm-button-disabled="savingSecrets || !credentialText.trim()" :confirm-button-loading="savingSecrets" @confirm="confirmSecrets">
      <YdAlert title="提交完整的 Headers" description="保存后会替换站点当前保存的凭据，请填写所有需要的 Header。"/>
      <YdFormItem label="Headers" extra="每行一项：名称: 值。"><YdTextarea v-model="credentialText" :rows="6" autocomplete="off" placeholder="Authorization: Bearer …&#10;Cookie: …"/></YdFormItem>
    </YdModal>
  </section>
</template>

<style scoped>
.studio-shell{display:flex;flex-direction:column;gap:var(--yd-content-gap,16px);height:100%;min-height:0;padding:var(--yd-page-padding,16px);background:var(--color-bg-1)}
.header-actions{display:flex;align-items:center;flex-wrap:wrap;gap:12px}.header-actions a{color:var(--color-text-2);font-size:13px;text-decoration:underline;text-underline-offset:4px}
.studio-grid{display:grid;grid-template-columns:minmax(0,1fr) minmax(380px,440px);flex:1;gap:var(--yd-workspace-gap,16px);min-height:620px}
.conversation-pane{display:flex;flex-direction:column;gap:8px;min-width:0;min-height:0}.workbench-loading{flex:1;min-height:0;height:100%}.studio-agent{height:100%;min-height:560px}
.inspector-pane{display:flex;flex-direction:column;min-width:0;min-height:0;overflow:hidden;border:1px solid var(--color-border-2);border-radius:var(--yd-surface-radius);background:var(--color-bg-2)}
.inspector-heading{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px;padding:12px 16px;border-bottom:1px solid var(--color-border-2)}
.inspector-content{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain;padding:16px}.proposal-actions{display:flex;justify-content:flex-end;flex-wrap:wrap;gap:8px;padding:12px 16px;border-top:1px solid var(--color-border-2)}
.workspace-hint{color:var(--color-text-3);font-size:12px;line-height:1.7;padding:0 16px;margin:8px 0}.mobile-switcher{display:none}
@media(min-width:1200px){.studio-grid{min-height:0}.studio-agent{min-height:0}.workbench-loading :deep(.yd-loading-overlay__content){height:100%;min-height:0}.inspector-pane{max-height:100%}}
@media(max-width:1199px){.studio-shell{height:auto;min-height:100%}.studio-grid{grid-template-columns:minmax(0,1fr);min-height:620px}.mobile-switcher{display:flex}.view-chat .inspector-pane{display:none}.view-design .conversation-pane,.view-preview .conversation-pane{display:none}.inspector-heading{display:none}.inspector-content{overflow:visible}.studio-agent{min-height:620px}.inspector-pane{min-height:620px}}
@media(max-width:480px){.studio-shell{padding:12px}.header-actions{gap:8px}.proposal-actions{padding:12px}.inspector-content{padding:12px}}
</style>
