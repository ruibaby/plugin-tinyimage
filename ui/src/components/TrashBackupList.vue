<script setup lang="ts">
import type {
  CompressionRecordListResult,
  CompressionRecordView,
  TinyImageStats,
} from '@/api/tinyimage'
import {
  formatBytes,
  formatDateTime,
  formatFullDateTime,
  mediaTypeLabel,
} from '@/utils/tinyimage'
import {
  IconArrowRight,
  IconClose,
  IconDeleteBin,
  IconHistoryLine,
  IconSearch,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VPagination,
} from '@halo-dev/components'
import { computed, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps<{
  stats: TinyImageStats
  trashPage?: CompressionRecordListResult
  isLoading: boolean
  isError: boolean
  errorMessage: string
  keyword: string
  page: number
  size: number
  canManage: boolean
  canViewAttachments: boolean
  canViewPluginSettings: boolean
  restoringRecord: string | null
  deletingRecord: string | null
  emptyingTrash: boolean
}>()

const emit = defineEmits<{
  'update:keyword': [value: string]
  'update:page': [value: number]
  'update:size': [value: number]
  restoreOne: [record: CompressionRecordView]
  deleteOne: [record: CompressionRecordView]
  emptyTrash: []
  openSettings: []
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

const items = computed(() => props.trashPage?.items ?? [])
const total = computed(() => props.trashPage?.total ?? 0)
const isFiltered = computed(() => props.keyword.trim().length > 0)

const backupTime = (record: CompressionRecordView) =>
  record.backupCreatedAt || record.finishedAt || null

const backupBytes = (record: CompressionRecordView) =>
  record.backupSize != null && record.backupSize > 0 ? record.backupSize : record.originalSize

const attachmentRoute = (record: CompressionRecordView) => ({
  name: 'Attachments',
  query: { keyword: record.displayName ?? '' },
})
</script>

<template>
  <VCard :flush="true" class="ti-records-card">
    <template #toolbar>
      <div class="ti-toolbar">
        <div class="ti-trash-summary">
          <template v-if="stats.backupCount > 0">
            <span>
              当前保留 <strong>{{ stats.backupCount }}</strong> 张原图备份，共占用
              <strong>{{ formatBytes(stats.backupTotalBytes) }}</strong>
            </span>
          </template>
          <span v-else>
            {{
              stats.backupOriginal
                ? '回收站当前没有原图备份'
                : '原图回收站未开启，新的压缩任务不会备份原图'
            }}
          </span>
        </div>

        <div class="ti-toolbar__right">
          <div class="ti-search">
            <IconSearch class="ti-search__icon" aria-hidden="true" />
            <input
              :value="localKeyword"
              type="text"
              class="ti-search__input"
              placeholder="搜索备份附件…"
              aria-label="搜索备份附件"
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
            v-if="canManage && stats.backupCount > 0"
            size="sm"
            color="danger"
            variant="soft"
            :loading="emptyingTrash"
            @click="emit('emptyTrash')"
          >
            <template #icon>
              <IconDeleteBin />
            </template>
            清空回收站
          </VButton>
        </div>
      </div>
    </template>

    <div v-if="isLoading && !trashPage" class="ti-list-state">
      <VLoading />
    </div>

    <div v-else-if="isError && !trashPage" class="ti-list-state">
      <VEmpty title="回收站加载失败" :message="errorMessage" size="sm">
        <template #actions>
          <VButton size="sm" @click="emit('refresh')">重试</VButton>
        </template>
      </VEmpty>
    </div>

    <VEmpty
      v-else-if="items.length === 0"
      size="sm"
      :title="
        isFiltered
          ? '没有匹配的备份'
          : stats.backupOriginal
            ? '回收站为空'
            : '原图回收站未开启'
      "
      :message="
        isFiltered
          ? '调整搜索关键词后重试'
          : stats.backupOriginal
            ? '压缩图片后，原图会自动备份到这里，支持随时恢复或清空释放空间'
            : '开启「保留原图备份（回收站）」设置后，压缩前的原图会自动保存在这里'
      "
    >
      <template v-if="isFiltered" #actions>
        <VButton size="sm" @click="clearKeyword">清除搜索</VButton>
      </template>
      <template v-else-if="!stats.backupOriginal && canViewPluginSettings" #actions>
        <VButton size="sm" @click="emit('openSettings')">前往设置</VButton>
      </template>
    </VEmpty>

    <ul v-else class="ti-record-list">
      <li
        v-for="(record, index) in items"
        :key="record.recordName ?? `${record.attachmentName ?? 'backup'}-${index}`"
        class="ti-record ti-record--trash"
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
              <span :title="formatFullDateTime(backupTime(record))">
                备份于 {{ formatDateTime(backupTime(record)) }}
              </span>
              <span v-if="record.resized" class="ti-chip ti-chip--info">已缩放</span>
            </div>
          </div>
        </div>

        <div class="ti-record__sizes">
          <span class="ti-record__size-new">{{ formatBytes(backupBytes(record)) }}</span>
          <IconArrowRight class="ti-record__arrow" aria-hidden="true" />
          <span class="ti-record__size-old">{{ formatBytes(record.compressedSize) }}</span>
        </div>

        <div class="ti-record__tail">
          <div v-if="canManage && record.recordName" class="ti-record__actions">
            <VButton
              size="xs"
              :loading="restoringRecord === record.recordName"
              :disabled="deletingRecord === record.recordName || emptyingTrash"
              @click="emit('restoreOne', record)"
            >
              <template #icon>
                <IconHistoryLine />
              </template>
              恢复原图
            </VButton>
            <VButton
              size="xs"
              color="danger"
              variant="ghost"
              :loading="deletingRecord === record.recordName"
              :disabled="restoringRecord === record.recordName || emptyingTrash"
              @click="emit('deleteOne', record)"
            >
              删除备份
            </VButton>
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
