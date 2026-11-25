<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import { YdAlert, YdButton, YdInput, YdPageHeader, YdSelect, YdSettingsSection, YdSwitch } from '@yudream/components'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const servers = ref<{label:string,value:string}[]>([])
const activities = ref<{id:string,title:string,entryCount:number,drawn:boolean}[]>([])
const receipts = ref<{items:{player:string,prize:string,status:string}[],hasNext:boolean}>()
const selected = ref(''), receiptPage = ref(1)
const statusLabel:Record<string,string> = {PENDING:'等待插件领取',CLAIMED:'插件已领取',UNCONFIRMED:'回执超时，需核对游戏服记录',
  GRANTED:'已到账',DISPATCHED:'游戏服已执行奖励指令',REVIEW:'结果待人工核对',MANUAL:'人工发放'}
async function showReceipts(id:string,page:number) {
  selected.value=id;receiptPage.value=page;receipts.value=undefined
  try {
    const result = await props.sdk.http.get<NonNullable<typeof receipts.value>>('/admin/lotteries/'+id+'/deliveries?page='+page)
    if(selected.value===id && receiptPage.value===page) receipts.value=result
  } catch(e) {error.value=String(e)}
}
const error = ref(''), notice = ref(''), busy = ref(false)
const draft = reactive({ title:'', end:'', days:'7', hours:'2', server:'', useHours:false })
let serial = 0
function prize() { return { id:++serial, tier:'', name:'', count:'1', chance:'100', type:'manual', amount:'1', key:'' } }
const prizes = ref([prize()])
const kinds = [{value:'manual',label:'人工发放'},{value:'physical',label:'实体奖品'},{value:'money',label:'游戏余额'},{value:'points',label:'游戏点数'},{value:'command',label:'游戏插件奖品'}]
const canSave = computed(() => draft.title.trim() && draft.end && (!draft.useHours || (draft.server && Number(draft.days)>0 && Number(draft.hours)>0)))
async function load() {
 activities.value = await props.sdk.http.get('/public/lotteries')
 servers.value = await props.sdk.http.get('/admin/lottery-servers')
 if (!draft.server && servers.value.length === 1) draft.server = servers.value[0].value
}
async function submit() {
 if (busy.value) return
 if (draft.useHours && Number(draft.hours)>24*Number(draft.days)) {
   notice.value=''
   error.value='累计时长不能超过统计窗口。'+draft.days+' 天内最多可设置 '+(24*Number(draft.days))+' 小时。'
   return
 }
 busy.value=true; error.value='';notice.value=''
 try {
  await props.sdk.http.post('/admin/lotteries',{title:draft.title,start_time:Date.now(),end_time:new Date(draft.end).getTime(),
   ...(draft.useHours?{playtime_days:Number(draft.days),min_online_hours:Number(draft.hours),playtime_server:draft.server}:{}),
   prizes:prizes.value.map(p=>({tier_label:p.tier,prize_name:p.name,winner_count:Number(p.count),win_chance:Number(p.chance),reward_type:p.type,
    reward_amount:['money','points','command'].includes(p.type)?Number(p.amount):0,reward_key:p.type==='command'?p.key:''}))})
  notice.value='抽奖活动已发布'; draft.title=''; draft.end=''; prizes.value=[prize()];await load()
 } catch(e){
   const response = (e as {response?:{data?:{message?:string}}})?.response
   error.value=response?.data?.message || (e instanceof Error ? e.message : '发布失败，请重新加载后再试')
 } finally{busy.value=false}
}
onMounted(()=>load().catch(e=>{error.value=String(e)}))
</script>
<template>
 <main class="lottery-admin">
  <YdPageHeader title="抽奖管理" />
  <YdAlert v-if="error" variant="destructive" title="操作失败" :description="error" />
  <p v-if="notice" role="status">{{ notice }}</p>
  <form @submit.prevent="submit">
   <YdSettingsSection title="新建抽奖活动">
    <div class="fields"><label>活动名称<YdInput v-model="draft.title" required maxlength="120" /></label>
    <label>报名截止时间<YdInput v-model="draft.end" type="datetime-local" required /></label></div>
    <label class="toggle"><YdSwitch v-model="draft.useHours" aria-label="累计在线时长要求" />累计在线时长要求</label>
    <div v-if="draft.useHours" class="fields">
     <label>统计区服<YdSelect v-model="draft.server" :options="servers" aria-label="统计区服" /></label>
     <label>最近天数<YdInput v-model="draft.days" type="number" min="1" step="1" required /></label>
     <label>主号累计小时数<YdInput v-model="draft.hours" type="number" min="0.001" step="0.001" required /></label>
    </div>
   </YdSettingsSection>
   <YdSettingsSection title="奖项">
    <fieldset v-for="(p,i) in prizes" :key="p.id"><legend>奖项 {{ i+1 }}</legend><div class="fields">
     <label>奖级<YdInput v-model="p.tier" required /></label><label>奖品名称<YdInput v-model="p.name" required /></label>
     <label>中奖名额<YdInput v-model="p.count" type="number" min="1" required /></label><label>中奖率（%）<YdInput v-model="p.chance" type="number" min="1" max="100" required /></label>
     <label>发放方式<YdSelect v-model="p.type" :options="kinds" aria-label="发放方式" /></label>
     <label v-if="['money','points','command'].includes(p.type)">发放数量<YdInput v-model="p.amount" type="number" min="1" required /></label>
     <label v-if="p.type==='command'">游戏服奖励标识<YdInput v-model="p.key" required /></label>
    </div><YdButton v-if="prizes.length>1" type="button" variant="outline" @click="prizes.splice(i,1)">移除此奖项</YdButton></fieldset>
    <YdButton type="button" variant="outline" @click="prizes.push(prize())">添加奖项</YdButton>
   </YdSettingsSection>
   <YdButton type="submit" :disabled="!canSave || busy">发布抽奖</YdButton>
  </form>
  <YdSettingsSection title="已发布活动"><p v-if="!activities.length">暂无活动</p>
   <ul><li v-for="a in activities" :key="a.id">{{ a.title }} · {{ a.entryCount }} 人报名 · {{ a.drawn?'已开奖':'待开奖' }}
    <YdButton v-if="a.drawn" variant="outline" @click="showReceipts(a.id,1)">查看发放记录</YdButton>
    <div v-if="selected===a.id && receipts" aria-live="polite">
     <p v-if="!receipts.items.length">暂无中奖记录</p>
     <ul><li v-for="r in receipts.items" :key="r.player">{{ r.player }} · {{ r.prize }} · {{ statusLabel[r.status] || r.status }}</li></ul>
     <YdButton v-if="receiptPage>1" @click="showReceipts(a.id,receiptPage-1)">上一页</YdButton>
     <YdButton v-if="receipts.hasNext" @click="showReceipts(a.id,receiptPage+1)">下一页</YdButton>
    </div></li></ul>
  </YdSettingsSection>
 </main>
</template>
<style scoped>
.lottery-admin,form{display:grid;gap:1rem}.fields{display:grid;gap:.8rem;grid-template-columns:repeat(auto-fit,minmax(12rem,1fr))}
label{display:grid;gap:.3rem}.toggle{display:flex;align-items:center;gap:.6rem;margin:1rem 0}fieldset{border:1px solid var(--border);border-radius:.5rem;padding:1rem;margin-bottom:1rem}form>button{justify-self:start}
</style>
