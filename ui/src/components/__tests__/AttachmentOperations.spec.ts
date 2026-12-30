import type { Attachment } from '@halo-dev/api-client'
import { tinyImageConsoleApi, type CompressAttachmentsResponse } from '@/api/tinyimage'
import AttachmentBatchCompressOperation from '@/components/AttachmentBatchCompressOperation.tsx'
import AttachmentCompressOperation from '@/components/AttachmentCompressOperation.tsx'
import AttachmentViewCompressionOperation from '@/components/AttachmentViewCompressionOperation.tsx'
import { watchCompressionCompletion } from '@/utils/tinyimage'
import { Toast } from '@halo-dev/components'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import type { AxiosResponse } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'

vi.mock('@halo-dev/components', async () => {
  const { defineComponent, h } = await import('vue')
  const createControl = (name: string) =>
    defineComponent({
      name,
      props: {
        disabled: Boolean,
        variant: String,
        loading: Boolean,
      },
      emits: ['click'],
      setup(props, { slots, emit }) {
        return () =>
          h(
            'button',
            {
              type: 'button',
              disabled: Boolean(props.disabled || props.loading),
              onClick: () => emit('click'),
            },
            slots.default?.(),
          )
      },
    })

  return {
    Toast: {
      success: vi.fn<(message?: string) => void>(),
      info: vi.fn<(message?: string) => void>(),
      warning: vi.fn<(message?: string) => void>(),
      error: vi.fn<(message?: string) => void>(),
    },
    VButton: createControl('VButton'),
    VDropdownItem: createControl('VDropdownItem'),
  }
})

vi.mock('@/utils/tinyimage', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/utils/tinyimage')>()
  return {
    ...actual,
    watchCompressionCompletion: vi.fn<(queryClient: QueryClient) => void>(),
  }
})

function ok<T>(data: T): AxiosResponse<T> {
  return { data } as AxiosResponse<T>
}

function makeAttachment(overrides: Partial<Attachment> = {}): Attachment {
  return {
    apiVersion: 'storage.halo.run/v1alpha1',
    kind: 'Attachment',
    metadata: {
      name: 'att-1',
      ...overrides.metadata,
    },
    spec: {
      displayName: 'hero.png',
      mediaType: 'image/png',
      size: 1024,
      ...overrides.spec,
    },
  } as Attachment
}

function okCompressResponse(): AxiosResponse<CompressAttachmentsResponse> {
  return ok({
    scanAll: false,
    total: 1,
    queued: 1,
    skipped: 0,
    unsupported: 0,
    notFound: 0,
  })
}

describe('attachment operation components', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('compresses one attachment and starts completion watching', async () => {
    const compressSpy = vi
      .spyOn(tinyImageConsoleApi, 'compressTinyImageAttachments')
      .mockResolvedValue(okCompressResponse())
    const queryClient = new QueryClient()
    const wrapper = mount(AttachmentCompressOperation, {
      props: { attachment: makeAttachment() },
      global: {
        plugins: [[VueQueryPlugin, { queryClient }]],
      },
    })

    expect(wrapper.find('button').text()).toBe('压缩图片')
    await wrapper.find('button').trigger('click')
    await flushPromises()

    expect(compressSpy).toHaveBeenCalledWith({
      compressAttachmentsRequest: { attachmentNames: ['att-1'] },
    })
    expect(Toast.success).toHaveBeenCalledWith('已加入压缩队列')
    expect(vi.mocked(watchCompressionCompletion)).toHaveBeenCalledWith(queryClient)
  })

  it('labels failed attachments as retryable', () => {
    const wrapper = mount(AttachmentCompressOperation, {
      props: {
        attachment: makeAttachment({
          metadata: {
            name: 'att-1',
            labels: { 'tinyimage.halo.run/status': 'failed' },
          },
        }),
      },
      global: {
        plugins: [[VueQueryPlugin, { queryClient: new QueryClient() }]],
      },
    })

    expect(wrapper.find('button').text()).toBe('重新压缩')
  })

  it('compresses a batch, clears selection, and refreshes the attachment list', async () => {
    const compressSpy = vi
      .spyOn(tinyImageConsoleApi, 'compressTinyImageAttachments')
      .mockResolvedValue(okCompressResponse())
    const refresh = vi.fn<() => void>()
    const clearSelection = vi.fn<() => void>()
    const queryClient = new QueryClient()
    const wrapper = mount(AttachmentBatchCompressOperation, {
      props: {
        attachmentNames: ['att-1', 'att-2'],
        refresh,
        clearSelection,
      },
      slots: { default: '压缩图片 (2)' },
      global: {
        plugins: [[VueQueryPlugin, { queryClient }]],
      },
    })

    await wrapper.find('button').trigger('click')
    await flushPromises()

    expect(compressSpy).toHaveBeenCalledWith({
      compressAttachmentsRequest: { attachmentNames: ['att-1', 'att-2'] },
    })
    expect(clearSelection).toHaveBeenCalledOnce()
    expect(refresh).toHaveBeenCalledOnce()
    expect(Toast.success).toHaveBeenCalledWith('已加入压缩队列')
    expect(vi.mocked(watchCompressionCompletion)).toHaveBeenCalledWith(queryClient)
  })

  it('navigates to the records view with the attachment name as keyword', async () => {
    const Empty = defineComponent({ render: () => null })
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/attachments', name: 'Attachments', component: Empty },
        { path: '/tinyimage', name: 'TinyImageOverview', component: Empty },
      ],
    })
    await router.push('/attachments')
    await router.isReady()

    const wrapper = mount(AttachmentViewCompressionOperation, {
      props: { attachment: makeAttachment() },
      global: { plugins: [router] },
    })

    await wrapper.find('button').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.name).toBe('TinyImageOverview')
    expect(router.currentRoute.value.query.keyword).toBe('hero.png')
  })
})
