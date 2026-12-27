<script setup lang="ts">
import type {
  CompressionRecordView,
  CompressionRecordViewList,
  TinyImageStats,
} from '@/api/tinyimage'
import {
  appendCacheVersion,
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
  IconRefreshLine,
  IconSearch,
  VActionBar,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VPagination,
} from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'
import { computed, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps<{
  stats: TinyImageStats
  trashPage?: CompressionRecordViewList
  isLoading: boolean
  isRefreshing: boolean
  isError: boolean
  keyword: string
  page: number
  size: number
  canManage: boolean
  canViewAttachments: boolean
  canViewPluginSettings: boolean
  restoringRecord: string | null
  deletingRecord: string | null
  batchRestoring: boolean
  batchDeleting: boolean
  emptyingTrash: boolean
}>()

const emit = defineEmits<{
  'update:keyword': [value: string]
  'update:page': [value: number]
  'update:size': [value: number]
  restoreOne: [record: CompressionRecordView]
  deleteOne: [record: CompressionRecordView]
  restoreBatch: [recordNames: string[]]
  deleteBatch: [recordNames: string[]]
  emptyTrash: []
  openSettings: []
  refresh: []
}>()

const localKeyword = ref(props.keyword)
const selectedNames = ref<string[]>([])
let debounceTimer: ReturnType<typeof setTimeout> | null = null

const items = computed(() => props.trashPage?.items ?? [])
const total = computed(() => props.trashPage?.total ?? 0)
const isFiltered = computed(() => props.keyword.trim().length > 0)

const selectableNames = computed(() =>
  items.value
    .map((item) => item.recordName)
    .filter((name): name is string => typeof name === 'string' && name.length > 0),
)

const isAllSelected = computed(
  () =>
    selectableNames.value.length > 0 &&
    selectableNames.value.every((name) => selectedNames.value.includes(name)),
)

const isBusy = computed(
  () => props.batchRestoring || props.batchDeleting || props.emptyingTrash,
)

watch(
  () => props.keyword,
  (next) => {
    if (next !== localKeyword.value) {
      localKeyword.value = next
    }
  },
)

watch(selectableNames, (validNames) => {
  const validSet = new Set(validNames)
  selectedNames.value = selectedNames.value.filter((name) => validSet.has(name))
})

const toggleSelectAll = (event: Event) => {
  const checked = (event.target as HTMLInputElement).checked
  selectedNames.value = checked ? [...selectableNames.value] : []
}

const handleToggleSelectAll = () => {
  selectedNames.value = isAllSelected.value ? [] : [...selectableNames.value]
}

const toggleSelectOne = (recordName: string, event: Event) => {
  const checked = (event.target as HTMLInputElement).checked
  if (checked) {
    if (!selectedNames.value.includes(recordName)) {
      selectedNames.value = [...selectedNames.value, recordName]
    }
  } else {
    selectedNames.value = selectedNames.value.filter((name) => name !== recordName)
  }
}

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

const failedThumbKeys = ref<Record<string, boolean>>({})

watch(items, () => {
  failedThumbKeys.value = {}
})

const thumbKey = (record: CompressionRecordView, index: number) =>
  `${record.recordName ?? record.attachmentName ?? index}:${record.permalink ?? ''}`

const thumbnailUrl = (record: CompressionRecordView, index: number) => {
  const permalink = record.permalink?.trim()
  if (!permalink || failedThumbKeys.value[thumbKey(record, index)]) {
    return null
  }
  return appendCacheVersion(utils.attachment.getThumbnailUrl(permalink, 'S'), backupTime(record))
}

const handleThumbnailError = (event: Event, record: CompressionRecordView, index: number) => {
  const permalink = record.permalink?.trim()
  const fallbackUrl = permalink ? appendCacheVersion(permalink, backupTime(record)) : null
  const img = event.target as HTMLImageElement | null
  if (fallbackUrl && img && img.getAttribute('src') !== fallbackUrl) {
    utils.attachment.handleThumbnailError(event, fallbackUrl)
    return
  }
  failedThumbKeys.value = {
    ...failedThumbKeys.value,
    [thumbKey(record, index)]: true,
  }
}

const backupTime = (record: CompressionRecordView) =>
  record.backupCreatedAt || record.finishedAt || null

const backupBytes = (record: CompressionRecordView) =>
  record.backupSize != null && record.backupSize > 0 ? record.backupSize : record.originalSize

const attachmentRoute = (record: CompressionRecordView) => ({
  name: 'Attachments',
  query: { name: record.attachmentName ?? '' },
})
</script>

<template>
  <VCard :flush="true" class="ti-records-card">
    <template #toolbar>
      <div class="ti-toolbar">
        <div class="ti-trash-summary">
          <label
            v-if="canManage && selectableNames.length > 0"
            class="ti-trash-select-all"
          >
            <input
              type="checkbox"
              class="ti-checkbox"
              :checked="isAllSelected"
              :disabled="isBusy"
              aria-label="全选当前页备份"
              @change="toggleSelectAll"
            />
          </label>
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
            size="sm"
            variant="ghost"
            label="刷新"
            :loading="isRefreshing"
            @click="emit('refresh')"
          >
            <template #icon>
              <IconRefreshLine />
            </template>
          </VButton>

          <VButton
            v-if="canManage && stats.backupCount > 0"
            size="sm"
            color="danger"
            variant="soft"
            :loading="emptyingTrash"
            :disabled="batchRestoring || batchDeleting"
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
      <VEmpty title="回收站加载失败" message="无法获取回收站列表，请稍后重试" size="sm">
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
          <input
            v-if="canManage && record.recordName"
            type="checkbox"
            class="ti-checkbox"
            :checked="selectedNames.includes(record.recordName)"
            :disabled="isBusy"
            :aria-label="`选择 ${record.displayName || record.attachmentName || '备份'}`"
            @change="toggleSelectOne(record.recordName, $event)"
          />
          <img
            v-if="thumbnailUrl(record, index)"
            class="ti-record__thumb"
            :src="thumbnailUrl(record, index)!"
            :alt="record.displayName || record.attachmentName || ''"
            loading="lazy"
            decoding="async"
            @error="handleThumbnailError($event, record, index)"
          />
          <span v-else class="ti-record__type">{{ mediaTypeLabel(record.mediaType) }}</span>
          <div class="ti-record__info">
            <RouterLink
              v-if="canViewAttachments && record.attachmentName"
              class="ti-record__name"
              :to="attachmentRoute(record)"
              :title="record.displayName || record.attachmentName"
            >
              {{ record.displayName || record.attachmentName }}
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
              :disabled="deletingRecord === record.recordName || isBusy"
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
              :disabled="restoringRecord === record.recordName || isBusy"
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

  <VActionBar
    :open="canManage && selectedNames.length > 0"
    :count="selectedNames.length"
    :all-selected="isAllSelected"
    aria-label="回收站批量操作"
    @toggle-select-all="handleToggleSelectAll"
    @close="selectedNames = []"
  >
    <VButton
      size="sm"
      :loading="batchRestoring"
      :disabled="batchDeleting || emptyingTrash"
      @click="emit('restoreBatch', [...selectedNames])"
    >
      <template #icon>
        <IconHistoryLine />
      </template>
      恢复原图
    </VButton>
    <VButton
      size="sm"
      color="danger"
      variant="soft"
      :loading="batchDeleting"
      :disabled="batchRestoring || emptyingTrash"
      @click="emit('deleteBatch', [...selectedNames])"
    >
      <template #icon>
        <IconDeleteBin />
      </template>
      删除备份
    </VButton>
  </VActionBar>
</template>
