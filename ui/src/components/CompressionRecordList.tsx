import type {
  CompressionRecordView,
  CompressionRecordViewList,
  TinyImageStats,
} from '@/api/tinyimage'
import {
  appendCacheVersion,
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
  VSegmentedControl,
  VStatusDot,
  type SegmentedControlOption,
} from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'
import { computed, defineComponent, onBeforeUnmount, ref, watch, type PropType } from 'vue'
import { RouterLink } from 'vue-router'

const PAGE_SIZE_OPTIONS = [10, 20, 50]

export type RecordStatusFilter =
  | 'all'
  | 'compressed'
  | 'skipped'
  | 'restored'
  | 'failed'
  | 'processing'

export default defineComponent({
  name: 'CompressionRecordList',
  props: {
    stats: {
      type: Object as PropType<TinyImageStats>,
      required: true,
    },
    recordsPage: {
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
    statusFilter: {
      type: String as PropType<RecordStatusFilter>,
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
    retryingAttachment: {
      type: [String, null] as PropType<string | null>,
      required: true,
    },
    retryingAllFailed: {
      type: Boolean,
      required: true,
    },
    restoringRecord: {
      type: [String, null] as PropType<string | null>,
      required: true,
    },
  },
  emits: {
    'update:statusFilter': (_value: RecordStatusFilter) => true,
    'update:keyword': (_value: string) => true,
    'update:page': (_value: number) => true,
    'update:size': (_value: number) => true,
    retryOne: (_record: CompressionRecordView) => true,
    retryAllFailed: () => true,
    restoreOne: (_record: CompressionRecordView) => true,
    refresh: () => true,
  },
  setup(props, { emit }) {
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

    const statusOptions = computed<SegmentedControlOption<RecordStatusFilter>[]>(() => [
      { value: 'all', label: '全部', badge: props.stats.totalOperations },
      { value: 'compressed', label: '已压缩', badge: props.stats.compressedCount },
      { value: 'skipped', label: '未减小', badge: props.stats.skippedCount },
      { value: 'restored', label: '已恢复', badge: props.stats.restoredCount },
      { value: 'failed', label: '失败', badge: props.stats.failedCount },
      { value: 'processing', label: '处理中', badge: props.stats.processingCount },
    ])

    const records = computed(() => props.recordsPage?.items ?? [])
    const total = computed(() => props.recordsPage?.total ?? 0)
    const isFiltered = computed(
      () => props.statusFilter !== 'all' || props.keyword.trim().length > 0,
    )
    const rowActionBusy = computed(
      () =>
        props.retryingAttachment !== null ||
        props.restoringRecord !== null ||
        props.retryingAllFailed,
    )

    const failedThumbKeys = ref<Record<string, boolean>>({})

    watch(records, () => {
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
        recordTime(record),
      )
    }

    const handleThumbnailError = (event: Event, record: CompressionRecordView, index: number) => {
      const permalink = record.permalink?.trim()
      const fallbackUrl = permalink ? appendCacheVersion(permalink, recordTime(record)) : null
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
      query: { name: record.attachmentName ?? '' },
    })

    return () => (
      <VCard
        flush
        class="ti-records-card"
        v-slots={{
          toolbar: () => (
            <div class="ti-toolbar">
              <div class="ti-segmented-scroll-wrap">
                <div class="ti-segmented-scroll">
                  <VSegmentedControl
                    modelValue={props.statusFilter}
                    options={statusOptions.value}
                    size="sm"
                    ariaLabel="记录状态筛选"
                    onUpdate:modelValue={(value: RecordStatusFilter) =>
                      emit('update:statusFilter', value)
                    }
                  />
                </div>
              </div>

              <div class="ti-toolbar__right">
                <div class="ti-search">
                  <IconSearch class="ti-search__icon" aria-hidden="true" />
                  <input
                    value={localKeyword.value}
                    type="text"
                    class="ti-search__input"
                    placeholder="搜索附件名…"
                    aria-label="搜索附件名"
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

                {props.canManage && props.stats.failedCount > 0 && (
                  <VButton
                    size="sm"
                    color="danger"
                    variant="soft"
                    disabled={
                      !props.stats.configured ||
                      props.retryingAttachment !== null ||
                      props.restoringRecord !== null
                    }
                    loading={props.retryingAllFailed}
                    onClick={() => emit('retryAllFailed')}
                    v-slots={{ icon: () => <IconRefreshLine /> }}
                  >
                    重试失败 ({props.stats.failedCount})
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
        {props.isLoading && !props.recordsPage ? (
          <div class="ti-list-state">
            <VLoading />
          </div>
        ) : props.isError && !props.recordsPage ? (
          <div class="ti-list-state">
            <VEmpty
              title="记录加载失败"
              message="无法获取压缩记录，请稍后重试"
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
        ) : records.value.length === 0 ? (
          <VEmpty
            size="sm"
            title={isFiltered.value ? '没有匹配的记录' : '暂无压缩记录'}
            message={
              isFiltered.value
                ? '调整状态筛选或搜索关键词后重试'
                : '上传图片或点击上方按钮批量压缩后，处理结果会显示在这里'
            }
            v-slots={
              isFiltered.value
                ? {
                    actions: () => (
                      <VButton
                        size="sm"
                        onClick={() => {
                          emit('update:statusFilter', 'all')
                          clearKeyword()
                        }}
                      >
                        重置筛选
                      </VButton>
                    ),
                  }
                : {}
            }
          />
        ) : (
          <ul class="ti-record-list">
            {records.value.map((record, index) => {
              const thumbnail = thumbnailUrl(record, index)
              const status = recordStatusView(record.status)
              const dimensions = recordDimensionsText(record)
              const time = recordTime(record)
              return (
                <li
                  key={record.recordName ?? `${record.attachmentName ?? 'record'}-${index}`}
                  class="ti-record"
                >
                  <div class="ti-record__main">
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
                        {dimensions ? <span>{dimensions}</span> : null}
                        {record.resized && <span class="ti-chip ti-chip--info">已缩放</span>}
                        {record.errorMessage ? (
                          <span class="ti-record__error" title={record.errorMessage}>
                            {record.errorMessage}
                          </span>
                        ) : null}
                      </div>
                    </div>
                  </div>

                  <div class="ti-record__status">
                    <VStatusDot
                      color={status.color}
                      animate={status.animate}
                      size="sm"
                      text={status.label}
                    />
                  </div>

                  <div class="ti-record__sizes">
                    {record.status === 'compressed' ? (
                      <>
                        <span class="ti-record__size-old">{formatBytes(record.originalSize)}</span>
                        <IconArrowRight class="ti-record__arrow" aria-hidden="true" />
                        <span class="ti-record__size-new">
                          {formatBytes(record.compressedSize)}
                        </span>
                        {record.savedPercent > 0 && (
                          <span class="ti-record__saving">
                            -{formatPercent(record.savedPercent)}
                          </span>
                        )}
                      </>
                    ) : (
                      <span class="ti-record__size-new">{formatBytes(record.originalSize)}</span>
                    )}
                  </div>

                  <div class="ti-record__tail">
                    <div class="ti-record__actions">
                      {props.canManage && record.status === 'failed' && record.attachmentName ? (
                        <VButton
                          size="xs"
                          disabled={!props.stats.configured || rowActionBusy.value}
                          loading={props.retryingAttachment === record.attachmentName}
                          onClick={() => emit('retryOne', record)}
                        >
                          重试
                        </VButton>
                      ) : props.canManage &&
                        record.status === 'restored' &&
                        record.attachmentName ? (
                        <VButton
                          size="xs"
                          disabled={!props.stats.configured || rowActionBusy.value}
                          loading={props.retryingAttachment === record.attachmentName}
                          onClick={() => emit('retryOne', record)}
                        >
                          重新压缩
                        </VButton>
                      ) : props.canManage &&
                        record.status === 'compressed' &&
                        record.backupAvailable &&
                        record.recordName ? (
                        <VButton
                          size="xs"
                          variant="ghost"
                          disabled={rowActionBusy.value}
                          loading={props.restoringRecord === record.recordName}
                          onClick={() => emit('restoreOne', record)}
                          v-slots={{ icon: () => <IconHistoryLine /> }}
                        >
                          恢复原图
                        </VButton>
                      ) : null}
                      <div class="ti-record__time">
                        <span title={formatFullDateTime(time)}>{formatDateTime(time)}</span>
                        {record.status !== 'restored' && record.durationMs != null && (
                          <span class="ti-record__duration">
                            {formatDuration(record.durationMs)}
                          </span>
                        )}
                      </div>
                    </div>
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </VCard>
    )
  },
})
