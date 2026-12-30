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
import { computed, defineComponent, onBeforeUnmount, ref, watch, type PropType } from 'vue'
import { RouterLink } from 'vue-router'

const PAGE_SIZE_OPTIONS = [10, 20, 50]

export default defineComponent({
  name: 'TrashBackupList',
  props: {
    stats: {
      type: Object as PropType<TinyImageStats>,
      required: true,
    },
    trashPage: {
      type: Object as PropType<CompressionRecordViewList>,
    },
    isLoading: {
      type: Boolean,
      required: true,
    },
    isRefreshing: {
      type: Boolean,
      required: true,
    },
    isError: {
      type: Boolean,
      required: true,
    },
    keyword: {
      type: String,
      required: true,
    },
    page: {
      type: Number,
      required: true,
    },
    size: {
      type: Number,
      required: true,
    },
    canManage: {
      type: Boolean,
      required: true,
    },
    canViewAttachments: {
      type: Boolean,
      required: true,
    },
    canViewPluginSettings: {
      type: Boolean,
      required: true,
    },
    restoringRecord: {
      type: [String, null] as PropType<string | null>,
      required: true,
    },
    deletingRecord: {
      type: [String, null] as PropType<string | null>,
      required: true,
    },
    batchRestoring: {
      type: Boolean,
      required: true,
    },
    batchDeleting: {
      type: Boolean,
      required: true,
    },
    emptyingTrash: {
      type: Boolean,
      required: true,
    },
  },
  emits: {
    'update:keyword': (_value: string) => true,
    'update:page': (_value: number) => true,
    'update:size': (_value: number) => true,
    restoreOne: (_record: CompressionRecordView) => true,
    deleteOne: (_record: CompressionRecordView) => true,
    restoreBatch: (_recordNames: string[]) => true,
    deleteBatch: (_recordNames: string[]) => true,
    emptyTrash: () => true,
    openSettings: () => true,
    refresh: () => true,
  },
  setup(props, { emit }) {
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
    const singleActionBusy = computed(
      () => props.restoringRecord !== null || props.deletingRecord !== null,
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
      return appendCacheVersion(
        utils.attachment.getThumbnailUrl(permalink, 'S'),
        backupTime(record),
      )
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

    return () => (
      <>
        <VCard
          flush
          class="ti-records-card"
          v-slots={{
            toolbar: () => (
              <div class="ti-toolbar">
                <div class="ti-trash-summary">
                  {props.canManage && selectableNames.value.length > 0 && (
                    <label class="ti-trash-select-all">
                      <input
                        type="checkbox"
                        class="ti-checkbox"
                        checked={isAllSelected.value}
                        disabled={isBusy.value || singleActionBusy.value}
                        aria-label="全选当前页备份"
                        onChange={toggleSelectAll}
                      />
                    </label>
                  )}
                  {props.stats.backupCount > 0 ? (
                    <span>
                      {'当前保留 '}
                      <strong>{props.stats.backupCount}</strong>
                      {' 张原图备份，共占用 '}
                      <strong>{formatBytes(props.stats.backupTotalBytes)}</strong>
                    </span>
                  ) : (
                    <span>
                      {props.stats.backupOriginal
                        ? '回收站当前没有原图备份'
                        : '原图回收站未开启，新的压缩任务不会备份原图'}
                    </span>
                  )}
                </div>

                <div class="ti-toolbar__right">
                  <div class="ti-search">
                    <IconSearch class="ti-search__icon" aria-hidden="true" />
                    <input
                      value={localKeyword.value}
                      type="text"
                      class="ti-search__input"
                      placeholder="搜索备份附件…"
                      aria-label="搜索备份附件"
                      onInput={handleKeywordInput}
                    />
                    {localKeyword.value ? (
                      <button
                        type="button"
                        class="ti-search__clear"
                        aria-label="清除搜索"
                        onClick={clearKeyword}
                      >
                        <IconClose />
                      </button>
                    ) : null}
                  </div>

                  <VButton
                    size="sm"
                    variant="ghost"
                    label="刷新"
                    loading={props.isRefreshing}
                    onClick={() => emit('refresh')}
                    v-slots={{ icon: () => <IconRefreshLine /> }}
                  />

                  {props.canManage && props.stats.backupCount > 0 && (
                    <VButton
                      size="sm"
                      color="danger"
                      variant="soft"
                      loading={props.emptyingTrash}
                      disabled={
                        props.batchRestoring || props.batchDeleting || singleActionBusy.value
                      }
                      onClick={() => emit('emptyTrash')}
                      v-slots={{ icon: () => <IconDeleteBin /> }}
                    >
                      清空回收站
                    </VButton>
                  )}
                </div>
              </div>
            ),
            ...(total.value > 0
              ? {
                  footer: () => (
                    <div class="ti-pagination">
                      <VPagination
                        page={props.page}
                        size={props.size}
                        total={total.value}
                        sizeOptions={PAGE_SIZE_OPTIONS}
                        showTotal
                        onUpdate:page={(value: number) => emit('update:page', value)}
                        onUpdate:size={(value: number) => emit('update:size', value)}
                      />
                    </div>
                  ),
                }
              : {}),
          }}
        >
          {props.isLoading && !props.trashPage ? (
            <div class="ti-list-state">
              <VLoading />
            </div>
          ) : props.isError && !props.trashPage ? (
            <div class="ti-list-state">
              <VEmpty
                title="回收站加载失败"
                message="无法获取回收站列表，请稍后重试"
                size="sm"
                v-slots={{
                  actions: () => (
                    <VButton size="sm" onClick={() => emit('refresh')}>
                      重试
                    </VButton>
                  ),
                }}
              />
            </div>
          ) : items.value.length === 0 ? (
            <VEmpty
              size="sm"
              title={
                isFiltered.value
                  ? '没有匹配的备份'
                  : props.stats.backupOriginal
                    ? '回收站为空'
                    : '原图回收站未开启'
              }
              message={
                isFiltered.value
                  ? '调整搜索关键词后重试'
                  : props.stats.backupOriginal
                    ? '压缩图片后，原图会自动备份到这里，支持随时恢复或清空释放空间'
                    : '开启「保留原图备份（回收站）」设置后，压缩前的原图会自动保存在这里'
              }
              v-slots={
                isFiltered.value
                  ? {
                      actions: () => (
                        <VButton size="sm" onClick={clearKeyword}>
                          清除搜索
                        </VButton>
                      ),
                    }
                  : !props.stats.backupOriginal && props.canViewPluginSettings
                    ? {
                        actions: () => (
                          <VButton size="sm" onClick={() => emit('openSettings')}>
                            前往设置
                          </VButton>
                        ),
                      }
                    : {}
              }
            />
          ) : (
            <ul class="ti-record-list">
              {items.value.map((record, index) => {
                const thumbnail = thumbnailUrl(record, index)
                const recordName = record.recordName
                const backupAt = backupTime(record)
                return (
                  <li
                    key={recordName ?? `${record.attachmentName ?? 'backup'}-${index}`}
                    class="ti-record ti-record--trash"
                  >
                    <div class="ti-record__main">
                      {props.canManage && recordName ? (
                        <input
                          type="checkbox"
                          class="ti-checkbox"
                          checked={selectedNames.value.includes(recordName)}
                          disabled={isBusy.value || singleActionBusy.value}
                          aria-label={`选择 ${
                            record.displayName || record.attachmentName || '备份'
                          }`}
                          onChange={(event) => toggleSelectOne(recordName, event)}
                        />
                      ) : null}
                      {thumbnail ? (
                        <img
                          class="ti-record__thumb"
                          src={thumbnail}
                          alt={record.displayName || record.attachmentName || ''}
                          loading="lazy"
                          decoding="async"
                          onError={(event) => handleThumbnailError(event, record, index)}
                        />
                      ) : (
                        <span class="ti-record__type">{mediaTypeLabel(record.mediaType)}</span>
                      )}
                      <div class="ti-record__info">
                        {props.canViewAttachments && record.attachmentName ? (
                          <RouterLink
                            class="ti-record__name"
                            to={attachmentRoute(record)}
                            title={record.displayName || record.attachmentName}
                          >
                            {record.displayName || record.attachmentName}
                          </RouterLink>
                        ) : (
                          <span class="ti-record__name" title={record.displayName ?? undefined}>
                            {record.displayName || record.attachmentName || '未命名附件'}
                          </span>
                        )}
                        <div class="ti-record__meta">
                          <span title={formatFullDateTime(backupAt)}>
                            {`备份于 ${formatDateTime(backupAt)}`}
                          </span>
                          {record.resized && <span class="ti-chip ti-chip--info">已缩放</span>}
                        </div>
                      </div>
                    </div>

                    <div class="ti-record__sizes">
                      <span class="ti-record__size-new">{formatBytes(backupBytes(record))}</span>
                      <IconArrowRight class="ti-record__arrow" aria-hidden="true" />
                      <span class="ti-record__size-old">{formatBytes(record.compressedSize)}</span>
                    </div>

                    <div class="ti-record__tail">
                      {props.canManage && recordName ? (
                        <div class="ti-record__actions">
                          <VButton
                            size="xs"
                            loading={props.restoringRecord === recordName}
                            disabled={singleActionBusy.value || isBusy.value}
                            onClick={() => emit('restoreOne', record)}
                            v-slots={{ icon: () => <IconHistoryLine /> }}
                          >
                            恢复原图
                          </VButton>
                          <VButton
                            size="xs"
                            color="danger"
                            variant="ghost"
                            loading={props.deletingRecord === recordName}
                            disabled={singleActionBusy.value || isBusy.value}
                            onClick={() => emit('deleteOne', record)}
                          >
                            删除备份
                          </VButton>
                        </div>
                      ) : null}
                    </div>
                  </li>
                )
              })}
            </ul>
          )}
        </VCard>

        <VActionBar
          open={props.canManage && selectedNames.value.length > 0}
          count={selectedNames.value.length}
          allSelected={isAllSelected.value}
          ariaLabel="回收站批量操作"
          onToggle-select-all={handleToggleSelectAll}
          onClose={() => {
            selectedNames.value = []
          }}
        >
          <VButton
            size="sm"
            loading={props.batchRestoring}
            disabled={props.batchDeleting || props.emptyingTrash || singleActionBusy.value}
            onClick={() => emit('restoreBatch', [...selectedNames.value])}
            v-slots={{ icon: () => <IconHistoryLine /> }}
          >
            恢复原图
          </VButton>
          <VButton
            size="sm"
            color="danger"
            variant="soft"
            loading={props.batchDeleting}
            disabled={props.batchRestoring || props.emptyingTrash || singleActionBusy.value}
            onClick={() => emit('deleteBatch', [...selectedNames.value])}
            v-slots={{ icon: () => <IconDeleteBin /> }}
          >
            删除备份
          </VButton>
        </VActionBar>
      </>
    )
  },
})
