<script setup lang="ts">
import type { Attachment } from '@halo-dev/api-client'
import { VDropdownItem } from '@halo-dev/components'
import { computed, unref, type Ref } from 'vue'
import { useRouter } from 'vue-router'

defineOptions({ inheritAttrs: false })

const props = defineProps<{
  attachment: Attachment | Ref<Attachment>
}>()

const router = useRouter()
const attachmentValue = computed(() => unref(props.attachment))

const handleOpenRecord = () => {
  const displayName = attachmentValue.value.spec?.displayName
  router.push({
    name: 'TinyImageOverview',
    query: displayName ? { keyword: displayName } : undefined,
  })
}
</script>

<template>
  <VDropdownItem @click="handleOpenRecord">查看压缩记录</VDropdownItem>
</template>
