<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import AppIcon from '../components/AppIcon.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError, type ApiError } from '../api/client'
import {
  createKnowledgeBase,
  deleteKnowledgeBase,
  deleteKnowledgeDocument,
  listKnowledgeBases,
  listKnowledgeDocuments,
  listKnowledgeGenerations,
  rebuildKnowledgeBase,
  searchKnowledgeBase,
  uploadKnowledgeDocument,
} from '../api/knowledge'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import type {
  KnowledgeBaseView,
  KnowledgeDocumentView,
  KnowledgeGenerationView,
  KnowledgeSearchView,
} from '../types/api'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'
import {
  boundAgentsFromError,
  formatBytes,
  formatLineRange,
  generationTone,
  isKnowledgeBaseInUse,
  knowledgeStatusTone,
} from '../utils/knowledge'

const bases = ref<KnowledgeBaseView[]>([])
const loading = ref(false)
const refreshing = ref(false)
const error = shallowRef<ApiError | null>(null)
const selectedId = ref('')
const documents = ref<KnowledgeDocumentView[]>([])
const generations = ref<KnowledgeGenerationView[]>([])
const detailLoading = ref(false)
const detailError = shallowRef<ApiError | null>(null)

const selected = computed(() => bases.value.find((base) => base.id === selectedId.value) ?? null)
const activeGeneration = computed(
  () => generations.value.find((generation) => generation.id === selected.value?.activeGenerationId) ?? null,
)
const capacity = computed(() => ({
  documents: selected.value?.documentCount ?? 0,
  bytes: formatBytes(selected.value?.totalBytes ?? 0),
  chunks: selected.value?.chunkCount ?? 0,
}))

async function refreshList(): Promise<void> {
  loading.value = bases.value.length === 0
  refreshing.value = true
  try {
    const items = await listKnowledgeBases()
    bases.value = items
    error.value = null
    if (!items.some((base) => base.id === selectedId.value)) {
      selectedId.value = items[0]?.id ?? ''
    }
  } catch (failure) {
    error.value = normalizeError(failure)
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

async function refreshDetail(): Promise<void> {
  const kbId = selectedId.value
  if (!kbId) {
    documents.value = []
    generations.value = []
    detailLoading.value = false
    return
  }
  detailLoading.value = true
  try {
    const [nextDocuments, nextGenerations] = await Promise.all([
      listKnowledgeDocuments(kbId),
      listKnowledgeGenerations(kbId),
    ])
    if (selectedId.value !== kbId) {
      return
    }
    documents.value = nextDocuments
    generations.value = nextGenerations
    detailError.value = null
  } catch (failure) {
    if (selectedId.value === kbId) {
      detailError.value = normalizeError(failure)
    }
  } finally {
    if (selectedId.value === kbId) {
      detailLoading.value = false
    }
  }
}

async function refreshAll(): Promise<void> {
  await refreshList()
  await refreshDetail()
}

watch(selectedId, () => {
  searchResult.value = null
  searchError.value = null
  void refreshDetail()
})

onMounted(() => {
  void refreshList()
})

// ---------------------------------------------------------------- 新建知识库
const createOpen = ref(false)
const createPending = ref(false)
const createError = shallowRef<ApiError | null>(null)
const createFieldError = ref('')
const form = reactive({
  name: '',
  description: '',
  chunkSize: 800,
  chunkOverlap: 120,
  embeddingProvider: '',
  embeddingModel: '',
})

function openCreate(): void {
  form.name = ''
  form.description = ''
  form.chunkSize = 800
  form.chunkOverlap = 120
  form.embeddingProvider = ''
  form.embeddingModel = ''
  createError.value = null
  createFieldError.value = ''
  createOpen.value = true
}

function closeCreate(): void {
  if (!createPending.value) {
    createOpen.value = false
  }
}

async function submitCreate(): Promise<void> {
  if (form.name.trim().length === 0) {
    createFieldError.value = t('知识库名称不能为空')
    return
  }
  createFieldError.value = ''
  createPending.value = true
  try {
    const created = await createKnowledgeBase({
      name: form.name.trim(),
      description: form.description.trim() || null,
      chunkSize: form.chunkSize,
      chunkOverlap: form.chunkOverlap,
      embeddingProvider: form.embeddingProvider.trim() || null,
      embeddingModel: form.embeddingModel.trim() || null,
    })
    createOpen.value = false
    pushToast(t('已创建知识库：{name}', { name: created.name }), 'success')
    await refreshList()
    selectedId.value = created.id
    await refreshDetail()
  } catch (failure) {
    createError.value = normalizeError(failure)
  } finally {
    createPending.value = false
  }
}

// ---------------------------------------------------------------- 上传与重建
const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const rebuilding = ref(false)

function chooseFile(): void {
  fileInput.value?.click()
}

async function onFileSelected(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  const base = selected.value
  if (!file || !base) {
    return
  }
  uploading.value = true
  try {
    const result = await uploadKnowledgeDocument(base.id, file)
    pushToast(
      result.deduplicated
        ? t('文档已存在，已复用：{name}', { name: file.name })
        : t('已上传文档：{name}', { name: file.name }),
      'success',
    )
    await refreshAll()
  } catch (failure) {
    reportError(failure)
  } finally {
    uploading.value = false
    input.value = ''
  }
}

async function rebuildIndex(): Promise<void> {
  const base = selected.value
  if (!base) {
    return
  }
  rebuilding.value = true
  try {
    const generation = await rebuildKnowledgeBase(base.id)
    pushToast(t('已触发重建：{id}', { id: generation.id }), 'info')
    await refreshDetail()
    await refreshList()
    // 构建在服务端异步执行：短暂等待后自动刷新一次；长任务可随时手动刷新。
    window.setTimeout(() => {
      if (selectedId.value === base.id) {
        void refreshAll()
      }
    }, 1500)
  } catch (failure) {
    reportError(failure)
  } finally {
    rebuilding.value = false
  }
}

// ---------------------------------------------------------------- 删除文档
const documentTarget = ref<KnowledgeDocumentView | null>(null)
const documentDeleteOpen = ref(false)
const documentDeleting = ref(false)

function askDeleteDocument(document: KnowledgeDocumentView): void {
  documentTarget.value = document
  documentDeleteOpen.value = true
}

async function confirmDeleteDocument(): Promise<void> {
  const base = selected.value
  const target = documentTarget.value
  if (!base || !target) {
    return
  }
  documentDeleting.value = true
  try {
    await deleteKnowledgeDocument(base.id, target.id)
    documentDeleteOpen.value = false
    pushToast(t('已删除文档：{name}', { name: target.path }), 'success')
    await refreshAll()
  } catch (failure) {
    reportError(failure)
  } finally {
    documentDeleting.value = false
  }
}

// ---------------------------------------------------------------- 删除知识库（含 409 保护）
const deleteOpen = ref(false)
const deletePending = ref(false)
const deleteTarget = ref<KnowledgeBaseView | null>(null)
const blockedOpen = ref(false)
const blockedAgents = ref<string[]>([])

function askDeleteBase(): void {
  if (!selected.value) {
    return
  }
  deleteTarget.value = selected.value
  blockedAgents.value = []
  deleteOpen.value = true
}

async function confirmDeleteBase(): Promise<void> {
  const target = deleteTarget.value
  if (!target) {
    return
  }
  deletePending.value = true
  try {
    await deleteKnowledgeBase(target.id)
    deleteOpen.value = false
    pushToast(t('已删除知识库：{name}', { name: target.name }), 'success')
    selectedId.value = ''
    await refreshList()
  } catch (failure) {
    const apiError = normalizeError(failure)
    if (isKnowledgeBaseInUse(apiError)) {
      blockedAgents.value = boundAgentsFromError(apiError)
      deleteOpen.value = false
      blockedOpen.value = true
    } else {
      reportError(failure)
    }
  } finally {
    deletePending.value = false
  }
}

// ---------------------------------------------------------------- 调试检索
const searchQuery = ref('')
const searchTopK = ref(5)
const searching = ref(false)
const searchResult = shallowRef<KnowledgeSearchView | null>(null)
const searchError = shallowRef<ApiError | null>(null)

async function runSearch(): Promise<void> {
  const base = selected.value
  if (!base || searchQuery.value.trim().length === 0) {
    return
  }
  searching.value = true
  try {
    searchResult.value = await searchKnowledgeBase(base.id, searchQuery.value.trim(), searchTopK.value)
    searchError.value = null
  } catch (failure) {
    searchError.value = normalizeError(failure)
  } finally {
    searching.value = false
  }
}
</script>

<template>
  <div class="page-shell page-stack knowledge-page">
    <PageHeader
      eyebrow="Knowledge / 063"
      :title="t('知识库')"
      :description="t('管理共享文档语料、索引代与调试检索。重建期间检索持续读取 ACTIVE 代。')"
    >
      <template #actions>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="refreshing || loading"
          @click="refreshAll"
        >
          <AppIcon name="refresh" size="14" :class="{ spinning: refreshing || loading }" />
          {{ refreshing || loading ? t('刷新中') : t('刷新') }}
        </button>
        <button type="button" class="btn btn--primary btn--sm" @click="openCreate">
          <AppIcon name="plus" size="14" />
          {{ t('新建知识库') }}
        </button>
      </template>
    </PageHeader>

    <div v-if="loading && bases.length === 0" class="knowledge-skeleton" :aria-label="t('知识库加载中')">
      <SkeletonBlock v-for="index in 4" :key="index" width="100%" height="64px" />
    </div>

    <ErrorState
      v-else-if="error && bases.length === 0"
      :title="t('知识库加载失败')"
      :error="error"
      @retry="refreshList"
      @inspect="openDiagnostics(error)"
    />

    <EmptyState
      v-else-if="bases.length === 0"
      :title="t('还没有知识库')"
      :description="t('创建一个知识库后即可上传文档、重建索引与调试检索。')"
      :action-label="t('新建知识库')"
      icon="memory"
      @action="openCreate"
    />

    <template v-else>
      <div v-if="error" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="16" />
        <span>{{ error.message }}</span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(error)">
          {{ t('诊断') }}
        </button>
      </div>

      <div class="knowledge-layout">
        <aside class="panel knowledge-list" :aria-label="t('知识库列表')">
          <div class="knowledge-list__head">
            <span class="eyebrow">{{ t('知识库列表') }}</span>
            <span class="count-note mono">{{ bases.length }}</span>
          </div>
          <button
            v-for="base in bases"
            :key="base.id"
            type="button"
            class="knowledge-list__item"
            :class="{ 'is-active': base.id === selectedId }"
            @click="selectedId = base.id"
          >
            <span class="knowledge-list__name">{{ base.name }}</span>
            <span class="knowledge-list__id mono">{{ base.id }}</span>
            <span class="knowledge-list__meta">
              <StatusChip :label="base.generationStatus || t('未建索引')" :tone="generationTone(base.generationStatus)" />
              <span class="mono">{{ t('文档 {count} 篇', { count: base.documentCount }) }}</span>
            </span>
          </button>
        </aside>

        <section v-if="selected" class="knowledge-main">
          <div class="panel knowledge-detail">
            <div class="knowledge-detail__head">
              <div class="knowledge-detail__title-group">
                <div class="eyebrow mono">{{ selected.id }}</div>
                <h2 class="knowledge-detail__title">{{ selected.name }}</h2>
                <p v-if="selected.description" class="knowledge-detail__description">{{ selected.description }}</p>
              </div>
              <div class="knowledge-detail__actions">
                <input
                  ref="fileInput"
                  type="file"
                  class="knowledge-file-input"
                  accept=".md,.txt,.html,.htm,.csv,.json,.pdf"
                  @change="onFileSelected"
                />
                <button type="button" class="btn btn--secondary btn--sm" :disabled="uploading" @click="chooseFile">
                  <AppIcon name="plus" size="14" />
                  {{ uploading ? t('上传中…') : t('上传文档') }}
                </button>
                <button type="button" class="btn btn--secondary btn--sm" :disabled="rebuilding" @click="rebuildIndex">
                  <AppIcon name="refresh" size="14" :class="{ spinning: rebuilding }" />
                  {{ rebuilding ? t('重建中…') : t('重建索引') }}
                </button>
                <button type="button" class="btn btn--danger btn--sm" @click="askDeleteBase">
                  <AppIcon name="close" size="14" />
                  {{ t('删除知识库') }}
                </button>
              </div>
            </div>

            <div class="knowledge-meta-grid">
              <div class="knowledge-meta">
                <span class="knowledge-meta__label">{{ t('容量') }}</span>
                <span class="knowledge-meta__value">{{ capacity.documents }} · {{ capacity.bytes }} · {{ capacity.chunks }}</span>
                <span class="knowledge-meta__hint">{{ t('文档 · 总大小 · 分块') }}</span>
              </div>
              <div class="knowledge-meta">
                <span class="knowledge-meta__label">{{ t('索引代状态') }}</span>
                <StatusChip
                  :label="activeGeneration?.status || selected.generationStatus || t('未建索引')"
                  :tone="generationTone(activeGeneration?.status || selected.generationStatus)"
                />
                <span class="knowledge-meta__hint mono">
                  {{ activeGeneration ? t('生成编号 {no}', { no: activeGeneration.generationNo }) : '—' }}
                </span>
              </div>
              <div class="knowledge-meta">
                <span class="knowledge-meta__label">{{ t('分块大小 / 重叠') }}</span>
                <span class="knowledge-meta__value mono">{{ selected.chunkSize }} / {{ selected.chunkOverlap }}</span>
              </div>
              <div class="knowledge-meta">
                <span class="knowledge-meta__label">Embedding</span>
                <span class="knowledge-meta__value mono">
                  {{ selected.embeddingProvider || t('未配置（仅关键词路）') }}
                  <template v-if="selected.embeddingModel"> · {{ selected.embeddingModel }}</template>
                </span>
              </div>
              <div class="knowledge-meta">
                <span class="knowledge-meta__label">{{ t('创建时间') }}</span>
                <span class="knowledge-meta__value mono">{{ formatDateTime(selected.createdAt) }}</span>
              </div>
              <div class="knowledge-meta">
                <span class="knowledge-meta__label">{{ t('更新时间') }}</span>
                <span class="knowledge-meta__value mono">{{ formatDateTime(selected.updatedAt) }}</span>
              </div>
            </div>
          </div>

          <ErrorState
            v-if="detailError && detailLoading === false"
            :title="t('知识库详情加载失败')"
            :error="detailError"
            @retry="refreshDetail"
            @inspect="openDiagnostics(detailError)"
          />

          <div v-else-if="detailLoading" class="knowledge-skeleton" :aria-label="t('知识库详情加载中')">
            <SkeletonBlock v-for="index in 3" :key="index" width="100%" height="48px" />
          </div>

          <template v-else>
            <div class="panel">
              <div class="panel__head">
                <div>
                  <span class="eyebrow">{{ t('文档') }}</span>
                  <h2 class="panel__title">{{ t('文档 {count} 篇', { count: documents.length }) }}</h2>
                </div>
              </div>
              <div v-if="documents.length === 0" class="knowledge-empty">{{ t('还没有文档。') }}</div>
              <div v-else class="table-wrap">
                <table class="data-table">
                  <thead>
                    <tr>
                      <th scope="col">{{ t('路径') }}</th>
                      <th scope="col">{{ t('标题') }}</th>
                      <th scope="col">{{ t('大小') }}</th>
                      <th scope="col">{{ t('状态') }}</th>
                      <th scope="col">{{ t('更新时间') }}</th>
                      <th scope="col" class="is-actions">{{ t('操作') }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="document in documents" :key="document.id">
                      <td><span class="mono">{{ document.path }}</span></td>
                      <td>{{ document.title || '—' }}</td>
                      <td class="mono">{{ formatBytes(document.sizeBytes) }}</td>
                      <td>
                        <StatusChip :label="document.status" :tone="knowledgeStatusTone(document.status)" />
                        <div v-if="document.errorSummary" class="knowledge-error">{{ document.errorSummary }}</div>
                      </td>
                      <td class="mono">{{ formatDateTime(document.updatedAt) }}</td>
                      <td class="is-actions">
                        <button type="button" class="btn btn--ghost btn--sm" @click="askDeleteDocument(document)">
                          {{ t('删除文档') }}
                        </button>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>

            <div class="panel">
              <div class="panel__head">
                <div>
                  <span class="eyebrow">{{ t('索引代历史') }}</span>
                  <h2 class="panel__title">{{ generations.length }}</h2>
                </div>
              </div>
              <div v-if="generations.length === 0" class="knowledge-empty">{{ t('还没有索引代。') }}</div>
              <div v-else class="table-wrap">
                <table class="data-table">
                  <thead>
                    <tr>
                      <th scope="col">{{ t('代号') }}</th>
                      <th scope="col">{{ t('状态') }}</th>
                      <th scope="col">{{ t('文档数') }}</th>
                      <th scope="col">{{ t('分块数') }}</th>
                      <th scope="col">{{ t('创建时间') }}</th>
                      <th scope="col">{{ t('错误') }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="generation in generations" :key="generation.id">
                      <td>
                        <span class="mono">{{ generation.generationNo }}</span>
                        <span class="knowledge-generation-id mono">{{ generation.id }}</span>
                      </td>
                      <td><StatusChip :label="generation.status" :tone="generationTone(generation.status)" /></td>
                      <td class="mono">{{ generation.docCount }}</td>
                      <td class="mono">{{ generation.chunkCount }}</td>
                      <td class="mono">{{ formatDateTime(generation.createdAt) }}</td>
                      <td class="knowledge-error">{{ generation.errorSummary || '—' }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>

            <div class="panel knowledge-search">
              <div class="panel__head">
                <div>
                  <span class="eyebrow">{{ t('调试检索') }}</span>
                  <h2 class="panel__title">{{ t('调试检索') }}</h2>
                </div>
              </div>
              <form class="knowledge-search__form" @submit.prevent="runSearch">
                <div class="filter-field filter-field--wide">
                  <label class="form-label" for="knowledge-query">{{ t('检索问题') }}</label>
                  <input
                    id="knowledge-query"
                    v-model="searchQuery"
                    class="input"
                    :placeholder="t('例如：如何重置管理员密码？')"
                  />
                </div>
                <div class="filter-field knowledge-search__topk">
                  <label class="form-label" for="knowledge-topk">{{ t('返回条数') }}</label>
                  <select id="knowledge-topk" v-model.number="searchTopK" class="select">
                    <option v-for="count in [3, 5, 10, 20]" :key="count" :value="count">{{ count }}</option>
                  </select>
                </div>
                <div class="filter-actions">
                  <button type="submit" class="btn btn--primary btn--sm" :disabled="searching">
                    <AppIcon name="search" size="14" />
                    {{ searching ? t('检索中…') : t('检索') }}
                  </button>
                </div>
              </form>

              <div v-if="searchError" class="inline-alert inline-alert--danger knowledge-search__error">
                <AppIcon name="alert" size="16" />
                <span>{{ searchError.message }}</span>
              </div>

              <template v-if="searchResult">
                <div class="knowledge-search__summary">
                  <span class="mono">
                    {{ t('命中 {count} 条', { count: searchResult.hits.length }) }} · {{ searchResult.elapsedMs }} ms
                  </span>
                  <StatusChip
                    v-if="searchResult.degraded"
                    :label="t('降级检索：{reason}', { reason: searchResult.degradeReason || 'EMBEDDING_UNAVAILABLE' })"
                    tone="warning"
                  />
                </div>
                <div v-if="searchResult.hits.length === 0" class="knowledge-empty">{{ t('没有命中片段。') }}</div>
                <ul v-else class="knowledge-hits">
                  <li v-for="hit in searchResult.hits" :key="hit.citation" class="knowledge-hit">
                    <div class="knowledge-hit__head">
                      <span class="mono knowledge-hit__citation">{{ hit.citation }}</span>
                      <span class="mono knowledge-hit__score">{{ t('分数 {score}', { score: hit.score.toFixed(4) }) }}</span>
                    </div>
                    <div class="knowledge-hit__meta mono">
                      <span v-if="hit.headingPath">{{ hit.headingPath }}</span>
                      <span>{{ t('第 {start}-{end} 行', { start: hit.startLine, end: hit.endLine }) }}</span>
                    </div>
                    <pre class="knowledge-hit__body">{{ hit.content }}</pre>
                    <div v-if="hit.explanation" class="knowledge-hit__explain mono">{{ hit.explanation }}</div>
                  </li>
                </ul>
              </template>
            </div>
          </template>
        </section>

        <section v-else class="panel knowledge-main knowledge-main--empty">
          <EmptyState
            :title="t('选择知识库')"
            :description="t('从左侧列表选择一个知识库查看容量、索引代与文档。')"
            icon="memory"
          />
        </section>
      </div>
    </template>

    <dialog v-if="createOpen" class="dialog knowledge-create-dialog" open aria-labelledby="knowledge-create-title">
      <div class="dialog__head">
        <div>
          <div class="eyebrow">Knowledge base</div>
          <h2 id="knowledge-create-title" class="dialog__title">{{ t('新建知识库') }}</h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" :disabled="createPending" @click="closeCreate">
          <AppIcon name="close" size="16" />
        </button>
      </div>
      <div class="dialog__body form-stack">
        <div v-if="createError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="16" />
          <span>{{ createError.message }}</span>
        </div>
        <div class="form-field">
          <label class="form-label" for="knowledge-name">{{ t('知识库名称') }}</label>
          <input id="knowledge-name" v-model="form.name" class="input" :disabled="createPending" />
          <span v-if="createFieldError" class="field-error">{{ createFieldError }}</span>
        </div>
        <div class="form-field">
          <label class="form-label" for="knowledge-description">{{ t('描述（可选）') }}</label>
          <input id="knowledge-description" v-model="form.description" class="input" :disabled="createPending" />
        </div>
        <div class="form-grid">
          <div class="form-field">
            <label class="form-label" for="knowledge-chunk-size">{{ t('分块大小') }}</label>
            <input
              id="knowledge-chunk-size"
              v-model.number="form.chunkSize"
              class="input mono"
              inputmode="numeric"
              :disabled="createPending"
            />
          </div>
          <div class="form-field">
            <label class="form-label" for="knowledge-chunk-overlap">{{ t('分块重叠') }}</label>
            <input
              id="knowledge-chunk-overlap"
              v-model.number="form.chunkOverlap"
              class="input mono"
              inputmode="numeric"
              :disabled="createPending"
            />
          </div>
        </div>
        <div class="form-grid">
          <div class="form-field">
            <label class="form-label" for="knowledge-embedding-provider">{{ t('Embedding provider（可选）') }}</label>
            <input
              id="knowledge-embedding-provider"
              v-model="form.embeddingProvider"
              class="input mono"
              :disabled="createPending"
            />
          </div>
          <div class="form-field">
            <label class="form-label" for="knowledge-embedding-model">{{ t('Embedding 模型（可选）') }}</label>
            <input
              id="knowledge-embedding-model"
              v-model="form.embeddingModel"
              class="input mono"
              :disabled="createPending"
            />
          </div>
        </div>
        <div class="form-note">
          <AppIcon name="info" size="14" />
          {{ t('未配置 embedding 时自动降级为关键词检索，并在检索结果中标记 degraded=true。') }}
        </div>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" :disabled="createPending" @click="closeCreate">
          {{ t('取消') }}
        </button>
        <button type="button" class="btn btn--primary" :disabled="createPending" @click="submitCreate">
          {{ createPending ? t('创建中…') : t('创建') }}
        </button>
      </div>
    </dialog>

    <ConfirmDialog
      :open="documentDeleteOpen"
      :title="t('删除文档')"
      :description="t('确认删除文档 {name}？此操作会触发一次新的索引代切换。', { name: documentTarget?.path || '—' })"
      :confirm-label="t('删除文档')"
      :pending="documentDeleting"
      danger
      @cancel="documentDeleteOpen = false"
      @confirm="confirmDeleteDocument"
    />

    <ConfirmDialog
      :open="deleteOpen"
      :title="t('删除知识库')"
      :description="t('确认删除知识库 {name}？此操作无法撤销。', { name: deleteTarget?.name || '—' })"
      :confirm-label="t('删除知识库')"
      :pending="deletePending"
      danger
      @cancel="deleteOpen = false"
      @confirm="confirmDeleteBase"
    />

    <dialog v-if="blockedOpen" class="dialog knowledge-blocked-dialog" open aria-labelledby="knowledge-blocked-title">
      <div class="dialog__head">
        <div>
          <div class="eyebrow">At AGENTS.md · 409</div>
          <h2 id="knowledge-blocked-title" class="dialog__title">{{ t('删除被阻止') }}</h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" @click="blockedOpen = false">
          <AppIcon name="close" size="16" />
        </button>
      </div>
      <div class="dialog__body form-stack">
        <div class="inline-alert inline-alert--warning">
          <AppIcon name="shield" size="16" />
          <span class="mono">KNOWLEDGE_BASE_IN_USE</span>
        </div>
        <p class="knowledge-blocked__description">
          {{ t('知识库仍被以下 Agent 引用，请先解除绑定：') }}
        </p>
        <div v-if="blockedAgents.length > 0" class="knowledge-blocked__agents">
          <span v-for="agent in blockedAgents" :key="agent" class="chip mono">{{ agent }}</span>
        </div>
        <p v-else class="knowledge-blocked__description">{{ t('引用列表为空，请刷新后重试。') }}</p>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" @click="blockedOpen = false">{{ t('关闭') }}</button>
      </div>
    </dialog>
  </div>
</template>

<style scoped>
.knowledge-page {
  min-width: 0;
}

.knowledge-skeleton {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.knowledge-layout {
  display: grid;
  align-items: start;
  grid-template-columns: minmax(220px, 280px) minmax(0, 1fr);
  gap: var(--space-4);
}

.knowledge-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: var(--space-2);
}

.knowledge-list__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--space-2) var(--space-3) var(--space-3);
}

.knowledge-list__item {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  padding: var(--space-3);
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  text-align: left;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    border-color var(--duration-fast) var(--ease-out);
}

.knowledge-list__item:hover {
  background: var(--hover);
}

.knowledge-list__item.is-active {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--text);
}

.knowledge-list__name {
  max-width: 100%;
  overflow: hidden;
  font-size: var(--fs-13);
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.knowledge-list__id {
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.knowledge-list__meta {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.knowledge-main {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: var(--space-4);
}

.knowledge-main--empty {
  padding: var(--space-6);
}

.knowledge-detail {
  padding: var(--space-5);
}

.knowledge-detail__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
  padding-bottom: var(--space-4);
  border-bottom: 1px solid var(--border-subtle);
}

.knowledge-detail__title-group {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
}

.knowledge-detail__title {
  font-size: var(--fs-20);
  font-weight: 600;
  line-height: var(--lh-28);
  overflow-wrap: anywhere;
}

.knowledge-detail__description {
  max-width: 68ch;
  color: var(--text-muted);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
}

.knowledge-detail__actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}

.knowledge-file-input {
  display: none;
}

.knowledge-meta-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--space-4);
  padding-top: var(--space-4);
}

.knowledge-meta {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 3px;
}

.knowledge-meta__label {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.knowledge-meta__value {
  color: var(--text);
  font-size: var(--fs-13);
  overflow-wrap: anywhere;
}

.knowledge-meta__hint {
  color: var(--text-faint);
  font-size: var(--fs-11);
  overflow-wrap: anywhere;
}

.knowledge-empty {
  padding: var(--space-4) var(--space-5);
  color: var(--text-faint);
  font-size: var(--fs-13);
}

.knowledge-error {
  margin-top: 2px;
  color: var(--failure, #fca5a5);
  font-size: var(--fs-11);
  overflow-wrap: anywhere;
}

.knowledge-generation-id {
  display: block;
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.knowledge-search__form {
  display: flex;
  align-items: flex-end;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding: var(--space-4) var(--space-5);
  border-bottom: 1px solid var(--border-subtle);
}

.knowledge-search__topk {
  flex: 0 0 120px;
}

.knowledge-search__error {
  margin: var(--space-4) var(--space-5) 0;
}

.knowledge-search__summary {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding: var(--space-3) var(--space-5);
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.knowledge-hits {
  display: flex;
  flex-direction: column;
  gap: 0;
  margin: 0;
  padding: 0;
  list-style: none;
}

.knowledge-hit {
  padding: var(--space-4) var(--space-5);
  border-top: 1px solid var(--border-subtle);
}

.knowledge-hit__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}

.knowledge-hit__citation {
  color: var(--accent);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.knowledge-hit__score {
  color: var(--text-faint);
  font-size: var(--fs-11);
  white-space: nowrap;
}

.knowledge-hit__meta {
  display: flex;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin: 2px 0 var(--space-2);
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.knowledge-hit__body {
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

.knowledge-hit__explain {
  margin-top: var(--space-2);
  color: var(--text-faint);
  font-size: 10px;
  overflow-wrap: anywhere;
}

.knowledge-create-dialog {
  width: min(620px, calc(100vw - 32px));
}

.knowledge-blocked-dialog {
  width: min(480px, calc(100vw - 32px));
}

.knowledge-blocked__description {
  color: var(--text-secondary);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
}

.knowledge-blocked__agents {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.spinning {
  animation: knowledge-spin 0.9s linear infinite;
}

@keyframes knowledge-spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 1023px) {
  .knowledge-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .knowledge-list {
    max-height: 260px;
    overflow-y: auto;
  }
}

@media (max-width: 767px) {
  .knowledge-detail {
    padding: var(--space-4);
  }

  .knowledge-detail__actions {
    width: 100%;
  }

  .knowledge-search__form {
    padding-right: var(--space-4);
    padding-left: var(--space-4);
  }

  .knowledge-hit {
    padding-right: var(--space-4);
    padding-left: var(--space-4);
  }
}
</style>
