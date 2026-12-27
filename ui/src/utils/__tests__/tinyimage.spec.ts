import type { Attachment } from '@halo-dev/api-client'
import type { QueryClient } from '@tanstack/vue-query'
import type { AxiosResponse } from 'axios'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { tinyImageConsoleApi, type TinyImageStats } from '@/api/tinyimage'
import {
  enqueueFeedback,
  formatBytes,
  formatPercent,
  isCompressibleAttachment,
  isRetryableAttachment,
  stopWatchingCompression,
  updateSupportedMediaTypes,
  watchCompressionCompletion,
} from '@/utils/tinyimage'

function makeAttachment(overrides: Partial<Attachment> = {}): Attachment {
  return {
    apiVersion: 'storage.halo.run/v1alpha1',
    kind: 'Attachment',
    metadata: {
      name: 'att-1',
      annotations: {
        'storage.halo.run/local-relative-path': 'images/a.png',
      },
      ...overrides.metadata,
    },
    spec: {
      displayName: 'a.png',
      mediaType: 'image/png',
      size: 1024,
      ...overrides.spec,
    },
  } as Attachment
}

describe('tinyimage utils', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    updateSupportedMediaTypes(null)
    stopWatchingCompression()
  })

  afterEach(() => {
    stopWatchingCompression()
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('tracks dynamic supported media types from provider metadata', () => {
    const avif = makeAttachment({ spec: { displayName: 'a.avif', mediaType: 'image/avif' } })
    expect(isCompressibleAttachment(avif)).toBe(false)

    updateSupportedMediaTypes(['image/png', 'image/avif'])
    expect(isCompressibleAttachment(avif)).toBe(true)

    const compressed = makeAttachment({
      metadata: {
        name: 'att-2',
        labels: {
          'tinyimage.halo.run/status': 'compressed',
        },
        annotations: {
          'storage.halo.run/local-relative-path': 'images/a.png',
        },
      },
    })
    expect(isCompressibleAttachment(compressed)).toBe(false)

    const failed = makeAttachment({
      metadata: {
        name: 'att-3',
        labels: {
          'tinyimage.halo.run/status': 'failed',
        },
        annotations: {
          'storage.halo.run/local-relative-path': 'images/a.png',
        },
      },
    })
    expect(isCompressibleAttachment(failed)).toBe(true)
    expect(isRetryableAttachment(failed)).toBe(true)

    const restored = makeAttachment({
      metadata: {
        name: 'att-4',
        labels: {
          'tinyimage.halo.run/status': 'restored',
        },
        annotations: {
          'storage.halo.run/local-relative-path': 'images/a.png',
        },
      },
    })
    expect(isCompressibleAttachment(restored)).toBe(true)
    expect(isRetryableAttachment(restored)).toBe(true)
  })

  it('formats sizes, percentages, and enqueue feedback accurately', () => {
    expect(formatBytes(0)).toBe('0 B')
    expect(formatBytes(null)).toBe('0 B')
    expect(formatBytes(-10)).toBe('0 B')
    expect(formatBytes(1536)).toBe('1.54 kB')
    expect(formatBytes(1_500_000)).toBe('1.5 MB')
    expect(formatPercent(61.44)).toBe('61.4%')
    expect(
      enqueueFeedback({
        scanAll: false,
        total: 3,
        queued: 2,
        skipped: 1,
        unsupported: 0,
        notFound: 0,
      }),
    ).toEqual({
      type: 'success',
      message: '已加入压缩队列 2 张，另有 1 张已跳过或处理中',
    })
  })

  it('deduplicates concurrent completion watchers and stops on completion', async () => {
    const fetchSpy = vi
      .spyOn(tinyImageConsoleApi, 'getTinyImageStats')
      .mockResolvedValueOnce({
        data: {
          processingCount: 2,
          supportedMediaTypes: ['image/png', 'image/jpeg', 'image/webp'],
        },
      } as AxiosResponse<TinyImageStats>)
      .mockResolvedValueOnce({
        data: {
          processingCount: 0,
          supportedMediaTypes: ['image/png', 'image/jpeg', 'image/webp'],
        },
      } as AxiosResponse<TinyImageStats>)

    const invalidateQueries = vi.fn<() => Promise<void>>().mockResolvedValue(undefined)
    const queryClient = { invalidateQueries } as unknown as QueryClient

    watchCompressionCompletion(queryClient)
    watchCompressionCompletion(queryClient)
    watchCompressionCompletion(queryClient)

    await vi.advanceTimersByTimeAsync(900)
    expect(fetchSpy).toHaveBeenCalledTimes(1)

    await vi.advanceTimersByTimeAsync(1500)
    expect(fetchSpy).toHaveBeenCalledTimes(2)
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ['attachments'] })
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ['plugin:tinyimage:stats'] })
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ['plugin:tinyimage:records'] })

    await vi.advanceTimersByTimeAsync(5000)
    expect(fetchSpy).toHaveBeenCalledTimes(2)
  })

  it('stops watching immediately on 401 auth errors', async () => {
    const authError = Object.assign(new Error('Unauthorized'), {
      isAxiosError: true,
      response: { status: 401 },
    })
    const fetchSpy = vi
      .spyOn(tinyImageConsoleApi, 'getTinyImageStats')
      .mockRejectedValue(authError)
    const queryClient = {
      invalidateQueries: vi.fn<() => Promise<void>>(),
    } as unknown as QueryClient

    watchCompressionCompletion(queryClient)
    await vi.advanceTimersByTimeAsync(900)
    await vi.advanceTimersByTimeAsync(10000)

    expect(fetchSpy).toHaveBeenCalledTimes(1)
  })
})
