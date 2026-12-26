<script setup lang="ts">
import type { CompressionRecordView } from '@/api/tinyimage'
import { compressAttachments, fetchTinyImageStats, getApiErrorMessage } from '@/api/tinyimage'
import {
  configurationMessage,
  dimensionsLabel,
  enqueueFeedback,
  formatBytes,
  formatDateTime,
  formatDuration,
  formatFullDateTime,
  formatMonthLabel,
  formatPercent,
  mediaTypeLabel,
  recordStatusView,
  watchCompressionCompletion,
} from '@/utils/tinyimage'
import {
  IconArrowRight,
  IconErrorWarning,
  IconImageAddLine,
  IconRefreshLine,
  Toast,
  VButton,
  VCard,
  VEmpty,
  VLoading,
  VPageHeader,
  VPageShell,
  VStatusDot,
} from '@halo-dev/components'
import { utils } from '@halo-dev/ui-shared'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import IconArrowDownCircle from '~icons/ri/arrow-down-circle-line'
import IconCalendarLine from '~icons/ri/calendar-line'
import IconImageLine from '~icons/ri/image-line'
import IconPercentLine from '~icons/ri/percent-line'

const router = useRouter()
const queryClient = useQueryClient()

const canManage = computed(() => utils.permission.has(['plugin:tinyimage:manage']))
const canViewAttachments = computed(() => utils.permission.has(['system:attachments:view']))
const canViewPluginSettings = computed(() => utils.permission.has(['system:plugins:view']))

const { data, isLoading, isFetching, isError, error, refetch } = useQuery({
  queryKey: ['plugin:tinyimage:stats'],
  queryFn: () => fetchTinyImageStats(20),
  refetchInterval: (stats) => (stats?.processingCount ? 1500 : false),
})

const errorMessage = computed(() => getApiErrorMessage(error.value, '无法获取压缩数据'))
const compressing = ref(false)

const compressedHint = computed(() => {
  const stats = data.value
  if (!stats) {
    return ''
  }
  const parts: string[] = []
  if (stats.failedCount > 0) {
    parts.push(`失败 ${stats.failedCount}`)
  }
  if (stats.skippedCount > 0) {
    parts.push(`未减小 ${stats.skippedCount}`)
  }
  return parts.length > 0 ? parts.join(' · ') : `共处理 ${stats.totalOperations} 次`
})

const recordTime = (record: CompressionRecordView) =>
  record.finishedAt || record.startedAt || record.queuedAt || null

const recordDimensions = (record: CompressionRecordView) =>
  dimensionsLabel(
    record.compressedWidth ?? record.originalWidth,
    record.compressedHeight ?? record.originalHeight,
  )

const attachmentRoute = (record: CompressionRecordView) => ({
  name: 'Attachments',
  query: { keyword: record.displayName ?? '' },
})

const handleRefresh = async () => {
  await refetch()
}

const openSettings = () => {
  router.push({
    path: '/plugins/tinyimage',
    query: { tab: 'basic' },
  })
}

const handleCompressAll = async () => {
  if (compressing.value) {
    return
  }
  compressing.value = true
  try {
    const result = await compressAttachments({ scanAll: true })
    const feedback = enqueueFeedback(result)
    Toast[feedback.type](feedback.message)
    if (result.queued > 0) {
      watchCompressionCompletion(queryClient)
    }
    await queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:stats'] })
  } catch (requestError) {
    Toast.error(getApiErrorMessage(requestError, '无法发起压缩'))
  } finally {
    compressing.value = false
  }
}

watch(
  () => data.value?.processingCount,
  (current, previous) => {
    if (previous && !current) {
      queryClient.invalidateQueries({ queryKey: ['attachments'] })
    }
  },
)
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
            :loading="isFetching"
            @click="handleRefresh"
          >
            <template #icon>
              <IconRefreshLine />
            </template>
          </VButton>
          <VButton
            v-if="canManage"
            size="sm"
            color="primary"
            :disabled="!data?.configured"
            :loading="compressing"
            @click="handleCompressAll"
          >
            <template #icon>
              <IconImageAddLine />
            </template>
            压缩全部未处理
          </VButton>
        </template>
      </VPageHeader>
    </template>

    <div class="ti-page">
      <div v-if="data && !data.configured" class="ti-notice" role="status">
        <IconErrorWarning class="ti-notice__icon" aria-hidden="true" />
        <span class="ti-notice__text">{{ configurationMessage(data.configurationCode) }}</span>
        <VButton v-if="canViewPluginSettings" size="sm" @click="openSettings">前往设置</VButton>
      </div>

      <VCard v-if="isLoading && !data" class="ti-state-card">
        <VLoading />
      </VCard>

      <VCard v-else-if="isError && !data" class="ti-state-card">
        <VEmpty title="加载失败" :message="errorMessage" size="sm">
          <template #actions>
            <VButton size="sm" @click="handleRefresh">重试</VButton>
          </template>
        </VEmpty>
      </VCard>

      <template v-else-if="data">
        <div class="ti-stats">
          <VCard variant="soft" shadow="never" class="ti-stat-card">
            <div class="ti-stat">
              <span class="ti-stat__icon ti-stat__icon--success">
                <IconArrowDownCircle />
              </span>
              <div class="ti-stat__content">
                <span class="ti-stat__label">累计节省</span>
                <span class="ti-stat__value">{{ formatBytes(data.savedBytes) }}</span>
                <span v-if="data.compressedCount > 0" class="ti-stat__hint">
                  原图 {{ formatBytes(data.compressedOriginalBytes) }}
                </span>
              </div>
            </div>
          </VCard>
          <VCard variant="soft" shadow="never" class="ti-stat-card">
            <div class="ti-stat">
              <span class="ti-stat__icon ti-stat__icon--primary">
                <IconImageLine />
              </span>
              <div class="ti-stat__content">
                <span class="ti-stat__label">已压缩</span>
                <span class="ti-stat__value"> {{ data.compressedCount }}<small> 张</small> </span>
                <span class="ti-stat__hint">{{ compressedHint }}</span>
              </div>
            </div>
          </VCard>
          <VCard variant="soft" shadow="never" class="ti-stat-card">
            <div class="ti-stat">
              <span class="ti-stat__icon ti-stat__icon--info">
                <IconPercentLine />
              </span>
              <div class="ti-stat__content">
                <span class="ti-stat__label">平均节省</span>
                <span class="ti-stat__value">
                  {{ data.compressedCount > 0 ? formatPercent(data.averageSavedPercent) : '—' }}
                </span>
              </div>
            </div>
          </VCard>
          <VCard variant="soft" shadow="never" class="ti-stat-card">
            <div class="ti-stat">
              <span class="ti-stat__icon">
                <IconCalendarLine />
              </span>
              <div class="ti-stat__content">
                <span class="ti-stat__label">本月用量</span>
                <span class="ti-stat__value"> {{ data.monthUsageCount }}<small> 次</small> </span>
                <span class="ti-stat__hint">
                  {{ data.providerName }} · {{ formatMonthLabel(data.usageMonth) }}
                </span>
              </div>
            </div>
          </VCard>
        </div>

        <VCard :flush="true" class="ti-records-card">
          <template #title>最近记录</template>
          <template #actions>
            <span v-if="data.processingCount > 0" class="ti-records-processing">
              <VStatusDot
                color="info"
                size="sm"
                animate
                :text="`处理中 ${data.processingCount} 张`"
              />
            </span>
          </template>

          <VEmpty
            v-if="data.records.length === 0"
            size="sm"
            title="暂无压缩记录"
            message="上传图片或手动压缩后，这里会显示最近的处理结果"
          />

          <ul v-else class="ti-record-list">
            <li
              v-for="(record, index) in data.records"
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
                    <span v-if="recordDimensions(record)">{{ recordDimensions(record) }}</span>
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
                  <span class="ti-record__saving">-{{ formatPercent(record.savedPercent) }}</span>
                </template>
                <span v-else class="ti-record__size-new">
                  {{ formatBytes(record.originalSize) }}
                </span>
              </div>

              <div class="ti-record__time">
                <span :title="formatFullDateTime(recordTime(record))">
                  {{ formatDateTime(recordTime(record)) }}
                </span>
                <span v-if="record.durationMs != null" class="ti-record__duration">
                  {{ formatDuration(record.durationMs) }}
                </span>
              </div>
            </li>
          </ul>
        </VCard>
      </template>
    </div>
  </VPageShell>
</template>
