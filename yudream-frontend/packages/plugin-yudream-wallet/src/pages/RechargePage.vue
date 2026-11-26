<script setup lang="ts">
import type { YdFormRule } from '@yudream/components'
import type { WalletPluginModel } from '../composables/useWalletPlugin'
import { computed } from 'vue'
import { YdAlert, YdButton, YdDescriptions, YdEmpty, YdForm, YdFormItem, YdIcon, YdLoadingOverlay, YdNumberField, YdPageHeader, YdPageMain, YdRadioGroup, YdResult, YdSelect, YdTextarea } from '@yudream/components'
import { rechargeAmountError } from '../utils/recharge'

const props = defineProps<{ model: WalletPluginModel }>()
const channelOptions = computed(() => props.model.paymentChannels.map(item => ({ label: item.name, value: item.code, description: item.description })))
const assetOptions = computed(() => props.model.rechargeableAssets.map(item => ({ label: `${item.name} (${item.code})`, value: item.code })))
const amount = computed({
  get: () => props.model.rechargeForm.payAmount ? Number(props.model.rechargeForm.payAmount) : Number.NaN,
  set: (value: number) => { props.model.rechargeForm.payAmount = Number.isFinite(value) ? String(value) : '' },
})
const amountRule: YdFormRule<string> = {
  validator: (value, callback) => callback(rechargeAmountError(value || '', props.model.selectedRechargeRule, props.model.selectedRechargeAsset?.scale) || undefined),
}
const limitText = computed(() => {
  const rule = props.model.selectedRechargeRule
  const minimum = Number(rule?.minPayAmount || 0)
  const maximum = Number(rule?.maxPayAmount || 0)
  return maximum > 0 ? `单笔 ${minimum > 0 ? minimum : '0.01'}～${maximum} 元` : minimum > 0 ? `单笔最低 ${minimum} 元` : '支持小数点后 2 位，单位：元'
})
const quickAmounts = computed(() => [10, 30, 50, 100].filter(value => !rechargeAmountError(String(value), props.model.selectedRechargeRule, props.model.selectedRechargeAsset?.scale)))
const summary = computed(() => [
  { label: '充值账号', value: props.model.accountName },
  { label: '当前余额', value: `${props.model.formatAmount(props.model.balanceOf(props.model.rechargeForm.assetCode), props.model.rechargeForm.assetCode)} ${props.model.rechargeForm.assetCode}` },
  { label: '兑换比例', value: `1 元 = ${props.model.selectedRechargeRule?.ratio ?? 1} ${props.model.rechargeForm.assetCode}` },
])
const orderSummary = computed(() => {
  const order = props.model.rechargeResult
  return order ? [
    { label: '订单号', value: order.outTradeNo },
    { label: '支付金额', value: `${order.payAmount} 元` },
    { label: '到账金额', value: `${order.walletAmount} ${order.assetCode}` },
    { label: '创建时间', value: props.model.formatTime(order.createdAt) },
  ] : []
})
</script>

<template>
  <div class="wallet-recharge-page">
    <YdPageHeader title="钱包充值" description="选择到账资产与充值金额，确认后前往支付" class="mb-0" />
    <YdPageMain>
      <YdLoadingOverlay :loading="model.loading" text="正在加载充值信息">
        <YdResult v-if="model.loadError && !model.rechargeOptions" status="error" title="充值信息加载失败" :description="model.loadError">
          <YdButton variant="outline" @click="model.load('recharge')">重新加载</YdButton>
        </YdResult>
        <YdEmpty v-else-if="!model.hasRecharge && !model.loading" title="暂时无法充值" description="当前没有可用的网页支付渠道或到账资产，请稍后重试。">
          <YdButton variant="outline" @click="model.load('recharge')">重新加载</YdButton>
        </YdEmpty>
        <div v-else class="wallet-recharge-content">
          <YdAlert v-if="model.loadError" title="刷新失败" variant="destructive">
            <p>{{ model.loadError }}</p>
            <YdButton variant="outline" @click="model.load('recharge')">重试</YdButton>
          </YdAlert>
          <div class="wallet-recharge-layout">
            <YdForm :model="model.rechargeForm" :disabled="model.saving" layout="vertical" @submit-success="model.submitRecharge">
              <YdFormItem v-slot="{ fieldProps }" field="channelCode" label="支付方式" :rules="[{ required: true, message: '请选择支付方式' }]">
                <YdRadioGroup v-model="model.rechargeForm.channelCode" v-bind="fieldProps" :options="channelOptions" />
              </YdFormItem>
              <YdFormItem v-slot="{ fieldProps }" field="assetCode" label="到账资产" :rules="[{ required: true, message: '请选择到账资产' }]">
                <YdSelect v-model="model.rechargeForm.assetCode" v-bind="fieldProps" :options="assetOptions" placeholder="请选择到账资产" class="w-full" />
              </YdFormItem>
              <YdFormItem v-slot="{ fieldProps }" field="payAmount" label="充值金额（元）" :rules="[{ required: true, message: '请输入充值金额' }, amountRule]" :extra="limitText">
                <div class="wallet-recharge-amount">
                  <YdNumberField v-model="amount" v-bind="fieldProps" :min="0" :step="0.01" class="w-full" />
                  <div v-if="quickAmounts.length" class="wallet-recharge-presets" aria-label="常用充值金额">
                    <YdButton v-for="value in quickAmounts" :key="value" type="button" :disabled="model.saving" :variant="amount === value ? 'secondary' : 'outline'" @click="amount = value">{{ value }} 元</YdButton>
                  </div>
                </div>
              </YdFormItem>
              <YdFormItem v-slot="{ fieldProps }" field="remark" label="备注" extra="选填，用于标记本次充值。">
                <YdTextarea v-model="model.rechargeForm.remark" v-bind="fieldProps" placeholder="例如：账户充值" />
              </YdFormItem>
              <YdAlert v-if="model.rechargeError" title="充值未完成" :description="model.rechargeError" variant="destructive" class="mb-4" />
              <YdButton :loading="model.saving" :disabled="!model.hasRecharge" type="submit" class="wallet-recharge-submit">
                {{ model.saving ? '正在创建订单…' : '前往支付' }}<YdIcon name="morph:arrow-up-right" />
              </YdButton>
            </YdForm>
            <aside class="wallet-recharge-summary" aria-label="充值摘要">
              <span class="wallet-recharge-muted">预计到账</span>
              <div class="wallet-recharge-total" aria-live="polite">
                <strong>{{ model.estimatedWalletAmount }}</strong>
                <span>{{ model.selectedRechargeAsset?.name || model.rechargeForm.assetCode }}</span>
              </div>
              <YdDescriptions :items="summary" :column="1" size="sm" />
              <p class="wallet-recharge-muted">支付成功后余额自动到账，可返回钱包查看余额与流水。</p>
            </aside>
          </div>
          <section v-if="model.rechargeResult" class="wallet-recharge-order" aria-label="最近创建的充值订单">
            <YdAlert title="订单已创建，请完成支付" description="如果未自动打开支付页面，可继续支付此订单。到账结果请查看钱包余额与流水。" />
            <YdDescriptions :items="orderSummary" :column="2" size="sm" class="mt-3" />
            <div class="wallet-recharge-presets mt-3">
              <YdButton :disabled="model.saving" @click="model.continueRecharge">继续支付此订单<YdIcon name="morph:arrow-up-right" /></YdButton>
              <YdButton variant="outline" :disabled="model.saving" @click="model.load('recharge')">刷新余额</YdButton>
            </div>
          </section>
        </div>
      </YdLoadingOverlay>
    </YdPageMain>
  </div>
</template>

<style scoped>
.wallet-recharge-content { max-width: 960px; margin: 0 auto; }
.wallet-recharge-layout { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr); gap: 40px; padding: 12px; }
.wallet-recharge-amount { display: grid; width: 100%; gap: 12px; }
.wallet-recharge-presets { display: flex; flex-wrap: wrap; gap: 8px; }
.wallet-recharge-summary { align-self: start; min-width: 0; padding-left: 28px; border-left: 1px solid var(--color-border-2); }
.wallet-recharge-total { display: flex; flex-wrap: wrap; align-items: baseline; gap: 8px; margin: 8px 0 20px; overflow-wrap: anywhere; }
.wallet-recharge-total strong { color: var(--color-text-1); font-size: 36px; line-height: 1.2; font-variant-numeric: tabular-nums; }
.wallet-recharge-total span, .wallet-recharge-muted { color: var(--color-text-3); font-size: 13px; line-height: 1.7; }
.wallet-recharge-order { padding: 24px 12px 12px; border-top: 1px solid var(--color-border-2); overflow-wrap: anywhere; }
@media (max-width: 767px) {
  .wallet-recharge-layout { grid-template-columns: minmax(0, 1fr); gap: 24px; padding: 0; }
  .wallet-recharge-summary { padding: 20px 0 0; border-left: 0; border-top: 1px solid var(--color-border-2); }
  .wallet-recharge-submit { width: 100%; }
  .wallet-recharge-order { margin-top: 20px; padding: 20px 0 0; }
}
</style>
