import { request } from './client'

export type Trigger = 'PRE_TOOL' | 'POST_TOOL' | 'RUN_END'
export type Action = 'RULE_VALIDATE' | 'AUDIT_LOG' | 'NOTIFY_CHANNEL'

export interface Rule {
  name: string
  description: string
  enabled: boolean
  priority: number
  timeoutMs: number
  hookPoint: Trigger
  actionType: Action
  actionConfig: Record<string, unknown>
  scope: { profileNames: string[]; toolNames: string[] }
  allowedInputFields: string[]
  allowExternalSideEffect: boolean
}

export type SavedRule = Rule & { id: string; updatedAt: string }

export const listRules = () => request<SavedRule[]>('/hooks')
export const saveRule = (rule: Rule, id?: string) =>
  request<SavedRule>(id ? '/hooks/' + encodeURIComponent(id) : '/hooks', {
    method: id ? 'PUT' : 'POST', body: rule,
  })
export const deleteRule = (id: string) =>
  request<void>('/hooks/' + encodeURIComponent(id), { method: 'DELETE' })

interface Cost {
  complete: boolean
  scope: string
  cacheUsageAssumedZero: boolean
  failedCallCount: number
  totals: { amount: string; currency: string; callCount: number }[]
  lines: { provider: string; model: string; version: string; currency: string; amount: string; callCount: number }[]
  assumptions: string[]
  gaps: { provider: string; model: string; reason: string; callCount: number; usageField: string; pricingField: string }[]
}

interface Verification {
  resumable: string
  passed: boolean
  reasonCode: string
  explanation: string
  impactScope: string
  remediation: string
  pendingVerificationCount: number
  checks: { name: string; status: string; detail: string }[]
  unconfirmedToolCalls: string[]
}

interface WorkOrder {
  workOrderId: string
  childRunId: string | null
  taskTitle: string
  targetProfileName: string
  mode: string
  status: string
  resultSummary: string | null
  errorMessage: string | null
  activeDurationMs: number
  totalTokens: number | null
}

interface Execution {
  id: number
  hookName: string
  hookPoint: Trigger
  status: string
  decision: string | null
  durationMs: number
  reason: string | null
}

export interface RunPanels {
  cost: Cost
  'resume-verification': Verification
  'work-orders': { items: WorkOrder[] }
  hooks: Execution[]
}

export function readPanel<K extends keyof RunPanels>(runId: string, section: K) {
  return request<RunPanels[K]>('/runs/' + encodeURIComponent(runId) + '/' + section)
}
