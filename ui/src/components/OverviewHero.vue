<script setup lang="ts">
import type { TinyImageStats } from '@/api/tinyimage'
import { formatBytes, formatMonthLabel, formatPercent, preserveFieldLabel } from '@/utils/tinyimage'
import { VButton, VCard, VStatusDot } from '@halo-dev/components'
import { computed } from 'vue'

const props = defineProps<{
  stats: TinyImageStats
  connectionVerified: boolean | null
  canManage: boolean
  testingConnection: boolean
  cancellingQueue: boolean
}>()

const emit = defineEmits<{
  filterFailed: []
  openTrash: []
  testConnection: []
  cancelQueue: []
}>()

const isProcessing = computed(() => props.stats.processingCount > 0)

const processingSummaryText = computed(() => {
  if (props.stats.queuedCount > 0) {
    return `处理 ${props.stats.runningCount} · 排队 ${props.stats.queuedCount}`
  }
  return `处理中 ${props.stats.runningCount} 张`
})

const optimizedCount = computed(() => Math.max(0, props.stats.optimizedLibraryCount ?? 0))

const coveragePercent = computed(() => {
  if (props.stats.eligibleLibraryCount <= 0) {
    return 0
  }
  return Math.min(100, (optimizedCount.value / props.stats.eligibleLibraryCount) * 100)
})

const progressBarWidth = computed(() => {
  if (isProcessing.value) {
    return `${Math.max(coveragePercent.value, 14)}%`
  }
  return `${coveragePercent.value}%`
})

const quotaPercent = computed(() => {
  const limit = props.stats.monthlyQuotaLimit
  if (!limit || limit <= 0) {
    return 0
  }
  return Math.min(100, (props.stats.monthUsageCount / limit) * 100)
})

const quotaBarTone = computed(() => {
  if (quotaPercent.value >= 100) {
    return 'ti-progress__fill--danger'
  }
  if (quotaPercent.value >= 80) {
    return 'ti-progress__fill--warning'
  }
  return 'ti-progress__fill--primary'
})

const providerStatus = computed(() => {
  if (!props.stats.configured) {
    return { color: 'warning' as const, text: '未配置' }
  }
  if (props.connectionVerified === true) {
    return { color: 'success' as const, text: '已验证' }
  }
  if (props.connectionVerified === false) {
    return { color: 'danger' as const, text: '连接异常' }
  }
  return { color: 'success' as const, text: '已配置' }
})

const policyChips = computed(() => {
  const backupChip = !props.stats.backupOriginal
    ? '原图回收站：关'
    : props.stats.backupRetentionDays > 0
      ? `回收站保留 ${props.stats.backupRetentionDays} 天`
      : '回收站：永久保留'
  const chips: string[] = [
    props.stats.autoCompress ? '自动压缩：开' : '自动压缩：关',
    backupChip,
    `并发 ${props.stats.maxConcurrency}`,
  ]
  if (props.stats.excludedPolicyNames.length > 0) {
    chips.push(`排除策略 ${props.stats.excludedPolicyNames.length}`)
  }
  if (props.stats.excludedGroupNames.length > 0) {
    chips.push(`排除分组 ${props.stats.excludedGroupNames.length}`)
  }
  if (props.stats.resizeEnabled && (props.stats.maxWidth || props.stats.maxHeight)) {
    const w = props.stats.maxWidth ? `${props.stats.maxWidth}` : '不限'
    const h = props.stats.maxHeight ? `${props.stats.maxHeight}` : '不限'
    chips.push(`缩放 ≤${w}×${h}`)
  }
  if (props.stats.minFileSizeKb > 0) {
    chips.push(`最小 ${props.stats.minFileSizeKb} KB`)
  }
  if (props.stats.preserveMetadata.length > 0) {
    chips.push(`保留 ${props.stats.preserveMetadata.map(preserveFieldLabel).join('/')}`)
  }
  return chips
})
</script>

<template>
  <div class="ti-hero">
    <VCard class="ti-hero-card">
      <div class="ti-hero-card__head">
        <span class="ti-hero-card__title">附件库优化进度</span>
        <div v-if="isProcessing" class="ti-hero-live">
          <VStatusDot color="info" animate size="sm" :text="processingSummaryText" />
          <VButton
            v-if="canManage && stats.queuedCount > 0"
            size="xs"
            color="danger"
            variant="soft"
            :loading="cancellingQueue"
            @click="emit('cancelQueue')"
          >
            取消排队
          </VButton>
        </div>
        <span v-else class="ti-hero-card__summary">
          <template v-if="stats.eligibleLibraryCount > 0">
            <strong>{{ optimizedCount }}</strong>
            <span>
              / {{ stats.eligibleLibraryCount }} 张 · {{ formatPercent(coveragePercent) }}
            </span>
          </template>
          <span v-else>暂无可压缩本地图片（仅支持本地存储策略）</span>
        </span>
      </div>

      <div
        class="ti-progress"
        role="progressbar"
        :aria-valuenow="Math.round(coveragePercent)"
        aria-valuemin="0"
        aria-valuemax="100"
        aria-label="附件库优化进度"
      >
        <div
          class="ti-progress__fill"
          :class="isProcessing ? 'ti-progress__fill--running' : 'ti-progress__fill--success'"
          :style="{ width: progressBarWidth }"
        />
      </div>

      <div class="ti-hero-metrics">
        <div class="ti-hero-metric">
          <span class="ti-hero-metric__label">累计节省</span>
          <span class="ti-hero-metric__value">{{ formatBytes(stats.savedBytes) }}</span>
          <span v-if="stats.compressedCount > 0" class="ti-hero-metric__hint">
            原图 {{ formatBytes(stats.compressedOriginalBytes) }}
          </span>
        </div>

        <div class="ti-hero-metric">
          <span class="ti-hero-metric__label">平均压缩率</span>
          <span class="ti-hero-metric__value">
            {{ stats.compressedCount > 0 ? formatPercent(stats.averageSavedPercent) : '—' }}
          </span>
          <span class="ti-hero-metric__hint">已压缩 {{ stats.compressedCount }} 张</span>
        </div>

        <div class="ti-hero-metric">
          <span class="ti-hero-metric__label">异常待重试</span>
          <button
            v-if="stats.failedCount > 0"
            type="button"
            class="ti-hero-metric__action"
            @click="emit('filterFailed')"
          >
            {{ stats.failedCount }}<small> 张</small>
          </button>
          <span v-else class="ti-hero-metric__value">0<small> 张</small></span>
          <span class="ti-hero-metric__hint">
            <template v-if="stats.skippedCount > 0">未减小 {{ stats.skippedCount }} 张</template>
            <template v-else>共处理 {{ stats.totalOperations }} 次</template>
          </span>
        </div>
      </div>
    </VCard>

    <VCard class="ti-hero-card ti-hero-card--provider">
      <div>
        <div class="ti-hero-card__head">
          <span class="ti-hero-card__title">
            {{ stats.providerName }}
            {{ stats.capabilities?.tracksMonthlyQuota ? '月度额度' : '平台状态' }}
          </span>
          <div class="ti-hero-card__head-actions">
            <VStatusDot :color="providerStatus.color" size="sm" :text="providerStatus.text" />
            <VButton
              v-if="canManage && stats.capabilities?.supportsConnectionTest"
              size="xs"
              :disabled="!stats.configured"
              :loading="testingConnection"
              @click="emit('testConnection')"
            >
              测试连接
            </VButton>
          </div>
        </div>

        <template v-if="stats.capabilities?.tracksMonthlyQuota">
          <div class="ti-quota-meta">
            <span>{{ formatMonthLabel(stats.usageMonth) }}</span>
            <span class="ti-quota-meta__count">
              <strong>{{ stats.monthUsageCount }}</strong>
              <template v-if="stats.monthlyQuotaLimit">
                / {{ stats.monthlyQuotaLimit }} 次
              </template>
              <template v-else> 次</template>
            </span>
          </div>
          <div
            v-if="stats.monthlyQuotaLimit"
            class="ti-progress"
            role="progressbar"
            :aria-valuenow="Math.round(quotaPercent)"
            aria-valuemin="0"
            aria-valuemax="100"
            aria-label="月度压缩额度"
          >
            <div
              class="ti-progress__fill"
              :class="quotaBarTone"
              :style="{ width: `${quotaPercent}%` }"
            />
          </div>
        </template>
        <p v-else class="ti-provider-note">当前平台无月度调用次数限制</p>
      </div>

      <div class="ti-policy-chips">
        <span v-for="chip in policyChips" :key="chip" class="ti-chip">{{ chip }}</span>
        <button
          v-if="stats.backupCount > 0"
          type="button"
          class="ti-chip ti-chip--action"
          @click="emit('openTrash')"
        >
          回收站 {{ stats.backupCount }} 张 · {{ formatBytes(stats.backupTotalBytes) }}
        </button>
      </div>
    </VCard>
  </div>
</template>
