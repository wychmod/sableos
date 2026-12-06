<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  cancelRun,
  createAgent,
  deleteAgent,
  getPreflightReport,
  startPreflight,
} from '../api/endpoints'
import { loadProfiles, profiles, profilesError, profilesLoading } from '../composables/useProfiles'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import { localeTag, t } from '../i18n'
import type { AgentView, PreflightReportView } from '../types/api'

const router = useRouter()

const MAX_DESCRIPTION_CHARS = 2000
const NAME_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$/

const refreshing = ref(false)

const agentCount = computed(() => profiles.value.length)
const toolCount = computed(() => new Set(profiles.value.flatMap((agent) => agent.tools)).size)
const scheduleCount = computed(() =>
  profiles.value.reduce((total, agent) => total + agent.schedules.length, 0),
)

// ---------------------------------------------------------------- 新建

const createOpen = ref(false)
const createName = ref('')
const createDescription = ref('')
const createPending = ref(false)
const createError = shallowRef<ApiError | null>(null)
const createFieldError = ref('')
const createDialog = ref<HTMLDialogElement | null>(null)
const nameField = ref<HTMLInputElement | null>(null)

const canCreate = computed(
  () =>
    !createPending.value &&
    createName.value.trim().length > 0 &&
    createDescription.value.length <= MAX_DESCRIPTION_CHARS,
)

function openCreate(): void {
  createName.value = ''
  createDescription.value = ''
  createError.value = null
  createFieldError.value = ''
  createOpen.value = true
}

function closeCreate(): void {
  if (createPending.value) return
  createOpen.value = false
}

async function submitCreate(): Promise<void> {
  if (!canCreate.value) return
  const name = createName.value.trim()
  if (!NAME_PATTERN.test(name)) {
    createFieldError.value = t('名字只允许字母、数字、_ . -；首字符须为字母或数字，最多 64 字符。')
    nameField.value?.focus()
    return
  }
  createFieldError.value = ''
  createError.value = null
  createPending.value = true
  try {
    const created = await createAgent(name, createDescription.value.trim())
    await loadProfiles(true)
    pushToast(t('Agent {name} 已创建', { name: created.agent.name }), 'success')
    createOpen.value = false
    void router.push(`/agents/${encodeURIComponent(created.agent.name)}`)
  } catch (error) {
    const apiError = normalizeError(error)
    createError.value = apiError
    reportError(apiError, { toast: false })
  } finally {
    createPending.value = false
  }
}

// ---------------------------------------------------------------- 删除

const deleteTarget = shallowRef<AgentView | null>(null)
const deletePending = ref(false)

function openDelete(agent: AgentView): void {
  deleteTarget.value = agent
}

function closeDelete(): void {
  if (deletePending.value) return
  deleteTarget.value = null
}

async function confirmDelete(): Promise<void> {
  const target = deleteTarget.value
  if (!target || deletePending.value) return
  deletePending.value = true
  try {
    await deleteAgent(target.name)
    await loadProfiles(true)
    pushToast(t('Agent {name} 已删除并归档', { name: target.name }), 'success')
    deleteTarget.value = null
  } catch (error) {
    reportError(normalizeError(error), { toast: true })
  } finally {
    deletePending.value = false
  }
}

// ---------------------------------------------------------------- 试跑

const PREFLIGHT_TERMINAL = new Set(['COMPLETED', 'FAILED', 'CANCELLED', 'TIMED_OUT'])
const PREFLIGHT_POLL_MS = 1_000

const preflightTarget = shallowRef<AgentView | null>(null)
const preflightMessage = ref('')
const preflightStarting = ref(false)
const preflightCancelling = ref(false)
const preflightError = shallowRef<ApiError | null>(null)
const preflightRunId = ref('')
const preflightReport = shallowRef<PreflightReportView | null>(null)
let preflightTimer: number | undefined
let preflightDisposed = false

const canStartPreflight = computed(
  () => !preflightStarting.value && preflightMessage.value.trim().length > 0,
)
const preflightRunning = computed(() => {
  if (!preflightRunId.value) return false
  const status = preflightReport.value?.status
  return status === undefined || !PREFLIGHT_TERMINAL.has(status)
})

function openPreflight(agent: AgentView): void {
  stopPreflightPolling()
  preflightTarget.value = agent
  preflightMessage.value = ''
  preflightStarting.value = false
  preflightCancelling.value = false
  preflightError.value = null
  preflightRunId.value = ''
  preflightReport.value = null
}

function closePreflight(): void {
  if (preflightStarting.value || preflightCancelling.value) return
  stopPreflightPolling()
  preflightTarget.value = null
}

function stopPreflightPolling(): void {
  if (preflightTimer !== undefined) {
    window.clearTimeout(preflightTimer)
    preflightTimer = undefined
  }
}

function schedulePreflightPoll(delay: number): void {
  if (preflightDisposed) return
  preflightTimer = window.setTimeout(() => void pollPreflight(), delay)
}

async function pollPreflight(): Promise<void> {
  const agent = preflightTarget.value
  const runId = preflightRunId.value
  if (preflightDisposed || !agent || !runId) return
  try {
    const report = await getPreflightReport(agent.name, runId)
    if (preflightDisposed || runId !== preflightRunId.value) return
    preflightReport.value = report
    preflightError.value = null
    if (!PREFLIGHT_TERMINAL.has(report.status)) {
      schedulePreflightPoll(PREFLIGHT_POLL_MS)
    }
  } catch (error) {
    if (preflightDisposed || runId !== preflightRunId.value) return
    preflightError.value = normalizeError(error)
    schedulePreflightPoll(PREFLIGHT_POLL_MS * 2)
  }
}

async function startPreflightRun(): Promise<void> {
  const agent = preflightTarget.value
  if (!agent || !canStartPreflight.value) return
  preflightStarting.value = true
  preflightError.value = null
  preflightReport.value = null
  try {
    const accepted = await startPreflight(agent.name, preflightMessage.value.trim())
    if (preflightDisposed) return
    preflightRunId.value = accepted.runId
    schedulePreflightPoll(300)
  } catch (error) {
    if (preflightDisposed) return
    preflightError.value = normalizeError(error)
    reportError(preflightError.value, { toast: false })
  } finally {
    preflightStarting.value = false
  }
}

async function cancelPreflightRun(): Promise<void> {
  const runId = preflightRunId.value
  if (!runId || preflightCancelling.value) return
  preflightCancelling.value = true
  try {
    await cancelRun(runId)
    stopPreflightPolling()
    await pollPreflight()
  } catch (error) {
    reportError(normalizeError(error), { toast: true })
  } finally {
    preflightCancelling.value = false
  }
}

// ---------------------------------------------------------------- 通用

async function refresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  await loadProfiles(true)
  if (profilesError.value) {
    reportError(profilesError.value)
  } else {
    pushToast(t('Agent 清单已刷新'), 'success')
  }
  refreshing.value = false
}

watch(createOpen, async (open) => {
  await nextTick()
  if (!createDialog.value) return
  if (open && !createDialog.value.open) {
    createDialog.value.showModal()
    await nextTick()
    nameField.value?.focus()
  } else if (!open && createDialog.value.open) {
    createDialog.value.close()
  }
})

watch(refreshTick, () => {
  void loadProfiles(true)
})

onMounted(() => {
  void loadProfiles()
})

onUnmounted(() => {
  preflightDisposed = true
  stopPreflightPolling()
})
</script>

<template>
  <div class="page-shell page-stack agents-page">
    <PageHeader
      eyebrow="Agent registry / 03"
      title="Agents"
      :description="t('丢一个目录、填一段描述，Agent 就上线——不需要重启进程。点卡片进入详情可看文件、聊天、查记忆。')"
    >
      <template #actions>
        <span class="registry-caption mono">{{ agentCount }} agents</span>
        <button type="button" class="btn btn--secondary btn--sm" :disabled="refreshing" @click="refresh">
          <AppIcon name="refresh" size="14" :class="{ spinning: refreshing || profilesLoading }" />
          {{ refreshing ? t('刷新中') : t('刷新') }}
        </button>
        <button type="button" class="btn btn--primary btn--sm" @click="openCreate">
          <AppIcon name="plus" size="14" />
          {{ t('新建 Agent') }}
        </button>
      </template>
    </PageHeader>

    <section v-if="agentCount > 0" class="registry-strip" :aria-label="t('Agent 注册摘要')">
      <div class="registry-cell">
        <span class="registry-cell__label">{{ t('已注册 Agent') }}</span>
        <strong class="registry-cell__value mono">{{ agentCount }}</strong>
      </div>
      <div class="registry-cell">
        <span class="registry-cell__label">{{ t('关联工具') }}</span>
        <strong class="registry-cell__value mono">{{ toolCount }}</strong>
      </div>
      <div class="registry-cell">
        <span class="registry-cell__label">{{ t('定时声明') }}</span>
        <strong class="registry-cell__value mono">{{ scheduleCount }}</strong>
      </div>
      <div class="registry-cell registry-cell--note">
        <span class="registry-cell__label">{{ t('录入方式') }}</span>
        <span class="registry-cell__text">{{ t('API 创建 / 往 agents/ 丢目录 / 页面上改，三条路径殊途同归') }}</span>
      </div>
    </section>

    <div v-if="profilesLoading && agentCount === 0" class="profile-grid" :aria-label="t('Agent 加载中')">
      <article v-for="index in 3" :key="index" class="profile-card profile-card--skeleton">
        <div class="profile-card__head">
          <SkeletonBlock width="46%" height="20px" />
          <SkeletonBlock width="12%" height="12px" />
        </div>
        <div class="profile-skeleton__body">
          <SkeletonBlock width="88%" height="12px" />
          <SkeletonBlock width="64%" height="12px" />
          <SkeletonBlock width="100%" height="52px" />
        </div>
      </article>
    </div>

    <ErrorState
      v-else-if="profilesError && agentCount === 0"
      :title="t('Agent 清单加载失败')"
      :error="profilesError"
      @retry="refresh"
      @inspect="openDiagnostics(profilesError)"
    />

    <EmptyState
      v-else-if="agentCount === 0"
      :title="t('还没有 Agent')"
      :description="t('点「新建 Agent」填一个名字和一句描述，系统会按模板脚手架出完整目录。')"
      :action-label="t('新建 Agent')"
      icon="agents"
      @action="openCreate"
    />

    <template v-else>
      <div v-if="profilesError" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="16" />
        <span>
          {{ profilesError.message }}
          <span class="inline-alert__trace">traceId: {{ profilesError.traceId || '—' }}</span>
        </span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(profilesError)">
          {{ t('诊断') }}
        </button>
      </div>

      <div class="profile-grid">
        <article v-for="(agent, index) in profiles" :key="agent.name" class="profile-card">
          <header class="profile-card__head">
            <div class="profile-identity">
              <span class="profile-index mono">#{{ String(index + 1).padStart(2, '0') }}</span>
              <h2 class="profile-name mono">
                <RouterLink :to="`/agents/${encodeURIComponent(agent.name)}`">{{ agent.name }}</RouterLink>
              </h2>
            </div>
            <span class="profile-state">
              <span class="status-dot" aria-hidden="true" />
              {{ t('已注册') }}
            </span>
          </header>

          <p class="profile-description" :class="{ 'profile-description--empty': !agent.description }">
            {{ agent.description || t('该 Agent 未提供描述。') }}
          </p>

          <dl class="profile-meta">
            <div class="profile-meta__item">
              <dt>Provider</dt>
              <dd class="mono">{{ agent.provider || '—' }}</dd>
            </div>
            <div class="profile-meta__item">
              <dt>Model</dt>
              <dd class="mono">{{ agent.model || '—' }}</dd>
            </div>
            <div class="profile-meta__item">
              <dt>{{ t('定时') }}</dt>
              <dd class="mono">{{ agent.schedules.length }}</dd>
            </div>
          </dl>

          <div class="profile-section">
            <span class="profile-section__label">
              Tools
              <span class="mono">{{ agent.tools.length }}</span>
            </span>
            <div v-if="agent.tools.length > 0" class="chip-row">
              <span v-for="tool in agent.tools" :key="tool" class="chip">{{ tool }}</span>
            </div>
            <p v-else class="profile-empty-line">{{ t('未挂载工具') }}</p>
          </div>

          <footer class="profile-card__foot">
            <button type="button" class="btn btn--danger-ghost btn--sm" @click="openDelete(agent)">
              <AppIcon name="close" size="12" />
              {{ t('删除') }}
            </button>
            <div class="profile-card__actions">
              <button type="button" class="btn btn--secondary btn--sm" @click="openPreflight(agent)">
                <AppIcon name="pulse" size="12" />
                {{ t('试跑') }}
              </button>
              <RouterLink
                class="btn btn--accent-ghost btn--sm"
                :to="`/agents/${encodeURIComponent(agent.name)}`"
              >
                <AppIcon name="play" size="12" />
                {{ t('打开') }}
              </RouterLink>
            </div>
          </footer>
        </article>
      </div>
    </template>

    <dialog
      ref="createDialog"
      class="dialog"
      aria-labelledby="create-dialog-title"
      @cancel.prevent="closeCreate"
      @click.self="closeCreate"
    >
      <div class="dialog__head">
        <div>
          <div class="eyebrow">New agent</div>
          <h2 id="create-dialog-title" class="dialog__title">{{ t('新建 Agent') }}</h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" :disabled="createPending" @click="closeCreate">
          <AppIcon name="close" size="16" />
        </button>
      </div>

      <div class="dialog__body">
        <p class="invoke-note">
          <AppIcon name="info" size="14" />
          {{ t('只需名字与描述；系统按模板生成 AGENT.md、REFERENCE.md 与示例脚本，立即注册、不用重启。') }}
        </p>

        <div class="form-field">
          <label class="form-label" for="create-name">{{ t('名字') }}</label>
          <input
            id="create-name"
            ref="nameField"
            v-model="createName"
            class="input mono"
            :placeholder="t('例如 weather-daily')"
            :disabled="createPending"
            :aria-invalid="Boolean(createFieldError)"
            @input="createFieldError = ''"
          />
          <p class="field-hint">{{ t('字母、数字、_ . -；首字符须为字母或数字，最多 64 字符。') }}</p>
        </div>

        <div class="form-field">
          <label class="form-label" for="create-description">
            {{ t('描述') }}
            <span class="char-count mono">
              {{ createDescription.length.toLocaleString(localeTag()) }} /
              {{ MAX_DESCRIPTION_CHARS.toLocaleString(localeTag()) }}
            </span>
          </label>
          <textarea
            id="create-description"
            v-model="createDescription"
            class="textarea"
            :placeholder="t('例如：每天早上九点查北京天气，把穿搭建议发到团队群')"
            :disabled="createPending"
          />
        </div>

        <p v-if="createFieldError" class="field-error">{{ createFieldError }}</p>

        <div v-if="createError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>{{ createError.message }}</span>
        </div>
      </div>

      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" :disabled="createPending" @click="closeCreate">{{ t('取消') }}</button>
        <button type="button" class="btn btn--primary" :disabled="!canCreate" @click="submitCreate">
          {{ createPending ? t('创建中…') : t('创建') }}
        </button>
      </div>
    </dialog>

    <dialog v-if="deleteTarget" class="dialog" aria-labelledby="delete-dialog-title" open @cancel.prevent="closeDelete">
      <div class="dialog__head">
        <div>
          <div class="eyebrow">Delete agent</div>
          <h2 id="delete-dialog-title" class="dialog__title">
            {{ t('删除') }} <span class="mono">{{ deleteTarget.name }}</span>{{ t('？') }}
          </h2>
        </div>
      </div>
      <div class="dialog__body">
        <p>{{ t('删除会先停掉它的定时、再移出注册表，最后把整个目录移到') }} <code>archive/</code>{{ t('（不物理删）。') }}</p>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" :disabled="deletePending" @click="closeDelete">{{ t('取消') }}</button>
        <button type="button" class="btn btn--danger" :disabled="deletePending" @click="confirmDelete">
          {{ deletePending ? t('删除中…') : t('确认删除') }}
        </button>
      </div>
    </dialog>

    <dialog
      v-if="preflightTarget"
      class="dialog preflight-dialog"
      aria-labelledby="preflight-dialog-title"
      open
      @cancel.prevent="closePreflight"
    >
      <div class="dialog__head">
        <div>
          <div class="eyebrow">Preflight</div>
          <h2 id="preflight-dialog-title" class="dialog__title">
            {{ t('试跑') }} <span class="mono">{{ preflightTarget.name }}</span>
          </h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" :disabled="preflightStarting || preflightCancelling" @click="closePreflight">
          <AppIcon name="close" size="16" />
        </button>
      </div>

      <div class="dialog__body preflight-body">
        <p class="invoke-note">
          <AppIcon name="info" size="14" />
          {{ t('试跑使用隔离临时会话：只读白名单工具与已映射的测试接收器，不写正式会话、记忆、定时任务或生产通知。') }}
        </p>

        <div v-if="!preflightRunId" class="form-field">
          <label class="form-label" for="preflight-message">{{ t('试跑指令') }}</label>
          <textarea
            id="preflight-message"
            v-model="preflightMessage"
            class="textarea"
            :placeholder="t('例如：请生成今天的天气日报')"
            :disabled="preflightStarting"
          />
          <p class="field-hint">{{ t('上限 32768 字符；只接受试跑入口，不执行草稿或指定接收器。') }}</p>
        </div>

        <div v-if="preflightError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>{{ preflightError.message }}</span>
        </div>

        <template v-if="preflightRunId">
          <div class="preflight-status">
            <span class="preflight-status__badge mono">{{ preflightReport?.status || 'ACCEPTED' }}</span>
            <span class="preflight-meta mono">run {{ preflightRunId }}</span>
            <span v-if="preflightReport" class="preflight-meta mono">cfg {{ preflightReport.config.version }}</span>
          </div>

          <template v-if="preflightReport">
            <div class="preflight-section">
              <span class="profile-section__label">{{ t('报告正文') }}</span>
              <p class="preflight-preview">{{ preflightReport.previewText || t('暂无正文') }}</p>
              <p v-if="preflightReport.previewTruncated" class="profile-empty-line">{{ t('正文已截断') }}</p>
            </div>

            <dl class="preflight-grid">
              <div class="preflight-grid__item">
                <dt>{{ t('测试投递') }}</dt>
                <dd class="mono">
                  {{ preflightReport.testDelivery.status }}
                  <template v-if="preflightReport.testDelivery.targetAlias"> · {{ preflightReport.testDelivery.targetAlias }}</template>
                </dd>
              </div>
              <div class="preflight-grid__item">
                <dt>{{ t('计划渠道') }}</dt>
                <dd class="mono">
                  {{ preflightReport.plannedChannels.map((item) => item.channel).join(', ') || '—' }}
                </dd>
              </div>
              <div class="preflight-grid__item">
                <dt>{{ t('数据来源') }}</dt>
                <dd class="mono">
                  {{ preflightReport.sources.map((item) => `${item.source}:${item.status}`).join(', ') || '—' }}
                </dd>
              </div>
              <div class="preflight-grid__item">
                <dt>{{ t('配置版本') }}</dt>
                <dd class="mono">{{ preflightReport.config.source }} · {{ preflightReport.config.version }}</dd>
              </div>
            </dl>

            <p v-if="preflightReport.testDelivery.reason" class="preflight-meta">
              {{ t('投递结论') }}: <span class="mono">{{ preflightReport.testDelivery.reason }}</span>
            </p>
            <p v-if="preflightReport.terminalReason" class="preflight-meta">
              {{ t('终态原因') }}: <span class="mono">{{ preflightReport.terminalReason }}</span>
            </p>

            <div v-if="preflightReport.toolSteps.length > 0" class="preflight-section">
              <span class="profile-section__label">
                Tools
                <span class="mono">{{ preflightReport.toolSteps.length }}</span>
              </span>
              <ul class="preflight-steps">
                <li v-for="step in preflightReport.toolSteps" :key="step.toolCallId" class="preflight-step mono">
                  <span>{{ step.toolName }}</span>
                  <span>{{ step.executionMode }}</span>
                  <span>{{ step.success ? 'OK' : 'FAILED' }}</span>
                </li>
              </ul>
            </div>

            <div v-if="preflightReport.hookSteps.length > 0" class="preflight-section">
              <span class="profile-section__label">
                Hooks
                <span class="mono">{{ preflightReport.hookSteps.length }}</span>
              </span>
              <ul class="preflight-steps">
                <li
                  v-for="step in preflightReport.hookSteps"
                  :key="step.hookId + (step.toolCallId || '')"
                  class="preflight-step mono"
                >
                  <span>{{ step.hookName }}</span>
                  <span>{{ step.executionMode }}</span>
                  <span>{{ step.status }}</span>
                </li>
              </ul>
            </div>

            <p class="profile-empty-line mono">traceId: {{ preflightReport.traceId }}</p>
          </template>
        </template>
      </div>

      <div class="dialog__footer">
        <template v-if="!preflightRunId">
          <button type="button" class="btn btn--secondary" :disabled="preflightStarting" @click="closePreflight">{{ t('取消') }}</button>
          <button type="button" class="btn btn--primary" :disabled="!canStartPreflight" @click="startPreflightRun">
            {{ preflightStarting ? t('发起中…') : t('发起试跑') }}
          </button>
        </template>
        <template v-else>
          <button
            v-if="preflightRunning"
            type="button"
            class="btn btn--danger-ghost"
            :disabled="preflightCancelling"
            @click="cancelPreflightRun"
          >
            {{ preflightCancelling ? t('取消中…') : t('取消运行') }}
          </button>
          <button type="button" class="btn btn--secondary" @click="closePreflight">{{ t('关闭') }}</button>
        </template>
      </div>
    </dialog>
  </div>
</template>

<style scoped>
.agents-page {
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

.registry-caption {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  white-space: nowrap;
}

.registry-strip {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 150px)) minmax(0, 1fr);
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #0a0a0a;
}

.registry-cell {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 4px;
  padding: var(--space-4) var(--space-5);
  border-right: 1px solid var(--border);
}

.registry-cell:last-child {
  border-right: 0;
}

.registry-cell__label {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.registry-cell__value {
  color: var(--text);
  font-size: var(--fs-20);
  font-weight: 600;
  letter-spacing: -0.03em;
  line-height: var(--lh-28);
}

.registry-cell__text {
  color: var(--text-secondary);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.registry-cell--note {
  justify-content: center;
}

.profile-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(340px, 1fr));
  gap: var(--space-4);
}

.profile-card {
  display: flex;
  min-width: 0;
  flex-direction: column;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel);
  transition: border-color var(--duration-fast) var(--ease-out);
}

.profile-card:hover {
  border-color: var(--border-strong);
}

.profile-card--skeleton {
  min-height: 268px;
}

.profile-skeleton__body {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4);
}

.profile-card__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-4) var(--space-4) var(--space-3);
  border-bottom: 1px solid var(--border-subtle);
}

.profile-identity {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 3px;
}

.profile-index {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
}

.profile-name {
  min-width: 0;
  color: var(--text);
  font-size: var(--fs-16);
  font-weight: 600;
  letter-spacing: -0.01em;
  line-height: var(--lh-24);
  overflow-wrap: anywhere;
}

.profile-state {
  display: inline-flex;
  align-items: center;
  flex: 0 0 auto;
  gap: 6px;
  color: #86efac;
  font-size: var(--fs-11);
  white-space: nowrap;
}

.profile-description {
  padding: var(--space-3) var(--space-4);
  color: var(--text-secondary);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
}

.profile-description--empty {
  color: var(--text-faint);
}

.profile-meta {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
  padding: 0 var(--space-4) var(--space-4);
}

.profile-meta__item {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: #080808;
}

.profile-meta__item dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.profile-meta__item dd {
  color: var(--text);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.profile-section {
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--border-subtle);
}

.profile-section__label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.profile-empty-line {
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.profile-card__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  margin-top: auto;
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--border);
}

.profile-card__actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.preflight-dialog {
  width: min(760px, calc(100vw - 32px));
}

.preflight-body {
  display: flex;
  max-height: 62vh;
  flex-direction: column;
  gap: var(--space-4);
  overflow-y: auto;
}

.preflight-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.preflight-status__badge {
  padding: 2px 8px;
  border: 1px solid var(--border-strong);
  border-radius: var(--radius-sm);
  background: #080808;
  color: #86efac;
  font-size: var(--fs-11);
  letter-spacing: 0.04em;
}

.preflight-meta {
  color: var(--text-faint);
  font-size: var(--fs-11);
  overflow-wrap: anywhere;
}

.preflight-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.preflight-preview {
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
  color: var(--text);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.preflight-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

.preflight-grid__item {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: #080808;
}

.preflight-grid__item dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.preflight-grid__item dd {
  color: var(--text);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.preflight-steps {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.preflight-step {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  gap: var(--space-3);
  padding: 4px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  font-size: var(--fs-11);
}

.profile-foot-note {
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.invoke-dialog {
  width: min(560px, calc(100vw - 32px));
}

.invoke-body {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.invoke-note {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #090909;
  color: var(--text-secondary);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.invoke-context {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

.invoke-context dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.invoke-context dd {
  color: var(--text);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.invoke-input {
  min-height: 104px;
}

.invoke-progress {
  display: flex;
  flex-direction: column;
  gap: 6px;
  color: var(--text-muted);
  font-size: var(--fs-12);
}

.invoke-error__text {
  min-width: 0;
  flex: 1 1 auto;
  overflow-wrap: anywhere;
}

.invoke-reply {
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.invoke-reply__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 6px 10px;
  border-bottom: 1px solid var(--border-subtle);
}

.invoke-reply__hint {
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.invoke-reply__text {
  max-height: 280px;
  overflow-y: auto;
  padding: var(--space-3) 10px;
  color: var(--text);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.invoke-footer-note {
  margin-right: auto;
  color: var(--text-faint);
  font-size: var(--fs-11);
}

@media (max-width: 900px) {
  .registry-strip {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .registry-cell--note {
    display: none;
  }
}

@media (max-width: 767px) {
  .profile-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .registry-cell {
    padding: var(--space-3) var(--space-4);
  }

  .invoke-footer-note {
    display: none;
  }
}
</style>

.profile-meta {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.profile-name a {
  color: inherit;
  text-decoration: none;
}

.profile-name a:hover {
  text-decoration: underline;
}

.field-hint {
  color: var(--text-faint);
  font-size: var(--fs-11);
  line-height: var(--lh-16);
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip {
  padding: 2px 8px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  font-size: var(--fs-11);
  overflow-wrap: anywhere;
}

.profile-empty-line {
  color: var(--text-faint);
  font-size: var(--fs-12);
}

.profile-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 0 var(--space-4) var(--space-4);
}

.profile-section__label {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.profile-card__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--border-subtle);
}

.profile-card__foot a.btn {
  text-decoration: none;
}

.invoke-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  color: var(--text-secondary);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}
