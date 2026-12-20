<script setup lang="ts">
import { computed, markRaw, reactive, ref, watch } from 'vue'
import AppIcon from '../components/AppIcon.vue'
import CopyButton from '../components/CopyButton.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError, type ApiError } from '../api/client'
import { listSessionAudit, listTraceAudit } from '../api/endpoints'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime, formatLatency } from '../utils/format'
import type { SessionAuditView, TraceAuditView } from '../types/api'

type AuditMode = 'session' | 'trace'
type AuditResult = SessionAuditView | TraceAuditView

/**
 * 每种查询模式各自一份状态。
 *
 * <p>模式之间只共享「当前选中哪个」；输入、结果、两类游标互不影响，所以来回切换模式既不会
 * 清掉另一种模式已填的目标，也不会把两张表的翻页位置串在一起。
 */
interface ModeState {
  input: string
  target: string
  loading: boolean
  error: ApiError | null
  result: AuditResult | null
  /** 当前页下标（0 起）与「打开第 N 页所需的游标」栈，两张表各一套。 */
  llmPage: number
  llmCursors: number[]
  toolPage: number
  toolCursors: number[]
}

const PAGE_SIZE = 50

function emptyState(): ModeState {
  return {
    input: '',
    target: '',
    loading: false,
    error: null,
    result: null,
    llmPage: 0,
    llmCursors: [],
    toolPage: 0,
    toolCursors: [],
  }
}

const mode = ref<AuditMode>('session')
const states = reactive<Record<AuditMode, ModeState>>({
  session: emptyState(),
  trace: emptyState(),
})
const state = computed(() => states[mode.value])
const fieldError = ref('')

/** 每个模式一个请求序号：迟到的旧响应用序号不匹配直接丢弃。 */
const requestSeq: Record<AuditMode, number> = { session: 0, trace: 0 }

const llmSlice = computed(() => state.value.result?.llmCalls ?? null)
const toolSlice = computed(() => state.value.result?.toolInvocations ?? null)
const usage = computed(() => state.value.result?.usage ?? null)
const llmItems = computed(() => llmSlice.value?.items ?? [])
const toolItems = computed(() => toolSlice.value?.items ?? [])
/**
 * 是否渲染表格区。
 *
 * <p>按 traceId 查询时后端会按可见性过滤，某一页可能整页为空但 `hasMore` 仍为真；若只看
 * 「两张表都空」就判定全局空态，翻到第 2 页会误报「没有记录」并把翻页按钮一起藏掉。
 */
const showTables = computed(
  () =>
    llmItems.value.length > 0 ||
    toolItems.value.length > 0 ||
    state.value.llmPage > 0 ||
    state.value.toolPage > 0,
)
const resultTarget = computed(() => {
  const result = state.value.result
  if (!result) return ''
  return 'sessionId' in result ? result.sessionId : result.traceId
})

/**
 * runId 单元格。
 *
 * <p>`runAssociationAvailable === false` 表示这条记录产生在 018 之前、本来就无法关联到运行，
 * 与「查询时被过滤掉」不是一回事，所以单独标出来，而不是笼统显示成空值。
 */
function runCell(runId: string | null, available: boolean): string {
  if (runId) return runId
  return available ? '—' : t('无运行关联')
}

/** 401 / 403 / 404 / 400 各有可读文案；其余状态回落到通用标题。 */
function errorTitle(error: ApiError | null, current: AuditMode = mode.value): string {
  switch (error?.httpStatus) {
    case 401:
      return t('未认证：请先在顶部填写 Bearer 令牌再查询')
    case 403:
      return t('无权查看该目标（会话 / traceId）的审计记录')
    case 404:
      return current === 'session'
        ? t('该会话不存在')
        : t('该 traceId 没有可查询的审计记录')
    case 400:
      return t('查询参数不合法')
    default:
      return t('审计查询失败')
  }
}

const queryHint = computed(() =>
  mode.value === 'session'
    ? t('输入完整会话 ID，例如 web:admin:demo')
    : t('输入 32 位小写十六进制 traceId'),
)

/** 表格里的空值统一显示破折号，绝不出现 null / undefined。 */
function cell(value: string | number | null | undefined): string {
  if (value === null || value === undefined || value === '') return '—'
  return String(value)
}

/** 用量单元格三态：null 是「没有可用数据」，0 是「明确为零」，两者视觉与文案都不同。 */
function usageCell(value: number | null | undefined): string {
  return value === null || value === undefined ? t('不可用') : String(value)
}

function usageUnavailable(value: number | null | undefined): boolean {
  return value === null || value === undefined
}

/** 用量提示区分「三态口径」与「刷新失败沿用旧数据」，否则读的人分不清这一屏是否可信。 */
const usageMeta = computed(() =>
  state.value.error
    ? t('下方是上一次成功查询的结果；最近一次刷新失败，请核对错误信息。')
    : t('统计范围是本页返回的模型调用，失败调用也计入条数。'),
)

async function runQuery(): Promise<void> {
  const key = mode.value
  // 先取快照：请求期间用户可能切换模式，迟到响应只应写回它出发时的那个模式。
  const snapshot = state.value
  const target = snapshot.target
  if (!target) return
  // 每次请求前清空旧错误：否则下一次成功的结果会顶着上一轮的红条和「沿用旧数据」提示。
  snapshot.error = null
  const seq = ++requestSeq[key]
  snapshot.loading = true
  try {
    const options = {
      llmLimit: PAGE_SIZE,
      llmBefore:
        snapshot.llmPage === 0 ? null : (snapshot.llmCursors[snapshot.llmPage - 1] ?? null),
      toolLimit: PAGE_SIZE,
      toolBefore:
        snapshot.toolPage === 0 ? null : (snapshot.toolCursors[snapshot.toolPage - 1] ?? null),
    }
    const result =
      key === 'session'
        ? await listSessionAudit(target, options)
        : await listTraceAudit(target, options)
    if (seq !== requestSeq[key]) return
    // markRaw：响应体与 ApiError 都是只读快照，深度代理既无必要也会放大行数开销。
    snapshot.result = markRaw(result)
  } catch (caught) {
    if (seq !== requestSeq[key]) return
    snapshot.error = markRaw(normalizeError(caught))
    reportError(snapshot.error, { toast: false })
  } finally {
    if (seq === requestSeq[key]) snapshot.loading = false
  }
}

function submit(): void {
  const current = state.value
  const target = current.input.trim()
  if (!target) {
    fieldError.value =
      mode.value === 'session' ? t('请输入会话 ID。') : t('请输入 traceId。')
    return
  }
  fieldError.value = ''
  current.target = target
  current.result = null
  current.error = null
  current.llmPage = 0
  current.llmCursors = []
  current.toolPage = 0
  current.toolCursors = []
  void runQuery()
}

/** 刷新只重取当前页；成功后给一句确认，失败由错误条统一呈现。 */
async function refresh(): Promise<void> {
  const current = state.value
  if (current.loading || !current.target) return
  await runQuery()
  if (!current.error) {
    pushToast(t('审计数据已刷新'), 'success')
  }
}

/** 下一模型页：只推进模型游标，工具表游标原样带过去，保证它停在原页。 */
async function nextLlmPage(): Promise<void> {
  const current = state.value
  const slice = current.result?.llmCalls
  if (!slice || !slice.hasMore || slice.nextCursor === null) return
  current.llmCursors = [...current.llmCursors.slice(0, current.llmPage), slice.nextCursor]
  current.llmPage += 1
  await runQuery()
}

async function previousLlmPage(): Promise<void> {
  const current = state.value
  if (current.llmPage === 0) return
  current.llmPage -= 1
  await runQuery()
}

/** 下一工具页：只推进工具游标，模型表游标保持不变。 */
async function nextToolPage(): Promise<void> {
  const current = state.value
  const slice = current.result?.toolInvocations
  if (!slice || !slice.hasMore || slice.nextCursor === null) return
  current.toolCursors = [...current.toolCursors.slice(0, current.toolPage), slice.nextCursor]
  current.toolPage += 1
  await runQuery()
}

async function previousToolPage(): Promise<void> {
  const current = state.value
  if (current.toolPage === 0) return
  current.toolPage -= 1
  await runQuery()
}

watch(mode, () => {
  // 校验提示只针对当前模式，切换后不能把另一模式的报错留在页面上。
  fieldError.value = ''
})

watch(
  () => state.value.input,
  () => {
    // 用户开始改目标就撤掉上一轮的「请输入…」提示，否则边打字边看着红字。
    if (fieldError.value) fieldError.value = ''
  },
)

watch(refreshTick, () => {
  if (state.value.target) {
    void runQuery()
  }
})
</script>

<template>
  <div class="page-shell page-stack audit-page">
    <PageHeader
      eyebrow="Audit query / 6.4"
      :title="t('审计查询')"
      :description="t('按会话或 traceId 分页查询模型调用与工具调用审计，附本页 Token 用量汇总。')"
    >
      <template #actions>
        <span v-if="state.result" class="audit-caption mono">
          {{ t('本页 {count} 条', { count: llmItems.length + toolItems.length }) }}
        </span>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="state.loading || !state.target"
          @click="refresh"
        >
          <AppIcon name="refresh" size="14" :class="{ spinning: state.loading }" />
          {{ state.loading ? t('刷新中') : t('刷新') }}
        </button>
      </template>
    </PageHeader>

    <section class="panel query-panel">
      <div class="query-modes" role="group" :aria-label="t('查询模式')">
        <button
          type="button"
          class="mode-tab"
          :class="{ 'mode-tab--active': mode === 'session' }"
          :aria-pressed="mode === 'session'"
          @click="mode = 'session'"
        >
          <AppIcon name="agents" size="14" />
          {{ t('按会话') }}
        </button>
        <button
          type="button"
          class="mode-tab"
          :class="{ 'mode-tab--active': mode === 'trace' }"
          :aria-pressed="mode === 'trace'"
          @click="mode = 'trace'"
        >
          <AppIcon name="pulse" size="14" />
          {{ t('按 traceId') }}
        </button>
      </div>

      <form class="query-form" @submit.prevent="submit">
        <div class="form-field query-field">
          <label class="form-label" for="audit-target">
            {{ mode === 'session' ? t('会话 ID') : 'traceId' }}
          </label>
          <input
            id="audit-target"
            v-model="state.input"
            class="input mono"
            type="text"
            autocomplete="off"
            spellcheck="false"
            :placeholder="mode === 'session' ? 'web:admin:demo' : '0123456789abcdef0123456789abcdef'"
            :aria-invalid="fieldError ? 'true' : undefined"
          />
          <p v-if="fieldError" class="field-error">{{ fieldError }}</p>
          <p v-else class="field-help">{{ queryHint }}</p>
        </div>
        <button type="submit" class="btn btn--primary query-submit" :disabled="state.loading">
          <AppIcon name="search" size="14" />
          {{ state.loading ? t('查询中…') : t('查询') }}
        </button>
      </form>

      <p class="query-note">
        <AppIcon name="info" size="13" />
        {{ t('切换模式不会清空另一种模式已填写的目标；两张表各自独立翻页。') }}
      </p>
    </section>

    <div v-if="state.loading && !state.result" class="audit-skeleton" :aria-label="t('审计加载中')">
      <SkeletonBlock v-for="index in 4" :key="index" width="100%" height="44px" />
    </div>

    <ErrorState
      v-else-if="state.error && !state.result"
      :title="errorTitle(state.error)"
      :error="state.error"
      @retry="refresh"
      @inspect="openDiagnostics(state.error)"
    />

    <section v-else-if="!state.result" class="panel audit-placeholder">
      <span class="empty-state__mark"><AppIcon name="search" size="18" /></span>
      <h2 class="empty-state__title">{{ t('还没有查询结果') }}</h2>
      <p class="empty-state__description">
        {{
          mode === 'session'
            ? t('输入一个会话 ID 后查询，会同时返回该会话的模型调用与工具调用。')
            : t('输入一个 traceId 后查询，会同时返回该链路下的模型调用与工具调用。')
        }}
      </p>
    </section>

    <EmptyState
      v-else-if="!showTables"
      :title="
        mode === 'session' ? t('该会话还没有审计记录') : t('该 traceId 还没有审计记录')
      "
      :description="
        mode === 'session'
          ? t('该会话还没有模型调用或工具调用记录。')
          : t('该 traceId 还没有模型调用或工具调用记录。')
      "
      icon="search"
    />

    <template v-else>
      <div v-if="state.error" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="16" />
        <span>
          {{ errorTitle(state.error) }}：{{ state.error.message }}
          <span class="inline-alert__trace">traceId: {{ state.error.traceId || '—' }}</span>
        </span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(state.error)">
          {{ t('诊断') }}
        </button>
      </div>

      <section v-if="usage" class="panel usage-panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('用量汇总') }}</h2>
            <span class="panel__meta">{{ usageMeta }}</span>
          </div>
          <span class="usage-panel__target mono" :title="resultTarget">{{ resultTarget }}</span>
        </header>
        <div class="panel__body">
          <dl class="usage-grid">
            <div class="usage-cell">
              <dt>{{ t('输入 Token') }}</dt>
              <dd class="mono" :class="{ 'is-unavailable': usageUnavailable(usage.promptTokens) }">
                {{ usageCell(usage.promptTokens) }}
              </dd>
            </div>
            <div class="usage-cell">
              <dt>{{ t('输出 Token') }}</dt>
              <dd
                class="mono"
                :class="{ 'is-unavailable': usageUnavailable(usage.completionTokens) }"
              >
                {{ usageCell(usage.completionTokens) }}
              </dd>
            </div>
            <div class="usage-cell">
              <dt>{{ t('总 Token') }}</dt>
              <dd class="mono" :class="{ 'is-unavailable': usageUnavailable(usage.totalTokens) }">
                {{ usageCell(usage.totalTokens) }}
              </dd>
            </div>
            <div class="usage-cell usage-cell--cache">
              <dt>{{ t('缓存读取 Token') }}</dt>
              <dd
                class="mono"
                :class="{ 'is-unavailable': usageUnavailable(usage.cacheReadTokens) }"
                :title="t('已含在输入 Token 内，不重复计入')"
              >
                {{ usageCell(usage.cacheReadTokens) }}
              </dd>
              <p class="usage-cell__hint">{{ t('已含在输入 Token 内，不重复计入') }}</p>
            </div>
            <div class="usage-cell usage-cell--cache">
              <dt>{{ t('缓存写入 Token') }}</dt>
              <dd
                class="mono"
                :class="{ 'is-unavailable': usageUnavailable(usage.cacheWriteTokens) }"
                :title="t('已含在输入 Token 内，不重复计入')"
              >
                {{ usageCell(usage.cacheWriteTokens) }}
              </dd>
              <p class="usage-cell__hint">{{ t('已含在输入 Token 内，不重复计入') }}</p>
            </div>
            <div class="usage-cell">
              <dt>{{ t('模型调用条数') }}</dt>
              <dd class="mono">{{ usage.llmCallCount }}</dd>
            </div>
          </dl>
          <p class="usage-note">
            <AppIcon name="info" size="13" />
            {{ t('缓存读取 / 写入 Token 已含在输入 Token 内，不重复计入；「不可用」表示上游没有给出该指标。') }}
          </p>
        </div>
      </section>

      <section class="panel audit-panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('模型调用') }}</h2>
            <span class="panel__meta">
              {{ t('本页 {count} 条', { count: llmItems.length }) }}
            </span>
          </div>
          <div class="pager">
            <button
              type="button"
              class="btn btn--ghost btn--sm"
              :disabled="state.loading || state.llmPage === 0"
              @click="previousLlmPage"
            >
              {{ t('上一页') }}
            </button>
            <span class="pager__position mono">
              {{ t('第 {page} 页', { page: state.llmPage + 1 }) }}
            </span>
            <button
              type="button"
              class="btn btn--ghost btn--sm"
              :disabled="state.loading || !llmSlice?.hasMore"
              @click="nextLlmPage"
            >
              {{ t('下一页') }}
            </button>
          </div>
        </header>
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th scope="col">ID</th>
                <th scope="col">runId</th>
                <th scope="col">provider</th>
                <th scope="col">model</th>
                <th scope="col" class="is-numeric">{{ t('尝试') }}</th>
                <th scope="col" class="is-numeric">{{ t('输入 Token') }}</th>
                <th scope="col" class="is-numeric">{{ t('输出 Token') }}</th>
                <th scope="col" class="is-numeric">{{ t('总 Token') }}</th>
                <th scope="col">{{ t('状态') }}</th>
                <th scope="col">{{ t('错误') }}</th>
                <th scope="col" class="is-numeric">{{ t('耗时') }}</th>
                <th scope="col">{{ t('时间') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="call in llmItems" :key="call.id">
                <td class="mono id-cell">{{ call.id }}</td>
                <td>
                  <div v-if="call.runId" class="value-cell">
                    <RouterLink class="mono value-text" :title="t('查看运行详情')"
                      :to="{ name: 'operations', query: { runId: call.runId } }">
                      {{ call.runId }}
                    </RouterLink>
                    <CopyButton :value="call.runId" :label="t('复制 runId')" />
                  </div>
                  <span v-else class="muted-cell">
                    {{ runCell(call.runId, call.runAssociationAvailable) }}
                  </span>
                </td>
                <td class="mono">{{ cell(call.provider) }}</td>
                <td class="mono">{{ cell(call.model) }}</td>
                <td class="is-numeric mono">{{ cell(call.attemptIndex) }}</td>
                <td class="is-numeric mono">{{ cell(call.promptTokens) }}</td>
                <td class="is-numeric mono">{{ cell(call.completionTokens) }}</td>
                <td class="is-numeric mono">{{ cell(call.totalTokens) }}</td>
                <td>
                  <StatusChip
                    :label="call.success ? t('成功') : t('失败')"
                    :tone="call.success ? 'success' : 'failure'"
                  />
                </td>
                <td class="error-cell">{{ cell(call.errorMessage) }}</td>
                <td class="is-numeric mono">{{ formatLatency(call.durationMs) }}</td>
                <td class="muted-cell">{{ formatDateTime(call.createdAt) }}</td>
              </tr>
              <tr v-if="llmItems.length === 0">
                <td colspan="12" class="table-empty">
                  {{ t('本页没有模型调用记录。') }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="panel audit-panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('工具调用') }}</h2>
            <span class="panel__meta">
              {{ t('本页 {count} 条', { count: toolItems.length }) }}
            </span>
          </div>
          <div class="pager">
            <button
              type="button"
              class="btn btn--ghost btn--sm"
              :disabled="state.loading || state.toolPage === 0"
              @click="previousToolPage"
            >
              {{ t('上一页') }}
            </button>
            <span class="pager__position mono">
              {{ t('第 {page} 页', { page: state.toolPage + 1 }) }}
            </span>
            <button
              type="button"
              class="btn btn--ghost btn--sm"
              :disabled="state.loading || !toolSlice?.hasMore"
              @click="nextToolPage"
            >
              {{ t('下一页') }}
            </button>
          </div>
        </header>
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th scope="col">ID</th>
                <th scope="col">runId</th>
                <th scope="col">toolCallId</th>
                <th scope="col">executionMode</th>
                <th scope="col">{{ t('工具') }}</th>
                <th scope="col">{{ t('状态') }}</th>
                <th scope="col">{{ t('错误') }}</th>
                <th scope="col" class="is-numeric">{{ t('耗时') }}</th>
                <th scope="col">{{ t('时间') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="invocation in toolItems" :key="invocation.id">
                <td class="mono id-cell">{{ invocation.id }}</td>
                <td>
                  <div v-if="invocation.runId" class="value-cell">
                    <RouterLink class="mono value-text" :title="t('查看运行详情')"
                      :to="{ name: 'operations', query: { runId: invocation.runId } }">
                      {{ invocation.runId }}
                    </RouterLink>
                    <CopyButton :value="invocation.runId" :label="t('复制 runId')" />
                  </div>
                  <span v-else class="muted-cell">
                    {{ runCell(invocation.runId, invocation.runAssociationAvailable) }}
                  </span>
                </td>
                <td class="mono value-text">{{ cell(invocation.toolCallId) }}</td>
                <td class="mono">{{ cell(invocation.executionMode) }}</td>
                <td class="mono">{{ cell(invocation.toolName) }}</td>
                <td>
                  <StatusChip
                    :label="invocation.success ? t('成功') : t('失败')"
                    :tone="invocation.success ? 'success' : 'failure'"
                  />
                </td>
                <td class="error-cell">{{ cell(invocation.errorMessage) }}</td>
                <td class="is-numeric mono">{{ formatLatency(invocation.durationMs) }}</td>
                <td class="muted-cell">{{ formatDateTime(invocation.createdAt) }}</td>
              </tr>
              <tr v-if="toolItems.length === 0">
                <td colspan="9" class="table-empty">
                  {{ t('本页没有工具调用记录。') }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.audit-page {
  animation: page-in var(--duration-base) var(--ease-out);
}

@keyframes page-in {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.spinning {
  animation: spin 700ms linear infinite;
}

.audit-caption {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.06em;
  white-space: nowrap;
}

.query-panel {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-5);
}

.query-modes {
  display: inline-flex;
  align-self: flex-start;
  gap: 4px;
  padding: 3px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.mode-tab {
  display: inline-flex;
  height: 28px;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  border: 0;
  border-radius: 3px;
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font-size: var(--fs-12);
  font-weight: 550;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.mode-tab:hover {
  background: var(--hover);
  color: var(--text);
}

.mode-tab--active {
  background: var(--accent-soft);
  color: var(--accent);
}

.mode-tab:focus-visible {
  outline: 1px solid var(--accent);
  outline-offset: 1px;
  box-shadow: none;
}

.query-form {
  display: flex;
  align-items: flex-start;
  gap: var(--space-3);
}

.query-field {
  flex: 1 1 auto;
  max-width: 560px;
}

.query-submit {
  margin-top: 26px;
  flex: 0 0 auto;
}

.query-note {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  color: var(--text-faint);
  font-size: var(--fs-11);
  line-height: var(--lh-16);
}

.audit-skeleton {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: var(--space-5);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel);
}

.audit-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-12) var(--space-6);
  text-align: center;
}

.usage-panel__target {
  max-width: 46%;
  overflow: hidden;
  color: var(--text-faint);
  font-size: var(--fs-11);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.usage-grid {
  display: grid;
  margin: 0;
  gap: var(--space-3);
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
}

.usage-cell {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 4px;
  padding: var(--space-3);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: #090909;
}

.usage-cell dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.06em;
  text-transform: uppercase;
}

.usage-cell dd {
  margin: 0;
  color: var(--text);
  font-size: var(--fs-20);
  font-weight: 600;
  line-height: var(--lh-28);
}

.usage-cell dd.is-unavailable {
  color: var(--text-faint);
  font-size: var(--fs-13);
  font-weight: 500;
  line-height: var(--lh-28);
}

.usage-cell__hint {
  margin: 0;
  color: var(--text-faint);
  font-size: 10px;
  line-height: var(--lh-16);
}

.usage-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: var(--space-3) 0 0;
  color: var(--text-muted);
  font-size: var(--fs-11);
  line-height: var(--lh-18);
}

.audit-panel {
  overflow: hidden;
}

.table-wrap {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-12);
}

.data-table th,
.data-table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border-subtle);
  text-align: left;
  vertical-align: top;
}

.data-table th {
  color: var(--text-faint);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  white-space: nowrap;
}

.data-table tbody tr:last-child td {
  border-bottom: 0;
}

.data-table tbody tr:hover {
  background: #0f0f0f;
}

.is-numeric {
  text-align: right;
  white-space: nowrap;
}

.id-cell {
  color: var(--text-faint);
  white-space: nowrap;
}

.value-cell {
  display: flex;
  min-width: 180px;
  align-items: center;
  gap: 6px;
}

.value-text {
  min-width: 0;
  max-width: 260px;
  overflow: hidden;
  color: var(--text);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted-cell {
  color: var(--text-muted);
  overflow-wrap: anywhere;
}

.error-cell {
  max-width: 280px;
  color: #fca5a5;
  overflow-wrap: anywhere;
}

.table-empty {
  color: var(--text-muted);
  text-align: center;
}

.pager {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
}

.pager__position {
  color: var(--text-faint);
  font-size: var(--fs-11);
  white-space: nowrap;
}

@media (max-width: 767px) {
  .query-form {
    flex-direction: column;
    align-items: stretch;
  }

  .query-field {
    max-width: none;
  }

  .query-submit {
    margin-top: 0;
    align-self: flex-start;
  }

  .panel__head .pager {
    flex-wrap: wrap;
  }
}
</style>
