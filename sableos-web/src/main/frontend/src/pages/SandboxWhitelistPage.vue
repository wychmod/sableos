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
import { normalizeError, type ApiError } from '../api/client'
import {
  createWhitelistEntry,
  deleteWhitelistEntry,
  getWhitelistEntry,
  listWhitelistEntries,
  updateWhitelistEntry,
} from '../api/endpoints'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import type { WhitelistEntryView, WhitelistType } from '../types/api'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'

type TypeFilter = WhitelistType | ''

const TYPES: WhitelistType[] = ['FILE_PATH', 'SHELL_COMMAND', 'HTTP_DOMAIN']

const entries = ref<WhitelistEntryView[]>([])
const typeFilter = ref<TypeFilter>('')
const loading = ref(false)
const refreshing = ref(false)
const error = shallowRef<ApiError | null>(null)

const formOpen = ref(false)
const editingId = ref<number | null>(null)
const formPending = ref(false)
const formError = shallowRef<ApiError | null>(null)
const formFieldError = ref('')
const formType = ref<WhitelistType>('FILE_PATH')
const formValue = ref('')
const formDescription = ref('')
const valueField = ref<HTMLInputElement | null>(null)

const detailOpen = ref(false)
const detailEntry = shallowRef<WhitelistEntryView | null>(null)
const detailLoading = ref(false)
const detailError = shallowRef<ApiError | null>(null)

const deleteTarget = ref<WhitelistEntryView | null>(null)
const deletePending = ref(false)

/** 开关关闭时这组端点整体不存在，列表请求会 404；据此给出可读提示而不是普通错误。 */
const adminDisabled = computed(
  () => error.value?.httpStatus === 404 && entries.value.length === 0,
)

const isEditing = computed(() => editingId.value !== null)
const canSubmit = computed(
  () => !formPending.value && formValue.value.trim().length > 0,
)

function typeLabel(type: string): string {
  if (type === 'FILE_PATH') return t('文件路径')
  if (type === 'SHELL_COMMAND') return t('Shell 命令')
  if (type === 'HTTP_DOMAIN') return t('HTTP 域名')
  return type
}

function typeHint(type: WhitelistType): string {
  if (type === 'FILE_PATH') {
    return t('目录或文件路径；入库时归一化并把分隔符统一为 /。')
  }
  if (type === 'SHELL_COMMAND') {
    return t('单个可执行文件名，不含空白，大小写敏感。')
  }
  return t('主机名或 *.主机名，仅 ASCII；通配符只能是最左侧的 *. 前缀。')
}

function typeTone(type: string): 'accent' | 'warning' | 'success' {
  if (type === 'FILE_PATH') return 'accent'
  if (type === 'SHELL_COMMAND') return 'warning'
  return 'success'
}

let loadSeq = 0

async function load(force = false): Promise<void> {
  if (loading.value && !force) return
  if (entries.value.length > 0 && !force && !error.value) return
  const seq = ++loadSeq
  loading.value = true
  error.value = null
  try {
    const rows = await listWhitelistEntries(typeFilter.value || undefined)
    // 连续切换筛选时只认最后一次的结果。
    if (seq !== loadSeq) return
    entries.value = rows
  } catch (caught) {
    if (seq !== loadSeq) return
    error.value = normalizeError(caught)
    entries.value = []
    reportError(error.value, { toast: force })
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function refresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  await load(true)
  if (!error.value) {
    pushToast(t('沙箱白名单已刷新'), 'success')
  }
  refreshing.value = false
}

async function changeFilter(): Promise<void> {
  entries.value = []
  await load(true)
}

function openCreate(): void {
  editingId.value = null
  formType.value = typeFilter.value || 'FILE_PATH'
  formValue.value = ''
  formDescription.value = ''
  formError.value = null
  formFieldError.value = ''
  formOpen.value = true
  void nextTick(() => valueField.value?.focus())
}

function openEdit(entry: WhitelistEntryView): void {
  editingId.value = entry.id
  formType.value = entry.type
  formValue.value = entry.value
  formDescription.value = entry.description ?? ''
  formError.value = null
  formFieldError.value = ''
  formOpen.value = true
  void nextTick(() => valueField.value?.focus())
}

function closeForm(): void {
  if (formPending.value) return
  formOpen.value = false
}

/** 用 GET /{id} 读取库里的当前状态，确认内存中的列表没有落后。 */
async function openDetail(entry: WhitelistEntryView): Promise<void> {
  detailOpen.value = true
  detailEntry.value = entry
  detailLoading.value = true
  detailError.value = null
  try {
    detailEntry.value = await getWhitelistEntry(entry.id)
  } catch (caught) {
    detailError.value = normalizeError(caught)
    reportError(detailError.value, { toast: false })
  } finally {
    detailLoading.value = false
  }
}

async function submitForm(): Promise<void> {
  if (!canSubmit.value) return
  const value = formValue.value.trim()
  if (value.length === 0) {
    formFieldError.value = t('值不能为空。')
    return
  }
  formFieldError.value = ''
  formPending.value = true
  formError.value = null
  const description = formDescription.value.trim() || null
  try {
    if (editingId.value !== null) {
      await updateWhitelistEntry(editingId.value, { value, description })
      pushToast(t('白名单条目已更新'), 'success')
    } else {
      await createWhitelistEntry({ type: formType.value, value, description })
      pushToast(t('白名单条目已新增'), 'success')
    }
    formOpen.value = false
    await load(true)
  } catch (caught) {
    const apiError = normalizeError(caught)
    formError.value = apiError
    reportError(apiError, { toast: false })
  } finally {
    formPending.value = false
  }
}

function askDelete(entry: WhitelistEntryView): void {
  deleteTarget.value = entry
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value) return
  const id = deleteTarget.value.id
  deletePending.value = true
  try {
    await deleteWhitelistEntry(id)
    deleteTarget.value = null
    pushToast(t('白名单条目已删除'), 'success')
    await load(true)
  } catch (caught) {
    reportError(normalizeError(caught), { toast: true })
  } finally {
    deletePending.value = false
  }
}

watch(refreshTick, () => {
  void load(true)
})

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page-shell page-stack whitelist-page">
    <PageHeader
      eyebrow="Sandbox whitelist / 008"
      :title="t('沙箱白名单')"
      :description="t('运行期生效的沙箱放行规则。新增、修改或删除后立即刷新运行时策略，无需重启。')"
    >
      <template #actions>
        <span class="count-note mono">{{ t('{count} 条规则', { count: entries.length }) }}</span>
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
          {{ t('新增条目') }}
        </button>
      </template>
    </PageHeader>

    <section class="panel type-bar" :aria-label="t('按类型筛选')">
      <span class="type-bar__label">{{ t('类型筛选') }}</span>
      <div class="chip-row">
        <button
          type="button"
          class="chip chip--action"
          :class="{ 'chip--active': typeFilter === '' }"
          @click="typeFilter = ''; changeFilter()"
        >
          {{ t('全部') }}
        </button>
        <button
          v-for="type in TYPES"
          :key="type"
          type="button"
          class="chip chip--action"
          :class="{ 'chip--active': typeFilter === type }"
          @click="typeFilter = type; changeFilter()"
        >
          {{ typeLabel(type) }}
        </button>
      </div>
    </section>

    <div v-if="loading && entries.length === 0" class="whitelist-skeleton" :aria-label="t('白名单加载中')">
      <SkeletonBlock v-for="index in 4" :key="index" width="100%" height="44px" />
    </div>

    <div v-else-if="adminDisabled" class="inline-alert inline-alert--warning">
      <AppIcon name="info" size="16" />
      <span>
        {{ t('白名单管理端点当前不可用（404）。它由 sableos.sandbox.admin.enabled 控制，默认开启；若显式关闭，这组接口整体不存在。') }}
        <span class="inline-alert__trace">traceId: {{ error?.traceId || '—' }}</span>
      </span>
      <button type="button" class="inline-alert__action" @click="refresh">{{ t('重新检查') }}</button>
    </div>

    <ErrorState
      v-else-if="error && entries.length === 0"
      :title="t('沙箱白名单加载失败')"
      :error="error"
      @retry="refresh"
      @inspect="openDiagnostics(error)"
    />

    <EmptyState
      v-else-if="entries.length === 0"
      :title="typeFilter ? t('该类型下还没有规则') : t('还没有白名单规则')"
      :description="
        typeFilter
          ? t('切换类型或新增一条规则。')
          : t('没有规则时，沙箱会拒绝所有文件、命令与 HTTP 访问。')
      "
      :action-label="t('新增条目')"
      icon="shield"
      @action="openCreate"
    />

    <div v-else class="panel whitelist-panel">
      <div class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th scope="col">ID</th>
              <th scope="col">{{ t('类型') }}</th>
              <th scope="col">{{ t('值') }}</th>
              <th scope="col">{{ t('说明') }}</th>
              <th scope="col">{{ t('更新时间') }}</th>
              <th scope="col" class="is-actions">{{ t('操作') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="entry in entries" :key="entry.id">
              <td class="mono id-cell">{{ entry.id }}</td>
              <td>
                <StatusChip :label="typeLabel(entry.type)" :tone="typeTone(entry.type)" />
              </td>
              <td>
                <div class="value-cell">
                  <code class="mono value-text">{{ entry.value }}</code>
                  <CopyButton :value="entry.value" :label="t('复制值')" />
                </div>
              </td>
              <td class="muted-cell">{{ entry.description || '—' }}</td>
              <td class="muted-cell">{{ formatDateTime(entry.updatedAt) }}</td>
              <td class="is-actions">
                <div class="row-actions">
                  <button type="button" class="btn btn--ghost btn--sm" @click="openDetail(entry)">
                    {{ t('查看') }}
                  </button>
                  <button type="button" class="btn btn--ghost btn--sm" @click="openEdit(entry)">
                    {{ t('编辑') }}
                  </button>
                  <button type="button" class="btn btn--danger btn--sm" @click="askDelete(entry)">
                    {{ t('删除') }}
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <dialog
      v-if="formOpen"
      class="dialog whitelist-dialog"
      open
      aria-labelledby="whitelist-form-title"
      @cancel.prevent="closeForm"
    >
      <div class="dialog__head">
        <div>
          <div class="eyebrow">{{ isEditing ? 'Edit rule' : 'New rule' }}</div>
          <h2 id="whitelist-form-title" class="dialog__title">
            {{ isEditing ? t('编辑白名单条目') : t('新增白名单条目') }}
          </h2>
        </div>
        <button
          type="button"
          class="icon-button"
          :aria-label="t('关闭')"
          :disabled="formPending"
          @click="closeForm"
        >
          <AppIcon name="close" size="16" />
        </button>
      </div>

      <div class="dialog__body form-stack">
        <p class="form-note">
          <AppIcon name="info" size="14" />
          {{ t('这组操作等价于放行主机资源：请只加入确实需要的路径、命令与域名。') }}
        </p>

        <div class="form-field">
          <label class="form-label" for="whitelist-type">{{ t('类型') }}</label>
          <select
            id="whitelist-type"
            v-model="formType"
            class="select"
            :disabled="isEditing || formPending"
          >
            <option v-for="type in TYPES" :key="type" :value="type">
              {{ typeLabel(type) }}
            </option>
          </select>
          <p class="field-help">
            {{ isEditing ? t('类型创建后不可修改；要换类型请删除后重新新增。') : typeHint(formType) }}
          </p>
        </div>

        <div class="form-field">
          <label class="form-label" for="whitelist-value">{{ t('值') }}</label>
          <input
            id="whitelist-value"
            ref="valueField"
            v-model="formValue"
            class="input mono"
            :placeholder="
              formType === 'FILE_PATH'
                ? '/data/workspace'
                : formType === 'SHELL_COMMAND'
                  ? 'bash'
                  : '*.example.com'
            "
            autocomplete="off"
            :disabled="formPending"
            :aria-invalid="Boolean(formFieldError)"
            @input="formFieldError = ''"
          />
          <p class="field-help">{{ typeHint(formType) }}</p>
        </div>

        <div class="form-field">
          <label class="form-label" for="whitelist-description">
            {{ t('说明') }}
            <span class="optional-label">{{ t('可选') }}</span>
          </label>
          <input
            id="whitelist-description"
            v-model="formDescription"
            class="input"
            :placeholder="t('谁申请的、为什么需要')"
            autocomplete="off"
            :disabled="formPending"
          />
        </div>

        <p v-if="formFieldError" class="field-error">{{ formFieldError }}</p>

        <div v-if="formError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>
            {{ formError.message }}
            <span class="inline-alert__trace">traceId: {{ formError.traceId || '—' }}</span>
          </span>
          <button type="button" class="inline-alert__action" @click="openDiagnostics(formError)">
            {{ t('诊断') }}
          </button>
        </div>
      </div>

      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" :disabled="formPending" @click="closeForm">
          {{ t('取消') }}
        </button>
        <button type="button" class="btn btn--primary" :disabled="!canSubmit" @click="submitForm">
          {{ formPending ? t('保存中…') : t('保存') }}
        </button>
      </div>
    </dialog>

    <dialog
      v-if="detailOpen"
      class="dialog whitelist-dialog"
      open
      aria-labelledby="whitelist-detail-title"
      @cancel.prevent="detailOpen = false"
    >
      <div class="dialog__head">
        <div>
          <div class="eyebrow">Rule detail</div>
          <h2 id="whitelist-detail-title" class="dialog__title">{{ t('白名单条目') }}</h2>
        </div>
        <button type="button" class="icon-button" :aria-label="t('关闭')" @click="detailOpen = false">
          <AppIcon name="close" size="16" />
        </button>
      </div>
      <div class="dialog__body form-stack">
        <div v-if="detailLoading" class="detail-loading">
          <SkeletonBlock width="60%" height="14px" />
          <SkeletonBlock width="100%" height="14px" />
        </div>
        <div v-else-if="detailError" class="inline-alert inline-alert--danger">
          <AppIcon name="alert" size="15" />
          <span>
            {{ detailError.message }}
            <span class="inline-alert__trace">traceId: {{ detailError.traceId || '—' }}</span>
          </span>
          <button type="button" class="inline-alert__action" @click="openDiagnostics(detailError)">
            {{ t('诊断') }}
          </button>
        </div>
        <dl v-else-if="detailEntry" class="detail-grid">
          <dt>ID</dt>
          <dd class="mono">{{ detailEntry.id }}</dd>
          <dt>{{ t('类型') }}</dt>
          <dd>
            <StatusChip :label="typeLabel(detailEntry.type)" :tone="typeTone(detailEntry.type)" />
          </dd>
          <dt>{{ t('值') }}</dt>
          <dd class="mono detail-value">{{ detailEntry.value }}</dd>
          <dt>{{ t('说明') }}</dt>
          <dd>{{ detailEntry.description || '—' }}</dd>
          <dt>{{ t('创建时间') }}</dt>
          <dd>{{ formatDateTime(detailEntry.createdAt) }}</dd>
          <dt>{{ t('更新时间') }}</dt>
          <dd>{{ formatDateTime(detailEntry.updatedAt) }}</dd>
        </dl>
      </div>
      <div class="dialog__footer">
        <button type="button" class="btn btn--secondary" @click="detailOpen = false">
          {{ t('关闭') }}
        </button>
      </div>
    </dialog>

    <ConfirmDialog
      :open="deleteTarget !== null"
      :title="t('删除白名单条目？')"
      :description="
        t('删除后，命中该规则的路径、命令或域名会立即被沙箱拒绝。值：{value}', {
          value: deleteTarget?.value ?? '',
        })
      "
      :confirm-label="t('确认删除')"
      :pending="deletePending"
      danger
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    />
  </div>
</template>

<style scoped>
.whitelist-page {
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

.type-bar {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding: var(--space-3) var(--space-5);
}

.type-bar__label {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  white-space: nowrap;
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

.whitelist-skeleton {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: var(--space-5);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel);
}

.whitelist-panel {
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

.id-cell {
  color: var(--text-faint);
  white-space: nowrap;
}

.value-cell {
  display: flex;
  min-width: 220px;
  align-items: center;
  gap: 6px;
}

.value-text {
  min-width: 0;
  overflow-wrap: anywhere;
  color: var(--text);
}

.muted-cell {
  color: var(--text-muted);
  overflow-wrap: anywhere;
}

.row-actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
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

.optional-label {
  color: var(--text-faint);
  font-size: var(--fs-11);
  font-weight: 400;
}

.whitelist-dialog {
  width: min(600px, calc(100vw - 32px));
}

.detail-loading {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.detail-grid {
  display: grid;
  align-items: start;
  grid-template-columns: 110px minmax(0, 1fr);
  gap: 10px var(--space-4);
}

.detail-grid dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.detail-grid dd {
  min-width: 0;
  color: var(--text-secondary);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.detail-value {
  color: var(--text);
}
</style>
