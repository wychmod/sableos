import type { ApiError } from '../api/client'
import type { KnowledgeHitView } from '../types/api'

export type KnowledgeTone = 'success' | 'failure' | 'warning' | 'neutral' | 'accent'

const BYTE_UNITS = ['B', 'KiB', 'MiB', 'GiB', 'TiB'] as const

/** 容量展示：二进制单位、最多两位小数，0 与非法值统一显示 0 B。 */
export function formatBytes(value: number | null | undefined): string {
  if (typeof value !== 'number' || !Number.isFinite(value) || value <= 0) {
    return '0 B'
  }
  let amount = value
  let unit = 0
  while (amount >= 1024 && unit < BYTE_UNITS.length - 1) {
    amount /= 1024
    unit += 1
  }
  const digits = unit === 0 || Number.isInteger(amount) ? 0 : 2
  const text = amount.toFixed(digits).replace(/\.?0+$/, '')
  return `${text} ${BYTE_UNITS[unit]}`
}

/** 索引代状态到徽标色调；未知状态保持中性，不猜测成功。 */
export function generationTone(status: string | null | undefined): KnowledgeTone {
  switch (status) {
    case 'ACTIVE':
      return 'success'
    case 'BUILDING':
    case 'READY':
      return 'warning'
    case 'FAILED':
      return 'failure'
    case 'RETIRED':
      return 'neutral'
    default:
      return 'neutral'
  }
}

/** 知识库与文档状态到徽标色调。 */
export function knowledgeStatusTone(status: string | null | undefined): KnowledgeTone {
  switch (status) {
    case 'READY':
    case 'INDEXED':
      return 'success'
    case 'INDEXING':
    case 'BUILDING':
      return 'warning'
    case 'FAILED':
      return 'failure'
    default:
      return 'neutral'
  }
}

/** 删除保护响应：HTTP 409 且 data.errorCode = KNOWLEDGE_BASE_IN_USE。 */
export function isKnowledgeBaseInUse(error: ApiError | null | undefined): boolean {
  if (!error || error.httpStatus !== 409) {
    return false
  }
  const data = error.data
  return (
    typeof data === 'object' &&
    data !== null &&
    'errorCode' in data &&
    (data as { errorCode?: unknown }).errorCode === 'KNOWLEDGE_BASE_IN_USE'
  )
}

/** 从 409 响应里取出 boundAgents；只接受字符串数组，忽略其它形状。 */
export function boundAgentsFromError(error: ApiError | null | undefined): string[] {
  if (!isKnowledgeBaseInUse(error)) {
    return []
  }
  const data = error?.data as { boundAgents?: unknown } | null | undefined
  if (!data || !Array.isArray(data.boundAgents)) {
    return []
  }
  return data.boundAgents.filter((agent): agent is string => typeof agent === 'string')
}

/** 命中片段的行区间文本；行号来自后端 1-based 定位。 */
export function formatLineRange(hit: Pick<KnowledgeHitView, 'startLine' | 'endLine'>): string {
  return `${hit.startLine}-${hit.endLine}`
}
