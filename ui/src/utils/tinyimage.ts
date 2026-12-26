import type { Attachment } from '@halo-dev/api-client'
import type { QueryClient } from '@tanstack/vue-query'
import { fetchTinyImageStats, type CompressAttachmentsResponse } from '@/api/tinyimage'

export const TINYIMAGE_STATUS_ANNOTATION = 'tinyimage.halo.run/status'

const LOCAL_REL_PATH_ANNOTATION = 'storage.halo.run/local-relative-path'
const SUPPORTED_MEDIA_TYPES = new Set(['image/png', 'image/jpeg', 'image/webp'])

export type StatusColor = 'success' | 'warning' | 'info' | 'danger' | 'neutral'

export function normalizeMediaType(mediaType?: string | null): string {
  if (!mediaType) {
    return ''
  }
  return mediaType.split(';')[0]?.trim().toLowerCase() ?? ''
}

export function isSupportedImageType(mediaType?: string | null): boolean {
  return SUPPORTED_MEDIA_TYPES.has(normalizeMediaType(mediaType))
}

export function isLocalAttachment(attachment?: Attachment | null): boolean {
  const path = attachment?.metadata?.annotations?.[LOCAL_REL_PATH_ANNOTATION]
  return typeof path === 'string' && path.trim().length > 0
}

export function attachmentTinyImageStatus(attachment?: Attachment | null): string {
  return attachment?.metadata?.annotations?.[TINYIMAGE_STATUS_ANNOTATION]?.trim() ?? ''
}

export function isCompressibleAttachment(attachment: Attachment): boolean {
  if (!isLocalAttachment(attachment) || !isSupportedImageType(attachment.spec?.mediaType)) {
    return false
  }
  const status = attachmentTinyImageStatus(attachment)
  return status !== 'compressed' && status !== 'skipped'
}

export function isRetryableAttachment(attachment: Attachment): boolean {
  return attachmentTinyImageStatus(attachment) === 'failed'
}

export function mediaTypeLabel(mediaType?: string | null): string {
  switch (normalizeMediaType(mediaType)) {
    case 'image/png':
      return 'PNG'
    case 'image/jpeg':
      return 'JPEG'
    case 'image/webp':
      return 'WebP'
    case 'image/gif':
      return 'GIF'
    case 'image/avif':
      return 'AVIF'
    default:
      return normalizeMediaType(mediaType) || '图片'
  }
}

export function recordStatusView(status: string): {
  label: string
  color: StatusColor
  animate: boolean
} {
  switch (status) {
    case 'compressed':
      return { label: '已压缩', color: 'success', animate: false }
    case 'skipped':
      return { label: '未减小', color: 'neutral', animate: false }
    case 'failed':
      return { label: '失败', color: 'danger', animate: false }
    case 'queued':
      return { label: '排队中', color: 'warning', animate: true }
    case 'running':
      return { label: '压缩中', color: 'info', animate: true }
    default:
      return { label: '处理中', color: 'info', animate: true }
  }
}

export function configurationMessage(code: string): string {
  switch (code) {
    case 'not_configured':
      return '配置 TinyPNG API Key 后即可开始压缩图片'
    case 'secret_missing':
      return 'API Key 所属密钥不存在，请重新配置'
    case 'secret_invalid':
      return '密钥中缺少有效的 apiKey 字段'
    case 'secret_read_failed':
      return '无法读取 API Key 所属密钥'
    case 'provider_unavailable':
      return '当前配置的压缩平台不可用'
    default:
      return '压缩服务尚未就绪'
  }
}

export function formatBytes(bytes?: number | null): string {
  if (!bytes || !Number.isFinite(bytes) || bytes <= 0) {
    return '0 B'
  }
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let unitIndex = 0
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024
    unitIndex++
  }
  const digits = unitIndex === 0 ? 0 : value >= 100 ? 0 : value >= 10 ? 1 : 2
  return `${value.toFixed(digits).replace(/\.0+$/, '')} ${units[unitIndex]}`
}

export function formatPercent(value?: number | null): string {
  if (!value || !Number.isFinite(value) || value <= 0) {
    return '0%'
  }
  const digits = value >= 10 ? 1 : 2
  return `${value.toFixed(digits).replace(/\.?0+$/, '')}%`
}

export function formatDuration(durationMs?: number | null): string {
  if (durationMs == null || !Number.isFinite(durationMs) || durationMs < 0) {
    return '—'
  }
  if (durationMs < 1000) {
    return `${Math.round(durationMs)} ms`
  }
  const seconds = durationMs / 1000
  return `${seconds.toFixed(seconds >= 10 ? 0 : 1).replace(/\.0$/, '')} s`
}

const pad2 = (value: number) => String(value).padStart(2, '0')

export function formatDateTime(value?: string | null): string {
  if (!value) {
    return '—'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  return `${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(
    date.getMinutes(),
  )}`
}

export function formatMonthLabel(value?: string | null): string {
  if (!value) {
    return ''
  }
  const match = /^(\d{4})-(\d{2})$/.exec(value)
  if (!match) {
    return value
  }
  return `${match[1]}年${Number(match[2])}月`
}

export function formatFullDateTime(value?: string | null): string {
  if (!value) {
    return ''
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return date.toLocaleString('zh-CN', { hour12: false })
}

export function dimensionsLabel(width?: number | null, height?: number | null): string {
  if (!width || !height) {
    return ''
  }
  return `${width}×${height}`
}

export interface EnqueueFeedback {
  type: 'success' | 'info' | 'warning'
  message: string
}

export function enqueueFeedback(result: CompressAttachmentsResponse): EnqueueFeedback {
  if (result.total === 0) {
    return { type: 'info', message: '没有需要压缩的图片' }
  }
  if (result.queued > 0) {
    const queuedText = result.queued === 1 ? '已加入压缩队列' : `已加入压缩队列 ${result.queued} 张`
    const extras: string[] = []
    if (result.skipped > 0) {
      extras.push(`${result.skipped} 张已处理或处理中`)
    }
    if (result.unsupported > 0) {
      extras.push(`${result.unsupported} 张不支持`)
    }
    if (result.notFound > 0) {
      extras.push(`${result.notFound} 张不存在`)
    }
    return {
      type: 'success',
      message: extras.length > 0 ? `${queuedText}，另有 ${extras.join('、')}` : queuedText,
    }
  }
  if (result.skipped === result.total) {
    return { type: 'info', message: '所选图片已处理或正在处理中' }
  }
  if (result.unsupported === result.total) {
    return { type: 'warning', message: '所选图片格式不支持压缩' }
  }
  if (result.notFound === result.total) {
    return { type: 'warning', message: '所选附件不存在' }
  }
  const details: string[] = []
  if (result.skipped > 0) {
    details.push(`${result.skipped} 张已处理或处理中`)
  }
  if (result.unsupported > 0) {
    details.push(`${result.unsupported} 张不支持`)
  }
  if (result.notFound > 0) {
    details.push(`${result.notFound} 张不存在`)
  }
  return {
    type: 'warning',
    message:
      details.length > 0 ? `未能加入压缩队列（${details.join('、')}）` : '没有图片可加入压缩队列',
  }
}

export function watchCompressionCompletion(queryClient: QueryClient): void {
  let attempts = 0
  const poll = async () => {
    attempts += 1
    let processing = true
    try {
      const stats = await fetchTinyImageStats(1)
      processing = stats.processingCount > 0
    } catch {
      processing = true
    }
    if (!processing || attempts >= 120) {
      await queryClient.invalidateQueries({ queryKey: ['attachments'] })
      return
    }
    window.setTimeout(poll, 1000)
  }
  window.setTimeout(poll, 800)
}
