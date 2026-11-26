import type { ModelPolicy } from '../types'

export function copyModelPolicy(policy?: ModelPolicy, providerCode = '', modelCode = ''): ModelPolicy {
  return { providerCode: policy?.providerCode ?? providerCode, modelCode: policy?.modelCode ?? modelCode, fallbackModels: policy?.fallbackModels?.map(model => ({ ...model })) ?? [] }
}

export function validateModelPolicy(policy: ModelPolicy, label: string) {
  if (!policy.providerCode && policy.modelCode) throw new Error(`${label}请完整选择首选模型`)
  if (policy.fallbackModels.length > 10) throw new Error(`${label}备用模型最多 10 个`)
  const selected = new Set([JSON.stringify([policy.providerCode, policy.modelCode])])
  for (const model of policy.fallbackModels) {
    if (!model.providerCode || !model.modelCode) throw new Error(`${label}请完整选择每个备用模型`)
    const key = JSON.stringify([model.providerCode, model.modelCode])
    if (selected.has(key)) throw new Error(`${label}不能重复选择相同模型`)
    selected.add(key)
  }
}
