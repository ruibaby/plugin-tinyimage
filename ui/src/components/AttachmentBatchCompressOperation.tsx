import { Toast, VButton } from '@halo-dev/components'
import { useQueryClient } from '@tanstack/vue-query'
import { defineComponent, ref, type PropType } from 'vue'
import { tinyImageConsoleApi } from '@/api/tinyimage'
import { enqueueFeedback, watchCompressionCompletion } from '@/utils/tinyimage'

export default defineComponent({
  name: 'AttachmentBatchCompressOperation',
  inheritAttrs: false,
  props: {
    attachmentNames: {
      type: Array as PropType<string[]>,
      required: true,
    },
    refresh: {
      type: Function as PropType<() => void | Promise<unknown>>,
      required: true,
    },
    clearSelection: {
      type: Function as PropType<() => void>,
      required: true,
    },
  },
  setup(props, { slots }) {
    const queryClient = useQueryClient()
    const loading = ref(false)

    const handleCompress = async () => {
      if (loading.value || props.attachmentNames.length === 0) {
        return
      }
      loading.value = true
      try {
        const { data: result } = await tinyImageConsoleApi.compressTinyImageAttachments({
          compressAttachmentsRequest: {
            attachmentNames: props.attachmentNames,
          },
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
      } finally {
        loading.value = false
      }
    }

    return () => (
      <VButton variant="ghost" loading={loading.value} onClick={handleCompress}>
        {slots.default?.()}
      </VButton>
    )
  },
})
