import { ref, shallowRef } from 'vue'
import { normalizeError, type ApiError } from '../api/client'
import { getWaitingRun, listRunInteractions, respondInteraction } from '../api/endpoints'
import { pushToast } from './useUiFeedback'
import { t } from '../i18n'
import type {
  InteractionQuestionPayload,
  InteractionRespondPayload,
  InteractionRespondView,
  InteractionType,
  RunEvent,
  RunInteractionView,
} from '../types/api'

function stringOrNull(value: unknown): string | null {
  return typeof value === 'string' && value.length > 0 ? value : null
}

function stringList(value: unknown): string[] {
  return Array.isArray(value)
    ? value.filter((item): item is string => typeof item === 'string')
    : []
}

/** 三态布尔：缺键与 false 严格区分（预览没截断 vs 不知道有没有截断）。 */
function booleanOrNull(value: unknown): boolean | null {
  return typeof value === 'boolean' ? value : null
}

/**
 * RUN_WAITING 事件只带展示所需字段，没有 status / createdAt。
 * 字段够用时直接拼出卡片，省一次往返；缺 requestId 或类型时返回 null，交给接口兜底。
 */
function interactionFromEvent(event: RunEvent): RunInteractionView | null {
  const payload = event.payload
  const requestId = stringOrNull(payload.requestId)
  const type = stringOrNull(payload.interactionType)
  if (!requestId || (type !== 'QUESTION' && type !== 'APPROVAL')) {
    return null
  }
  let question: InteractionQuestionPayload | null = null
  if (type === 'QUESTION') {
    const prompt = stringOrNull(payload.prompt)
    if (!prompt) {
      return null
    }
    question = {
      prompt,
      options: stringList(payload.options),
      allowNote: payload.allowNote !== false,
    }
  }
  return {
    requestId,
    runId: event.runId,
    sessionId: event.sessionId,
    interactionType: type as InteractionType,
    status: 'PENDING',
    initiatorPrincipalId: null,
    toolCallId: stringOrNull(payload.toolCallId),
    toolName: stringOrNull(payload.toolName),
    logicalTarget: stringOrNull(payload.logicalTarget),
    resolvedTarget: stringOrNull(payload.resolvedTarget),
    targetVersion: stringOrNull(payload.targetVersion),
    paramsHash: stringOrNull(payload.paramsHash),
    paramsSummary: stringOrNull(payload.paramsSummary),
    question,
    decidedByPrincipalId: null,
    decisionNote: null,
    decidedAt: null,
    executionPhase: null,
    executionOutcome: null,
    executionToolInvocationId: null,
    invalidationReason: null,
    expiresAt: stringOrNull(payload.expiresAt),
    createdAt: new Date().toISOString(),
    // 042：RUN_WAITING 负载里带了预览就直接用，省一次往返；没有就交给 listRunInteractions 兜底。
    diffPreview: stringOrNull(payload.diffPreview),
    diffPreviewTruncated: booleanOrNull(payload.diffPreviewTruncated),
    diffPreviewRedacted: booleanOrNull(payload.diffPreviewRedacted),
    diffFingerprint: stringOrNull(payload.diffFingerprint),
  }
}

/**
 * 等待交互的共享状态：抽屉开关、当前请求、提交与刷新。
 *
 * <p>SSE 的 RUN_WAITING 与刷新后的 `/waiting` 对账都收敛到这里，避免会话页和 Agent 详情页各写一份。
 */
export function useRunInteractions() {
  const activeInteraction = shallowRef<RunInteractionView | null>(null)
  const drawerOpen = ref(false)
  const submitting = ref(false)
  const error = shallowRef<ApiError | null>(null)
  let lastRunId = ''

  function open(interaction: RunInteractionView): void {
    activeInteraction.value = interaction
    drawerOpen.value = true
    error.value = null
    lastRunId = interaction.runId
  }

  function close(): void {
    drawerOpen.value = false
    error.value = null
  }

  function reopen(): void {
    if (activeInteraction.value) {
      drawerOpen.value = true
    }
  }

  function clear(): void {
    drawerOpen.value = false
    activeInteraction.value = null
    error.value = null
    lastRunId = ''
  }

  async function loadLatestPending(
    runId: string,
    requestId?: string,
  ): Promise<RunInteractionView | null> {
    const list = await listRunInteractions(runId)
    const pending = list.filter((item) => item.status === 'PENDING')
    if (requestId) {
      const matched = pending.find((item) => item.requestId === requestId)
      if (matched) {
        return matched
      }
    }
    return pending.length > 0 ? pending[pending.length - 1] ?? null : null
  }

  /** 刷新后按会话重建等待卡片；失败时静默，不打断页面加载。 */
  async function restore(sessionId: string): Promise<RunInteractionView | null> {
    try {
      const waiting = await getWaitingRun(sessionId)
      if (!waiting) {
        return null
      }
      const interaction = await loadLatestPending(waiting.runId, waiting.requestId)
      if (interaction) {
        open(interaction)
      }
      return interaction
    } catch {
      return null
    }
  }

  /** 处理 RUN_WAITING：优先用事件负载，字段不足时回查该运行的最新 PENDING。 */
  async function handleWaitingEvent(event: RunEvent): Promise<RunInteractionView | null> {
    const candidate = interactionFromEvent(event)
    if (candidate) {
      open(candidate)
      return candidate
    }
    try {
      const interaction = await loadLatestPending(event.runId)
      if (interaction) {
        open(interaction)
      }
      return interaction
    } catch {
      return null
    }
  }

  async function submit(payload: InteractionRespondPayload): Promise<InteractionRespondView | null> {
    const current = activeInteraction.value
    if (!current || submitting.value) {
      return null
    }
    submitting.value = true
    error.value = null
    try {
      const result = await respondInteraction(current.requestId, payload)
      clear()
      pushToast(t('交互决定已提交'), 'success')
      return result
    } catch (submitError) {
      error.value = normalizeError(submitError)
      return null
    } finally {
      submitting.value = false
    }
  }

  /** 409 / 404 后重新对账：仍有 PENDING 就刷新卡片，否则关闭。 */
  async function refresh(): Promise<void> {
    const runId = activeInteraction.value?.runId ?? lastRunId
    if (!runId) {
      return
    }
    try {
      const interaction = await loadLatestPending(runId, activeInteraction.value?.requestId)
      if (interaction) {
        activeInteraction.value = interaction
        drawerOpen.value = true
        error.value = null
      } else {
        clear()
        pushToast(t('该等待请求已结束'), 'info')
      }
    } catch (refreshError) {
      error.value = normalizeError(refreshError)
    }
  }

  return {
    activeInteraction,
    drawerOpen,
    submitting,
    error,
    open,
    close,
    reopen,
    clear,
    restore,
    handleWaitingEvent,
    submit,
    refresh,
  }
}
