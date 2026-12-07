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
  createNotifyChannel,
  deleteNotifyChannel,
  listNotifyChannels,
  updateNotifyChannel,
} from '../api/endpoints'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import type { NotifyChannelPayload, NotifyChannelView } from '../types/api'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'

const MAX_NAME_LENGTH = 128
const MAX_DESCRIPTION_LENGTH = 1000
const NAME_PATTERN = /^[A-Za-z0-9._-]+$/
const URL_PATTERN = /^https?:\/\/\S+$/i

interface ConfigRow {
  uid: number
  key: string
  value: string
}

const channels = ref<NotifyChannelView[]>([])
const loading = ref(false)
const refreshing = ref(false)
const error = shallowRef<ApiError | null>(null)

const formOpen = ref(false)
const editingName = ref<string | null>(null)
const formPending = ref(false)
const formError = shallowRef<ApiError | null>(null)
const formFieldError = ref('')
const formName = ref('')
const formType = ref('webhook')
const formUrl = ref('')
const formDescription = ref('')
const configRows = ref<ConfigRow[]>([])
const nameField = ref<HTMLInputElement | null>(null)

const deleteTarget = ref<NotifyChannelView | null>(null)
const deletePending = ref(false)
const deleteError = shallowRef<ApiError | null>(null)

let configUid = 0

const isEditing = computed(() => editingName.value !== null)
const formTitle = computed(() =>
  isEditing.value
    ? t('编辑通知渠道 {name}', { name: editingName.value ?? '' })
    : t('新建通知渠道'),
)
const canSubmit = computed(
  () =>
    !formPending.value &&
    formName.value.trim().length > 0 &&
    formType.value.trim().length > 0 &&
    formUrl.value.trim().length > 0 &&
    formDescription.value.length <= MAX_DESCRIPTION_LENGTH,
)

async function load(force = false): Promise<void> {
  if (loading.value) return
  if (channels.value.length > 0 && !force && !error.value) return
  loading.value = true
  error.value = null
  try {
    channels.value = await listNotifyChannels()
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
    pushToast(t('通知渠道已刷新'), 'success')
  }
  refreshing.value = false
}

function addConfigRow(key = '', value = ''): void {
  configRows.value = [...configRows.value, { uid: ++configUid, key, value }]
}

function removeConfigRow(uid: number): void {
  configRows.value = configRows.value.filter((row) => row.uid !== uid)
}

function resetForm(): void {
  formName.value = ''
  formType.value = 'webhook'
  formUrl.value = ''
  formDescription.value = ''
  configRows.value = []
  formError.value = null
  formFieldError.value = ''
}

async function openCreate(): Promise<void> {
  editingName.value = null
  resetForm()
  formOpen.value = true
  await nextTick()
  nameField.value?.focus()
}

function openEdit(channel: NotifyChannelView): void {
  editingName.value = channel.name
  resetForm()
  formName.value = channel.name
  formType.value = channel.type
  formUrl.value = channel.url
  formDescription.value = channel.description ?? ''
  configRows.value = Object.entries(channel.config ?? {}).map(([key, value]) => ({
    uid: ++configUid,
    key,
    value,
  }))
  formOpen.value = true
}

function closeForm(): void {
  if (formPending.value) return
  formOpen.value = false
}

function validateLocally(): string {
  const name = formName.value.trim()
  if (name.length === 0) return t('渠道名不能为空。')
  if (name.length > MAX_NAME_LENGTH || !NAME_PATTERN.test(name)) {
    return t('渠道名只允许字母、数字、点、下划线与短横线，最多 128 字符。')
  }
  const type = formType.value.trim()
  if (type.toLowerCase() !== 'webhook') {
    return t('核心阶段只支持 webhook 类型的通知渠道。')
  }
  const url = formUrl.value.trim()
  if (!URL_PATTERN.test(url)) {
    return t('url 必须是 http 或 https 地址。')
  }
  if (formDescription.value.length > MAX_DESCRIPTION_LENGTH) {
    return t('描述不能超过 1000 字符。')
  }
  return ''
}

function buildPayload(): NotifyChannelPayload | null {
  const config: Record<string, string> = {}
  // 用 Set 判重而不是 `key in config`：后者会把 toString 这类原型属性误判成重复键。
  const seen = new Set<string>()
  for (const row of configRows.value) {
    const key = row.key.trim()
    if (key.length === 0) continue
    if (seen.has(key)) {
      formFieldError.value = t('配置项的键不能重复。')
      return null
    }
    seen.add(key)
    config[key] = row.value
  }
  return {
    name: formName.value.trim(),
    type: formType.value.trim().toLowerCase(),
    url: formUrl.value.trim(),
    description: formDescription.value.trim() || null,
    config,
  }
}

async function submitForm(): Promise<void> {
  if (!canSubmit.value) return
  const localError = validateLocally()
  if (localError) {
    formFieldError.value = localError
    return
  }
  formFieldError.value = ''
  const payload = buildPayload()
  if (!payload) return

  formPending.value = true
  formError.value = null
  try {
    if (editingName.value !== null) {
      await updateNotifyChannel(editingName.value, payload)
      pushToast(t('通知渠道已更新'), 'success')
    } else {
      await createNotifyChannel(payload)
      pushToast(t('通知渠道已创建'), 'success')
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

function askDelete(channel: NotifyChannelView): void {
  deleteError.value = null
  deleteTarget.value = channel
}

async function confirmDelete(): Promise<void> {
  if (!deleteTarget.value) return
  const name = deleteTarget.value.name
  deletePending.value = true
  deleteError.value = null
  try {
    await deleteNotifyChannel(name)
    deleteTarget.value = null
    pushToast(t('通知渠道已删除'), 'success')
    await load(true)
  } catch (caught) {
    const apiError = normalizeError(caught)
    deleteError.value = apiError
    reportError(apiError, { toast: false })
  } finally {
    deletePending.value = false
  }
}

function typeLabel(type: string): string {
  return type === 'webhook' ? 'webhook' : type
}

function configSummary(channel: NotifyChannelView): string {
  const keys = Object.keys(channel.config ?? {})
  return keys.length === 0 ? '—' : keys.join(', ')
}

watch(refreshTick, () => {
  void load(true)
})

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page-shell page-stack notify-page">
    <PageHeader
      eyebrow="Notify channels / 28"
      :title="t('通知渠道')"
      :description="t('全局通知渠道注册表。核心阶段只支持 webhook，出站地址仍受沙箱 http.allowed_domains 约束。')"
    >
      <template #actions>
        <span class="count-note mono">{{ t('{count} 个渠道', { count: channels.length }) }}</span>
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
          {{ t('新建渠道') }}
        </button>
      </template>
    </PageHeader>

    <div v-if="loading && channels.length === 0" class="channel-skeleton" :aria-label="t('通知渠道加载中')">
      <SkeletonBlock v-for="index in 4" :key="index" width="100%" height="44px" />
    </div>

    <ErrorState
      v-else-if="error && channels.length === 0"
      :title="t('通知渠道加载失败')"
      :error="error"
      @retry="refresh"
      @inspect="openDiagnostics(error)"
    />

    <EmptyState
      v-else-if="channels.length === 0"
      :title="t('还没有通知渠道')"
      :description="t('Agent 在正文里按注册名引用渠道。新建后无需重启即可生效。')"
      :action-label="t('新建渠道')"
      icon="bell"
      @action="openCreate"
    />

    <template v-else>
      <div v-if="error" class="inline-alert inline-alert--danger">
        <AppIcon name="alert" size="16" />
        <span>
          {{ error.message }}
          <span class="inline-alert__trace">traceId: {{ error.traceId || '—' }}</span>
        </span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(error)">
          {{ t('诊断') }}
        </button>
      </div>

      <div class="panel channel-panel">
        <div class="table-wrap">
          <table class="data-table">
            <thead>
              <tr>
                <th scope="col">{{ t('渠道名') }}</th>
                <th scope="col">{{ t('类型') }}</th>
                <th scope="col">URL</th>
                <th scope="col">{{ t('描述') }}</th>
                <th scope="col">config</th>
                <th scope="col">{{ t('更新时间') }}</th>
                <th scope="col" class="is-actions">{{ t('操作') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="channel in channels" :key="channel.name">
                <td>
                  <span class="mono channel-name">{{ channel.name }}</span>
                </td>
                <td>
                  <StatusChip :label="typeLabel(channel.type)" tone="accent" />
                </td>
                <td>
                  <div class="url-cell">
                    <span class="mono url-text">{{ channel.url }}</span>
                    <CopyButton :value="channel.url" :label="t('复制地址')" />
                  </div>
                </td>
                <td class="muted-cell">{{ channel.description || '—' }}</td>
                <td class="mono muted-cell">{{ configSummary(channel) }}</td>
                <td class="muted-cell">{{ formatDateTime(channel.updatedAt) }}</td>
                <td class="is-actions">
                  <div class="row-actions">
                    <button type="button" class="btn btn--ghost btn--sm" @click="openEdit(channel)">
                      {{ t('编辑') }}
                    </button>
                    <button
                      type="button"
                      class="btn btn--danger btn--sm"
                      @click="askDelete(channel)"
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

    <dialog
      v-if="formOpen"
      class="dialog channel-dialog"
      open
      aria-labelledby="channel-form-title"
      @cancel.prevent="closeForm"
    >
      <div class="dialog__head">
        <div>
          <div class="eyebrow">{{ isEditing ? 'Edit channel' : 'New channel' }}</div>
          <h2 id="channel-form-title" class="dialog__title">{{ formTitle }}</h2>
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
          {{ t('核心阶段只支持 webhook；域名放行由沙箱的 http.allowed_domains 负责，这里不重复配置。') }}
        </p>

        <div class="form-field">
          <label class="form-label" for="channel-name">{{ t('渠道名') }}</label>
          <input
            id="channel-name"
            ref="nameField"
            v-model="formName"
            class="input mono"
            placeholder="ops-webhook"
            autocomplete="off"
            :disabled="isEditing || formPending"
            :aria-invalid="Boolean(formFieldError)"
            @input="formFieldError = ''"
          />
          <p class="field-help">
            {{ t('全局唯一注册名，Agent 在正文按名引用。字母、数字、点、下划线、短横线，最多 128 字符。') }}
          </p>
          <p v-if="isEditing" class="field-help">{{ t('渠道名创建后不可修改。') }}</p>
        </div>

        <div class="form-field">
          <label class="form-label" for="channel-type">{{ t('类型') }}</label>
          <select id="channel-type" v-model="formType" class="select" :disabled="formPending">
            <option value="webhook">webhook</option>
          </select>
        </div>

        <div class="form-field">
          <label class="form-label" for="channel-url">URL</label>
          <input
            id="channel-url"
            v-model="formUrl"
            class="input mono"
            placeholder="https://example.com/hooks/sableos"
            autocomplete="off"
            :disabled="formPending"
            @input="formFieldError = ''"
          />
          <p class="field-help">{{ t('必须是 http 或 https 地址。') }}</p>
        </div>

        <div class="form-field">
          <label class="form-label" for="channel-description">
            {{ t('描述') }}
            <span class="char-count mono">
              {{ formDescription.length }} / {{ MAX_DESCRIPTION_LENGTH }}
            </span>
          </label>
          <textarea
            id="channel-description"
            v-model="formDescription"
            class="textarea"
            :placeholder="t('例如：运维值班群 webhook')"
            :disabled="formPending"
          />
        </div>

        <div class="form-field">
          <div class="form-label">
            <span>config</span>
            <span class="field-help">{{ t('可选，键值都是字符串') }}</span>
          </div>
          <div v-if="configRows.length > 0" class="config-rows">
            <div v-for="row in configRows" :key="row.uid" class="config-row">
              <input
                v-model="row.key"
                class="input mono"
                :placeholder="t('键')"
                :disabled="formPending"
                :aria-label="t('配置键')"
              />
              <input
                v-model="row.value"
                class="input mono"
                :placeholder="t('值')"
                :disabled="formPending"
                :aria-label="t('配置值')"
              />
              <button
                type="button"
                class="icon-button"
                :aria-label="t('移除配置项')"
                :disabled="formPending"
                @click="removeConfigRow(row.uid)"
              >
                <AppIcon name="close" size="13" />
              </button>
            </div>
          </div>
          <button
            type="button"
            class="btn btn--ghost btn--sm config-add"
            :disabled="formPending"
            @click="addConfigRow()"
          >
            <AppIcon name="plus" size="13" />
            {{ t('添加配置项') }}
          </button>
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

    <ConfirmDialog
      :open="deleteTarget !== null"
      :title="t('删除通知渠道？')"
      :description="
        t('删除后引用该渠道的 Agent 会解析不到它，发送通知会失败。渠道名：{name}', {
          name: deleteTarget?.name ?? '',
        })
      "
      :confirm-label="t('确认删除')"
      :pending="deletePending"
      danger
      @cancel="deleteTarget = null"
      @confirm="confirmDelete"
    >
      <div v-if="deleteError" class="inline-alert inline-alert--danger delete-error">
        <AppIcon name="alert" size="15" />
        <span>
          {{ deleteError.message }}
          <span class="inline-alert__trace">traceId: {{ deleteError.traceId || '—' }}</span>
        </span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(deleteError)">
          {{ t('诊断') }}
        </button>
      </div>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.notify-page {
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

.channel-skeleton {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: var(--space-5);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel);
}

.channel-panel {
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

.channel-name {
  color: var(--text);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.url-cell {
  display: flex;
  min-width: 220px;
  align-items: center;
  gap: 6px;
}

.url-text {
  min-width: 0;
  overflow-wrap: anywhere;
  color: var(--text-secondary);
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

.char-count {
  color: var(--text-faint);
  font-size: 10px;
  font-weight: 400;
}

.config-rows {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.config-row {
  display: grid;
  align-items: center;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.4fr) 32px;
  gap: 6px;
}

.config-add {
  align-self: flex-start;
}

.channel-dialog {
  width: min(640px, calc(100vw - 32px));
}

.delete-error {
  margin-top: var(--space-3);
}

@media (max-width: 767px) {
  .config-row {
    grid-template-columns: minmax(0, 1fr) 32px;
  }
}
</style>
