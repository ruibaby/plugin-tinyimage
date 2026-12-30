import { tinyImageConsoleApi, type CompressionRecordView } from '@/api/tinyimage'
import CompressionRecordList, {
  type RecordStatusFilter,
} from '@/components/CompressionRecordList.tsx'
import OverviewHero from '@/components/OverviewHero.tsx'
import TrashBackupList from '@/components/TrashBackupList.tsx'
import {
  configurationMessage,
  enqueueFeedback,
  formatBytes,
  updateSupportedMediaTypes,
} from '@/utils/tinyimage'
import {
  Dialog,
  IconDeleteBin,
  IconSettings,
  Toast,
  VAlert,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VPageHeader,
  VPageShell,
  VSegmentedControl,
  type SegmentedControlOption,
} from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { useRouteQuery } from '@vueuse/router'
import {
  computed,
  defineComponent,
  markRaw,
  ref,
  resolveComponent,
  watch,
  type DefineComponent,
} from 'vue'
import RiImageEditLine from '~icons/ri/image-edit-line'

type ActiveView = 'records' | 'trash'

export default defineComponent({
  name: 'TinyImageOverview',
  setup() {
    const PluginDetailModal = resolveComponent('PluginDetailModal') as DefineComponent<{
      name?: string
      onClose?: () => void
    }>

    const queryClient = useQueryClient()

    const isSuperAdmin = computed(() => utils.permission.has(['*']))
    const canManage = isSuperAdmin
    const canViewAttachments = isSuperAdmin
    const canViewPluginSettings = isSuperAdmin

    const activeView = useRouteQuery<string | string[] | null | undefined, ActiveView>(
      'view',
      'records',
      {
        transform: {
          get: (value) => (value === 'trash' ? 'trash' : 'records'),
          set: (value) => value,
        },
      },
    )
    const settingsModalVisible = ref(false)

    const statusFilter = ref<RecordStatusFilter>('all')
    const keyword = useRouteQuery<string | string[] | null | undefined, string>('keyword', '', {
      transform: {
        get: (value) => {
          if (typeof value === 'string') return value
          if (Array.isArray(value)) return typeof value[0] === 'string' ? value[0] : ''
          return ''
        },
        set: (value) => value,
      },
    })
    const page = ref(1)
    const size = ref(20)

    const trashKeyword = ref('')
    const trashPage = ref(1)
    const trashSize = ref(20)

    const connectionVerified = ref<boolean | null>(null)
    const testingConnection = ref(false)
    const compressingAll = ref(false)
    const cancellingQueue = ref(false)
    const retryingAllFailed = ref(false)
    const retryingAttachment = ref<string | null>(null)
    const restoringRecord = ref<string | null>(null)
    const deletingRecord = ref<string | null>(null)
    const batchRestoring = ref(false)
    const batchDeleting = ref(false)
    const emptyingTrash = ref(false)

    const {
      data: stats,
      isLoading: statsLoading,
      isFetching: statsFetching,
      isError: statsError,
      refetch: refetchStats,
    } = useQuery({
      queryKey: ['plugin:tinyimage:stats'],
      queryFn: async () => {
        const { data } = await tinyImageConsoleApi.getTinyImageStats()
        return data
      },
      refetchInterval: (current) => (current?.processingCount ? 1500 : false),
    })

    const activePollInterval = computed(() => (stats.value?.processingCount ? 1500 : false))

    const {
      data: recordsPage,
      isLoading: recordsLoading,
      isFetching: recordsFetching,
      isError: recordsError,
      refetch: refetchRecords,
    } = useQuery({
      queryKey: ['plugin:tinyimage:records', statusFilter, keyword, page, size],
      queryFn: async () => {
        const { data } = await tinyImageConsoleApi.listTinyImageRecords({
          page: page.value,
          size: size.value,
          status: statusFilter.value !== 'all' ? statusFilter.value : undefined,
          keyword: keyword.value.trim() || undefined,
        })
        return data
      },
      keepPreviousData: true,
      refetchInterval: activePollInterval,
    })

    const {
      data: trashPageData,
      isLoading: trashLoading,
      isFetching: trashFetching,
      isError: trashError,
      refetch: refetchTrash,
    } = useQuery({
      queryKey: ['plugin:tinyimage:trash', trashKeyword, trashPage, trashSize],
      queryFn: async () => {
        const { data } = await tinyImageConsoleApi.listTinyImageTrash({
          page: trashPage.value,
          size: trashSize.value,
          keyword: trashKeyword.value.trim() || undefined,
        })
        return data
      },
      enabled: computed(() => activeView.value === 'trash'),
      keepPreviousData: true,
    })

    const isRefreshing = computed(
      () => statsFetching.value || recordsFetching.value || trashFetching.value,
    )

    const unprocessedLabel = computed(() => {
      const count = stats.value?.unprocessedLibraryCount ?? 0
      return count > 0 ? `压缩未处理 (${count})` : '压缩未处理'
    })

    const unprocessedShortLabel = computed(() => {
      const count = stats.value?.unprocessedLibraryCount ?? 0
      return count > 0 ? `压缩 (${count})` : '压缩'
    })

    const viewOptions = computed<SegmentedControlOption<ActiveView>[]>(() => {
      const current = stats.value
      const trashBadge = current
        ? current.backupTotalBytes > 0
          ? `${current.backupCount} · ${formatBytes(current.backupTotalBytes)}`
          : current.backupCount
        : 0
      return [
        {
          value: 'records',
          label: '压缩记录',
          badge: current?.totalOperations ?? 0,
        },
        {
          value: 'trash',
          label: '原图回收站',
          icon: markRaw(IconDeleteBin),
          badge: trashBadge,
        },
      ]
    })

    watch(keyword, () => {
      page.value = 1
    })

    watch(
      () => recordsPage.value,
      (current) => {
        if (current && current.totalPages > 0 && page.value > current.totalPages) {
          page.value = current.totalPages
        }
      },
    )

    watch(
      () => trashPageData.value,
      (current) => {
        if (current && current.totalPages > 0 && trashPage.value > current.totalPages) {
          trashPage.value = current.totalPages
        }
      },
    )

    watch(
      () => stats.value,
      (current, previous) => {
        if (!current) {
          return
        }
        updateSupportedMediaTypes(current.supportedMediaTypes)
        if (!current.configured) {
          connectionVerified.value = null
        }
        if (previous?.processingCount && !current.processingCount) {
          queryClient.invalidateQueries({ queryKey: ['attachments'] })
          queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:records'] })
          queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:trash'] })
        }
      },
    )

    const invalidateAll = async () => {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:stats'] }),
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:records'] }),
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:trash'] }),
      ])
    }

    const handleRefresh = async () => {
      const tasks: Array<Promise<unknown>> = [refetchStats(), refetchRecords()]
      if (activeView.value === 'trash') {
        tasks.push(refetchTrash())
      }
      await Promise.all(tasks)
    }

    const openSettings = () => {
      settingsModalVisible.value = true
    }

    const handleSettingsModalClose = () => {
      settingsModalVisible.value = false
      void invalidateAll()
    }

    const handleStatusFilterChange = (next: RecordStatusFilter) => {
      activeView.value = 'records'
      statusFilter.value = next
      page.value = 1
    }

    const handleKeywordChange = (next: string) => {
      keyword.value = next
      page.value = 1
    }

    const handlePageSizeChange = (next: number) => {
      size.value = next
      page.value = 1
    }

    const handleTrashKeywordChange = (next: string) => {
      trashKeyword.value = next
      trashPage.value = 1
    }

    const handleTrashPageSizeChange = (next: number) => {
      trashSize.value = next
      trashPage.value = 1
    }

    const handleTestConnection = async () => {
      if (testingConnection.value) {
        return
      }
      testingConnection.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.testTinyImageProvider()
        connectionVerified.value = result.ok
        if (result.ok) {
          const usageSuffix =
            result.usageCount != null
              ? result.monthlyQuotaLimit
                ? `（本月已用 ${result.usageCount} / ${result.monthlyQuotaLimit} 次）`
                : `（本月已用 ${result.usageCount} 次）`
              : ''
          Toast.success(`${result.message}${usageSuffix}`)
        } else {
          Toast.error(result.message)
        }
        await queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:stats'] })
      } catch {
        connectionVerified.value = false
      } finally {
        testingConnection.value = false
      }
    }

    const buildScanConfirmDescription = () => {
      const current = stats.value
      if (!current) {
        return '将扫描附件库中所有符合条件的未处理图片并在后台压缩覆盖原文件。'
      }
      const backupNote = current.backupOriginal
        ? '压缩前的原图会自动保存到回收站，支持随时恢复。'
        : '当前未开启原图回收站，覆盖后无法恢复原图。'
      const parts: string[] = [
        `当前附件库共有 ${current.unprocessedLibraryCount} 张未处理图片将通过 ${current.providerName} 后台压缩。${backupNote}`,
      ]
      const policies: string[] = []
      if (current.resizeEnabled && (current.maxWidth || current.maxHeight)) {
        policies.push(`自动缩放 ≤${current.maxWidth ?? '不限'}×${current.maxHeight ?? '不限'}`)
      }
      if (current.minFileSizeKb > 0) {
        policies.push(`跳过小于 ${current.minFileSizeKb} KB`)
      }
      if (current.excludedPolicyNames.length > 0) {
        policies.push(`排除 ${current.excludedPolicyNames.length} 个存储策略`)
      }
      if (current.excludedGroupNames.length > 0) {
        policies.push(`排除 ${current.excludedGroupNames.length} 个附件分组`)
      }
      policies.push('仅处理本地存储且跳过已恢复原图')
      if (current.capabilities?.tracksMonthlyQuota && current.monthlyQuotaLimit) {
        const remaining = Math.max(0, current.monthlyQuotaLimit - current.monthUsageCount)
        policies.push(`本月剩余参考额度 ${remaining} 次`)
      }
      if (policies.length > 0) {
        parts.push(`生效策略：${policies.join(' · ')}。`)
      }
      return parts.join(' ')
    }

    const executeCompressAll = async () => {
      if (compressingAll.value) {
        return
      }
      compressingAll.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.compressTinyImageAttachments({
          compressAttachmentsRequest: { scanAll: true },
        })
        const feedback = enqueueFeedback(result)
        Toast[feedback.type](feedback.message)
        await invalidateAll()
      } finally {
        compressingAll.value = false
      }
    }

    const handleCompressAll = () => {
      if (compressingAll.value || !stats.value?.configured) {
        return
      }
      if (stats.value.unprocessedLibraryCount === 0) {
        Toast.info('当前附件库没有需要压缩的未处理图片')
        return
      }
      Dialog.warning({
        title: '确认压缩全部未处理图片？',
        description: buildScanConfirmDescription(),
        confirmText: '确认加入队列',
        cancelText: '取消',
        uniqueId: 'tinyimage-compress-all',
        onConfirm: executeCompressAll,
      })
    }

    const handleCancelQueue = async () => {
      if (cancellingQueue.value) {
        return
      }
      cancellingQueue.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.cancelTinyImageJobs()
        if (result.cancelled > 0) {
          Toast.info(
            result.running > 0
              ? `已取消 ${result.cancelled} 个排队任务，${result.running} 个正在处理中`
              : `已取消 ${result.cancelled} 个排队任务`,
          )
        } else {
          Toast.info('当前没有可取消的排队任务')
        }
        await invalidateAll()
      } finally {
        cancellingQueue.value = false
      }
    }

    const handleRetryAllFailed = async () => {
      if (retryingAllFailed.value) {
        return
      }
      retryingAllFailed.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.compressTinyImageAttachments({
          compressAttachmentsRequest: { retryFailed: true },
        })
        const feedback = enqueueFeedback(result)
        Toast[feedback.type](feedback.message)
        await invalidateAll()
      } finally {
        retryingAllFailed.value = false
      }
    }

    const handleRetryOne = async (record: CompressionRecordView) => {
      const name = record.attachmentName
      if (!name || retryingAttachment.value) {
        return
      }
      retryingAttachment.value = name
      try {
        const { data: result } = await tinyImageConsoleApi.compressTinyImageAttachments({
          compressAttachmentsRequest: { attachmentNames: [name] },
        })
        const feedback = enqueueFeedback(result)
        Toast[feedback.type](feedback.message)
        await invalidateAll()
      } finally {
        retryingAttachment.value = null
      }
    }

    const executeRestoreOne = async (record: CompressionRecordView) => {
      const recordName = record.recordName
      if (!recordName || restoringRecord.value) {
        return
      }
      restoringRecord.value = recordName
      try {
        const { data: result } = await tinyImageConsoleApi.restoreTinyImageTrash({
          trashRecordsRequest: { recordNames: [recordName] },
        })
        if (result.succeeded > 0) {
          Toast.success(
            `已恢复原图「${record.displayName || record.attachmentName || recordName}」`,
          )
        } else if (result.notFound > 0) {
          Toast.warning('原附件或备份记录已不存在，无法恢复')
        } else if (result.skipped > 0) {
          Toast.info('当前图片正在处理中或没有可恢复的原图备份')
        } else {
          Toast.error(result.lastError || '恢复原图失败')
        }
        await Promise.all([
          invalidateAll(),
          queryClient.invalidateQueries({ queryKey: ['attachments'] }),
        ])
      } finally {
        restoringRecord.value = null
      }
    }

    const handleRestoreOne = (record: CompressionRecordView) => {
      if (!record.recordName || restoringRecord.value) {
        return
      }
      const name = record.displayName || record.attachmentName || '该图片'
      Dialog.warning({
        title: '确认恢复原图？',
        description: `将使用回收站中保存的原图覆盖当前压缩文件「${name}」，并恢复附件原始大小与缩略图。恢复后该原图备份会从回收站移除，附件将标记为「已恢复」并默认跳过批量扫描（仍可手动重新压缩）。`,
        confirmText: '确认恢复',
        cancelText: '取消',
        uniqueId: `tinyimage-restore-${record.recordName}`,
        onConfirm: () => executeRestoreOne(record),
      })
    }

    const executeRestoreBatch = async (recordNames: string[]) => {
      if (batchRestoring.value || recordNames.length === 0) {
        return
      }
      batchRestoring.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.restoreTinyImageTrash({
          trashRecordsRequest: { recordNames },
        })
        if (result.succeeded > 0) {
          const extras: string[] = []
          if (result.notFound > 0) extras.push(`${result.notFound} 张不存在`)
          if (result.skipped > 0) extras.push(`${result.skipped} 张已跳过`)
          if (result.failed > 0) extras.push(`${result.failed} 张失败`)
          const suffix = extras.length > 0 ? `（另有 ${extras.join('、')}）` : ''
          Toast.success(`已批量恢复 ${result.succeeded} 张原图${suffix}`)
        } else if (result.failed > 0) {
          Toast.error(result.lastError || '批量恢复原图失败')
        } else {
          Toast.info('没有可恢复的原图备份')
        }
        await Promise.all([
          invalidateAll(),
          queryClient.invalidateQueries({ queryKey: ['attachments'] }),
        ])
      } finally {
        batchRestoring.value = false
      }
    }

    const handleRestoreBatch = (recordNames: string[]) => {
      if (batchRestoring.value || recordNames.length === 0) {
        return
      }
      Dialog.warning({
        title: `确认批量恢复 ${recordNames.length} 张原图？`,
        description: `将使用回收站中保存的原图覆盖所选的 ${recordNames.length} 个附件并恢复原始大小与缩略图。恢复后这些原图备份会从回收站移除，附件将标记为「已恢复」并默认跳过批量扫描（仍可手动重新压缩）。`,
        confirmText: '确认批量恢复',
        cancelText: '取消',
        uniqueId: 'tinyimage-restore-batch',
        onConfirm: () => executeRestoreBatch(recordNames),
      })
    }

    const executeDeleteBackupBatch = async (recordNames: string[]) => {
      if (batchDeleting.value || recordNames.length === 0) {
        return
      }
      batchDeleting.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.deleteTinyImageTrash({
          trashRecordsRequest: { recordNames },
        })
        if (result.succeeded > 0) {
          Toast.success(
            result.bytes > 0
              ? `已删除 ${result.succeeded} 张原图备份，释放 ${formatBytes(result.bytes)}`
              : `已删除 ${result.succeeded} 张原图备份`,
          )
        } else {
          Toast.info('所选备份已不存在')
        }
        await invalidateAll()
      } finally {
        batchDeleting.value = false
      }
    }

    const handleDeleteBackupBatch = (recordNames: string[]) => {
      if (batchDeleting.value || recordNames.length === 0) {
        return
      }
      Dialog.warning({
        title: `确认批量删除 ${recordNames.length} 张原图备份？`,
        description: `仅删除回收站中所选的 ${recordNames.length} 张原图备份以释放空间，不影响当前附件与压缩记录，删除后无法再恢复原图。`,
        confirmText: '确认批量删除',
        cancelText: '取消',
        uniqueId: 'tinyimage-delete-backup-batch',
        onConfirm: () => executeDeleteBackupBatch(recordNames),
      })
    }

    const executeDeleteBackupOne = async (record: CompressionRecordView) => {
      const recordName = record.recordName
      if (!recordName || deletingRecord.value) {
        return
      }
      deletingRecord.value = recordName
      try {
        const { data: result } = await tinyImageConsoleApi.deleteTinyImageTrash({
          trashRecordsRequest: { recordNames: [recordName] },
        })
        if (result.succeeded > 0) {
          Toast.success(
            result.bytes > 0
              ? `已删除原图备份，释放 ${formatBytes(result.bytes)}`
              : '已删除原图备份',
          )
        } else {
          Toast.info('该备份已不存在')
        }
        await invalidateAll()
      } finally {
        deletingRecord.value = null
      }
    }

    const handleDeleteBackupOne = (record: CompressionRecordView) => {
      if (!record.recordName || deletingRecord.value) {
        return
      }
      const name = record.displayName || record.attachmentName || '该图片'
      Dialog.warning({
        title: '确认删除此原图备份？',
        description: `仅删除回收站中「${name}」的原图备份以释放空间，不影响当前附件与压缩记录，删除后无法再恢复原图。`,
        confirmText: '确认删除',
        cancelText: '取消',
        uniqueId: `tinyimage-delete-backup-${record.recordName}`,
        onConfirm: () => executeDeleteBackupOne(record),
      })
    }

    const executeEmptyTrash = async () => {
      if (emptyingTrash.value) {
        return
      }
      emptyingTrash.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.emptyTinyImageTrash()
        if (result.deletedCount > 0) {
          Toast.success(
            `已清空回收站，删除 ${result.deletedCount} 张原图备份，释放 ${formatBytes(result.freedBytes)}`,
          )
        } else {
          Toast.info('回收站已为空')
        }
        trashPage.value = 1
        await invalidateAll()
      } finally {
        emptyingTrash.value = false
      }
    }

    const handleEmptyTrash = () => {
      if (emptyingTrash.value || !stats.value?.backupCount) {
        return
      }
      Dialog.warning({
        title: '确认清空原图回收站？',
        description: `将永久删除回收站中的全部 ${stats.value.backupCount} 张原图备份（共 ${formatBytes(
          stats.value.backupTotalBytes,
        )}）。已压缩的附件与统计记录不受影响，但清空后无法再恢复这些图片的原图。`,
        confirmText: '确认清空',
        cancelText: '取消',
        uniqueId: 'tinyimage-empty-trash',
        onConfirm: executeEmptyTrash,
      })
    }

    return () => {
      const currentStats = stats.value
      const haltedMessage = currentStats?.queueHaltedMessage
      return (
        <VPageShell
          v-slots={{
            header: () => (
              <VPageHeader
                title="TinyImage 图片压缩"
                v-slots={{
                  icon: () => <RiImageEditLine />,
                  actions: () => (
                    <>
                      {canViewPluginSettings.value && (
                        <span class="ti-desktop-only">
                          <VButton
                            size="sm"
                            onClick={openSettings}
                            v-slots={{ icon: () => <IconSettings /> }}
                          >
                            设置
                          </VButton>
                        </span>
                      )}
                      {canViewPluginSettings.value && (
                        <span class="ti-mobile-only">
                          <VButton
                            size="sm"
                            label="设置"
                            onClick={openSettings}
                            v-slots={{ icon: () => <IconSettings /> }}
                          />
                        </span>
                      )}
                      {canManage.value && (
                        <VButton
                          size="sm"
                          color="primary"
                          disabled={!currentStats?.configured}
                          loading={compressingAll.value}
                          onClick={handleCompressAll}
                          v-slots={{ icon: () => <RiImageEditLine /> }}
                        >
                          <span class="ti-header-cta-full">{unprocessedLabel.value}</span>
                          <span class="ti-header-cta-short">{unprocessedShortLabel.value}</span>
                        </VButton>
                      )}
                    </>
                  ),
                }}
              />
            ),
          }}
        >
          <div class="ti-page">
            {currentStats && !currentStats.configured && (
              <VAlert
                color="warning"
                title="压缩平台尚未就绪"
                description={configurationMessage(
                  currentStats.configurationCode,
                  currentStats.configurationMessage,
                )}
                closable={false}
                v-slots={
                  canViewPluginSettings.value
                    ? {
                        actions: () => (
                          <VButton size="sm" onClick={openSettings}>
                            前往配置
                          </VButton>
                        ),
                      }
                    : {}
                }
              />
            )}

            {haltedMessage ? (
              <VAlert
                color="danger"
                title="压缩队列已自动熔断"
                description={haltedMessage}
                closable={false}
                v-slots={{
                  actions: () => (
                    <>
                      {canManage.value && currentStats?.capabilities?.supportsConnectionTest && (
                        <VButton
                          size="sm"
                          loading={testingConnection.value}
                          onClick={handleTestConnection}
                        >
                          重新测试
                        </VButton>
                      )}
                      {canViewPluginSettings.value && (
                        <VButton size="sm" onClick={openSettings}>
                          检查配置
                        </VButton>
                      )}
                    </>
                  ),
                }}
              />
            ) : null}

            {statsLoading.value && !currentStats ? (
              <VCard class="ti-state-card">
                <VLoading />
              </VCard>
            ) : statsError.value && !currentStats ? (
              <VCard class="ti-state-card">
                <VEmpty
                  title="加载失败"
                  message="无法获取压缩数据，请稍后重试"
                  size="sm"
                  v-slots={{
                    actions: () => (
                      <VButton size="sm" onClick={handleRefresh}>
                        重试
                      </VButton>
                    ),
                  }}
                />
              </VCard>
            ) : currentStats ? (
              <>
                <OverviewHero
                  stats={currentStats}
                  connectionVerified={connectionVerified.value}
                  canManage={canManage.value}
                  testingConnection={testingConnection.value}
                  cancellingQueue={cancellingQueue.value}
                  onFilterFailed={() => handleStatusFilterChange('failed')}
                  onOpenTrash={() => {
                    activeView.value = 'trash'
                  }}
                  onTestConnection={handleTestConnection}
                  onCancelQueue={handleCancelQueue}
                />

                <div class="ti-view-switcher">
                  <div class="ti-segmented-scroll-wrap">
                    <div class="ti-segmented-scroll">
                      <VSegmentedControl
                        modelValue={activeView.value}
                        options={viewOptions.value}
                        size="sm"
                        ariaLabel="页面视图切换"
                        onUpdate:modelValue={(value: ActiveView) => {
                          activeView.value = value
                        }}
                      />
                    </div>
                  </div>
                </div>

                {activeView.value === 'records' ? (
                  <CompressionRecordList
                    stats={currentStats}
                    recordsPage={recordsPage.value}
                    isLoading={recordsLoading.value}
                    isRefreshing={isRefreshing.value}
                    isError={recordsError.value}
                    statusFilter={statusFilter.value}
                    keyword={keyword.value}
                    page={page.value}
                    size={size.value}
                    canManage={canManage.value}
                    canViewAttachments={canViewAttachments.value}
                    retryingAttachment={retryingAttachment.value}
                    retryingAllFailed={retryingAllFailed.value}
                    restoringRecord={restoringRecord.value}
                    onUpdate:statusFilter={handleStatusFilterChange}
                    onUpdate:keyword={handleKeywordChange}
                    onUpdate:page={(value: number) => {
                      page.value = value
                    }}
                    onUpdate:size={handlePageSizeChange}
                    onRetryOne={handleRetryOne}
                    onRetryAllFailed={handleRetryAllFailed}
                    onRestoreOne={handleRestoreOne}
                    onRefresh={handleRefresh}
                  />
                ) : (
                  <TrashBackupList
                    stats={currentStats}
                    trashPage={trashPageData.value}
                    isLoading={trashLoading.value}
                    isRefreshing={isRefreshing.value}
                    isError={trashError.value}
                    keyword={trashKeyword.value}
                    page={trashPage.value}
                    size={trashSize.value}
                    canManage={canManage.value}
                    canViewAttachments={canViewAttachments.value}
                    canViewPluginSettings={canViewPluginSettings.value}
                    restoringRecord={restoringRecord.value}
                    deletingRecord={deletingRecord.value}
                    batchRestoring={batchRestoring.value}
                    batchDeleting={batchDeleting.value}
                    emptyingTrash={emptyingTrash.value}
                    onUpdate:keyword={handleTrashKeywordChange}
                    onUpdate:page={(value: number) => {
                      trashPage.value = value
                    }}
                    onUpdate:size={handleTrashPageSizeChange}
                    onRestoreOne={handleRestoreOne}
                    onDeleteOne={handleDeleteBackupOne}
                    onRestoreBatch={handleRestoreBatch}
                    onDeleteBatch={handleDeleteBackupBatch}
                    onEmptyTrash={handleEmptyTrash}
                    onOpenSettings={openSettings}
                    onRefresh={handleRefresh}
                  />
                )}
              </>
            ) : null}
          </div>

          {settingsModalVisible.value && (
            <PluginDetailModal name="tinyimage" onClose={handleSettingsModalClose} />
          )}
        </VPageShell>
      )
    }
  },
})
