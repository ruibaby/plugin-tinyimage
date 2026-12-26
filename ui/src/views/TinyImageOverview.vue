<script setup lang="ts">
import type { CompressionRecordView } from '@/api/tinyimage'
import {
  cancelTinyImageJobs,
  compressAttachments,
  deleteTinyImageBackups,
  emptyTinyImageTrash,
  fetchTinyImageRecords,
  fetchTinyImageStats,
  fetchTinyImageTrash,
  getApiErrorMessage,
  restoreTinyImageBackups,
  testTinyImageProvider,
} from '@/api/tinyimage'
import CompressionRecordList, {
  type RecordStatusFilter,
} from '@/components/CompressionRecordList.vue'
import OverviewHero from '@/components/OverviewHero.vue'
import TrashBackupList from '@/components/TrashBackupList.vue'
import {
  configurationMessage,
  enqueueFeedback,
  formatBytes,
  updateSupportedMediaTypes,
} from '@/utils/tinyimage'
import {
  Dialog,
  IconDeleteBin,
  IconImageAddLine,
  IconRefreshLine,
  IconSettings,
  Toast,
  VAlert,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VPageHeader,
  VPageShell,
} from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

type ActiveView = 'records' | 'trash'

const route = useRoute()
const router = useRouter()
const queryClient = useQueryClient()

const canManage = computed(() => utils.permission.has(['plugin:tinyimage:manage']))
const canViewAttachments = computed(() => utils.permission.has(['system:attachments:view']))
const canViewPluginSettings = computed(() => utils.permission.has(['system:plugins:view']))

const activeView = ref<ActiveView>(route.query.view === 'trash' ? 'trash' : 'records')

const statusFilter = ref<RecordStatusFilter>('all')
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '')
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
  error: statsErrorObj,
  refetch: refetchStats,
} = useQuery({
  queryKey: ['plugin:tinyimage:stats'],
  queryFn: () => fetchTinyImageStats(0),
  refetchInterval: (current) => (current?.processingCount ? 1500 : false),
})

const {
  data: recordsPage,
  isLoading: recordsLoading,
  isFetching: recordsFetching,
  isError: recordsError,
  error: recordsErrorObj,
  refetch: refetchRecords,
} = useQuery({
  queryKey: ['plugin:tinyimage:records', statusFilter, keyword, page, size],
  queryFn: () =>
    fetchTinyImageRecords({
      page: page.value,
      size: size.value,
      status: statusFilter.value,
      keyword: keyword.value,
    }),
  keepPreviousData: true,
  refetchInterval: () => (stats.value?.processingCount ? 1500 : false),
})

const {
  data: trashPageData,
  isLoading: trashLoading,
  isFetching: trashFetching,
  isError: trashError,
  error: trashErrorObj,
  refetch: refetchTrash,
} = useQuery({
  queryKey: ['plugin:tinyimage:trash', trashKeyword, trashPage, trashSize],
  queryFn: () =>
    fetchTinyImageTrash({
      page: trashPage.value,
      size: trashSize.value,
      keyword: trashKeyword.value,
    }),
  enabled: computed(() => activeView.value === 'trash'),
  keepPreviousData: true,
})

const statsErrorMessage = computed(() =>
  getApiErrorMessage(statsErrorObj.value, '无法获取压缩数据'),
)
const recordsErrorMessage = computed(() =>
  getApiErrorMessage(recordsErrorObj.value, '无法获取压缩记录'),
)
const trashErrorMessage = computed(() =>
  getApiErrorMessage(trashErrorObj.value, '无法获取回收站列表'),
)
const isRefreshing = computed(
  () => statsFetching.value || recordsFetching.value || trashFetching.value,
)

const unprocessedLabel = computed(() => {
  const count = stats.value?.unprocessedLibraryCount ?? 0
  return count > 0 ? `压缩未处理 (${count})` : '压缩未处理'
})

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
  if (router.hasRoute('PluginDetail')) {
    router.push({
      name: 'PluginDetail',
      params: { name: 'tinyimage' },
      query: { tab: 'basic' },
    })
    return
  }
  router.push({
    path: '/plugins/tinyimage',
    query: { tab: 'basic' },
  })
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
    const result = await testTinyImageProvider()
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
  } catch (error) {
    connectionVerified.value = false
    Toast.error(getApiErrorMessage(error, '连接测试失败'))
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
    const result = await compressAttachments({ scanAll: true })
    const feedback = enqueueFeedback(result)
    Toast[feedback.type](feedback.message)
    await invalidateAll()
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '无法发起压缩'))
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
    const result = await cancelTinyImageJobs()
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
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '无法取消队列'))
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
    const result = await compressAttachments({ retryFailed: true })
    const feedback = enqueueFeedback(result)
    Toast[feedback.type](feedback.message)
    await invalidateAll()
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '无法重试失败记录'))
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
    const result = await compressAttachments({ attachmentNames: [name] })
    const feedback = enqueueFeedback(result)
    Toast[feedback.type](feedback.message)
    await invalidateAll()
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '无法重新压缩'))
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
    const result = await restoreTinyImageBackups([recordName])
    if (result.succeeded > 0) {
      Toast.success(`已恢复原图「${record.displayName || record.attachmentName || recordName}」`)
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
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '恢复原图失败'))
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
    const result = await restoreTinyImageBackups(recordNames)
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
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '批量恢复原图失败'))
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
    const result = await deleteTinyImageBackups(recordNames)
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
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '批量删除备份失败'))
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
    const result = await deleteTinyImageBackups([recordName])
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
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '删除备份失败'))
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
    const result = await emptyTinyImageTrash()
    if (result.deletedCount > 0) {
      Toast.success(
        `已清空回收站，删除 ${result.deletedCount} 张原图备份，释放 ${formatBytes(result.freedBytes)}`,
      )
    } else {
      Toast.info('回收站已为空')
    }
    trashPage.value = 1
    await invalidateAll()
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '清空回收站失败'))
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
</script>

<template>
  <VPageShell>
    <template #header>
      <VPageHeader title="图片压缩">
        <template #icon>
          <IconImageAddLine />
        </template>
        <template #actions>
          <VButton
            size="sm"
            variant="ghost"
            label="刷新"
            :loading="isRefreshing"
            @click="handleRefresh"
          >
            <template #icon>
              <IconRefreshLine />
            </template>
          </VButton>
          <VButton
            v-if="canManage && stats?.capabilities?.supportsConnectionTest"
            size="sm"
            :disabled="!stats?.configured"
            :loading="testingConnection"
            @click="handleTestConnection"
          >
            测试连接
          </VButton>
          <VButton v-if="canViewPluginSettings" size="sm" @click="openSettings">
            <template #icon>
              <IconSettings />
            </template>
            设置
          </VButton>
          <VButton
            v-if="canManage"
            size="sm"
            color="primary"
            :disabled="!stats?.configured"
            :loading="compressingAll"
            @click="handleCompressAll"
          >
            <template #icon>
              <IconImageAddLine />
            </template>
            {{ unprocessedLabel }}
          </VButton>
        </template>
      </VPageHeader>
    </template>

    <div class="ti-page">
      <VAlert
        v-if="stats && !stats.configured"
        color="warning"
        title="压缩平台尚未就绪"
        :description="configurationMessage(stats.configurationCode, stats.configurationMessage)"
        :closable="false"
      >
        <template v-if="canViewPluginSettings" #actions>
          <VButton size="sm" @click="openSettings">前往配置</VButton>
        </template>
      </VAlert>

      <VAlert
        v-if="stats?.queueHaltedMessage"
        color="danger"
        title="压缩队列已自动熔断"
        :description="stats.queueHaltedMessage"
        :closable="false"
      >
        <template #actions>
          <VButton
            v-if="canManage && stats.capabilities?.supportsConnectionTest"
            size="sm"
            :loading="testingConnection"
            @click="handleTestConnection"
          >
            重新测试
          </VButton>
          <VButton v-if="canViewPluginSettings" size="sm" @click="openSettings">检查配置</VButton>
        </template>
      </VAlert>

      <VAlert
        v-if="stats && stats.processingCount > 0"
        color="info"
        :title="`后台压缩进行中（正在处理 ${stats.runningCount} 张，排队 ${stats.queuedCount} 张）`"
        :closable="false"
      >
        <template v-if="canManage && stats.queuedCount > 0" #actions>
          <VButton
            size="sm"
            color="danger"
            variant="soft"
            :loading="cancellingQueue"
            @click="handleCancelQueue"
          >
            取消排队
          </VButton>
        </template>
      </VAlert>

      <VCard v-if="statsLoading && !stats" class="ti-state-card">
        <VLoading />
      </VCard>

      <VCard v-else-if="statsError && !stats" class="ti-state-card">
        <VEmpty title="加载失败" :message="statsErrorMessage" size="sm">
          <template #actions>
            <VButton size="sm" @click="handleRefresh">重试</VButton>
          </template>
        </VEmpty>
      </VCard>

      <template v-else-if="stats">
        <OverviewHero
          :stats="stats"
          :connection-verified="connectionVerified"
          @filter-failed="handleStatusFilterChange('failed')"
          @open-trash="activeView = 'trash'"
        />

        <div class="ti-view-tabs" role="tablist" aria-label="页面视图切换">
          <button
            type="button"
            role="tab"
            class="ti-view-tabs__item"
            :class="{ 'ti-view-tabs__item--active': activeView === 'records' }"
            :aria-selected="activeView === 'records'"
            @click="activeView = 'records'"
          >
            <span>压缩记录</span>
            <span class="ti-view-tabs__badge">{{ stats.totalOperations }}</span>
          </button>
          <button
            type="button"
            role="tab"
            class="ti-view-tabs__item"
            :class="{ 'ti-view-tabs__item--active': activeView === 'trash' }"
            :aria-selected="activeView === 'trash'"
            @click="activeView = 'trash'"
          >
            <IconDeleteBin class="ti-view-tabs__icon" aria-hidden="true" />
            <span>原图回收站</span>
            <span class="ti-view-tabs__badge">
              {{ stats.backupCount }}
              <template v-if="stats.backupTotalBytes > 0">
                · {{ formatBytes(stats.backupTotalBytes) }}
              </template>
            </span>
          </button>
        </div>

        <CompressionRecordList
          v-if="activeView === 'records'"
          :stats="stats"
          :records-page="recordsPage"
          :is-loading="recordsLoading"
          :is-error="recordsError"
          :error-message="recordsErrorMessage"
          :status-filter="statusFilter"
          :keyword="keyword"
          :page="page"
          :size="size"
          :can-manage="canManage"
          :can-view-attachments="canViewAttachments"
          :retrying-attachment="retryingAttachment"
          :retrying-all-failed="retryingAllFailed"
          :restoring-record="restoringRecord"
          @update:status-filter="handleStatusFilterChange"
          @update:keyword="handleKeywordChange"
          @update:page="(value: number) => (page = value)"
          @update:size="handlePageSizeChange"
          @retry-one="handleRetryOne"
          @retry-all-failed="handleRetryAllFailed"
          @restore-one="handleRestoreOne"
          @refresh="handleRefresh"
        />

        <TrashBackupList
          v-else
          :stats="stats"
          :trash-page="trashPageData"
          :is-loading="trashLoading"
          :is-error="trashError"
          :error-message="trashErrorMessage"
          :keyword="trashKeyword"
          :page="trashPage"
          :size="trashSize"
          :can-manage="canManage"
          :can-view-attachments="canViewAttachments"
          :can-view-plugin-settings="canViewPluginSettings"
          :restoring-record="restoringRecord"
          :deleting-record="deletingRecord"
          :batch-restoring="batchRestoring"
          :batch-deleting="batchDeleting"
          :emptying-trash="emptyingTrash"
          @update:keyword="handleTrashKeywordChange"
          @update:page="(value: number) => (trashPage = value)"
          @update:size="handleTrashPageSizeChange"
          @restore-one="handleRestoreOne"
          @delete-one="handleDeleteBackupOne"
          @restore-batch="handleRestoreBatch"
          @delete-batch="handleDeleteBackupBatch"
          @empty-trash="handleEmptyTrash"
          @open-settings="openSettings"
          @refresh="handleRefresh"
        />
      </template>
    </div>
  </VPageShell>
</template>
