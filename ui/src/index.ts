import { definePlugin } from '@halo-dev/ui-shared'
import { IconImageAddLine } from '@halo-dev/components'
import type { Attachment } from '@halo-dev/api-client'
import { markRaw } from 'vue'
import type { Ref } from 'vue'
import AttachmentBatchCompressOperation from './components/AttachmentBatchCompressOperation.vue'
import AttachmentCompressOperation from './components/AttachmentCompressOperation.vue'
import AttachmentViewCompressionOperation from './components/AttachmentViewCompressionOperation.vue'
import './styles/tinyimage.css'
import {
  attachmentTinyImageStatus,
  isCompressibleAttachment,
  isRetryableAttachment,
} from './utils/tinyimage'

export default definePlugin({
  components: {},
  routes: [
    {
      parentName: 'Root',
      route: {
        path: '/tinyimage',
        name: 'TinyImageOverview',
        component: () => import('./views/TinyImageOverview.vue'),
        meta: {
          title: '图片压缩',
          searchable: true,
          permissions: ['plugin:tinyimage:view'],
          menu: {
            name: '图片压缩',
            group: 'tool',
            icon: markRaw(IconImageAddLine),
            priority: 0,
          },
        },
      },
    },
  ],
  extensionPoints: {
    'attachment:list-item:operation:create': (attachment: Ref<Attachment>) => {
      const status = attachmentTinyImageStatus(attachment.value)
      return [
        {
          priority: 15,
          component: markRaw(AttachmentCompressOperation),
          props: {
            attachment,
          },
          label: isRetryableAttachment(attachment.value) ? '重新压缩' : '压缩图片',
          hidden: !isCompressibleAttachment(attachment.value),
          permissions: ['plugin:tinyimage:manage'],
        },
        {
          priority: 16,
          component: markRaw(AttachmentViewCompressionOperation),
          props: {
            attachment,
          },
          label: '查看压缩记录',
          hidden: status !== 'compressed' && status !== 'restored',
          permissions: ['plugin:tinyimage:view'],
        },
      ]
    },
    'attachment:list:batch-operation:create': (context) => {
      const attachmentNames = context.items
        .filter(isCompressibleAttachment)
        .map((item) => item.metadata.name)
      return [
        {
          priority: 10,
          component: markRaw(AttachmentBatchCompressOperation),
          label: `压缩图片 (${attachmentNames.length})`,
          props: {
            attachmentNames,
            refresh: context.refresh,
            clearSelection: context.clearSelection,
          },
          hidden: attachmentNames.length === 0,
          permissions: ['plugin:tinyimage:manage'],
        },
      ]
    },
  },
})
