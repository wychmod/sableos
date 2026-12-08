<script setup lang="ts">
import { computed } from 'vue'
import MarkdownMessage from './MarkdownMessage.vue'
import { t } from '../i18n'
import type { RunSummaryView } from '../types/api'

export interface ToolProgress {
  toolCallId: string
  toolName: string
  state: 'running' | 'done'
  success: boolean | null
  summary: string
  durationMs: number | null
}

const props = defineProps<{
  text: string
  tools: ToolProgress[]
  status: string
  partial: boolean
  cancelling: boolean
  /** 035：终态原因；仅用于区分「自然答完」与「撞满轮数被停」，非终态时为空。 */
  terminalReason?: string
  /** 035 US3：终止明细（如重复失败时的工具调用 ID 与脱敏摘要）；仅 REPEATED_FAILURE 等诊断型原因下非空。 */
  terminalDetail?: string
  // 035：运行结束处的摘要；未拿到（审计不可用或尚未收敛）时为 null，不展示也不伪造零值。
  summary?: RunSummaryView | null
}>()

const emit = defineEmits<{
  cancel: []
}>()

const terminal = computed(() =>
  ['COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED'].includes(props.status),
)

/** 035：撞满最大轮数是 COMPLETED 终态下的另一种收尾，不能与自然答完显示成同一个词。 */
const maxIterations = computed(
  () => props.status === 'COMPLETED' && props.terminalReason === 'MAX_ITERATIONS',
)

/** 035 US3：同一只读工具连续同类失败被提前收尾，同样不能显示成「已完成」。 */
const repeatedFailure = computed(
  () => props.status === 'COMPLETED' && props.terminalReason === 'REPEATED_FAILURE',
)

const statusLabel = computed(() => {
  if (maxIterations.value) return t('达到最大轮数，已停止')
  if (repeatedFailure.value) return t('同一工具连续失败，已停止')
  if (props.status === 'COMPLETED') return t('已完成')
  if (props.status === 'FAILED') return t('失败')
  if (props.status === 'TIMED_OUT') return t('超时')
  if (props.status === 'CANCELLED') return t('已取消')
  if (props.status === 'WAITING_INPUT') return t('等待输入')
  if (props.status === 'RUNNING' || props.status === 'ACCEPTED') return t('运行中')
  return t('等待事件')
})
</script>

<template>
  <section class="run-progress" aria-live="polite">
    <header class="run-progress__head">
      <strong>{{ statusLabel }}</strong>
      <span v-if="partial" class="run-progress__partial">{{ t('输出未完成') }}</span>
      <button
        type="button"
        class="btn btn--secondary btn--sm"
        :disabled="terminal || cancelling"
        @click="emit('cancel')"
      >
        {{ cancelling ? t('正在取消') : t('取消') }}
      </button>
    </header>
    <p v-if="terminalDetail" class="run-progress__detail mono">{{ terminalDetail }}</p>
    <div v-if="text" class="run-progress__text">
      <MarkdownMessage :text="text" />
    </div>
    <ul v-if="tools.length > 0" class="run-progress__tools">
      <li v-for="tool in tools" :key="tool.toolCallId">
        <span class="mono">{{ tool.toolName }}</span>
        <span>{{ tool.state === 'running' ? t('执行中') : tool.success ? t('执行成功') : t('执行失败') }}</span>
        <span v-if="tool.durationMs !== null">{{ tool.durationMs }} ms</span>
        <span v-if="tool.summary">{{ tool.summary }}</span>
      </li>
    </ul>
    <dl v-if="summary" class="run-progress__summary">
      <div>
        <dt>{{ t('模型调用') }}</dt>
        <dd class="mono">{{ summary.llmCallCount }}</dd>
      </div>
      <div>
        <dt>{{ t('尝试') }}</dt>
        <dd class="mono">{{ summary.attemptCount }}</dd>
      </div>
      <div>
        <dt>{{ t('重试') }}</dt>
        <dd class="mono">{{ summary.retryCount }}</dd>
      </div>
      <div>
        <dt>{{ t('工具实际执行') }}</dt>
        <dd class="mono">{{ summary.toolExecutedCount }}</dd>
      </div>
      <div>
        <dt>{{ t('执行前拒绝') }}</dt>
        <dd class="mono">{{ summary.toolDeniedCount }}</dd>
      </div>
    </dl>
  </section>
</template>

<style scoped>
.run-progress {
  margin: 0 0 12px;
  padding: 12px;
  border: 1px solid var(--line, #d7d2c8);
  border-radius: 12px;
  background: var(--bg-raised, #fff);
}

.run-progress__head {
  display: flex;
  gap: 8px;
  align-items: center;
}

.run-progress__partial {
  color: var(--danger, #9a3412);
}

.run-progress__text {
  margin: 8px 0 0;
}

.run-progress__tools {
  margin: 8px 0 0;
  padding-left: 18px;
}

.run-progress__tools li {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.run-progress__summary {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin: 12px 0 0;
  padding: 8px 0 0;
  border-top: 1px solid var(--line, #d7d2c8);
}

.run-progress__detail {
  margin: 8px 0 0;
  padding: 6px 8px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--muted, #6b655c);
  background: var(--surface-sunken, rgba(0, 0, 0, 0.03));
  border-radius: 4px;
  word-break: break-word;
}

.run-progress__summary dt {
  font-size: 12px;
  color: var(--muted, #6b655c);
}

.run-progress__summary dd {
  margin: 2px 0 0;
  font-weight: 600;
}
</style>
