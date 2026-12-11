<script setup lang="ts">
import { computed } from 'vue'
import MarkdownMessage from './MarkdownMessage.vue'
import { t } from '../i18n'
import type { RunSummaryView } from '../types/api'

/** 单条输出通道的累积状态（049 / N-3）。 */
export interface ToolOutputChannel {
  /** 该通道已收到的文本，页面上限内只保留最后一段。 */
  text: string
  /** 该通道是否已达上限（后端只发一次提示；页面裁剪也会置位）。 */
  truncated: boolean
}

/**
 * 045 / 049：一次工具调用两路实时输出的累积状态。
 *
 * <p><b>为什么按通道分开存</b>：FR-017 要求「每通道最多保留最后 4096 字符」。两路拼进同一个字符串时，
 * 一条刷屏的 stdout 会把 stderr 整个挤掉，而且渲染后读者分不清哪行是错误输出。
 */
export interface ToolOutputState {
  stdout: ToolOutputChannel
  stderr: ToolOutputChannel
}

export interface ToolProgress {
  toolCallId: string
  toolName: string
  state: 'running' | 'done'
  success: boolean | null
  summary: string
  durationMs: number | null
  /** 041：后端摘要被截断（TOOL_FINISHED.truncated）；与工具成败无关。 */
  truncated?: boolean
  /** 041：审批结论（APPROVED / DENIED）；非交互工具为 null。 */
  decisionStatus?: string | null
  /** 045 / 049：工具执行过程中的增量输出，按 stdout / stderr 分通道累积。 */
  output?: ToolOutputState
}

/**
 * 041：非终态的运行阶段。
 *
 * <p>只描述「此刻在等什么」，不描述结果——终态由 status 标签接管，两者同时存在时以 status 为准。
 * 空串表示尚未收到能判断阶段的事件。
 */
export type RunStage =
  | ''
  | 'MODEL_REQUESTED'
  | 'TOOL_RUNNING'
  | 'WAITING_APPROVAL'
  | 'WAITING_INPUT'
  | 'APPROVED_EXECUTING'
  | 'DENIED'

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
  /** 041：当前阶段；终态时不再展示。 */
  stage?: RunStage
  /**
   * 041：正文是否由本面板渲染。
   *
   * <p>运行结束后若本次回答已载入会话历史，正文由历史消息渲染，这里必须收起以避免同一段回答出现两份；
   * 历史刷新失败或输出中断时保持 true（宁可见两次，也不丢已收到的文本）。
   */
  textVisible?: boolean
}>()

const emit = defineEmits<{
  cancel: []
}>()

/** 049：任一通道有内容才展开折叠块（原来只看单一 `output` 字符串非空）。 */
function hasOutput(tool: ToolProgress): boolean {
  return Boolean(tool.output?.stdout.text || tool.output?.stderr.text)
}

/** 049：任一通道已达上限就提示一次（两路各自有上限，提示不区分通道，前缀处已标明来源）。 */
function outputTruncated(tool: ToolProgress): boolean {
  return tool.output?.stdout.truncated === true || tool.output?.stderr.truncated === true
}

/**
 * 049：与 CLI 的 `RunEventRenderer` 同款通道前缀——**逐行**加，管理台不再靠顺序去猜哪段是错误输出。
 *
 * <p>逐行而不是整块：折叠块里两路的行交错时，块级标签一旦滚出视口，读者仍要能分清每行来自哪个通道。
 */
function prefixed(text: string | undefined, stream: 'stdout' | 'stderr'): string {
  if (!text) return ''
  return text
    .split('\n')
    .map((line) => `[${stream}] ${line}`)
    .join('\n')
}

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

/**
 * 041：阶段文案。
 *
 * <p>只在非终态期间展示：运行一结束，「已完成 / 失败 / 超时 / 已取消」才是唯一结论，阶段只是过程信息。
 * WAITING_INPUT 复用状态标签的「等待输入」，避免同一行出现两个近义标签。
 */
const stageLabel = computed(() => {
  if (terminal.value) return ''
  if (props.stage === 'MODEL_REQUESTED') return t('正在请求模型')
  if (props.stage === 'TOOL_RUNNING') return t('正在处理工具请求')
  if (props.stage === 'WAITING_APPROVAL') return t('等待审批')
  if (props.stage === 'APPROVED_EXECUTING') return t('已批准执行')
  if (props.stage === 'DENIED') return t('已拒绝')
  return ''
})

const showText = computed(() => props.textVisible !== false)
</script>

<template>
  <section class="run-progress" aria-live="polite">
    <header class="run-progress__head">
      <strong>{{ statusLabel }}</strong>
      <span v-if="stageLabel" class="run-progress__stage">{{ stageLabel }}</span>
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
    <div v-if="showText && text" class="run-progress__text">
      <MarkdownMessage :text="text" />
    </div>
    <ul v-if="tools.length > 0" class="run-progress__tools">
      <li v-for="tool in tools" :key="tool.toolCallId">
        <span class="mono">{{ tool.toolName }}</span>
        <span v-if="tool.state === 'running' && tool.decisionStatus === 'APPROVED'">{{ t('已批准执行') }}</span>
        <span v-else-if="tool.state === 'running'">{{ t('执行中') }}</span>
        <span v-else>{{ tool.success ? t('执行成功') : t('执行失败') }}</span>
        <!-- 041：人工审批结论单独成标；进入执行后不再重复，拒绝时保留 -->
        <span v-if="tool.decisionStatus === 'DENIED'" class="run-progress__denied">{{ t('已拒绝') }}</span>
        <span v-if="tool.durationMs !== null">{{ tool.durationMs }} ms</span>
        <span v-if="tool.summary">{{ tool.summary }}</span>
        <span v-if="tool.truncated" class="run-progress__truncated">{{ t('预览已截断') }}</span>
        <!-- 045 / 049：实时输出折叠块；两路分通道渲染，各自带上 CLI 侧同款前缀 -->
        <details v-if="hasOutput(tool)" class="run-progress__output" :open="tool.state === 'running'">
          <summary>
            {{ t('实时输出') }}
            <span v-if="outputTruncated(tool)" class="run-progress__truncated">
              {{ t('实时输出已达上限') }}
            </span>
          </summary>
          <pre v-if="tool.output?.stdout.text" class="mono">{{ prefixed(tool.output?.stdout.text, 'stdout') }}</pre>
          <pre v-if="tool.output?.stderr.text" class="mono">{{ prefixed(tool.output?.stderr.text, 'stderr') }}</pre>
        </details>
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

.run-progress__stage {
  font-size: 12px;
  color: var(--muted, #6b655c);
}

.run-progress__truncated {
  font-size: 12px;
  color: var(--muted, #6b655c);
  border: 1px dashed var(--line, #d7d2c8);
  border-radius: 4px;
  padding: 0 4px;
}

.run-progress__denied {
  color: var(--danger, #9a3412);
}

.run-progress__approved {
  color: var(--success, #15803d);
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

.run-progress__output {
  width: 100%;
  margin: 4px 0 0;
}

.run-progress__output summary {
  cursor: pointer;
  font-size: 12px;
  color: var(--muted, #6b655c);
}

.run-progress__output pre {
  margin: 4px 0 0;
  max-height: 240px;
  overflow: auto;
  padding: 6px 8px;
  font-size: 12px;
  line-height: 1.4;
  white-space: pre-wrap;
  word-break: break-all;
  background: var(--surface-sunken, rgba(0, 0, 0, 0.03));
  border-radius: 4px;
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
