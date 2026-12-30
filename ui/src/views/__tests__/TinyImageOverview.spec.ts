import {
  tinyImageConsoleApi,
  type CancelJobsResponse,
  type CompressAttachmentsResponse,
  type CompressionRecordViewList,
  type ConnectionTestResult,
  type EmptyTrashResponse,
  type TinyImageStats,
  type TrashActionResponse,
} from '@/api/tinyimage'
import TinyImageOverview from '@/views/TinyImageOverview.tsx'
import { Dialog, Toast } from '@halo-dev/components'
import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { flushPromises, mount } from '@vue/test-utils'
import type { AxiosResponse } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'

function ok<T>(data: T): AxiosResponse<T> {
  return { data } as AxiosResponse<T>
}

vi.mock('@halo-dev/ui-shared', () => ({
  utils: {
    permission: {
      has: vi.fn<() => boolean>(() => true),
    },
    attachment: {
      getThumbnailUrl: vi.fn<(url: string, size: string) => string>(
        (url, size) => `${url}?width=${size === 'S' ? 400 : 800}`,
      ),
      handleThumbnailError: vi.fn<(event: Event, originalUrl: string) => void>(
        (event, originalUrl) => {
          const img = event.target as HTMLImageElement | null
          if (img && img.getAttribute('src') !== originalUrl) {
            img.src = originalUrl
          }
        },
      ),
    },
  },
}))

vi.mock('@halo-dev/components', async () => {
  const { defineComponent, h } = await import('vue')
  const passThrough = (name: string) =>
    defineComponent({
      name,
      props: [
        'title',
        'description',
        'message',
        'text',
        'label',
        'disabled',
        'loading',
        'color',
        'variant',
      ],
      emits: ['click', 'update:page', 'update:size'],
      setup(props, { slots, attrs, emit }) {
        return () =>
          h(
            name === 'VButton' ? 'button' : 'div',
            {
              ...attrs,
              'aria-label': name === 'VButton' && props.label ? props.label : attrs['aria-label'],
              disabled: name === 'VButton' ? Boolean(props.disabled) : undefined,
              onClick: name === 'VButton' ? () => emit('click') : undefined,
            },
            [
              slots.header?.(),
              slots.title?.(),
              slots.actions?.(),
              slots.toolbar?.(),
              props.title ? h('span', props.title) : null,
              props.description ? h('span', props.description) : null,
              props.message ? h('span', props.message) : null,
              props.text ? h('span', props.text) : null,
              slots.default?.(),
              slots.footer?.(),
            ],
          )
      },
    })

  const VSegmentedControl = defineComponent({
    name: 'VSegmentedControl',
    props: ['modelValue', 'options', 'size', 'ariaLabel'],
    emits: ['update:modelValue', 'change'],
    setup(props, { emit }) {
      return () =>
        h(
          'div',
          { role: 'tablist', 'aria-label': props.ariaLabel },
          (props.options || []).map(
            (opt: { value: string; label?: string; badge?: string | number }) =>
              h(
                'button',
                {
                  type: 'button',
                  role: 'tab',
                  'aria-selected': props.modelValue === opt.value,
                  onClick: () => {
                    emit('update:modelValue', opt.value)
                    emit('change', opt.value)
                  },
                },
                [opt.label, opt.badge != null ? h('span', String(opt.badge)) : null],
              ),
          ),
        )
    },
  })

  const VActionBar = defineComponent({
    name: 'VActionBar',
    props: ['open', 'count', 'allSelected', 'ariaLabel'],
    emits: ['close', 'toggle-select-all'],
    setup(props, { slots, emit }) {
      return () =>
        props.open
          ? h(
              'div',
              {
                'data-testid': 'action-bar',
                'aria-label': props.ariaLabel,
                'data-count': props.count,
                'data-all-selected': String(Boolean(props.allSelected)),
              },
              [
                h(
                  'button',
                  {
                    type: 'button',
                    'data-testid': 'action-bar-toggle-all',
                    onClick: () => emit('toggle-select-all'),
                  },
                  props.allSelected ? '取消全选' : '全选',
                ),
                slots.default?.(),
                h(
                  'button',
                  {
                    type: 'button',
                    'data-testid': 'action-bar-close',
                    onClick: () => emit('close'),
                  },
                  '关闭',
                ),
              ],
            )
          : null
    },
  })

  return {
    Dialog: { warning: vi.fn<(opts?: unknown) => void>() },
    Toast: {
      success: vi.fn<(msg?: string) => void>(),
      info: vi.fn<(msg?: string) => void>(),
      warning: vi.fn<(msg?: string) => void>(),
      error: vi.fn<(msg?: string) => void>(),
    },
    IconArrowRight: passThrough('IconArrowRight'),
    IconClose: passThrough('IconClose'),
    IconDeleteBin: passThrough('IconDeleteBin'),
    IconHistoryLine: passThrough('IconHistoryLine'),
    IconRefreshLine: passThrough('IconRefreshLine'),
    IconSearch: passThrough('IconSearch'),
    IconSettings: passThrough('IconSettings'),
    VActionBar,
    VAlert: passThrough('VAlert'),
    VButton: passThrough('VButton'),
    VCard: passThrough('VCard'),
    VEmpty: passThrough('VEmpty'),
    VLoading: passThrough('VLoading'),
    VPageHeader: passThrough('VPageHeader'),
    VPageShell: passThrough('VPageShell'),
    VPagination: passThrough('VPagination'),
    VSegmentedControl,
    VStatusDot: passThrough('VStatusDot'),
  }
})

function makeStats(overrides: Partial<TinyImageStats> = {}): TinyImageStats {
  return {
    providerId: 'tinypng',
    providerName: 'TinyPNG',
    configured: true,
    configurationCode: 'ready',
    configurationMessage: '',
    capabilities: {
      supportedMediaTypes: ['image/png', 'image/jpeg', 'image/webp'],
      maxInputSizeBytes: 500 * 1024 * 1024,
      supportsResize: true,
      supportsPreserveMetadata: true,
      supportsConnectionTest: true,
      tracksMonthlyQuota: true,
    },
    autoCompress: true,
    backupOriginal: true,
    backupRetentionDays: 30,
    excludedPolicyNames: ['local-archive'],
    excludedGroupNames: ['raw-originals', 'wallpapers'],
    maxConcurrency: 2,
    minFileSizeKb: 50,
    enabledMediaTypes: ['image/png', 'image/jpeg', 'image/webp'],
    resizeEnabled: true,
    maxWidth: 2048,
    maxHeight: 2048,
    preserveMetadata: ['copyright'],
    supportedMediaTypes: ['image/png', 'image/jpeg', 'image/webp'],
    totalOperations: 10,
    compressedCount: 7,
    skippedCount: 1,
    failedCount: 2,
    restoredCount: 0,
    processingCount: 0,
    queuedCount: 0,
    runningCount: 0,
    backupCount: 2,
    backupTotalBytes: 3 * 1024 * 1024,
    eligibleLibraryCount: 20,
    optimizedLibraryCount: 8,
    unprocessedLibraryCount: 12,
    savedBytes: 4 * 1024 * 1024,
    compressedOriginalBytes: 8 * 1024 * 1024,
    averageSavedPercent: 50,
    monthUsageCount: 18,
    monthlyQuotaLimit: 500,
    usageMonth: '2026-12',
    queueHaltedCode: undefined,
    queueHaltedMessage: undefined,
    generatedAt: '2026-12-26T00:00:00Z',
    ...overrides,
  }
}

function makeRecordsPage(): CompressionRecordViewList {
  return {
    page: 1,
    size: 20,
    total: 2,
    totalPages: 1,
    first: true,
    last: true,
    hasNext: false,
    hasPrevious: false,
    items: [
      {
        recordName: 'r1',
        attachmentName: 'att-1',
        displayName: 'hero.png',
        permalink: '/upload/hero.png',
        mediaType: 'image/png',
        provider: 'tinypng',
        status: 'compressed',
        originalSize: 2048 * 1024,
        compressedSize: 512 * 1024,
        savedBytes: 1536 * 1024,
        savedPercent: 75,
        originalWidth: 3840,
        originalHeight: 2160,
        compressedWidth: 2048,
        compressedHeight: 1152,
        resized: true,
        finishedAt: '2026-12-26T08:00:00Z',
        durationMs: 1200,
        backupAvailable: true,
        backupSize: 2048 * 1024,
        backupCreatedAt: '2026-12-26T08:00:00Z',
      },
      {
        recordName: 'r2',
        attachmentName: 'att-2',
        displayName: 'broken.jpg',
        mediaType: 'image/jpeg',
        provider: 'tinypng',
        status: 'failed',
        originalSize: 1024 * 1024,
        compressedSize: 0,
        savedBytes: 0,
        savedPercent: 0,
        resized: false,
        errorCode: 'rate_limited',
        errorMessage: 'TinyPNG 请求过于频繁，请稍后重试',
        finishedAt: '2026-12-26T08:01:00Z',
        backupAvailable: false,
      },
    ],
  }
}

describe('TinyImageOverview', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  async function mountOverview(stats = makeStats()) {
    vi.spyOn(tinyImageConsoleApi, 'getTinyImageStats').mockResolvedValue(ok(stats))
    vi.spyOn(tinyImageConsoleApi, 'listTinyImageRecords').mockResolvedValue(ok(makeRecordsPage()))
    vi.spyOn(tinyImageConsoleApi, 'listTinyImageTrash').mockResolvedValue(
      ok({
        page: 1,
        size: 20,
        total: 1,
        totalPages: 1,
        first: true,
        last: true,
        hasNext: false,
        hasPrevious: false,
        items: [makeRecordsPage().items[0]!],
      }),
    )
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/tinyimage', name: 'TinyImageOverview', component: { template: '<div />' } },
        { path: '/attachments', name: 'Attachments', component: { template: '<div />' } },
        { path: '/plugins/:name', name: 'PluginDetail', component: { template: '<div />' } },
      ],
    })
    await router.push('/tinyimage')
    await router.isReady()

    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    })

    const wrapper = mount(TinyImageOverview, {
      global: {
        plugins: [router, [VueQueryPlugin, { queryClient }]],
        stubs: {
          PluginDetailModal: {
            props: ['name'],
            emits: ['close'],
            template:
              '<div data-testid="plugin-detail-modal" :data-plugin-name="name"><button data-testid="close-settings-modal" @click="$emit(\'close\')">close</button></div>',
          },
        },
      },
    })
    await flushPromises()
    return { wrapper, router }
  }

  it('renders coverage, quota, policies, and records with inline retry', async () => {
    const compressSpy = vi
      .spyOn(tinyImageConsoleApi, 'compressTinyImageAttachments')
      .mockResolvedValue(
        ok<CompressAttachmentsResponse>({
          scanAll: false,
          total: 1,
          queued: 1,
          skipped: 0,
          unsupported: 0,
          notFound: 0,
        }),
      )
    const { wrapper } = await mountOverview()

    expect(wrapper.text()).toContain('附件库优化进度')
    expect(wrapper.text()).toContain('TinyPNG 月度额度')
    expect(wrapper.text()).toContain('已配置')
    expect(wrapper.text()).toContain('缩放 ≤2048×2048')
    expect(wrapper.text()).toContain('回收站保留 30 天')
    expect(wrapper.text()).toContain('排除策略 1')
    expect(wrapper.text()).toContain('排除分组 2')
    expect(wrapper.find('.ti-quota-meta').text()).toContain('/ 500 次')
    expect(wrapper.find('[aria-label="月度压缩额度"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('hero.png')
    expect(wrapper.text()).toContain('已缩放')
    expect(wrapper.text()).toContain('broken.jpg')

    // Thumbnail rendered via utils.attachment.getThumbnailUrl with cache-busting timestamp
    // for record with permalink, and format badge rendered as fallback when permalink is absent
    const thumb = wrapper.find('img.ti-record__thumb')
    expect(thumb.exists()).toBe(true)
    expect(thumb.attributes('src')).toBe(
      `/upload/hero.png?width=400&v=${Date.parse('2026-12-26T08:00:00Z')}`,
    )
    expect(wrapper.find('.ti-record__type').text()).toBe('JPEG')

    // Attachment link passes `name` query param to auto-open detail modal
    const attachmentLink = wrapper.find('a.ti-record__name')
    expect(attachmentLink.attributes('href')).toBe('/attachments?name=att-1')

    // Refresh button sits inside list toolbar rather than page header
    const toolbarRefreshBtn = wrapper.find('.ti-toolbar__right button[aria-label="刷新"]')
    expect(toolbarRefreshBtn.exists()).toBe(true)
    expect(wrapper.find('.ti-segmented-scroll [role="tablist"]').exists()).toBe(true)

    // Clicking settings opens PluginDetailModal in-place instead of navigating
    const settingsBtn = wrapper.find('button[aria-label="设置"]')
    expect(settingsBtn.exists()).toBe(true)
    await settingsBtn.trigger('click')
    await flushPromises()
    const modal = wrapper.find('[data-testid="plugin-detail-modal"]')
    expect(modal.exists()).toBe(true)
    expect(modal.attributes('data-plugin-name')).toBe('tinyimage')
    await wrapper.find('[data-testid="close-settings-modal"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="plugin-detail-modal"]').exists()).toBe(false)

    const retryButton = wrapper.findAll('button').find((btn) => btn.text().trim() === '重试')
    expect(retryButton).toBeDefined()
    await retryButton!.trigger('click')
    await flushPromises()

    expect(compressSpy).toHaveBeenCalledWith({
      compressAttachmentsRequest: { attachmentNames: ['att-2'] },
    })
    expect(Toast.success).toHaveBeenCalled()
  })

  it('disables other row actions while one action is in flight', async () => {
    let resolveRequest: (value: AxiosResponse<CompressAttachmentsResponse>) => void = () => {}
    const pending = new Promise<AxiosResponse<CompressAttachmentsResponse>>((resolve) => {
      resolveRequest = resolve
    })
    vi.spyOn(tinyImageConsoleApi, 'compressTinyImageAttachments').mockReturnValue(pending)

    const { wrapper } = await mountOverview()
    const retryButton = wrapper.findAll('button').find((btn) => btn.text().trim() === '重试')
    expect(retryButton).toBeDefined()
    await retryButton!.trigger('click')
    await flushPromises()

    const restoreButton = wrapper.findAll('button').find((btn) => btn.text().trim() === '恢复原图')
    expect(restoreButton).toBeDefined()
    expect(restoreButton!.attributes('disabled')).toBeDefined()

    resolveRequest(
      ok<CompressAttachmentsResponse>({
        scanAll: false,
        total: 1,
        queued: 1,
        skipped: 0,
        unsupported: 0,
        notFound: 0,
      }),
    )
    await flushPromises()
  })

  it('hides the quota progress bar without stray text when monthlyQuotaLimit is 0', async () => {
    const { wrapper } = await mountOverview(
      makeStats({ monthUsageCount: 18, monthlyQuotaLimit: 0 }),
    )

    const quotaMeta = wrapper.find('.ti-quota-meta')
    expect(quotaMeta.exists()).toBe(true)
    expect(quotaMeta.text()).toContain('18 次')
    expect(quotaMeta.text()).toContain('不设上限')
    expect(quotaMeta.text()).not.toContain('/')
    expect(wrapper.find('[aria-label="月度压缩额度"]').exists()).toBe(false)

    const parent = quotaMeta.element.parentElement!
    const children = Array.from(parent.childNodes)
    const trailingText = children
      .slice(children.indexOf(quotaMeta.element) + 1)
      .map((node) => node.textContent ?? '')
      .join('')
      .trim()
    expect(trailingText).toBe('')
  })

  it('asks for confirmation before scanning all unprocessed attachments', async () => {
    const { wrapper } = await mountOverview()

    const compressAllBtn = wrapper
      .findAll('button')
      .find((btn) => btn.text().includes('压缩未处理 (12)'))
    expect(compressAllBtn).toBeDefined()
    await compressAllBtn!.trigger('click')

    expect(Dialog.warning).toHaveBeenCalledWith(
      expect.objectContaining({
        title: '确认压缩全部未处理图片？',
        confirmText: '确认加入队列',
      }),
    )
  })

  it('tests connection and updates badge to verified', async () => {
    vi.spyOn(tinyImageConsoleApi, 'testTinyImageProvider').mockResolvedValue(
      ok<ConnectionTestResult>({
        providerId: 'tinypng',
        providerName: 'TinyPNG',
        ok: true,
        code: 'ok',
        message: 'TinyPNG API Key 验证通过',
        usageCount: 22,
        usageMonth: '2026-12',
        monthlyQuotaLimit: 500,
      }),
    )
    const { wrapper } = await mountOverview()

    const testBtn = wrapper
      .findAll('.ti-hero-card--provider button')
      .find((btn) => btn.text().trim() === '测试连接')
    expect(testBtn).toBeDefined()
    await testBtn!.trigger('click')
    await flushPromises()

    expect(Toast.success).toHaveBeenCalled()
    expect(wrapper.text()).toContain('已验证')
  })

  it('shows halt alert and inline progress status with cancel queue action when processing', async () => {
    const cancelSpy = vi.spyOn(tinyImageConsoleApi, 'cancelTinyImageJobs').mockResolvedValue(
      ok<CancelJobsResponse>({
        cancelled: 5,
        running: 1,
      }),
    )
    const { wrapper } = await mountOverview(
      makeStats({
        processingCount: 6,
        runningCount: 1,
        queuedCount: 5,
        queueHaltedCode: 'quota_exhausted',
        queueHaltedMessage: 'TinyPNG 本月压缩额度已用完',
      }),
    )

    expect(wrapper.text()).toContain('压缩队列已自动熔断')
    expect(wrapper.text()).toContain('TinyPNG 本月压缩额度已用完')
    // Processing state is rendered inline inside OverviewHero instead of a top VAlert
    expect(wrapper.text()).not.toContain('后台压缩进行中')
    expect(wrapper.find('.ti-hero-live').text()).toContain('处理 1 · 排队 5')
    expect(wrapper.find('.ti-progress__fill--running').exists()).toBe(true)

    const cancelBtn = wrapper
      .findAll('.ti-hero-live button')
      .find((btn) => btn.text().trim() === '取消排队')
    expect(cancelBtn).toBeDefined()
    await cancelBtn!.trigger('click')
    await flushPromises()

    expect(cancelSpy).toHaveBeenCalled()
    expect(Toast.info).toHaveBeenCalled()
  })

  it('opens recycle bin view and confirms restore, delete backup, and empty trash', async () => {
    const restoreSpy = vi.spyOn(tinyImageConsoleApi, 'restoreTinyImageTrash').mockResolvedValue(
      ok<TrashActionResponse>({
        total: 1,
        succeeded: 1,
        skipped: 0,
        notFound: 0,
        failed: 0,
        bytes: 2048 * 1024,
      }),
    )
    const deleteSpy = vi.spyOn(tinyImageConsoleApi, 'deleteTinyImageTrash').mockResolvedValue(
      ok<TrashActionResponse>({
        total: 1,
        succeeded: 1,
        skipped: 0,
        notFound: 0,
        failed: 0,
        bytes: 2048 * 1024,
      }),
    )
    const emptySpy = vi.spyOn(tinyImageConsoleApi, 'emptyTinyImageTrash').mockResolvedValue(
      ok<EmptyTrashResponse>({
        deletedCount: 2,
        freedBytes: 3 * 1024 * 1024,
      }),
    )

    const { wrapper, router } = await mountOverview()

    const trashTab = wrapper
      .findAll('button[role="tab"]')
      .find((btn) => btn.text().includes('原图回收站'))
    expect(trashTab).toBeDefined()
    await trashTab!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.view).toBe('trash')

    expect(wrapper.text()).toContain('当前保留 2 张原图备份')
    expect(wrapper.text()).toContain('hero.png')
    expect(wrapper.find('.ti-toolbar__right button[aria-label="刷新"]').exists()).toBe(true)

    const restoreBtn = wrapper.findAll('button').find((btn) => btn.text().includes('恢复原图'))
    expect(restoreBtn).toBeDefined()
    await restoreBtn!.trigger('click')
    const restoreCalls = vi.mocked(Dialog.warning).mock.calls
    const restoreDialogArgs = restoreCalls[restoreCalls.length - 1]?.[0] as {
      title: string
      onConfirm: () => Promise<void>
    }
    expect(restoreDialogArgs.title).toBe('确认恢复原图？')
    await restoreDialogArgs.onConfirm()
    await flushPromises()
    expect(restoreSpy).toHaveBeenCalledWith({ trashRecordsRequest: { recordNames: ['r1'] } })
    expect(Toast.success).toHaveBeenCalled()

    const deleteBtn = wrapper.findAll('button').find((btn) => btn.text().includes('删除备份'))
    expect(deleteBtn).toBeDefined()
    await deleteBtn!.trigger('click')
    const deleteCalls = vi.mocked(Dialog.warning).mock.calls
    const deleteDialogArgs = deleteCalls[deleteCalls.length - 1]?.[0] as {
      title: string
      onConfirm: () => Promise<void>
    }
    expect(deleteDialogArgs.title).toBe('确认删除此原图备份？')
    await deleteDialogArgs.onConfirm()
    await flushPromises()
    expect(deleteSpy).toHaveBeenCalledWith({ trashRecordsRequest: { recordNames: ['r1'] } })

    const emptyBtn = wrapper.findAll('button').find((btn) => btn.text().includes('清空回收站'))
    expect(emptyBtn).toBeDefined()
    await emptyBtn!.trigger('click')
    const emptyCalls = vi.mocked(Dialog.warning).mock.calls
    const emptyDialogArgs = emptyCalls[emptyCalls.length - 1]?.[0] as {
      title: string
      onConfirm: () => Promise<void>
    }
    expect(emptyDialogArgs.title).toBe('确认清空原图回收站？')
    await emptyDialogArgs.onConfirm()
    await flushPromises()
    expect(emptySpy).toHaveBeenCalled()

    // Batch select opens VActionBar & confirms restore / delete
    expect(wrapper.find('[data-testid="action-bar"]').exists()).toBe(false)
    const selectAllCheckbox = wrapper.find('input[aria-label="全选当前页备份"]')
    expect(selectAllCheckbox.exists()).toBe(true)
    await selectAllCheckbox.setValue(true)
    await flushPromises()

    const actionBar = wrapper.find('[data-testid="action-bar"]')
    expect(actionBar.exists()).toBe(true)
    expect(actionBar.attributes('data-count')).toBe('1')
    expect(actionBar.attributes('data-all-selected')).toBe('true')

    const batchRestoreBtn = actionBar
      .findAll('button')
      .find((btn) => btn.text().includes('恢复原图'))
    expect(batchRestoreBtn).toBeDefined()
    await batchRestoreBtn!.trigger('click')
    const batchRestoreCalls = vi.mocked(Dialog.warning).mock.calls
    const batchRestoreArgs = batchRestoreCalls[batchRestoreCalls.length - 1]?.[0] as {
      title: string
      onConfirm: () => Promise<void>
    }
    expect(batchRestoreArgs.title).toBe('确认批量恢复 1 张原图？')
    await batchRestoreArgs.onConfirm()
    await flushPromises()
    expect(restoreSpy).toHaveBeenLastCalledWith({ trashRecordsRequest: { recordNames: ['r1'] } })

    const batchDeleteBtn = actionBar
      .findAll('button')
      .find((btn) => btn.text().includes('删除备份'))
    expect(batchDeleteBtn).toBeDefined()
    await batchDeleteBtn!.trigger('click')
    const batchDeleteCalls = vi.mocked(Dialog.warning).mock.calls
    const batchDeleteArgs = batchDeleteCalls[batchDeleteCalls.length - 1]?.[0] as {
      title: string
      onConfirm: () => Promise<void>
    }
    expect(batchDeleteArgs.title).toBe('确认批量删除 1 张原图备份？')
    await batchDeleteArgs.onConfirm()
    await flushPromises()
    expect(deleteSpy).toHaveBeenLastCalledWith({ trashRecordsRequest: { recordNames: ['r1'] } })

    // Closing VActionBar clears selection
    await wrapper.find('[data-testid="action-bar-close"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="action-bar"]').exists()).toBe(false)
  })

  it('syncs route keyword and view query changes after mount', async () => {
    const { wrapper, router } = await mountOverview()
    const listRecordsSpy = vi.mocked(tinyImageConsoleApi.listTinyImageRecords)

    await router.push({ name: 'TinyImageOverview', query: { keyword: 'hero.png' } })
    await flushPromises()

    expect(listRecordsSpy).toHaveBeenLastCalledWith(
      expect.objectContaining({ keyword: 'hero.png', page: 1 }),
    )

    await router.push({ name: 'TinyImageOverview', query: { view: 'trash' } })
    await flushPromises()
    expect(wrapper.text()).toContain('当前保留 2 张原图备份')
  })
})
