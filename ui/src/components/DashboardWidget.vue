<script setup lang="ts">
import { IconImageAddLine, VButton, VLoading, VStatusDot } from '@halo-dev/components'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { computed, watch } from 'vue'
import { fetchTinyImageStats } from '@/api/tinyimage'
import { formatBytes, formatPercent } from '@/utils/tinyimage'

const props = defineProps<{
  editMode?: boolean
  previewMode?: boolean
  config?: Record<string, unknown>
}>()

const queryClient = useQueryClient()

const { data, isLoading, isError, refetch } = useQuery({
  queryKey: ['plugin:tinyimage:stats', 'widget'],
  queryFn: () => fetchTinyImageStats(1),
  enabled: computed(() => !props.previewMode),
  refetchInterval: (stats) => (stats?.processingCount ? 1500 : false),
})

const showDetailsLink = computed(() => !props.editMode && !props.previewMode)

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
  <WidgetCard class="ti-widget">
    <template #title>
      <div class="ti-widget__title">
        <span class="ti-widget__mark">
          <IconImageAddLine />
        </span>
        <span>图片压缩</span>
      </div>
    </template>
    <template v-if="showDetailsLink" #actions>
      <RouterLink class="ti-widget__link" :to="{ name: 'TinyImageOverview' }">详情</RouterLink>
    </template>

    <div class="ti-widget__body">
      <div v-if="previewMode" class="ti-widget__metrics">
        <div class="ti-widget__metric">
          <span class="ti-widget__label">累计节省</span>
          <span class="ti-widget__value">—</span>
        </div>
        <div class="ti-widget__metric">
          <span class="ti-widget__label">已压缩</span>
          <span class="ti-widget__value">—</span>
        </div>
        <div class="ti-widget__metric">
          <span class="ti-widget__label">平均节省</span>
          <span class="ti-widget__value">—</span>
        </div>
        <div class="ti-widget__metric">
          <span class="ti-widget__label">本月用量</span>
          <span class="ti-widget__value">—</span>
        </div>
      </div>

      <div v-else-if="isLoading && !data" class="ti-widget__state">
        <VLoading />
      </div>

      <div v-else-if="isError && !data" class="ti-widget__state ti-widget__state--error">
        <span>加载失败</span>
        <VButton size="xs" variant="outline" @click="refetch()">重试</VButton>
      </div>

      <template v-else-if="data">
        <div class="ti-widget__metrics">
          <div class="ti-widget__metric">
            <span class="ti-widget__label">累计节省</span>
            <span class="ti-widget__value">{{ formatBytes(data.savedBytes) }}</span>
          </div>
          <div class="ti-widget__metric">
            <span class="ti-widget__label">已压缩</span>
            <span class="ti-widget__value"> {{ data.compressedCount }}<small> 张</small> </span>
          </div>
          <div class="ti-widget__metric">
            <span class="ti-widget__label">平均节省</span>
            <span class="ti-widget__value">
              {{ data.compressedCount > 0 ? formatPercent(data.averageSavedPercent) : '—' }}
            </span>
          </div>
          <div class="ti-widget__metric">
            <span class="ti-widget__label">本月用量</span>
            <span class="ti-widget__value"> {{ data.monthUsageCount }}<small> 次</small> </span>
          </div>
        </div>
        <div class="ti-widget__footer">
          <span class="ti-widget__provider">
            <VStatusDot
              :color="data.configured ? 'success' : 'warning'"
              size="sm"
              :text="data.configured ? '已连接' : '未配置'"
            />
          </span>
          <span v-if="data.processingCount > 0" class="ti-widget__processing">
            <VStatusDot
              color="info"
              size="sm"
              animate
              :text="`正在处理 ${data.processingCount} 张`"
            />
          </span>
          <span v-else class="ti-widget__name">{{ data.providerName }}</span>
        </div>
      </template>
    </div>
  </WidgetCard>
</template>
