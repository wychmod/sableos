<script setup lang="ts">
import { computed, nextTick, onMounted, ref, shallowRef, watch } from 'vue'
import AppIcon from '../components/AppIcon.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import CopyButton from '../components/CopyButton.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import { bearerToken, normalizeError, type ApiError } from '../api/client'
import {
  approveMemoryCandidate,
  createMemoryEntry,
  getAgentMemory,
  invalidateMemoryEntry,
  listMemoryCandidates,
  listMemoryEntries,
  reconcileMemoryCandidate,
  rejectMemoryCandidate,
} from '../api/endpoints'
import { loadProfiles, profiles, profilesError, profilesLoading } from '../composables/useProfiles'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import type { MemoryCandidateView, MemoryEntryView, MemoryView } from '../types/api'
import { t } from '../i18n'
import { formatClock, formatDateTime } from '../utils/format'

interface MemorySection {
  level: number
  title: string
  bullets: string[]
  paragraphs: string[]
  raw: string
}

const profileInput = ref('')
const activeProfile = ref('')
const memory = shallowRef<MemoryView | null>(null)
const loading = ref(false)
const refreshing = ref(false)
const error = shallowRef<ApiError | null>(null)
const fieldError = ref('')
const lastLoadedAt = ref<Date | null>(null)
const profileField = ref<HTMLInputElement | null>(null)

const content = computed(() => memory.value?.content ?? '')
const hasContent = computed(() => content.value.trim().length > 0)
const charCount = computed(() => content.value.length)

const parsed = computed(() => {
  const lines = content.value.replace(/\r\n/g, '\n').split('\n')
  const intro: string[] = []
  const sections: MemorySection[] = []
  let current: MemorySection | null = null

  for (const line of lines) {
    const heading = /^(#{2,4})\s+(.*)$/.exec(line)
    if (heading) {
      if (current) sections.push(current)
      current = {
        level: heading[1]?.length ?? 2,
        title: (heading[2] ?? '').trim(),
        bullets: [],
        paragraphs: [],
        raw: '',
      }
      continue
    }

    if (current) {
      current.raw += `${line}\n`
      const bullet = /^\s*[-*]\s+(.*)$/.exec(line)
      if (bullet) {
        current.bullets.push((bullet[1] ?? '').trim())
      } else if (line.trim().length > 0) {
        current.paragraphs.push(line.trimEnd())
      }
    } else if (line.trim().length > 0) {
      intro.push(line.trimEnd())
    }
  }

  if (current) sections.push(current)
  return { intro: intro.join('\n'), sections }
})

const sectionCount = computed(() => parsed.value.sections.length)
const lastLoadedLabel = computed(() =>
  lastLoadedAt.value ? formatClock(lastLoadedAt.value) : '—',
)

function sectionMeta(section: MemorySection): string {
  if (section.bullets.length > 0 && section.paragraphs.length === 0) {
    return t('{count} 条记录', { count: section.bullets.length })
  }
  const lines = section.raw.split('\n').filter((line) => line.trim().length > 0).length
  return t('{count} 行', { count: lines })
}

// ---------------------------------------------------------------- 027：结构化条目与候选审核
// 条目清单直接读 GET /agents/{name}/memory/entries（core 的 listEntries 已含鉴权与 403）；
// 作废走 DELETE /memory/entries/{entryId}，候选批准 / 拒绝 / 对账是另一组端点。

const SCOPES: Array<'CORE' | 'ARCHIVAL'> = ['CORE', 'ARCHIVAL']
const CATEGORIES = ['PREFERENCE', 'CONVENTION', 'FACT', 'CONSTRAINT', 'OTHER'] as const
const MAX_ENTRY_CHARS = 2000

const authenticated = ref(bearerToken().length > 0)
const entries = ref<MemoryEntryView[]>([])
const includeInvalidated = ref(false)
const entriesLoading = ref(false)
const entriesError = shallowRef<ApiError | null>(null)
/** 端点尚未合并到当前后端时返回 404：单独成态，明确提示，不按「没有条目」静默降级。 */
const entriesEndpointMissing = ref(false)

const entryOpen = ref(false)
const entryPending = ref(false)
const entryError = shallowRef<ApiError | null>(null)
const entryFieldError = ref('')
const entryScope = ref<'CORE' | 'ARCHIVAL'>('CORE')
const entryContent = ref('')
const entryCategory = ref('')
const entryExpiresAt = ref('')
const contentField = ref<HTMLTextAreaElement | null>(null)

const invalidateTarget = ref<MemoryEntryView | null>(null)
const invalidatePending = ref(false)

const candidates = ref<MemoryCandidateView[]>([])
const candidatesLoading = ref(false)
const candidatesError = shallowRef<ApiError | null>(null)
const candidateBusyId = ref<string | null>(null)
const candidateScope = ref<Record<string, 'CORE' | 'ARCHIVAL'>>({})

const pendingCandidates = computed(() =>
  candidates.value.filter(
    (candidate) =>
      candidate.status === 'PENDING' || candidate.status === 'PENDING_RECONCILIATION',
  ),
)

function entryLengthOk(): boolean {
  const length = entryContent.value.trim().length
  return length > 0 && length <= MAX_ENTRY_CHARS
}

const canCreateEntry = computed(
  () => !entryPending.value && authenticated.value && entryLengthOk(),
)

function scopeLabel(scope: string | null): string {
  if (scope === 'CORE') return 'CORE'
  if (scope === 'ARCHIVAL') return 'ARCHIVAL'
  return '—'
}

function scopeTone(scope: string | null): 'accent' | 'neutral' {
  return scope === 'CORE' ? 'accent' : 'neutral'
}

/**
 * 条目来源：`confirmedBy` 在手工写入与候选批准两条路径上都会写操作者，不能作为判据；
 * 真正的区分是候选写入才带 `correlationId` / `sourceRunId` / `sourceSessionId`（手工写入三者均为 null）。
 */
function entrySourceLabel(entry: MemoryEntryView): string {
  return entry.correlationId || entry.sourceRunId || entry.sourceSessionId
    ? t('候选批准')
    : t('手工写入')
}

function entrySourceTone(entry: MemoryEntryView): 'success' | 'neutral' {
  return entry.correlationId || entry.sourceRunId || entry.sourceSessionId ? 'success' : 'neutral'
}

/** 来源会话 / 运行的展示串；都没有时返回空串，模板据此决定是否显示。 */
function entrySourceDetail(entry: MemoryEntryView): string {
  if (entry.sourceSessionId) return entry.sourceSessionId
  return entry.sourceRunId ?? ''
}

function candidateStatusLabel(status: string): string {
  if (status === 'PENDING') return t('待审核')
  if (status === 'WRITING') return t('写入中')
  if (status === 'APPROVED') return t('已批准')
  if (status === 'REJECTED') return t('已拒绝')
  if (status === 'EXPIRED') return t('已过期')
  if (status === 'PENDING_RECONCILIATION') return t('待对账')
  return status
}

function candidateStatusTone(status: string): 'success' | 'failure' | 'warning' | 'neutral' {
  if (status === 'APPROVED') return 'success'
  if (status === 'REJECTED') return 'failure'
  if (status === 'EXPIRED') return 'neutral'
  return 'warning'
}

/** 顶栏令牌可能随时变动，每次拉数据都重读，不缓存成模块级常量。 */
function refreshAuthState(): boolean {
  authenticated.value = bearerToken().length > 0
  return authenticated.value
}

/** 条目列表：失败时保留错误态，404 单独标成「端点未就绪」。 */
async function loadEntries(): Promise<void> {
  const name = activeProfile.value.trim()
  if (!name) return
  if (!refreshAuthState()) {
    entries.value = []
    entriesError.value = null
    entriesEndpointMissing.value = false
    return
  }
  entriesLoading.value = true
  entriesError.value = null
  entriesEndpointMissing.value = false
  try {
    entries.value = await listMemoryEntries(name, includeInvalidated.value)
  } catch (caught) {
    const apiError = normalizeError(caught)
    entries.value = []
    entriesError.value = apiError
    entriesEndpointMissing.value = apiError.httpStatus === 404
    reportError(apiError, { toast: false })
  } finally {
    entriesLoading.value = false
  }
}

/** 候选列表与条目列表是两条独立请求：一条失败不影响另一条呈现。 */
async function loadCandidates(): Promise<void> {
  const name = activeProfile.value.trim()
  if (!name) return
  if (!refreshAuthState()) {
    candidates.value = []
    candidatesError.value = null
    return
  }
  candidatesLoading.value = true
  candidatesError.value = null
  try {
    candidates.value = await listMemoryCandidates(name)
  } catch (caught) {
    const apiError = normalizeError(caught)
    candidates.value = []
    candidatesError.value = apiError
    reportError(apiError, { toast: false })
  } finally {
    candidatesLoading.value = false
  }
}

async function loadStructured(): Promise<void> {
  if (!activeProfile.value.trim()) return
  await Promise.all([loadEntries(), loadCandidates()])
}

async function toggleIncludeInvalidated(): Promise<void> {
  includeInvalidated.value = !includeInvalidated.value
  await loadEntries()
}

function openEntryForm(): void {
  entryScope.value = 'CORE'
  entryContent.value = ''
  entryCategory.value = ''
  entryExpiresAt.value = ''
  entryError.value = null
  entryFieldError.value = ''
  entryOpen.value = true
  void nextTick(() => contentField.value?.focus())
}

function closeEntryForm(): void {
  if (entryPending.value) return
  entryOpen.value = false
}

function toInstant(value: string): string | null {
  if (!value) return null
  const parsed = new Date(value)
  if (Number.isNaN(parsed.getTime())) return null
  return parsed.toISOString()
}

async function submitEntry(): Promise<void> {
  if (!canCreateEntry.value) return
  const name = activeProfile.value.trim()
  if (!name) return
  const expiresAt = toInstant(entryExpiresAt.value)
  if (entryExpiresAt.value && !expiresAt) {
    entryFieldError.value = t('有效期格式无效。')
    return
  }
  if (expiresAt && new Date(expiresAt).getTime() <= Date.now()) {
    entryFieldError.value = t('有效期必须晚于当前时间。')
    return
  }
  entryFieldError.value = ''
  entryPending.value = true
  entryError.value = null
  try {
    await createMemoryEntry(name, {
      scope: entryScope.value,
      content: entryContent.value.trim(),
      category: entryCategory.value || null,
      expiresAt,
    })
    entryOpen.value = false
    pushToast(t('记忆条目已写入'), 'success')
    // 以服务端清单为准，不在前端拼一条乐观记录。
    await loadEntries()
  } catch (caught) {
    const apiError = normalizeError(caught)
    entryError.value = apiError
    reportError(apiError, { toast: false })
  } finally {
    entryPending.value = false
  }
}

function askInvalidate(row: MemoryEntryView): void {
  invalidateTarget.value = row
}

async function confirmInvalidate(): Promise<void> {
  const target = invalidateTarget.value
  const name = activeProfile.value.trim()
  if (!target || !name) return
  invalidatePending.value = true
  try {
    await invalidateMemoryEntry(name, target.entryId)
    invalidateTarget.value = null
    pushToast(t('记忆条目已作废'), 'success')
    await loadEntries()
  } catch (caught) {
    reportError(normalizeError(caught), { toast: true })
  } finally {
    invalidatePending.value = false
  }
}

function scopeFor(candidate: MemoryCandidateView): 'CORE' | 'ARCHIVAL' {
  return (
    candidateScope.value[candidate.id] ??
    (candidate.suggestedScope === 'ARCHIVAL' ? 'ARCHIVAL' : 'CORE')
  )
}

function setScope(candidate: MemoryCandidateView, scope: 'CORE' | 'ARCHIVAL'): void {
  candidateScope.value = { ...candidateScope.value, [candidate.id]: scope }
}

async function approve(candidate: MemoryCandidateView): Promise<void> {
  const name = activeProfile.value.trim()
  if (!name || candidateBusyId.value) return
  candidateBusyId.value = candidate.id
  try {
    const updated = await approveMemoryCandidate(name, candidate.id, {
      scope: scopeFor(candidate),
    })
    candidates.value = candidates.value.map((item) => (item.id === updated.id ? updated : item))
    pushToast(t('候选已批准并写入'), 'success')
    // 批准会新增一条长期记忆条目：立刻回读条目清单。
    if (updated.writtenEntryId) {
      await loadEntries()
    }
  } catch (caught) {
    reportError(normalizeError(caught), { toast: true })
  } finally {
    candidateBusyId.value = null
  }
}

async function reject(candidate: MemoryCandidateView): Promise<void> {
  const name = activeProfile.value.trim()
  if (!name || candidateBusyId.value) return
  candidateBusyId.value = candidate.id
  try {
    const updated = await rejectMemoryCandidate(name, candidate.id, null)
    candidates.value = candidates.value.map((item) => (item.id === updated.id ? updated : item))
    pushToast(t('候选已拒绝'), 'success')
  } catch (caught) {
    reportError(normalizeError(caught), { toast: true })
  } finally {
    candidateBusyId.value = null
  }
}

async function reconcile(candidate: MemoryCandidateView): Promise<void> {
  const name = activeProfile.value.trim()
  if (!name || candidateBusyId.value) return
  candidateBusyId.value = candidate.id
  try {
    const updated = await reconcileMemoryCandidate(name, candidate.id)
    candidates.value = candidates.value.map((item) => (item.id === updated.id ? updated : item))
    pushToast(t('对账已执行'), 'success')
    // 对账可能把候选收敛成 APPROVED 并真正落库，条目清单需要跟着刷新。
    if (updated.writtenEntryId && updated.status === 'APPROVED') {
      await loadEntries()
    }
  } catch (caught) {
    reportError(normalizeError(caught), { toast: true })
  } finally {
    candidateBusyId.value = null
  }
}

function selectProfile(name: string): void {
  profileInput.value = name
  void loadMemory(name)
}

async function loadMemory(name: string, options: { silent?: boolean } = {}): Promise<void> {
  const profile = name.trim()
  if (!profile) {
    fieldError.value = t('请输入 Agent 名称。')
    profileField.value?.focus()
    return
  }

  if (loading.value && activeProfile.value === profile) return

  fieldError.value = ''
  loading.value = true
  error.value = null
  activeProfile.value = profile
  entries.value = []
  entriesError.value = null
  entriesEndpointMissing.value = false
  candidates.value = []
  candidatesError.value = null
  try {
    memory.value = await getAgentMemory(profile)
    lastLoadedAt.value = new Date()
  } catch (caught) {
    const apiError = normalizeError(caught)
    error.value = apiError
    memory.value = null
    reportError(apiError, { toast: options.silent !== true })
  } finally {
    loading.value = false
  }
  // 全文与结构化数据是两条独立请求：全文可用时结构化账号仍可能 401，错误各自呈现。
  await loadStructured()
}

async function refresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  await loadProfiles(true)
  await loadMemory(activeProfile.value, { silent: true })
  if (!error.value) {
    pushToast(t('长期记忆已刷新'), 'success')
  }
  refreshing.value = false
}

function loadCurrent(): void {
  void loadMemory(profileInput.value)
}

watch(refreshTick, () => {
  void loadProfiles(true)
  void loadMemory(activeProfile.value, { silent: true })
})

onMounted(async () => {
  await loadProfiles()
  // 第 30 节：记忆按 Agent 隔离，默认选第一个已注册 Agent（不再有全局 memory 端点）
  const first = profiles.value[0]?.name
  if (first) {
    profileInput.value = first
    void loadMemory(first, { silent: true })
  }
})

watch(
  () => profiles.value.length,
  (length) => {
    if (length > 0 && !activeProfile.value) {
      const first = profiles.value[0]?.name
      if (first) {
        profileInput.value = first
        void loadMemory(first, { silent: true })
      }
    }
  },
)
</script>

<template>
  <div class="page-shell page-stack memory-page">
    <PageHeader
      eyebrow="Long-term memory / 05"
      :title="t('长期记忆')"
      :description="t('查看 Agent 写入的长期记忆全文，并管理结构化的核心 / 归档条目与待审核候选。')"
    >
      <template #actions>
        <span class="readonly-badge">
          <AppIcon name="info" size="12" />
          {{ t('全文只读 · 条目可管理') }}
        </span>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="refreshing || loading"
          @click="refresh"
        >
          <AppIcon name="refresh" size="14" :class="{ spinning: refreshing || loading }" />
          {{ refreshing ? t('刷新中') : t('刷新') }}
        </button>
      </template>
    </PageHeader>

    <section class="panel memory-selector" :aria-label="t('选择 Profile')">
      <form class="memory-form" @submit.prevent="loadCurrent">
        <div class="form-field memory-form__field">
          <label class="form-label" for="memory-profile">Agent</label>
          <input
            id="memory-profile"
            ref="profileField"
            v-model="profileInput"
            class="input mono"
            list="memory-profile-options"
            placeholder="weather-daily"
            autocomplete="off"
            :aria-invalid="Boolean(fieldError)"
            @input="fieldError = ''"
          />
          <datalist id="memory-profile-options">
            <option v-for="profile in profiles" :key="profile.name" :value="profile.name" />
          </datalist>
        </div>
        <button type="submit" class="btn btn--primary memory-form__submit" :disabled="loading">
          <AppIcon name="memory" size="14" />
          {{ loading ? t('读取中…') : t('读取记忆') }}
        </button>
      </form>

      <div v-if="fieldError" class="field-error memory-field-error">{{ fieldError }}</div>

      <div v-if="profilesError" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="15" />
        <span>
          {{ t('Agent 清单加载失败：{message}', { message: profilesError.message }) }}
          <span class="inline-alert__trace">traceId: {{ profilesError.traceId || '—' }}</span>
        </span>
        <button type="button" class="inline-alert__action" @click="loadProfiles(true)">{{ t('重试') }}</button>
      </div>

      <div class="profile-shortcuts">
        <span class="profile-shortcuts__label">
          {{ profilesLoading ? t('正在加载 Agent 清单…') : t('已注册 Agent') }}
        </span>
        <div v-if="profiles.length > 0" class="chip-row">
          <button
            v-for="profile in profiles"
            :key="profile.name"
            type="button"
            class="chip chip--action"
            :class="{ 'chip--active': activeProfile === profile.name && hasContent }"
            @click="selectProfile(profile.name)"
          >
            {{ profile.name }}
          </button>
        </div>
        <span v-else-if="!profilesLoading" class="profile-shortcuts__empty">
          {{ t('没有可选 Agent，可直接手动输入 profile 名。') }}
        </span>
      </div>
    </section>

    <div class="memory-meta">
      <span class="memory-meta__item mono">profile: {{ memory?.profile || activeProfile }}</span>
      <span class="memory-meta__item mono">{{ charCount.toLocaleString('zh-CN') }} chars</span>
      <span class="memory-meta__item mono">{{ sectionCount }} sections</span>
      <span class="memory-meta__item">{{ t('最后读取 {time}', { time: lastLoadedLabel }) }}</span>
      <span class="memory-meta__item memory-meta__hint">{{ t('内容原样展示，不做改写') }}</span>
    </div>

    <!-- 027：结构化条目（新增 / 作废）与待审核候选 -->
    <section class="panel entry-panel" :aria-label="t('结构化记忆条目')">
      <header class="panel__head">
        <div class="panel__title-group">
          <span class="eyebrow">Structured entries</span>
          <h2 class="panel__title">{{ t('结构化条目') }}</h2>
          <span class="panel__meta">
            {{ t('带来源、分类、有效期与作废状态；作废后不再注入上下文') }}
          </span>
        </div>
        <div class="button-row">
          <label class="opt-in">
            <input
              type="checkbox"
              :checked="includeInvalidated"
              :disabled="entriesLoading || !activeProfile"
              @change="toggleIncludeInvalidated"
            />
            <span>{{ t('含已作废条目') }}</span>
          </label>
          <button
            type="button"
            class="btn btn--secondary btn--sm"
            :disabled="entriesLoading || !activeProfile"
            @click="loadEntries"
          >
            <AppIcon name="refresh" size="13" :class="{ spinning: entriesLoading }" />
            {{ t('刷新条目') }}
          </button>
          <button
            type="button"
            class="btn btn--primary btn--sm"
            :disabled="!activeProfile"
            @click="openEntryForm"
          >
            <AppIcon name="plus" size="13" />
            {{ t('新增条目') }}
          </button>
        </div>
      </header>

      <div class="panel__body entry-body">
        <div v-if="!authenticated" class="inline-alert inline-alert--warning">
          <AppIcon name="info" size="15" />
          <span>{{ t('写入与作废需要认证：请先在顶栏填写 Bearer 令牌（候选请求一律 401）。') }}</span>
        </div>

        <div v-if="entriesEndpointMissing" class="inline-alert inline-alert--warning">
          <AppIcon name="info" size="15" />
          <span>
            {{ t('条目列表端点尚未就绪（GET /api/v1/agents/{name}/memory/entries 返回 404）。后端合并后可刷新重试。') }}
            <span class="inline-alert__trace">traceId: {{ entriesError?.traceId || '—' }}</span>
          </span>
          <button type="button" class="inline-alert__action" @click="loadEntries">
            {{ t('重新检查') }}
          </button>
        </div>

        <div v-else-if="entriesError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>
            {{ entriesError.message }}
            <span class="inline-alert__trace">traceId: {{ entriesError.traceId || '—' }}</span>
          </span>
          <button type="button" class="inline-alert__action" @click="openDiagnostics(entriesError)">
            {{ t('诊断') }}
          </button>
        </div>

        <div v-if="entriesLoading && entries.length === 0" class="entry-loading">
          <SkeletonBlock v-for="index in 3" :key="index" width="100%" height="40px" />
        </div>

        <p
          v-else-if="entries.length === 0 && !entriesError && authenticated"
          class="entry-empty"
        >
          {{
            includeInvalidated
              ? t('该 Agent 还没有任何长期记忆条目。')
              : t('还没有生效中的条目。新增一条，或先批准下面的候选。')
          }}
        </p>

        <div v-else-if="entries.length > 0" class="entry-table-wrap">
          <table class="entry-table">
            <thead>
              <tr>
                <th scope="col">scope</th>
                <th scope="col">{{ t('内容') }}</th>
                <th scope="col">{{ t('分类') }}</th>
                <th scope="col">{{ t('来源') }}</th>
                <th scope="col">{{ t('有效期') }}</th>
                <th scope="col">{{ t('状态') }}</th>
                <th scope="col" class="is-actions">{{ t('操作') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in entries" :key="row.entryId">
                <td>
                  <StatusChip :label="scopeLabel(row.scope)" :tone="scopeTone(row.scope)" />
                </td>
                <td class="entry-content">
                  <span>{{ row.content }}</span>
                  <span class="entry-id mono">{{ row.entryId }}</span>
                </td>
                <td class="mono muted-cell">{{ row.category || '—' }}</td>
                <td>
                  <div class="entry-source">
                    <StatusChip
                      :label="entrySourceLabel(row)"
                      :tone="entrySourceTone(row)"
                    />
                    <span
                      v-if="entrySourceDetail(row)"
                      class="entry-source__detail mono"
                      :title="entrySourceDetail(row)"
                    >
                      {{ entrySourceDetail(row) }}
                    </span>
                  </div>
                </td>
                <td class="muted-cell">
                  {{ row.expiresAt ? formatDateTime(row.expiresAt) : t('永不过期') }}
                </td>
                <td>
                  <StatusChip v-if="row.invalidatedAt" :label="t('已作废')" tone="failure" />
                  <StatusChip v-else-if="row.expired" :label="t('已过期')" tone="warning" />
                  <StatusChip v-else :label="t('生效中')" tone="success" />
                </td>
                <td class="is-actions">
                  <button
                    type="button"
                    class="btn btn--danger btn--sm"
                    :disabled="Boolean(row.invalidatedAt)"
                    @click="askInvalidate(row)"
                  >
                    {{ t('作废') }}
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <p v-if="entries.length > 0" class="entry-note">
          <AppIcon name="info" size="13" />
          {{ t('清单来自 GET /api/v1/agents/{name}/memory/entries，默认只列未作废条目。') }}
        </p>

        <div class="candidate-block">
          <div class="candidate-block__head">
            <div>
              <span class="eyebrow">Pending candidates</span>
              <span class="candidate-block__count mono">
                {{ t('{count} 条待审核', { count: pendingCandidates.length }) }}
              </span>
            </div>
          </div>

          <div v-if="candidatesLoading" class="entry-loading">
            <SkeletonBlock width="80%" height="14px" />
            <SkeletonBlock width="60%" height="14px" />
          </div>

          <p v-else-if="!authenticated" class="entry-empty">
            {{ t('未认证，无法读取候选；填写 Bearer 令牌后可查看与审核。') }}
          </p>

          <p v-else-if="pendingCandidates.length === 0" class="entry-empty">
            {{ t('没有待审核候选。候选由运行结束后的异步提取产生，默认双层关闭。') }}
          </p>

          <ul v-else class="candidate-list">
            <li v-for="candidate in pendingCandidates" :key="candidate.id" class="candidate-item">
              <div class="candidate-item__main">
                <p class="candidate-item__text">
                  {{ candidate.approvedContent || candidate.factSummary || t('（空候选）') }}
                </p>
                <div class="candidate-item__meta">
                  <StatusChip
                    :label="candidateStatusLabel(candidate.status)"
                    :tone="candidateStatusTone(candidate.status)"
                  />
                  <span v-if="candidate.category" class="chip">{{ candidate.category }}</span>
                  <span v-if="candidate.sensitiveFlagged" class="chip chip--warn">
                    {{ t('疑似敏感') }}
                  </span>
                  <span v-if="candidate.statusReason" class="candidate-item__reason">
                    {{ candidate.statusReason }}
                  </span>
                  <span class="candidate-item__id mono">{{ candidate.id }}</span>
                  <CopyButton :value="candidate.id" :label="t('复制候选 ID')" />
                </div>
                <p v-if="candidate.sourceSessionId" class="candidate-item__source mono">
                  {{ t('来源会话：{id}', { id: candidate.sourceSessionId }) }}
                </p>
              </div>

              <div class="candidate-item__actions">
                <select
                  class="select candidate-scope"
                  :value="scopeFor(candidate)"
                  :aria-label="t('批准后的 scope')"
                  :disabled="candidateBusyId === candidate.id || !authenticated"
                  @change="
                    setScope(
                      candidate,
                      ($event.target as HTMLSelectElement).value as 'CORE' | 'ARCHIVAL',
                    )
                  "
                >
                  <option v-for="scope in SCOPES" :key="scope" :value="scope">{{ scope }}</option>
                </select>
                <button
                  type="button"
                  class="btn btn--primary btn--sm"
                  :disabled="candidateBusyId === candidate.id || !authenticated"
                  @click="approve(candidate)"
                >
                  {{ t('批准') }}
                </button>
                <button
                  type="button"
                  class="btn btn--secondary btn--sm"
                  :disabled="candidateBusyId === candidate.id || !authenticated"
                  @click="reject(candidate)"
                >
                  {{ t('拒绝') }}
                </button>
                <button
                  v-if="candidate.status === 'PENDING_RECONCILIATION'"
                  type="button"
                  class="btn btn--ghost btn--sm"
                  :disabled="candidateBusyId === candidate.id || !authenticated"
                  @click="reconcile(candidate)"
                >
                  {{ t('对账') }}
                </button>
              </div>
            </li>
          </ul>

          <div v-if="candidatesError" class="inline-alert inline-alert--danger">
            <AppIcon name="alert" size="15" />
            <span>{{ candidatesError.message }}</span>
          </div>
        </div>
      </div>
    </section>

    <section class="panel memory-panel">
      <div v-if="loading" class="memory-loading" :aria-label="t('记忆加载中')">
        <SkeletonBlock width="28%" height="18px" />
        <SkeletonBlock width="86%" height="12px" />
        <SkeletonBlock width="64%" height="12px" />
        <SkeletonBlock width="100%" height="120px" />
      </div>

      <ErrorState
        v-else-if="error"
        :title="t('长期记忆读取失败')"
        :error="error"
        @retry="loadMemory(activeProfile)"
        @inspect="openDiagnostics(error)"
      />

      <EmptyState
        v-else-if="!hasContent"
        :title="t('该 Agent 还没有写入长期记忆')"
        :description="t('后端返回了空内容，这是正常状态，不代表读取失败。Agent 在运行期写入记忆后会出现在这里。')"
        :action-label="t('重新读取')"
        icon="memory"
        @action="loadMemory(activeProfile)"
      />

      <article v-else class="memory-doc">
        <header class="memory-doc__head">
          <div>
            <span class="eyebrow">Memory transcript</span>
            <h2 class="memory-doc__title mono">{{ memory?.profile }}</h2>
          </div>
          <span class="memory-doc__note">{{ t('全文视图') }}</span>
        </header>

        <div v-if="parsed.intro" class="memory-intro">{{ parsed.intro }}</div>

        <section
          v-for="(section, index) in parsed.sections"
          :key="`${section.title}-${index}`"
          class="memory-section"
          :class="{ 'memory-section--primary': section.level <= 2 }"
        >
          <header class="memory-section__head">
            <div class="memory-section__title-group">
              <span class="memory-section__index mono">
                {{ String(index + 1).padStart(2, '0') }}
              </span>
              <h3 class="memory-section__title" :class="{ 'memory-section__title--top': section.level <= 2 }">
                {{ section.title }}
              </h3>
            </div>
            <span class="memory-section__meta mono">{{ sectionMeta(section) }}</span>
          </header>

          <ul v-if="section.bullets.length > 0 && section.paragraphs.length === 0" class="memory-list">
            <li v-for="(bullet, bulletIndex) in section.bullets" :key="bulletIndex" class="memory-list__item">
              <span class="memory-list__marker" aria-hidden="true" />
              <span>{{ bullet }}</span>
            </li>
          </ul>

          <pre v-else class="memory-pre">{{ section.raw.trimEnd() }}</pre>
        </section>

        <footer class="memory-doc__foot">
          <AppIcon name="memory" size="13" />
          {{ t('全文按后端原样渲染，控制台不改写也不检索；条目的新增与作废在上方的结构化区域。') }}
        </footer>
      </article>
    </section>

    <dialog
      v-if="entryOpen"
      class="dialog entry-dialog"
      open
      aria-labelledby="memory-entry-title"
      @cancel.prevent="closeEntryForm"
    >
      <div class="dialog__head">
        <div>
          <div class="eyebrow">New memory entry</div>
          <h2 id="memory-entry-title" class="dialog__title">
            {{ t('新增记忆条目') }}
          </h2>
        </div>
        <button
          type="button"
          class="icon-button"
          :aria-label="t('关闭')"
          :disabled="entryPending"
          @click="closeEntryForm"
        >
          <AppIcon name="close" size="16" />
        </button>
      </div>

      <div class="dialog__body form-stack">
        <p class="form-note">
          <AppIcon name="info" size="14" />
          {{ t('scope 必须显式选择：CORE 永不截断，ARCHIVAL 可截断且过期或作废后不注入。') }}
        </p>

        <div class="form-field">
          <label class="form-label" for="entry-scope">scope</label>
          <select id="entry-scope" v-model="entryScope" class="select" :disabled="entryPending">
            <option v-for="scope in SCOPES" :key="scope" :value="scope">{{ scope }}</option>
          </select>
        </div>

        <div class="form-field">
          <label class="form-label" for="entry-content">
            {{ t('内容') }}
            <span class="char-count mono">
              {{ entryContent.trim().length }} / {{ MAX_ENTRY_CHARS }}
            </span>
          </label>
          <textarea
            id="entry-content"
            ref="contentField"
            v-model="entryContent"
            class="textarea"
            :placeholder="t('例如：所有并发锁使用 ReentrantLock，禁止在 synchronized 内做阻塞 IO')"
            :disabled="entryPending"
            :aria-invalid="Boolean(entryFieldError)"
          />
        </div>

        <div class="form-row">
          <div class="form-field">
            <label class="form-label" for="entry-category">
              {{ t('分类') }}
              <span class="optional-label">{{ t('可选') }}</span>
            </label>
            <select
              id="entry-category"
              v-model="entryCategory"
              class="select"
              :disabled="entryPending"
            >
              <option value="">{{ t('不指定') }}</option>
              <option v-for="category in CATEGORIES" :key="category" :value="category">
                {{ category }}
              </option>
            </select>
          </div>

          <div class="form-field">
            <label class="form-label" for="entry-expires">
              {{ t('有效期') }}
              <span class="optional-label">{{ t('可选') }}</span>
            </label>
            <input
              id="entry-expires"
              v-model="entryExpiresAt"
              class="input"
              type="datetime-local"
              :disabled="entryPending"
            />
          </div>
        </div>

        <p v-if="entryFieldError" class="field-error">{{ entryFieldError }}</p>

        <div v-if="entryError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>
            {{ entryError.message }}
            <span class="inline-alert__trace">traceId: {{ entryError.traceId || '—' }}</span>
          </span>
          <button type="button" class="inline-alert__action" @click="openDiagnostics(entryError)">
            {{ t('诊断') }}
          </button>
        </div>
      </div>

      <div class="dialog__footer">
        <button
          type="button"
          class="btn btn--secondary"
          :disabled="entryPending"
          @click="closeEntryForm"
        >
          {{ t('取消') }}
        </button>
        <button
          type="button"
          class="btn btn--primary"
          :disabled="!canCreateEntry"
          @click="submitEntry"
        >
          {{ entryPending ? t('保存中…') : t('写入条目') }}
        </button>
      </div>
    </dialog>

    <ConfirmDialog
      :open="invalidateTarget !== null"
      :title="t('作废该记忆条目？')"
      :description="
        t('作废后该条目不再注入上下文，且不会自动恢复。条目 ID：{id}', {
          id: invalidateTarget?.entryId ?? '',
        })
      "
      :confirm-label="t('确认作废')"
      :pending="invalidatePending"
      danger
      @cancel="invalidateTarget = null"
      @confirm="confirmInvalidate"
    />
  </div>
</template>

<style scoped>
.memory-page {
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

.readonly-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #090909;
  color: var(--text-muted);
  font-size: var(--fs-11);
  white-space: nowrap;
}

.entry-panel {
  min-width: 0;
}

.entry-body {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.entry-loading {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.entry-empty {
  color: var(--text-muted);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.entry-table-wrap {
  overflow-x: auto;
}

.entry-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-12);
}

.entry-table th,
.entry-table td {
  padding: 9px 10px;
  border-bottom: 1px solid var(--border-subtle);
  text-align: left;
  vertical-align: top;
}

.entry-table th {
  color: var(--text-faint);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  white-space: nowrap;
}

.entry-table tbody tr:last-child td {
  border-bottom: 0;
}

.entry-table .is-actions {
  width: 1%;
  text-align: right;
  white-space: nowrap;
}

.entry-content {
  display: flex;
  min-width: 240px;
  flex-direction: column;
  gap: 3px;
  color: var(--text);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.entry-id {
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.entry-source {
  display: flex;
  min-width: 140px;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
}

.entry-source__detail {
  max-width: 180px;
  overflow: hidden;
  color: var(--text-faint);
  font-size: 10px;
  line-height: 14px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted-cell {
  color: var(--text-muted);
  overflow-wrap: anywhere;
}

.entry-note {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--text-faint);
  font-size: var(--fs-11);
  line-height: var(--lh-18);
}

.candidate-block {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding-top: var(--space-4);
  border-top: 1px solid var(--border-subtle);
}

.candidate-block__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
}

.candidate-block__count {
  color: var(--text-faint);
  font-size: 10px;
}

.candidate-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.candidate-item {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.candidate-item__main {
  display: flex;
  min-width: 240px;
  flex: 1 1 320px;
  flex-direction: column;
  gap: 6px;
}

.candidate-item__text {
  color: var(--text);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.candidate-item__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.candidate-item__reason {
  color: var(--text-muted);
  font-size: var(--fs-11);
}

.candidate-item__id {
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.candidate-item__source {
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.candidate-item__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.candidate-scope {
  width: auto;
  height: 28px;
  padding: 0 6px;
  font-size: var(--fs-11);
}

.chip--warn {
  border-color: rgba(245, 158, 11, 0.4);
  color: #fcd34d;
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.form-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #090909;
  color: var(--text-muted);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.form-row {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--space-3);
}

.optional-label {
  color: var(--text-faint);
  font-size: var(--fs-11);
  font-weight: 400;
}

.char-count {
  color: var(--text-faint);
  font-size: 10px;
  font-weight: 400;
}

.entry-dialog {
  width: min(620px, calc(100vw - 32px));
}

.memory-selector {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-4) var(--space-5);
}

.memory-form {
  display: flex;
  align-items: flex-end;
  gap: var(--space-3);
  flex-wrap: wrap;
}

.memory-form__field {
  min-width: 200px;
  flex: 1 1 240px;
  max-width: 360px;
}

.memory-form__submit {
  height: 36px;
  flex: 0 0 auto;
}

.memory-field-error {
  margin-top: calc(var(--space-1) * -1);
}

.profile-shortcuts {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding-top: var(--space-3);
  border-top: 1px solid var(--border-subtle);
}

.profile-shortcuts__label {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  white-space: nowrap;
}

.profile-shortcuts__empty {
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip--action {
  cursor: pointer;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    border-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.chip--action:hover {
  border-color: var(--border-strong);
  background: var(--hover);
  color: var(--text);
}

.chip--active {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

.memory-meta {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  flex-wrap: wrap;
  padding: 0 var(--space-1);
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.memory-meta__item {
  white-space: nowrap;
}

.memory-meta__hint {
  margin-left: auto;
  color: var(--text-faint);
}

.memory-panel {
  min-width: 0;
}

.memory-loading {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-5);
}

.memory-doc {
  display: flex;
  flex-direction: column;
}

.memory-doc__head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-5);
  border-bottom: 1px solid var(--border);
}

.memory-doc__title {
  margin-top: 2px;
  color: var(--text);
  font-size: var(--fs-16);
  font-weight: 600;
  line-height: var(--lh-24);
  overflow-wrap: anywhere;
}

.memory-doc__note {
  color: var(--text-faint);
  font-size: var(--fs-11);
  white-space: nowrap;
}

.memory-intro {
  padding: var(--space-4) var(--space-5);
  border-bottom: 1px solid var(--border-subtle);
  color: var(--text-secondary);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.memory-section {
  padding: var(--space-4) var(--space-5) var(--space-5);
  border-bottom: 1px solid var(--border-subtle);
}

.memory-section:last-of-type {
  border-bottom: 0;
}

.memory-section__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
  margin-bottom: var(--space-3);
}

.memory-section__title-group {
  display: flex;
  min-width: 0;
  align-items: baseline;
  gap: var(--space-3);
}

.memory-section__index {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
}

.memory-section--primary .memory-section__index {
  color: var(--accent);
}

.memory-section__title {
  color: var(--text-secondary);
  font-size: var(--fs-13);
  font-weight: 600;
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
}

.memory-section__title--top {
  color: var(--text);
  font-size: var(--fs-14);
  line-height: var(--lh-22);
}

.memory-section__meta {
  flex: 0 0 auto;
  color: var(--text-faint);
  font-size: 10px;
  white-space: nowrap;
}

.memory-list {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.memory-list__item {
  display: grid;
  align-items: start;
  grid-template-columns: 8px minmax(0, 1fr);
  gap: var(--space-3);
  color: var(--text);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
}

.memory-list__marker {
  width: 4px;
  height: 4px;
  margin-top: 8px;
  border-radius: 1px;
  background: var(--text-faint);
}

.memory-section--primary .memory-list__marker {
  background: var(--accent);
}

.memory-pre {
  margin: 0;
  overflow-x: auto;
  padding: var(--space-3);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: #080808;
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.memory-doc__foot {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-5);
  border-top: 1px solid var(--border);
  background: #0a0a0a;
  color: var(--text-faint);
  font-size: var(--fs-11);
}

@media (max-width: 767px) {
  .memory-selector {
    padding: var(--space-4);
  }

  .memory-form__field {
    max-width: none;
    flex-basis: 100%;
  }

  .memory-form__submit {
    width: 100%;
  }

  .memory-doc__head,
  .memory-section,
  .memory-intro,
  .memory-doc__foot {
    padding-right: var(--space-4);
    padding-left: var(--space-4);
  }

  .memory-meta__hint {
    margin-left: 0;
  }
}
</style>
