<script setup lang="ts">
import type { Attachment } from '@halo-dev/api-client'
import { Toast, VDropdownItem } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, unref, type Ref } from 'vue'
import { compressAttachments, getApiErrorMessage } from '@/api/tinyimage'
import {
  enqueueFeedback,
  isRetryableAttachment,
  watchCompressionCompletion,
} from '@/utils/tinyimage'

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  attachment: Attachment | Ref<Attachment>
}>()

const queryClient = useQueryClient()
const loading = ref(false)
const attachmentValue = computed(() => unref(props.attachment))
const actionLabel = computed(() =>
  isRetryableAttachment(attachmentValue.value) ? '重新压缩' : '压缩图片',
)

const handleCompress = async () => {
  if (loading.value) {
    return
  }
  loading.value = true
  try {
    const result = await compressAttachments({
      attachmentNames: [attachmentValue.value.metadata.name],
    })
    const feedback = enqueueFeedback(result)
    Toast[feedback.type](feedback.message)
    if (result.queued > 0) {
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:stats'] }),
        queryClient.invalidateQueries({ queryKey: ['plugin:tinyimage:records'] }),
      ])
      watchCompressionCompletion(queryClient)
    }
    await queryClient.invalidateQueries({ queryKey: ['attachments'] })
  } catch (error) {
    Toast.error(getApiErrorMessage(error, '无法发起压缩'))
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <VDropdownItem :disabled="loading" @click="handleCompress">
    <template v-if="loading">正在提交…</template>
    <template v-else>{{ actionLabel }}</template>
  </VDropdownItem>
</template>
