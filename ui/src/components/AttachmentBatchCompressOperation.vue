<script setup lang="ts">
import { Toast, VButton } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { ref } from 'vue'
import { compressAttachments, getApiErrorMessage } from '@/api/tinyimage'
import { enqueueFeedback, watchCompressionCompletion } from '@/utils/tinyimage'

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  attachmentNames: string[]
  refresh: () => void | Promise<unknown>
  clearSelection: () => void
}>()

const queryClient = useQueryClient()
const loading = ref(false)

const handleCompress = async () => {
  if (loading.value || props.attachmentNames.length === 0) {
    return
  }
  loading.value = true
  try {
    const result = await compressAttachments({
      attachmentNames: props.attachmentNames,
    })
    const feedback = enqueueFeedback(result)
    Toast[feedback.type](feedback.message)
    props.clearSelection()
    if (result.queued > 0) {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:stats'] }),
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:records'] }),
      ])
      watchCompressionCompletion(queryClient)
    }
    await props.refresh()
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '无法发起压缩'))
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <VButton variant="ghost" :loading="loading" @click="handleCompress">
    <slot />
  </VButton>
</template>
