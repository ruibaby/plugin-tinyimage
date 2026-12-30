import type { Attachment } from '@halo-dev/api-client'
import { VDropdownItem } from '@halo-dev/components'
import { computed, defineComponent, unref, type PropType, type Ref } from 'vue'
import { useRouter } from 'vue-router'

export default defineComponent({
  name: 'AttachmentViewCompressionOperation',
  inheritAttrs: false,
  props: {
    attachment: {
      type: Object as PropType<Attachment | Ref<Attachment>>,
      required: true,
    },
  },
  setup(props) {
    const router = useRouter()
    const attachmentValue = computed(() => unref(props.attachment))

    const handleOpenRecord = () => {
      const displayName = attachmentValue.value.spec?.displayName
      router.push({
        name: 'TinyImageOverview',
        query: displayName ? { keyword: displayName } : undefined,
      })
    }

    return () => <VDropdownItem onClick={handleOpenRecord}>查看压缩记录</VDropdownItem>
  },
})
