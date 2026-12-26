import { axiosInstance } from '@halo-dev/api-client'
import axios from 'axios'

const API_BASE = '/apis/console.api.tinyimage.halo.run/v1alpha1'

export interface CompressionRecordView {
  recordName?: string | null
  attachmentName?: string | null
  displayName?: string | null
  mediaType?: string | null
  provider: string
  status: string
  originalSize: number
  compressedSize: number
  savedBytes: number
  savedPercent: number
  originalWidth?: number | null
  originalHeight?: number | null
  compressedWidth?: number | null
  compressedHeight?: number | null
  usageCount?: number | null
  usageMonth?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  queuedAt?: string | null
  startedAt?: string | null
  finishedAt?: string | null
  durationMs?: number | null
}

export interface TinyImageStats {
  providerId: string
  providerName: string
  configured: boolean
  configurationCode: string
  autoCompress: boolean
  maxConcurrency: number
  supportedMediaTypes: string[]
  totalOperations: number
  compressedCount: number
  skippedCount: number
  failedCount: number
  processingCount: number
  savedBytes: number
  compressedOriginalBytes: number
  averageSavedPercent: number
  monthUsageCount: number
  usageMonth: string
  generatedAt: string
  records: CompressionRecordView[]
}

export interface CompressAttachmentsRequest {
  attachmentNames?: string[]
  scanAll?: boolean
}

export interface CompressAttachmentsResponse {
  scanAll: boolean
  total: number
  queued: number
  skipped: number
  unsupported: number
  notFound: number
}

export async function fetchTinyImageStats(limit = 20): Promise<TinyImageStats> {
  const { data } = await axiosInstance.get<TinyImageStats>(`${API_BASE}/stats`, {
    params: { limit },
    mute: true,
  })
  return data
}

export async function compressAttachments(
  payload: CompressAttachmentsRequest,
): Promise<CompressAttachmentsResponse> {
  const { data } = await axiosInstance.post<CompressAttachmentsResponse>(
    `${API_BASE}/attachments/-/compress`,
    payload,
    { mute: true },
  )
  return data
}

export function getApiErrorMessage(error: unknown, fallback = '操作失败'): string {
  if (axios.isAxiosError(error)) {
    const status = error.response?.status
    if (status === 401) {
      return '登录状态已失效，请重新登录'
    }
    if (status === 403) {
      return '没有执行该操作的权限'
    }
    const data: unknown = error.response?.data
    if (data && typeof data === 'object') {
      const problem = data as Record<string, unknown>
      for (const key of ['detail', 'message', 'title']) {
        const value = problem[key]
        if (typeof value === 'string' && value.trim()) {
          return value.trim()
        }
      }
    }
    if (typeof data === 'string' && data.trim() && !/^<|^<!doctype/i.test(data.trim())) {
      return data.trim()
    }
    if (error.message && !error.message.startsWith('Request failed with status code')) {
      return error.message
    }
  }
  if (error instanceof Error && error.message) {
    return error.message
  }
  return fallback
}
