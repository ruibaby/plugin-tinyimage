<script setup lang="ts">
import type {
  CompressionRecordListResult,
  CompressionRecordView,
  TinyImageStats,
} from '@/api/tinyimage'
import {
  dimensionsLabel,
  formatBytes,
  formatDateTime,
  formatDuration,
  formatFullDateTime,
  formatPercent,
  mediaTypeLabel,
  recordStatusView,
} from '@/utils/tinyimage'
import {
  IconArrowRight,
  IconClose,
  IconHistoryLine,
  IconRefreshLine,
  IconSearch,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VPagination,
  VStatusDot,
} from '@halo-dev/components'
import { computed, onBeforeUnmount, ref, watch } from 'vue'

export type RecordStatusFilter =
  | 'all'
  | 'compressed'
  | 'skipped'
  | 'restored'
  | 'failed'
  | 'processing'

const props = defineProps<{
  stats: TinyImageStats
  recordsPage?: CompressionRecordListResult
  isLoading: boolean
  isError: boolean
  errorMessage: string
  statusFilter: RecordStatusFilter
  keyword: string
  page: number
  size: number
  canManage: boolean
  canViewAttachments: boolean
  retryingAttachment: string | null
  retryingAllFailed: boolean
  restoringRecord: string | null
}>()

const emit = defineEmits<{
  'update:statusFilter': [value: RecordStatusFilter]
  'update:keyword': [value: string]
  'update:page': [value: number]
  'update:size': [value: number]
  retryOne: [record: CompressionRecordView]
  retryAllFailed: []
  restoreOne: [record: CompressionRecordView]
  refresh: []
}>()

const localKeyword = ref(props.keyword)
let debounceTimer: ReturnType<typeof setTimeout> | null = null

watch(
  () => props.keyword,
  (next) => {
    if (next !== localKeyword.value) {
      localKeyword.value = next
    }
  },
)

const handleKeywordInput = (event: Event) => {
  const value = (event.target as HTMLInputElement).value
  localKeyword.value = value
  if (debounceTimer !== null) {
    clearTimeout(debounceTimer)
  }
  debounceTimer = setTimeout(() => {
    debounceTimer = null
    emit('update:keyword', value.trim())
  }, 300)
}

const clearKeyword = () => {
  if (debounceTimer !== null) {
    clearTimeout(debounceTimer)
    debounceTimer = null
  }
  localKeyword.value = ''
  emit('update:keyword', '')
}

onBeforeUnmount(() => {
  if (debounceTimer !== null) {
    clearTimeout(debounceTimer)
  }
})

const statusTabs = computed<Array<{ value: RecordStatusFilter; label: string; count: number }>>(
  () => [
    { value: 'all', label: '全部', count: props.stats.totalOperations },
    { value: 'compressed', label: '已压缩', count: props.stats.compressedCount },
    { value: 'skipped', label: '未减小', count: props.stats.skippedCount },
    { value: 'restored', label: '已恢复', count: props.stats.restoredCount },
    { value: 'failed', label: '失败', count: props.stats.failedCount },
    { value: 'processing', label: '处理中', count: props.stats.processingCount },
  ],
)

const records = computed(() => props.recordsPage?.items ?? [])
const total = computed(() => props.recordsPage?.total ?? 0)
const isFiltered = computed(() => props.statusFilter !== 'all' || props.keyword.trim().length > 0)

const recordTime = (record: CompressionRecordView) =>
  record.restoredAt || record.finishedAt || record.startedAt || record.queuedAt || null

const recordDimensionsText = (record: CompressionRecordView) => {
  const before = dimensionsLabel(record.originalWidth, record.originalHeight)
  const after = dimensionsLabel(record.compressedWidth, record.compressedHeight)
  if (record.resized && before && after && before !== after) {
    return `${before} → ${after}`
  }
  return after || before
}

const attachmentRoute = (record: CompressionRecordView) => ({
  name: 'Attachments',
  query: { keyword: record.displayName ?? '' },
})
</script>

<template>
  <VCard :flush="true" class="ti-records-card">
    <template #toolbar>
      <div class="ti-toolbar">
        <div class="ti-segmented" role="tablist" aria-label="记录状态筛选">
          <button
            v-for="tab in statusTabs"
            :key="tab.value"
            type="button"
            role="tab"
            class="ti-segmented__item"
            :class="{ 'ti-segmented__item--active': statusFilter === tab.value }"
            :aria-selected="statusFilter === tab.value"
            @click="emit('update:statusFilter', tab.value)"
          >
            <span>{{ tab.label }}</span>
            <span
              class="ti-segmented__count"
              :class="{ 'ti-segmented__count--danger': tab.value === 'failed' && tab.count > 0 }"
            >
              {{ tab.count }}
            </span>
          </button>
        </div>

        <div class="ti-toolbar__right">
          <div class="ti-search">
            <IconSearch class="ti-search__icon" aria-hidden="true" />
            <input
              :value="localKeyword"
              type="text"
              class="ti-search__input"
              placeholder="搜索附件名…"
              aria-label="搜索附件名"
              @input="handleKeywordInput"
            />
            <button
              v-if="localKeyword"
              type="button"
              class="ti-search__clear"
              aria-label="清除搜索"
              @click="clearKeyword"
            >
              <IconClose />
            </button>
          </div>

          <VButton
            v-if="canManage && stats.failedCount > 0"
            size="sm"
            color="danger"
            variant="soft"
            :disabled="!stats.configured"
            :loading="retryingAllFailed"
            @click="emit('retryAllFailed')"
          >
            <template #icon>
              <IconRefreshLine />
            </template>
            重试失败 ({{ stats.failedCount }})
          </VButton>
        </div>
      </div>
    </template>

    <div v-if="isLoading && !recordsPage" class="ti-list-state">
      <VLoading />
    </div>

    <div v-else-if="isError && !recordsPage" class="ti-list-state">
      <VEmpty title="记录加载失败" :message="errorMessage" size="sm">
        <template #actions>
          <VButton size="sm" @click="emit('refresh')">重试</VButton>
        </template>
      </VEmpty>
    </div>

    <VEmpty
      v-else-if="records.length === 0"
      size="sm"
      :title="isFiltered ? '没有匹配的记录' : '暂无压缩记录'"
      :message="
        isFiltered
          ? '调整状态筛选或搜索关键词后重试'
          : '上传图片或点击上方按钮批量压缩后，处理结果会显示在这里'
      "
    >
      <template v-if="isFiltered" #actions>
        <VButton
          size="sm"
          @click="
            () => {
              emit('update:statusFilter', 'all')
              clearKeyword()
            }
          "
        >
          重置筛选
        </VButton>
      </template>
    </VEmpty>

    <ul v-else class="ti-record-list">
      <li
        v-for="(record, index) in records"
        :key="record.recordName ?? `${record.attachmentName ?? 'record'}-${index}`"
        class="ti-record"
      >
        <div class="ti-record__main">
          <span class="ti-record__type">{{ mediaTypeLabel(record.mediaType) }}</span>
          <div class="ti-record__info">
            <RouterLink
              v-if="canViewAttachments && record.displayName"
              class="ti-record__name"
              :to="attachmentRoute(record)"
              :title="record.displayName"
            >
              {{ record.displayName }}
            </RouterLink>
            <span v-else class="ti-record__name" :title="record.displayName ?? undefined">
              {{ record.displayName || record.attachmentName || '未命名附件' }}
            </span>
            <div class="ti-record__meta">
              <span v-if="recordDimensionsText(record)">{{ recordDimensionsText(record) }}</span>
              <span v-if="record.resized" class="ti-chip ti-chip--info">已缩放</span>
              <span
                v-if="record.errorMessage"
                class="ti-record__error"
                :title="record.errorMessage"
              >
                {{ record.errorMessage }}
              </span>
            </div>
          </div>
        </div>

        <div class="ti-record__status">
          <VStatusDot
            :color="recordStatusView(record.status).color"
            :animate="recordStatusView(record.status).animate"
            size="sm"
            :text="recordStatusView(record.status).label"
          />
        </div>

        <div class="ti-record__sizes">
          <template v-if="record.status === 'compressed'">
            <span class="ti-record__size-old">{{ formatBytes(record.originalSize) }}</span>
            <IconArrowRight class="ti-record__arrow" aria-hidden="true" />
            <span class="ti-record__size-new">{{ formatBytes(record.compressedSize) }}</span>
            <span v-if="record.savedPercent > 0" class="ti-record__saving">
              -{{ formatPercent(record.savedPercent) }}
            </span>
          </template>
          <span v-else class="ti-record__size-new">
            {{ formatBytes(record.originalSize) }}
          </span>
        </div>

        <div class="ti-record__tail">
          <div class="ti-record__actions">
            <VButton
              v-if="canManage && record.status === 'failed' && record.attachmentName"
              size="xs"
              :disabled="!stats.configured"
              :loading="retryingAttachment === record.attachmentName"
              @click="emit('retryOne', record)"
            >
              重试
            </VButton>
            <VButton
              v-else-if="canManage && record.status === 'restored' && record.attachmentName"
              size="xs"
              :disabled="!stats.configured"
              :loading="retryingAttachment === record.attachmentName"
              @click="emit('retryOne', record)"
            >
              重新压缩
            </VButton>
            <VButton
              v-else-if="
                canManage &&
                record.status === 'compressed' &&
                record.backupAvailable &&
                record.recordName
              "
              size="xs"
              variant="ghost"
              :loading="restoringRecord === record.recordName"
              @click="emit('restoreOne', record)"
            >
              <template #icon>
                <IconHistoryLine />
              </template>
              恢复原图
            </VButton>
            <div class="ti-record__time">
              <span :title="formatFullDateTime(recordTime(record))">
                {{ formatDateTime(recordTime(record)) }}
              </span>
              <span
                v-if="record.status !== 'restored' && record.durationMs != null"
                class="ti-record__duration"
              >
                {{ formatDuration(record.durationMs) }}
              </span>
            </div>
          </div>
        </div>
      </li>
    </ul>

    <template v-if="total > 0" #footer>
      <div class="ti-pagination">
        <VPagination
          :page="page"
          :size="size"
          :total="total"
          :size-options="[10, 20, 50]"
          show-total
          @update:page="(value: number) => emit('update:page', value)"
          @update:size="(value: number) => emit('update:size', value)"
        />
      </div>
    </template>
  </VCard>
</template>
