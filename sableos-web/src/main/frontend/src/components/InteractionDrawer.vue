<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import AppIcon from './AppIcon.vue'
import StatusChip from './StatusChip.vue'
import type { ApiError } from '../api/client'
import { t } from '../i18n'
import type {
  InteractionQuestionPayload,
  InteractionRespondPayload,
  RunInteractionView,
} from '../types/api'

const props = defineProps<{
  open: boolean
  interaction: RunInteractionView | null
  submitting: boolean
  error: ApiError | null
}>()

const emit = defineEmits<{
  close: []
  submit: [payload: InteractionRespondPayload]
  refresh: []
}>()

const dialog = ref<HTMLDialogElement | null>(null)
const selectedOption = ref('')
const answerText = ref('')
const note = ref('')
const now = ref(Date.now())
let ticker: number | undefined

const isQuestion = computed(() => props.interaction?.interactionType === 'QUESTION')
const conflict = computed(
  () => props.error?.httpStatus === 409 || props.error?.httpStatus === 404,
)

const questionPayload = computed<InteractionQuestionPayload | null>(() => {
  const question = props.interaction?.question
  if (!question) return null
  return {
    prompt: typeof question.prompt === 'string' ? question.prompt : undefined,
    options: Array.isArray(question.options)
      ? question.options.filter((item): item is string => typeof item === 'string')
      : [],
    allowNote: question.allowNote !== false,
    noteLabel: typeof question.noteLabel === 'string' ? question.noteLabel : undefined,
  }
})

const options = computed(() => questionPayload.value?.options ?? [])
const showQuestionNote = computed(() => questionPayload.value?.allowNote !== false)

/**
 * 042：审批的 diff 预览。只做「按行首字符分类 + 文本渲染」，**不用 v-html**——
 * 预览正文来自模型生成的工具参数，把它当 HTML 插入等于让模型直接写页面。
 */
interface DiffLine {
  kind: 'add' | 'remove' | 'meta' | 'context'
  text: string
}

const diffPreview = computed<string | null>(() => {
  const raw = props.interaction?.diffPreview
  return typeof raw === 'string' && raw.length > 0 ? raw : null
})

const diffLines = computed<DiffLine[]>(() => {
  const raw = diffPreview.value
  if (!raw) return []
  // 去掉末尾换行再切：否则最后一行永远是空的占位行。
  const normalized = raw.endsWith('\n') ? raw.slice(0, -1) : raw
  return normalized.split('\n').map((line) => {
    if (line.startsWith('+++') || line.startsWith('---')) {
      return { kind: 'meta', text: line }
    }
    if (line.startsWith('@@')) {
      return { kind: 'meta', text: line }
    }
    if (line.startsWith('+')) {
      return { kind: 'add', text: line }
    }
    if (line.startsWith('-')) {
      return { kind: 'remove', text: line }
    }
    return { kind: 'context', text: line }
  })
})

const diffTruncated = computed(() => props.interaction?.diffPreviewTruncated === true)
const diffRedacted = computed(() => props.interaction?.diffPreviewRedacted === true)
const questionPrompt = computed(
  () => questionPayload.value?.prompt || t('Agent 正在等待你的答复'),
)
const noteLabel = computed(() =>
  isQuestion.value
    ? questionPayload.value?.noteLabel || t('备注（可选）')
    : t('备注（可选，会记录到审批结果）'),
)

const expiresAtMs = computed(() => {
  const raw = props.interaction?.expiresAt
  if (!raw) return null
  const parsed = Date.parse(raw)
  return Number.isFinite(parsed) ? parsed : null
})
const remainingMs = computed(() =>
  expiresAtMs.value === null ? null : expiresAtMs.value - now.value,
)
const expired = computed(() => remainingMs.value !== null && remainingMs.value <= 0)
const countdownLabel = computed(() => {
  const remaining = remainingMs.value
  if (remaining === null) return t('无过期时间')
  if (remaining <= 0) return t('已过期')
  const totalSeconds = Math.ceil(remaining / 1000)
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = String(totalSeconds % 60).padStart(2, '0')
  return t('剩余 {minutes}:{seconds}', { minutes, seconds })
})

const typeLabel = computed(() =>
  isQuestion.value ? t('问题') : t('审批请求'),
)
const typeTone = computed(() => (isQuestion.value ? 'accent' : 'warning'))

const canSubmitQuestion = computed(
  () =>
    !props.submitting &&
    !expired.value &&
    !conflict.value &&
    (selectedOption.value.trim().length > 0 || answerText.value.trim().length > 0),
)
const canDecide = computed(() => !props.submitting && !expired.value && !conflict.value)

watch(
  () => props.open,
  async (open) => {
    await nextTick()
    if (!dialog.value) return
    if (open && !dialog.value.open) {
      dialog.value.showModal()
    } else if (!open && dialog.value.open) {
      dialog.value.close()
    }
  },
  { immediate: true, flush: 'post' },
)

watch(
  () => props.interaction?.requestId,
  () => {
    selectedOption.value = ''
    answerText.value = ''
    note.value = ''
  },
)

function stopTicker(): void {
  if (ticker !== undefined) {
    window.clearInterval(ticker)
    ticker = undefined
  }
}

function startTicker(): void {
  stopTicker()
  now.value = Date.now()
  ticker = window.setInterval(() => {
    now.value = Date.now()
  }, 1000)
}

watch(
  () => [props.open, props.interaction?.requestId] as const,
  ([open]) => {
    if (open) {
      startTicker()
    } else {
      stopTicker()
    }
  },
  { immediate: true },
)

onBeforeUnmount(stopTicker)

function requestClose(): void {
  if (!props.submitting) {
    emit('close')
  }
}

function onBackdrop(event: MouseEvent): void {
  if (event.target === dialog.value) {
    requestClose()
  }
}

function chooseOption(option: string): void {
  selectedOption.value = option
  answerText.value = ''
}

function submitQuestion(): void {
  if (!canSubmitQuestion.value) return
  const payload: InteractionRespondPayload = { decision: 'ANSWER' }
  const option = selectedOption.value.trim()
  const answer = answerText.value.trim()
  if (option) payload.selectedOption = option
  if (answer) payload.answerText = answer
  const trimmedNote = note.value.trim()
  if (trimmedNote) payload.note = trimmedNote
  emit('submit', payload)
}

function submitDecision(decision: 'APPROVE' | 'DENY'): void {
  if (!canDecide.value) return
  const payload: InteractionRespondPayload = { decision }
  const trimmedNote = note.value.trim()
  if (trimmedNote) payload.note = trimmedNote
  emit('submit', payload)
}

function handleKeydown(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key === 'Enter' && isQuestion.value) {
    event.preventDefault()
    submitQuestion()
  }
}
</script>

<template>
  <dialog
    ref="dialog"
    class="interaction-drawer"
    aria-labelledby="interaction-drawer-title"
    @cancel.prevent="requestClose"
    @click="onBackdrop"
  >
    <div class="interaction-drawer__head">
      <div>
        <div class="eyebrow">Interaction request / 022</div>
        <h2 id="interaction-drawer-title" class="interaction-drawer__title">
          {{ isQuestion ? t('等待你的答复') : t('等待审批') }}
        </h2>
      </div>
      <button
        type="button"
        class="icon-button"
        :aria-label="t('关闭等待卡片')"
        :disabled="submitting"
        @click="requestClose"
      >
        <AppIcon name="close" size="16" />
      </button>
    </div>

    <div v-if="interaction" class="interaction-drawer__body" @keydown="handleKeydown">
      <div class="interaction-meta">
        <StatusChip :label="typeLabel" :tone="typeTone" />
        <StatusChip v-if="interaction.status !== 'PENDING'" :label="interaction.status" tone="neutral" />
        <span class="interaction-expiry" :class="{ 'interaction-expiry--expired': expired }">
          <AppIcon name="clock" size="13" />
          {{ countdownLabel }}
        </span>
      </div>

      <div v-if="expired" class="inline-alert inline-alert--warning">
        <AppIcon name="clock" size="15" />
        <span>{{ t('该请求已过期，无法再提交。') }}</span>
        <button type="button" class="inline-alert__action" @click="emit('refresh')">
          {{ t('刷新') }}
        </button>
      </div>

      <div v-if="error" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="15" />
        <span>
          {{ error.message }}
          <span class="inline-alert__trace">traceId: {{ error.traceId || '—' }}</span>
        </span>
      </div>
      <div v-if="error" class="interaction-error-actions">
        <button type="button" class="btn btn--secondary btn--sm" @click="emit('refresh')">
          <AppIcon name="refresh" size="13" />
          {{ t('刷新等待状态') }}
        </button>
        <button type="button" class="btn btn--ghost btn--sm" @click="emit('close')">
          {{ t('关闭') }}
        </button>
      </div>

      <!-- QUESTION -->
      <form v-if="isQuestion" class="interaction-form" @submit.prevent="submitQuestion">
        <p class="interaction-prompt">{{ questionPrompt }}</p>

        <div
          v-if="options.length > 0"
          class="option-list"
          role="radiogroup"
          :aria-label="t('可选答复')"
        >
          <button
            v-for="option in options"
            :key="option"
            type="button"
            class="option-item"
            :class="{ 'option-item--selected': selectedOption === option }"
            role="radio"
            :aria-checked="selectedOption === option"
            :disabled="submitting || expired || conflict"
            @click="chooseOption(option)"
          >
            <span class="option-item__mark" aria-hidden="true" />
            <span class="option-item__text">{{ option }}</span>
          </button>
        </div>

        <div class="form-field">
          <label class="form-label" for="interaction-answer">{{ t('自由回答') }}</label>
          <textarea
            id="interaction-answer"
            v-model="answerText"
            class="textarea interaction-textarea"
            :placeholder="
              options.length > 0 ? t('也可以直接输入自定义答复…') : t('输入你的答复…')
            "
            :disabled="submitting || expired || conflict"
            @input="selectedOption = ''"
          />
        </div>

        <div v-if="showQuestionNote" class="form-field">
          <label class="form-label" for="interaction-question-note">{{ noteLabel }}</label>
          <textarea
            id="interaction-question-note"
            v-model="note"
            class="textarea interaction-textarea interaction-textarea--note"
            :disabled="submitting || expired || conflict"
          />
        </div>

        <div class="interaction-actions">
          <button
            type="button"
            class="btn btn--secondary"
            :disabled="submitting"
            @click="requestClose"
          >
            {{ t('关闭') }}
          </button>
          <button type="submit" class="btn btn--primary" :disabled="!canSubmitQuestion">
            <AppIcon name="send" size="14" />
            {{ submitting ? t('提交中…') : t('提交答复') }}
          </button>
        </div>
      </form>

      <!-- APPROVAL -->
      <form v-else class="interaction-form" @submit.prevent="submitDecision('APPROVE')">
        <dl class="interaction-facts">
          <div>
            <dt>{{ t('工具') }}</dt>
            <dd class="mono">{{ interaction.toolName || '—' }}</dd>
          </div>
          <div>
            <dt>{{ t('参数摘要') }}</dt>
            <dd>{{ interaction.paramsSummary || t('（无参数摘要）') }}</dd>
          </div>
        </dl>

        <div class="interaction-target">
          <span class="interaction-target__label">{{ t('逻辑目标 → 实际目标') }}</span>
          <div class="interaction-target__value">
            <span class="mono">{{ interaction.logicalTarget || '—' }}</span>
            <AppIcon name="arrow-right" size="12" />
            <span class="mono">{{ interaction.resolvedTarget || '—' }}</span>
          </div>
        </div>

        <!-- 042：批准前看得见增删行。文本节点逐行渲染，禁 v-html。 -->
        <section v-if="diffPreview" class="interaction-diff" aria-label="变更预览">
          <div class="interaction-diff__head">
            <span class="interaction-diff__title">{{ t('变更预览') }}</span>
            <span v-if="diffRedacted" class="interaction-diff__badge interaction-diff__badge--warn">
              {{ t('敏感值已隐藏') }}
            </span>
            <span v-if="diffTruncated" class="interaction-diff__badge">
              {{ t('预览已截断') }}
            </span>
          </div>
          <pre class="interaction-diff__body"><code><span
            v-for="(line, index) in diffLines"
            :key="index"
            class="interaction-diff__line"
            :class="`interaction-diff__line--${line.kind}`"
          >{{ line.text }}</span></code></pre>
          <p v-if="interaction.diffFingerprint" class="interaction-diff__fingerprint">
            <span>{{ t('变更指纹') }}</span>
            <span class="mono">{{ interaction.diffFingerprint }}</span>
          </p>
        </section>

        <details class="interaction-details">
          <summary>{{ t('查看版本与参数指纹') }}</summary>
          <dl class="interaction-detail-grid">
            <div>
              <dt>{{ t('目标版本') }}</dt>
              <dd class="mono">{{ interaction.targetVersion || '—' }}</dd>
            </div>
            <div>
              <dt>{{ t('参数指纹') }}</dt>
              <dd class="mono">{{ interaction.paramsHash || '—' }}</dd>
            </div>
            <div v-if="interaction.toolCallId">
              <dt>toolCallId</dt>
              <dd class="mono">{{ interaction.toolCallId }}</dd>
            </div>
          </dl>
        </details>

        <div class="form-field">
          <label class="form-label" for="interaction-approval-note">{{ noteLabel }}</label>
          <textarea
            id="interaction-approval-note"
            v-model="note"
            class="textarea interaction-textarea interaction-textarea--note"
            :disabled="submitting || expired || conflict"
          />
        </div>

        <div class="interaction-actions">
          <button
            type="button"
            class="btn btn--secondary"
            :disabled="submitting"
            @click="requestClose"
          >
            {{ t('关闭') }}
          </button>
          <button
            type="button"
            class="btn btn--danger"
            :disabled="!canDecide"
            @click="submitDecision('DENY')"
          >
            {{ t('拒绝') }}
          </button>
          <button
            type="submit"
            class="btn btn--primary"
            :disabled="!canDecide"
          >
            <AppIcon name="check" size="14" />
            {{ submitting ? t('提交中…') : t('批准') }}
          </button>
        </div>
      </form>
    </div>
  </dialog>
</template>

<style scoped>
.interaction-drawer {
  width: min(540px, 100vw);
  max-width: 540px;
  height: 100vh;
  max-height: 100vh;
  margin: 0 0 0 auto;
  padding: 0;
  overflow-y: auto;
  border: 0;
  border-left: 1px solid var(--border-strong);
  border-radius: 0;
  background: #0b0b0b;
  color: var(--text);
  box-shadow: var(--shadow-overlay);
}

.interaction-drawer::backdrop {
  background: rgba(0, 0, 0, 0.62);
}

.interaction-drawer__head {
  position: sticky;
  z-index: 1;
  top: 0;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-5);
  border-bottom: 1px solid var(--border);
  background: #0b0b0b;
}

.interaction-drawer__title {
  margin-top: 2px;
  font-size: var(--fs-20);
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: var(--lh-28);
}

.interaction-drawer__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: var(--space-5);
}

.interaction-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.interaction-expiry {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: auto;
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--fs-11);
  white-space: nowrap;
}

.interaction-expiry--expired {
  color: #fca5a5;
}

.interaction-error-actions {
  display: flex;
  gap: var(--space-2);
}

.interaction-form {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.interaction-prompt {
  color: var(--text);
  font-size: var(--fs-14);
  line-height: var(--lh-22);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.option-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.option-item {
  display: flex;
  width: 100%;
  align-items: flex-start;
  gap: var(--space-3);
  padding: 9px 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--radius-sm);
  background: #080808;
  color: var(--text-secondary);
  cursor: pointer;
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  text-align: left;
  transition:
    border-color var(--duration-fast) var(--ease-out),
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.option-item:hover:not(:disabled) {
  border-color: #484848;
  color: var(--text);
}

.option-item--selected {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--text);
}

.option-item:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.option-item__mark {
  width: 12px;
  height: 12px;
  flex: 0 0 auto;
  margin-top: 4px;
  border: 1px solid var(--border-strong);
  border-radius: 50%;
  background: transparent;
}

.option-item--selected .option-item__mark {
  border-color: var(--accent);
  box-shadow: inset 0 0 0 3px #080808;
  background: var(--accent);
}

.option-item__text {
  min-width: 0;
  overflow-wrap: anywhere;
}

.interaction-textarea {
  min-height: 84px;
}

.interaction-textarea--note {
  min-height: 64px;
}

.interaction-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel);
}

.interaction-facts dt,
.interaction-detail-grid dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.interaction-facts dd,
.interaction-detail-grid dd {
  margin-top: 2px;
  color: var(--text-secondary);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.interaction-target {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.interaction-target__label {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.interaction-target__value {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  color: var(--accent);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.interaction-target__value .mono {
  color: var(--text-secondary);
}

/* 042：diff 预览。等宽、可滚动；增删行只靠左侧色条与文字色区分，不引入图标依赖。 */
.interaction-diff {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.interaction-diff__head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.interaction-diff__title {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.interaction-diff__badge {
  padding: 1px 6px;
  border: 1px solid var(--border-strong);
  border-radius: 999px;
  color: var(--text-secondary);
  font-size: 10px;
  white-space: nowrap;
}

.interaction-diff__badge--warn {
  border-color: #7c4a12;
  color: #f0b46c;
}

.interaction-diff__body {
  max-height: 260px;
  margin: 0;
  padding: var(--space-2) 0;
  overflow: auto;
  border-radius: var(--radius-sm);
  background: #040404;
  font-family: var(--font-mono);
  font-size: var(--fs-11);
  line-height: 1.5;
}

.interaction-diff__line {
  display: block;
  padding: 0 var(--space-2);
  white-space: pre;
  /* 行内换行不折行：diff 的对齐信息在行首，折行会让看不出来哪条是增删。 */
}

.interaction-diff__line--add {
  border-left: 2px solid #2f7d4f;
  background: rgba(47, 125, 79, 0.14);
  color: #8fd6a8;
}

.interaction-diff__line--remove {
  border-left: 2px solid #8f3a3a;
  background: rgba(143, 58, 58, 0.14);
  color: #f0a0a0;
}

.interaction-diff__line--meta {
  border-left: 2px solid transparent;
  color: var(--text-faint);
}

.interaction-diff__line--context {
  border-left: 2px solid transparent;
  color: var(--text-secondary);
}

.interaction-diff__fingerprint {
  display: flex;
  align-items: baseline;
  gap: 6px;
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.interaction-diff__fingerprint .mono {
  color: var(--text-secondary);
}

.interaction-details summary {
  color: var(--text-secondary);
  font-size: var(--fs-12);
  cursor: pointer;
}

.interaction-detail-grid {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  margin-top: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: #080808;
}

.interaction-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-2);
  padding-top: var(--space-2);
  border-top: 1px solid var(--border);
}

@media (max-width: 480px) {
  .interaction-drawer {
    width: 100vw;
    max-width: none;
  }

  .interaction-actions {
    flex-wrap: wrap;
  }
}
</style>
