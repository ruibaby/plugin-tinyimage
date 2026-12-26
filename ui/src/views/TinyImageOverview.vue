<script setup lang="ts">
import type { CompressionRecordView } from '@/api/tinyimage'
import {
  cancelTinyImageJobs,
  compressAttachments,
  fetchTinyImageRecords,
  fetchTinyImageStats,
  getApiErrorMessage,
  testTinyImageProvider,
} from '@/api/tinyimage'
import CompressionRecordList, {
  type RecordStatusFilter,
} from '@/components/CompressionRecordList.vue'
import OverviewHero from '@/components/OverviewHero.vue'
import { configurationMessage, enqueueFeedback, updateSupportedMediaTypes } from '@/utils/tinyimage'
import {
  Dialog,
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
import { useRouter } from 'vue-router'

const router = useRouter()
const queryClient = useQueryClient()

const canManage = computed(() => utils.permission.has(['plugin:tinyimage:manage']))
const canViewAttachments = computed(() => utils.permission.has(['system:attachments:view']))
const canViewPluginSettings = computed(() => utils.permission.has(['system:plugins:view']))

const statusFilter = ref<RecordStatusFilter>('all')
const keyword = ref('')
const page = ref(1)
const size = ref(20)

const connectionVerified = ref<boolean | null>(null)
const testingConnection = ref(false)
const compressingAll = ref(false)
const cancellingQueue = ref(false)
const retryingAllFailed = ref(false)
const retryingAttachment = ref<string | null>(null)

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

const statsErrorMessage = computed(() =>
  getApiErrorMessage(statsErrorObj.value, '无法获取压缩数据'),
)
const recordsErrorMessage = computed(() =>
  getApiErrorMessage(recordsErrorObj.value, '无法获取压缩记录'),
)
const isRefreshing = computed(() => statsFetching.value || recordsFetching.value)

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
    }
  },
)

const invalidateAll = async () => {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:stats'] }),
    queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:records'] }),
  ])
}

const handleRefresh = async () => {
  await Promise.all([refetchStats(), refetchRecords()])
}

const openSettings = (tab?: string) => {
  const targetTab = tab || stats.value?.settingGroup || 'basic'
  if (router.hasRoute('PluginDetail')) {
    router.push({
      name: 'PluginDetail',
      params: { name: 'tinyimage' },
      query: { tab: targetTab },
    })
    return
  }
  router.push({
    path: '/plugins/tinyimage',
    query: { tab: targetTab },
  })
}

const handleStatusFilterChange = (next: RecordStatusFilter) => {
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
  const parts: string[] = [
    `当前附件库共有 ${current.unprocessedLibraryCount} 张未处理图片将通过 ${current.providerName} 后台压缩并覆盖原文件。`,
  ]
  const policies: string[] = []
  if (current.resizeEnabled && (current.maxWidth || current.maxHeight)) {
    policies.push(`自动缩放 ≤${current.maxWidth ?? '不限'}×${current.maxHeight ?? '不限'}`)
  }
  if (current.minFileSizeKb > 0) {
    policies.push(`跳过小于 ${current.minFileSizeKb} KB`)
  }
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
          <VButton v-if="canViewPluginSettings" size="sm" @click="openSettings('basic')">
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
          <VButton size="sm" @click="openSettings(stats.settingGroup)">前往配置</VButton>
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
          <VButton v-if="canViewPluginSettings" size="sm" @click="openSettings(stats.settingGroup)">
            检查配置
          </VButton>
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
        />

        <CompressionRecordList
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
          @update:status-filter="handleStatusFilterChange"
          @update:keyword="handleKeywordChange"
          @update:page="(value: number) => (page = value)"
          @update:size="handlePageSizeChange"
          @retry-one="handleRetryOne"
          @retry-all-failed="handleRetryAllFailed"
          @refresh="handleRefresh"
        />
      </template>
    </div>
  </VPageShell>
</template>
