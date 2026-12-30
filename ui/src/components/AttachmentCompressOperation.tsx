import type { Attachment } from '@halo-dev/api-client'
import { Toast, VDropdownItem } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { computed, defineComponent, ref, unref, type PropType, type Ref } from 'vue'
import { tinyImageConsoleApi } from '@/api/tinyimage'
import {
  enqueueFeedback,
  isRetryableAttachment,
  watchCompressionCompletion,
} from '@/utils/tinyimage'

export default defineComponent({
  name: 'AttachmentCompressOperation',
  inheritAttrs: false,
  props: {
    attachment: {
      type: Object as PropType<Attachment | Ref<Attachment>>,
      required: true,
    },
  },
  setup(props) {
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
        const { data: result } = await tinyImageConsoleApi.compressTinyImageAttachments({
          compressAttachmentsRequest: {
            attachmentNames: [attachmentValue.value.metadata.name],
          },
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
      } finally {
        loading.value = false
      }
    }

    return () => (
      <VDropdownItem disabled={loading.value} onClick={handleCompress}>
        {loading.value ? '正在提交…' : actionLabel.value}
      </VDropdownItem>
    )
  },
})
