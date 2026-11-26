<script setup lang="ts">
import type { YuDreamPluginSdk } from '@yudream/plugin-sdk'
import type { Integration } from '../types'
import { computed, onMounted, ref } from 'vue'
import { YdAlert, YdButton, YdCopyButton, YdDescriptions, YdLoadingOverlay, YdPageHeader, YdPageMain, YdResult } from '@yudream/components'
import { createEpayApi, errorMessage } from '../api/epay-api'
const props = defineProps<{ sdk: YuDreamPluginSdk }>()
const api = createEpayApi(props.sdk)
const data = ref<Integration | null>(null)
const loading = ref(true)
const error = ref('')
const endpoints = computed(() => data.value ? [
  { key: 'gateway', label: '网关地址', value: data.value.baseUrl },
  { key: 'submit', label: '页面支付（GET / POST）', value: data.value.submitUrl },
  { key: 'apiPay', label: 'API 下单（POST）', value: data.value.apiPayUrl },
  { key: 'query', label: '订单查询（GET / POST）', value: data.value.queryUrl },
] : [])
async function load() {
  loading.value = true
  error.value = ''
  try { data.value = await api.integration() }
  catch (e) { error.value = errorMessage(e) }
  finally { loading.value = false }
}
onMounted(load)
</script>

<template>
  <div>
    <YdPageHeader title="易支付接入" description="供外部平台调用的支付宝收款接口" />
    <YdLoadingOverlay :loading="loading">
      <YdPageMain v-if="error && !data"><YdResult status="error" title="接入信息加载失败" :description="error"><template #action><YdButton variant="outline" @click="load">重新加载</YdButton></template></YdResult></YdPageMain>
      <template v-if="data">
        <YdPageMain title="网关信息" main-class="flex flex-col gap-4">
          <YdAlert v-if="error" variant="destructive" :description="error" />
          <YdAlert title="易支付 V1 · 支付宝网页支付" description="外部订单收款后通知商户平台，不充值站内钱包。款项由支付宝直接进入已配置的收款账号。" />
          <YdDescriptions :items="endpoints" :column="1" direction="vertical" value-class="break-all">
            <template #value-gateway><div class="flex flex-wrap items-center gap-2"><code>{{ data.baseUrl }}</code><YdCopyButton :text="data.baseUrl" label="复制网关地址" /></div></template>
          </YdDescriptions>
        </YdPageMain>
        <YdPageMain title="接入步骤"><ol class="list-decimal pl-5 space-y-3">
          <li>在支付宝配置页启用网页支付，填写 AppId、收款账号 UID 与密钥，并确保站点公开地址正确。</li>
          <li>在易支付商户页创建商户，登记外部平台通知与返回地址使用的来源，保存首次显示的 PID 和密钥。</li>
          <li>外部平台选择易支付 V1，填入上述网关地址、商户 PID 和密钥，支付方式填写 <code>alipay</code>。</li>
          <li>下单提交 <code>pid、type、out_trade_no、notify_url、name、money、sign、sign_type</code>，页面支付另填 <code>return_url</code>，扩展参数可填 <code>param</code>。</li>
          <li>参数按名称 ASCII 升序排列，排除 sign、sign_type 与空值，拼接未经 URL 编码的 <code>key=value</code>，最后拼接商户密钥并计算小写 MD5。传输使用 UTF-8 表单编码。</li>
          <li>API 下单返回 <code>code=1、trade_no、payurl</code>，引导用户打开 payurl；相同商户订单号与相同内容重试会复用订单。</li>
        </ol></YdPageMain>
        <YdPageMain title="支付通知与查询" main-class="flex flex-col gap-4 break-words">
          <p>通知以 GET 请求发送到 notify_url，含商户订单号、平台订单号、金额、<code>TRADE_SUCCESS</code>、原始 param 与 MD5 签名。外部平台应验签、核对订单和金额、幂等入账，再返回纯文本 <code>success</code>。</p>
          <p>通知失败会自动重试，最多 12 次；可在订单页查看失败原因和下次重试时间。页面返回只读取已确认的支付结果，业务入账应以服务器通知或订单查询为准。</p>
          <p>回调域名若解析到自有内网服务器，须在该商户的“可信内网回调 IP”登记实际地址；仅登记域名不会放开内网访问。</p>
          <p>查询使用 <code class="break-all">api.php?act=order&amp;pid=...&amp;key=...&amp;out_trade_no=...</code>；亦支持平台 <code>trade_no</code>、<code>act=orders</code> 与 <code>act=query</code>。密钥仅用于服务端请求。</p>
          <YdAlert title="支持范围" description="支持易支付 V1 的支付宝网页收款、商户信息和订单查询；暂不支持 V2、扫码直出、微信、退款、代付、余额和结算。重置密钥后，新请求使用新密钥，已创建订单的通知保留原密钥。" />
        </YdPageMain>
      </template>
    </YdLoadingOverlay>
  </div>
</template>
