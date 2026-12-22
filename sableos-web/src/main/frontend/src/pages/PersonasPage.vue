<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import AppIcon from '../components/AppIcon.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  createPersona,
  deletePersona,
  instantiatePersona,
  listPersonas,
  updatePersona,
} from '../api/personas'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import {
  instantiationSignature,
  previewMatches,
} from '../utils/personaInstantiation'
import {
  cloneRecommendedSettings,
  mergeRecommendedSettings,
} from '../utils/personaSettings'
import type {
  PersonaDiagnosticView,
  PersonaInstantiationView,
  PersonaSource,
  PersonaView,
  UpsertPersonaPayload,
} from '../types/api'
import { t } from '../i18n'

const ID_PATTERN = /^[a-z0-9][a-z0-9-]{1,62}$/

const personas = ref<PersonaView[]>([])
const diagnostics = ref<PersonaDiagnosticView[]>([])
const loading = ref(false)
const refreshing = ref(false)
const error = shallowRef<ApiError | null>(null)

const sourceFilter = ref<PersonaSource | ''>('')
const categoryFilter = ref('')
const keywordFilter = ref('')

const detailTarget = ref<PersonaView | null>(null)
const formOpen = ref(false)
const editingId = ref<string | null>(null)
const formPending = ref(false)
const formError = shallowRef<ApiError | null>(null)
const formFieldError = ref('')
const formId = ref('')
const formName = ref('')
const formCategory = ref('engineering')
const formSummary = ref('')
const formTags = ref('')
const formVersion = ref('1')
const formTools = ref('')
const formMaxIterations = ref('')
const formMaxHistoryTurns = ref('')
const formTemperature = ref('')
const formSettingsBase = ref<Record<string, unknown>>({})
const formBody = ref('')

const deleteTarget = ref<PersonaView | null>(null)
const deletePending = ref(false)
const deleteError = shallowRef<ApiError | null>(null)

const instantiateTarget = ref<PersonaView | null>(null)
const agentName = ref('')
const providerName = ref('')
const providerModel = ref('')
const overrideTools = ref(false)
const instantiateTools = ref('')
const instantiateDescription = ref('')
const previewPending = ref(false)
const createPending = ref(false)
const instantiateError = shallowRef<ApiError | null>(null)
const previewResult = ref<PersonaInstantiationView | null>(null)
const previewSignature = ref('')

const builtinCount = computed(
  () => personas.value.filter((persona) => persona.source === 'BUILTIN').length,
)
const customCount = computed(() => personas.value.length - builtinCount.value)
const isEditing = computed(() => editingId.value !== null)
const formTitle = computed(() =>
  isEditing.value
    ? t('编辑人格 {id}', { id: editingId.value ?? '' })
    : t('新建自定义人格'),
)
const canSubmit = computed(
  () =>
    !formPending.value &&
    formId.value.trim().length > 0 &&
    formName.value.trim().length > 0 &&
    formCategory.value.trim().length > 0 &&
    formSummary.value.trim().length > 0 &&
    formBody.value.trim().length > 0,
)
const previewFresh = computed(() =>
  previewMatches(previewSignature.value, instantiateSignature()),
)

async function load(force = false): Promise<void> {
  if (loading.value) return
  if (!force && personas.value.length > 0 && !error.value) return
  loading.value = true
  error.value = null
  try {
    const response = await listPersonas({
      source: sourceFilter.value,
      category: categoryFilter.value,
      keyword: keywordFilter.value,
    })
    personas.value = response.items
    diagnostics.value = response.diagnostics
  } catch (caught) {
    error.value = normalizeError(caught)
    reportError(error.value, { toast: force })
  } finally {
    loading.value = false
  }
}

async function refresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  await load(true)
  if (!error.value) {
    pushToast(t('人格库已刷新'), 'success')
  }
  refreshing.value = false
}

async function applyFilters(): Promise<void> {
  await load(true)
}

async function clearFilters(): Promise<void> {
  sourceFilter.value = ''
  categoryFilter.value = ''
  keywordFilter.value = ''
  await load(true)
}

function sourceLabel(source: PersonaSource): string {
  return source === 'BUILTIN' ? t('内置') : t('自定义')
}

function settingsText(persona: PersonaView): string {
  const entries = Object.entries(persona.recommendedSettings)
  return entries.length === 0
    ? '—'
    : entries.map(([key, value]) => `${key}=${String(value)}`).join(', ')
}

function resetForm(): void {
  formId.value = ''
  formName.value = ''
  formCategory.value = 'engineering'
  formSummary.value = ''
  formTags.value = ''
  formVersion.value = '1'
  formTools.value = ''
  formMaxIterations.value = ''
  formMaxHistoryTurns.value = ''
  formTemperature.value = ''
  formSettingsBase.value = {}
  formBody.value = ''
  formError.value = null
  formFieldError.value = ''
}

function openCreate(): void {
  editingId.value = null
  resetForm()
  formOpen.value = true
}

function openEdit(persona: PersonaView): void {
  if (persona.readonly) return
  editingId.value = persona.id
  resetForm()
  formId.value = persona.id
  formName.value = persona.name
  formCategory.value = persona.category
  formSummary.value = persona.summary
  formTags.value = persona.tags.join(', ')
  formVersion.value = String(persona.version)
  formTools.value = persona.recommendedTools.join(', ')
  const maxIterations = persona.recommendedSettings.max_iterations
  const maxHistoryTurns = persona.recommendedSettings.max_history_turns
  const temperature = persona.recommendedSettings.temperature
  formSettingsBase.value = cloneRecommendedSettings(persona.recommendedSettings)
  formMaxIterations.value = maxIterations === undefined ? '' : String(maxIterations)
  formMaxHistoryTurns.value = maxHistoryTurns === undefined ? '' : String(maxHistoryTurns)
  formTemperature.value = temperature === undefined ? '' : String(temperature)
  formBody.value = persona.body
  formOpen.value = true
}

function closeForm(): void {
  if (!formPending.value) formOpen.value = false
}

function splitList(value: string): string[] {
  return value
    .split(',')
    .map((item) => item.trim())
    .filter((item) => item.length > 0)
}

function buildPayload(): UpsertPersonaPayload | null {
  const id = formId.value.trim()
  if (!ID_PATTERN.test(id)) {
    formFieldError.value = t('人格 id 只允许小写字母、数字与短横线，长度 2–63。')
    return null
  }
  if (!formName.value.trim() || !formCategory.value.trim() || !formSummary.value.trim()) {
    formFieldError.value = t('名称、分类与摘要不能为空。')
    return null
  }
  if (!formBody.value.trim()) {
    formFieldError.value = t('提示词正文不能为空。')
    return null
  }
  const version = Number.parseInt(formVersion.value, 10)
  if (!Number.isInteger(version) || version < 1) {
    formFieldError.value = t('版本必须是正整数。')
    return null
  }
  const settingUpdates: Record<string, unknown | null> = {}
  if (formMaxIterations.value.trim()) {
    const parsed = Number.parseInt(formMaxIterations.value, 10)
    if (!Number.isInteger(parsed) || parsed < 1) {
      formFieldError.value = t('max_iterations 必须是正整数。')
      return null
    }
    settingUpdates.max_iterations = parsed
  } else {
    settingUpdates.max_iterations = null
  }
  if (formMaxHistoryTurns.value.trim()) {
    const parsed = Number.parseInt(formMaxHistoryTurns.value, 10)
    if (!Number.isInteger(parsed) || parsed < 1) {
      formFieldError.value = t('max_history_turns 必须是正整数。')
      return null
    }
    settingUpdates.max_history_turns = parsed
  } else {
    settingUpdates.max_history_turns = null
  }
  if (formTemperature.value.trim()) {
    const parsed = Number.parseFloat(formTemperature.value)
    if (!Number.isFinite(parsed)) {
      formFieldError.value = t('temperature 必须是数字。')
      return null
    }
    settingUpdates.temperature = parsed
  } else {
    settingUpdates.temperature = null
  }
  return {
    id,
    name: formName.value.trim(),
    category: formCategory.value.trim(),
    summary: formSummary.value.trim(),
    tags: splitList(formTags.value),
    version,
    recommendedTools: splitList(formTools.value),
    recommendedSettings: mergeRecommendedSettings(formSettingsBase.value, settingUpdates),
    body: formBody.value,
  }
}

async function submitForm(): Promise<void> {
  const payload = buildPayload()
  if (!payload) return
  formPending.value = true
  formError.value = null
  formFieldError.value = ''
  try {
    if (editingId.value) {
      await updatePersona(editingId.value, payload)
      pushToast(t('自定义人格已更新'), 'success')
    } else {
      await createPersona(payload)
      pushToast(t('自定义人格已创建'), 'success')
    }
    formOpen.value = false
    await load(true)
  } catch (caught) {
    formError.value = normalizeError(caught)
    reportError(formError.value, { toast: false })
  } finally {
    formPending.value = false
  }
}

function askDelete(persona: PersonaView): void {
  if (persona.readonly) return
  deleteTarget.value = persona
  deleteError.value = null
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value) return
  deletePending.value = true
  deleteError.value = null
  try {
    await deletePersona(deleteTarget.value.id)
    pushToast(t('自定义人格已删除'), 'success')
    deleteTarget.value = null
    await load(true)
  } catch (caught) {
    deleteError.value = normalizeError(caught)
    reportError(deleteError.value, { toast: false })
  } finally {
    deletePending.value = false
  }
}

function openInstantiate(persona: PersonaView): void {
  instantiateTarget.value = persona
  agentName.value = ''
  providerName.value = ''
  providerModel.value = ''
  overrideTools.value = false
  instantiateTools.value = persona.recommendedTools.join(', ')
  instantiateDescription.value = persona.summary
  previewResult.value = null
  previewSignature.value = ''
  instantiateError.value = null
}

function closeInstantiate(): void {
  if (!previewPending.value && !createPending.value) {
    instantiateTarget.value = null
    previewResult.value = null
    previewSignature.value = ''
  }
}

function instantiatePayload(previewOnly: boolean) {
  return {
    agentName: agentName.value.trim(),
    provider: {
      name: providerName.value.trim(),
      model: providerModel.value.trim(),
    },
    tools: overrideTools.value ? splitList(instantiateTools.value) : null,
    description: instantiateDescription.value.trim() || null,
    previewOnly,
  }
}

function instantiateSignature(): string {
  if (!instantiateTarget.value) return ''
  const payload = instantiatePayload(false)
  return instantiationSignature({
    personaId: instantiateTarget.value.id,
    agentName: payload.agentName,
    providerName: payload.provider.name,
    providerModel: payload.provider.model,
    tools: payload.tools,
    description: payload.description,
  })
}

async function previewInstantiation(): Promise<void> {
  if (!instantiateTarget.value) return
  const targetId = instantiateTarget.value.id
  const signature = instantiateSignature()
  previewPending.value = true
  instantiateError.value = null
  try {
    const result = await instantiatePersona(targetId, instantiatePayload(true))
    if (instantiateTarget.value?.id === targetId && instantiateSignature() === signature) {
      previewResult.value = result
      previewSignature.value = signature
    }
  } catch (caught) {
    instantiateError.value = normalizeError(caught)
    reportError(instantiateError.value, { toast: false })
  } finally {
    previewPending.value = false
  }
}

async function confirmInstantiation(): Promise<void> {
  if (!instantiateTarget.value) return
  if (!previewFresh.value) {
    pushToast(t('表单已变更，请重新预览后再创建。'), 'info')
    return
  }
  const targetId = instantiateTarget.value.id
  const payload = instantiatePayload(false)
  const signature = instantiateSignature()
  createPending.value = true
  instantiateError.value = null
  try {
    const result = await instantiatePersona(targetId, payload)
    pushToast(t('Agent {name} 已创建', { name: result.agentName }), 'success')
    if (instantiateTarget.value?.id === targetId && instantiateSignature() === signature) {
      instantiateTarget.value = null
      previewResult.value = null
      previewSignature.value = ''
    }
  } catch (caught) {
    instantiateError.value = normalizeError(caught)
    reportError(instantiateError.value, { toast: false })
  } finally {
    createPending.value = false
  }
}

watch(refreshTick, () => {
  void load(true)
})

watch(instantiateSignature, () => {
  previewResult.value = null
  previewSignature.value = ''
  instantiateError.value = null
})

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page-shell page-stack personas-page">
    <PageHeader
      eyebrow="Personas / 062"
      :title="t('人格库')"
      :description="t('浏览内置角色模板，维护团队自定义人格，并以 copy-in 方式创建独立 Agent。内置预设始终只读。')"
    >
      <template #actions>
        <span class="count-note mono">
          {{ t('{builtin} 内置 · {custom} 自定义', { builtin: builtinCount, custom: customCount }) }}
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
        <button type="button" class="btn btn--primary btn--sm" @click="openCreate">
          <AppIcon name="plus" size="14" />
          {{ t('新建人格') }}
        </button>
      </template>
    </PageHeader>

    <form class="panel filter-bar" @submit.prevent="applyFilters">
      <div class="filter-field">
        <label class="form-label" for="persona-source">{{ t('来源') }}</label>
        <select id="persona-source" v-model="sourceFilter" class="select">
          <option value="">{{ t('全部') }}</option>
          <option value="BUILTIN">{{ t('内置') }}</option>
          <option value="CUSTOM">{{ t('自定义') }}</option>
        </select>
      </div>
      <div class="filter-field">
        <label class="form-label" for="persona-category">{{ t('分类') }}</label>
        <input
          id="persona-category"
          v-model="categoryFilter"
          class="input mono"
          :placeholder="t('例如 engineering')"
        />
      </div>
      <div class="filter-field filter-field--wide">
        <label class="form-label" for="persona-keyword">{{ t('关键词') }}</label>
        <input
          id="persona-keyword"
          v-model="keywordFilter"
          class="input"
          :placeholder="t('匹配 id、名称、摘要与标签')"
        />
      </div>
      <div class="filter-actions">
        <button type="submit" class="btn btn--secondary btn--sm" :disabled="loading">
          <AppIcon name="search" size="14" />
          {{ t('筛选') }}
        </button>
        <button type="button" class="btn btn--ghost btn--sm" @click="clearFilters">
          {{ t('清除') }}
        </button>
      </div>
    </form>

    <div v-if="loading && personas.length === 0" class="persona-skeleton" :aria-label="t('人格库加载中')">
      <SkeletonBlock v-for="index in 5" :key="index" width="100%" height="54px" />
    </div>

    <ErrorState
      v-else-if="error && personas.length === 0"
      :title="t('人格库加载失败')"
      :error="error"
      @retry="refresh"
      @inspect="openDiagnostics(error)"
    />

    <EmptyState
      v-else-if="personas.length === 0"
      :title="t('没有匹配的人格')"
      :description="t('调整筛选条件，或新建一个团队自定义人格。')"
      :action-label="t('新建人格')"
      icon="agents"
      @action="openCreate"
    />

    <template v-else>
      <div v-if="error" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="16" />
        <span>{{ error.message }} <span class="inline-alert__trace">traceId: {{ error.traceId || '—' }}</span></span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(error)">
          {{ t('诊断') }}
        </button>
      </div>

      <div v-if="diagnostics.length > 0" class="inline-alert inline-alert--warning">
        <AppIcon name="alert" size="16" />
        <span>
          {{ t('有 {count} 个自定义条目无法解析，已隔离且不影响列表。', { count: diagnostics.length }) }}
        </span>
        <button type="button" class="inline-alert__action" @click="detailTarget = null">
          {{ t('查看诊断') }}
        </button>
      </div>
      <ul v-if="diagnostics.length > 0" class="diagnostic-list mono">
        <li v-for="diagnostic in diagnostics" :key="`${diagnostic.id}-${diagnostic.code}`">
          {{ diagnostic.id }} · {{ diagnostic.code }} · {{ diagnostic.message }}
        </li>
      </ul>

      <div class="panel persona-panel">
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th scope="col">ID</th>
                <th scope="col">{{ t('名称') }}</th>
                <th scope="col">{{ t('分类') }}</th>
                <th scope="col">{{ t('摘要') }}</th>
                <th scope="col">{{ t('来源') }}</th>
                <th scope="col">{{ t('标签') }}</th>
                <th scope="col" class="is-actions">{{ t('操作') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="persona in personas" :key="persona.id">
                <td><span class="mono persona-id">{{ persona.id }}</span></td>
                <td>
                  <button type="button" class="link-button" @click="detailTarget = persona">
                    {{ persona.name }}
                  </button>
                </td>
                <td><span class="mono muted-cell">{{ persona.category }}</span></td>
                <td class="summary-cell">{{ persona.summary }}</td>
                <td>
                  <StatusChip
                    :label="persona.readonly ? t('内置 · 只读') : sourceLabel(persona.source)"
                    :tone="persona.readonly ? 'neutral' : 'accent'"
                  />
                </td>
                <td class="tag-cell">
                  <span v-for="tag in persona.tags" :key="tag" class="mini-tag">{{ tag }}</span>
                </td>
                <td class="is-actions">
                  <div class="row-actions">
                    <button type="button" class="btn btn--ghost btn--sm" @click="detailTarget = persona">
                      {{ t('详情') }}
                    </button>
                    <button type="button" class="btn btn--ghost btn--sm" @click="openInstantiate(persona)">
                      {{ t('创建 Agent') }}
                    </button>
                    <button
                      v-if="!persona.readonly"
                      type="button"
                      class="btn btn--ghost btn--sm"
                      @click="openEdit(persona)"
                    >
                      {{ t('编辑') }}
                    </button>
                    <button
                      v-if="!persona.readonly"
                      type="button"
                      class="btn btn--danger btn--sm"
                      @click="askDelete(persona)"
                    >
                      {{ t('删除') }}
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>

    <dialog v-if="detailTarget" class="dialog persona-detail-dialog" open aria-labelledby="persona-detail-title">
      <div class="dialog__head">
        <div>
          <div class="eyebrow">{{ detailTarget.source }} / {{ detailTarget.id }}</div>
          <h2 id="persona-detail-title" class="dialog__title">{{ detailTarget.name }}</h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" @click="detailTarget = null">
          <AppIcon name="close" size="16" />
        </button>
      </div>
      <div class="dialog__body detail-stack">
        <div class="detail-meta">
          <StatusChip
            :label="detailTarget.readonly ? t('内置 · 只读') : t('自定义')"
            :tone="detailTarget.readonly ? 'neutral' : 'accent'"
          />
          <span class="mono">{{ detailTarget.category }}</span>
          <span class="mono">v{{ detailTarget.version }}</span>
        </div>
        <p class="detail-summary">{{ detailTarget.summary }}</p>
        <div>
          <div class="detail-label">{{ t('标签') }}</div>
          <div class="tag-cell">
            <span v-for="tag in detailTarget.tags" :key="tag" class="mini-tag">{{ tag }}</span>
            <span v-if="detailTarget.tags.length === 0">—</span>
          </div>
        </div>
        <div>
          <div class="detail-label">{{ t('推荐工具（不自动授权）') }}</div>
          <div class="tag-cell">
            <span v-for="tool in detailTarget.recommendedTools" :key="tool" class="mini-tag mono">{{ tool }}</span>
            <span v-if="detailTarget.recommendedTools.length === 0">—</span>
          </div>
        </div>
        <div>
          <div class="detail-label">{{ t('推荐参数') }}</div>
          <div class="mono detail-settings">{{ settingsText(detailTarget) }}</div>
        </div>
        <div>
          <div class="detail-label">{{ t('提示词正文') }}</div>
          <pre class="persona-body">{{ detailTarget.body }}</pre>
        </div>
        <div v-if="detailTarget.readonly" class="form-note">
          <AppIcon name="shield" size="14" />
          {{ t('内置人格为只读基线；如需调整，请复制为自定义人格后再编辑。') }}
        </div>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" @click="detailTarget = null">{{ t('关闭') }}</button>
        <button type="button" class="btn btn--primary" @click="openInstantiate(detailTarget); detailTarget = null">
          {{ t('基于此人格创建 Agent') }}
        </button>
      </div>
    </dialog>

    <dialog v-if="formOpen" class="dialog persona-form-dialog" open aria-labelledby="persona-form-title">
      <div class="dialog__head">
        <div>
          <div class="eyebrow">{{
            isEditing ? t('Custom persona') : t('New persona')
          }}</div>
          <h2 id="persona-form-title" class="dialog__title">{{ formTitle }}</h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" :disabled="formPending" @click="closeForm">
          <AppIcon name="close" size="16" />
        </button>
      </div>
      <div class="dialog__body form-stack">
        <div class="form-note">
          <AppIcon name="info" size="14" />
          {{ t('自定义人格保存在 .sableos/personas/<id>/PERSONA.md；id 创建后不可修改。') }}
        </div>
        <div class="form-grid">
          <div class="form-field">
            <label class="form-label" for="persona-id">id</label>
            <input
              id="persona-id"
              v-model="formId"
              class="input mono"
              :disabled="isEditing || formPending"
              placeholder="team-reviewer"
            />
          </div>
          <div class="form-field">
            <label class="form-label" for="persona-name">{{ t('名称') }}</label>
            <input id="persona-name" v-model="formName" class="input" :disabled="formPending" />
          </div>
          <div class="form-field">
            <label class="form-label" for="persona-category-input">{{ t('分类') }}</label>
            <input id="persona-category-input" v-model="formCategory" class="input mono" :disabled="formPending" />
          </div>
          <div class="form-field">
            <label class="form-label" for="persona-version">{{ t('版本') }}</label>
            <input id="persona-version" v-model="formVersion" class="input mono" inputmode="numeric" :disabled="formPending" />
          </div>
        </div>
        <div class="form-field">
          <label class="form-label" for="persona-summary">{{ t('摘要') }}</label>
          <input id="persona-summary" v-model="formSummary" class="input" :disabled="formPending" />
        </div>
        <div class="form-field">
          <label class="form-label" for="persona-tags">{{ t('标签（逗号分隔）') }}</label>
          <input id="persona-tags" v-model="formTags" class="input" :disabled="formPending" />
        </div>
        <div class="form-field">
          <label class="form-label" for="persona-tools">{{ t('推荐工具（逗号分隔，不自动授权）') }}</label>
          <input id="persona-tools" v-model="formTools" class="input mono" :disabled="formPending" />
        </div>
        <div class="form-grid">
          <div class="form-field">
            <label class="form-label" for="persona-max-iterations">max_iterations</label>
            <input id="persona-max-iterations" v-model="formMaxIterations" class="input mono" inputmode="numeric" :disabled="formPending" />
          </div>
          <div class="form-field">
            <label class="form-label" for="persona-max-history-turns">max_history_turns</label>
            <input id="persona-max-history-turns" v-model="formMaxHistoryTurns" class="input mono" inputmode="numeric" :disabled="formPending" />
          </div>
          <div class="form-field">
            <label class="form-label" for="persona-temperature">temperature</label>
            <input id="persona-temperature" v-model="formTemperature" class="input mono" inputmode="decimal" :disabled="formPending" />
          </div>
        </div>
        <div class="form-field">
          <label class="form-label" for="persona-body">{{ t('提示词正文') }}</label>
          <textarea
            id="persona-body"
            v-model="formBody"
            class="textarea persona-body-input"
            :disabled="formPending"
            :placeholder="t('描述角色职责、工作方式与输出要求。实例化后会成为 AGENT.md 的正文。')"
          />
        </div>
        <p v-if="formFieldError" class="field-error">{{ formFieldError }}</p>
        <div v-if="formError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>{{ formError.message }} <span class="inline-alert__trace">traceId: {{ formError.traceId || '—' }}</span></span>
          <button type="button" class="inline-alert__action" @click="openDiagnostics(formError)">
            {{ t('诊断') }}
          </button>
        </div>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" :disabled="formPending" @click="closeForm">{{ t('取消') }}</button>
        <button type="button" class="btn btn--primary" :disabled="!canSubmit" @click="submitForm">
          {{ formPending ? t('保存中…') : t('保存') }}
        </button>
      </div>
    </dialog>

    <dialog v-if="instantiateTarget" class="dialog persona-instantiate-dialog" open aria-labelledby="persona-instantiate-title">
      <div class="dialog__head">
        <div>
          <div class="eyebrow">Copy-in / {{ instantiateTarget.id }}</div>
          <h2 id="persona-instantiate-title" class="dialog__title">
            {{ t('基于「{name}」创建 Agent', { name: instantiateTarget.name }) }}
          </h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" :disabled="previewPending || createPending" @click="closeInstantiate">
          <AppIcon name="close" size="16" />
        </button>
      </div>
      <div class="dialog__body form-stack">
        <p class="form-note">
          <AppIcon name="info" size="14" />
          {{ t('创建后 AGENT.md 与源人格完全解耦；修改或删除源人格不会影响该 Agent。provider 必须显式填写。') }}
        </p>
        <div class="form-grid">
          <div class="form-field">
            <label class="form-label" for="instantiate-agent-name">{{ t('Agent 名') }}</label>
            <input id="instantiate-agent-name" v-model="agentName" class="input mono" placeholder="my-reviewer" />
          </div>
          <div class="form-field">
            <label class="form-label" for="instantiate-provider">provider.name</label>
            <input id="instantiate-provider" v-model="providerName" class="input mono" placeholder="mock" />
          </div>
          <div class="form-field">
            <label class="form-label" for="instantiate-model">provider.model</label>
            <input id="instantiate-model" v-model="providerModel" class="input mono" placeholder="mock-model" />
          </div>
          <div class="form-field">
            <label class="form-label" for="instantiate-description">{{ t('描述') }}</label>
            <input id="instantiate-description" v-model="instantiateDescription" class="input" />
          </div>
        </div>
        <label class="checkbox-row">
          <input v-model="overrideTools" type="checkbox" />
          <span>{{ t('覆写工具列表') }}</span>
        </label>
        <div v-if="overrideTools" class="form-field">
          <label class="form-label" for="instantiate-tools">{{ t('工具（逗号分隔）') }}</label>
          <input id="instantiate-tools" v-model="instantiateTools" class="input mono" />
        </div>
        <div v-if="instantiateError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>{{ instantiateError.message }} <span class="inline-alert__trace">traceId: {{ instantiateError.traceId || '—' }}</span></span>
        </div>
        <p v-if="!previewFresh" class="form-note">
          <AppIcon name="info" size="14" />
          {{ t('创建前需要先预览当前表单；任何字段变更都会使旧预览失效。') }}
        </p>
        <div v-if="previewResult" class="preview-stack">
          <div class="preview-head">
            <div class="detail-label">{{ t('预览 AGENT.md') }}</div>
            <StatusChip :label="previewResult.warnings.length === 0 ? t('无告警') : t('{count} 条告警', { count: previewResult.warnings.length })" :tone="previewResult.warnings.length === 0 ? 'success' : 'warning'" />
          </div>
          <ul v-if="previewResult.warnings.length > 0" class="warning-list">
            <li v-for="warning in previewResult.warnings" :key="warning">{{ warning }}</li>
          </ul>
          <pre class="agent-preview">{{ previewResult.agentMarkdown }}</pre>
        </div>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" :disabled="previewPending || createPending" @click="closeInstantiate">{{ t('取消') }}</button>
        <button type="button" class="btn btn--secondary" :disabled="previewPending || createPending" @click="previewInstantiation">
          <AppIcon name="search" size="14" />
          {{ previewPending ? t('预览中…') : t('预览') }}
        </button>
        <button type="button" class="btn btn--primary" :disabled="previewPending || createPending || !previewFresh" @click="confirmInstantiation">
          <AppIcon name="play" size="14" />
          {{ createPending ? t('创建中…') : t('创建 Agent') }}
        </button>
      </div>
    </dialog>

    <ConfirmDialog
      :open="deleteTarget !== null"
      :title="t('删除自定义人格？')"
      :description="t('删除后源模板不可恢复；已经 copy-in 创建的 Agent 不受影响。人格：{id}', { id: deleteTarget?.id ?? '' })"
      :confirm-label="t('确认删除')"
      :pending="deletePending"
      danger
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    >
      <div v-if="deleteError" class="inline-alert inline-alert--danger delete-error">
        <AppIcon name="alert" size="15" />
        <span>{{ deleteError.message }} <span class="inline-alert__trace">traceId: {{ deleteError.traceId || '—' }}</span></span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(deleteError)">
          {{ t('诊断') }}
        </button>
      </div>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.personas-page {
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

.count-note {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.06em;
  white-space: nowrap;
}

.filter-bar {
  display: grid;
  align-items: end;
  grid-template-columns: 160px minmax(160px, 0.7fr) minmax(220px, 1.3fr) auto;
  gap: var(--space-3);
  padding: var(--space-4);
}

.filter-field {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 6px;
}

.filter-actions {
  display: flex;
  gap: 6px;
}

.persona-skeleton {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: var(--space-5);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel);
}

.persona-panel {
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

.data-table .is-actions {
  width: 1%;
  text-align: right;
  white-space: nowrap;
}

.persona-id {
  color: var(--text);
  white-space: nowrap;
}

.muted-cell {
  color: var(--text-muted);
}

.summary-cell {
  min-width: 260px;
  max-width: 460px;
  color: var(--text-secondary);
  line-height: var(--lh-18);
}

.tag-cell {
  display: flex;
  min-width: 120px;
  flex-wrap: wrap;
  gap: 4px;
}

.mini-tag {
  padding: 1px 6px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #090909;
  color: var(--text-muted);
  font-size: 10px;
  line-height: 16px;
  white-space: nowrap;
}

.row-actions {
  display: flex;
  justify-content: flex-end;
  gap: 4px;
}

.link-button {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--accent);
  cursor: pointer;
  font: inherit;
  text-align: left;
}

.link-button:hover {
  text-decoration: underline;
}

.diagnostic-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 0;
  padding: 0 0 0 18px;
  color: var(--text-muted);
  font-size: var(--fs-11);
}

.persona-detail-dialog,
.persona-form-dialog,
.persona-instantiate-dialog {
  width: min(920px, calc(100vw - 32px));
}

.persona-form-dialog,
.persona-instantiate-dialog {
  width: min(780px, calc(100vw - 32px));
}

.detail-stack,
.form-stack,
.preview-stack {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.detail-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-3);
  color: var(--text-muted);
}

.detail-summary {
  color: var(--text-secondary);
  line-height: var(--lh-20);
}

.detail-label {
  margin-bottom: 6px;
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.detail-settings {
  color: var(--text-secondary);
  font-size: var(--fs-11);
  overflow-wrap: anywhere;
}

.persona-body,
.agent-preview {
  max-height: 42vh;
  margin: 0;
  overflow: auto;
  padding: var(--space-4);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #050505;
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--fs-11);
  line-height: var(--lh-18);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}

.persona-body-input {
  min-height: 220px;
  font-family: var(--font-mono);
}

.checkbox-row {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--text-secondary);
  font-size: var(--fs-12);
}

.preview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.warning-list {
  margin: 0;
  padding-left: 18px;
  color: #fcd34d;
  font-size: var(--fs-11);
}

.delete-error {
  margin-top: var(--space-3);
}

@media (max-width: 900px) {
  .filter-bar {
    grid-template-columns: 1fr 1fr;
  }

  .filter-field--wide,
  .filter-actions {
    grid-column: 1 / -1;
  }
}

@media (max-width: 600px) {
  .filter-bar,
  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
