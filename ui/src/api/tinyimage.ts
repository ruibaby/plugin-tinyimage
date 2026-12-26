import { axiosInstance } from '@halo-dev/api-client'
import axios from 'axios'

const API_BASE = '/apis/console.api.tinyimage.halo.run/v1alpha1'

export interface ProviderCapabilities {
  supportedMediaTypes: string[]
  maxInputSizeBytes: number
  supportsResize: boolean
  supportsPreserveMetadata: boolean
  supportsConnectionTest: boolean
  tracksMonthlyQuota: boolean
}

export interface ProviderSummary {
  id: string
  displayName: string
  capabilities: ProviderCapabilities
}

export interface FormatBreakdown {
  mediaType: string
  count: number
  originalBytes: number
  savedBytes: number
  savedPercent: number
}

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
  resized: boolean
  usageCount?: number | null
  usageMonth?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  queuedAt?: string | null
  startedAt?: string | null
  finishedAt?: string | null
  durationMs?: number | null
  backupAvailable?: boolean
  backupSize?: number | null
  backupCreatedAt?: string | null
  restoredAt?: string | null
}

export interface CompressionRecordListResult {
  page: number
  size: number
  total: number
  totalPages: number
  first: boolean
  last: boolean
  hasNext: boolean
  hasPrevious: boolean
  items: CompressionRecordView[]
}

export interface TinyImageStats {
  providerId: string
  providerName: string
  configured: boolean
  configurationCode: string
  configurationMessage: string
  capabilities?: ProviderCapabilities | null
  availableProviders: ProviderSummary[]
  autoCompress: boolean
  backupOriginal: boolean
  backupRetentionDays: number
  maxConcurrency: number
  minFileSizeKb: number
  enabledMediaTypes: string[]
  excludedPolicyNames: string[]
  excludedGroupNames: string[]
  resizeEnabled: boolean
  maxWidth?: number | null
  maxHeight?: number | null
  preserveMetadata: string[]
  supportedMediaTypes: string[]
  totalOperations: number
  compressedCount: number
  skippedCount: number
  failedCount: number
  restoredCount: number
  processingCount: number
  queuedCount: number
  runningCount: number
  backupCount: number
  backupTotalBytes: number
  eligibleLibraryCount: number
  optimizedLibraryCount: number
  unprocessedLibraryCount: number
  savedBytes: number
  compressedOriginalBytes: number
  averageSavedPercent: number
  formatBreakdown: FormatBreakdown[]
  monthUsageCount: number
  monthlyQuotaLimit?: number | null
  usageMonth: string
  queueHaltedCode?: string | null
  queueHaltedMessage?: string | null
  generatedAt: string
  records: CompressionRecordView[]
}

export interface CompressAttachmentsRequest {
  attachmentNames?: string[]
  scanAll?: boolean
  retryFailed?: boolean
}

export interface CompressAttachmentsResponse {
  scanAll: boolean
  total: number
  queued: number
  skipped: number
  unsupported: number
  notFound: number
}

export interface CancelJobsResponse {
  cancelled: number
  running: number
}

export interface ConnectionTestResult {
  providerId: string
  providerName: string
  ok: boolean
  code: string
  message: string
  usageCount?: number | null
  usageMonth?: string | null
  monthlyQuotaLimit?: number | null
}

export interface TrashActionResponse {
  total: number
  succeeded: number
  skipped: number
  notFound: number
  failed: number
  bytes: number
  lastError?: string | null
}

export interface EmptyTrashResponse {
  deletedCount: number
  freedBytes: number
}

export interface FetchRecordsParams {
  page?: number
  size?: number
  status?: string
  provider?: string
  keyword?: string
}

export interface FetchTrashParams {
  page?: number
  size?: number
  keyword?: string
}

export async function fetchTinyImageStats(limit = 0): Promise<TinyImageStats> {
  const { data } = await axiosInstance.get<TinyImageStats>(`${API_BASE}/stats`, {
    params: { limit },
    mute: true,
  })
  return data
}

export async function fetchTinyImageRecords(
  params: FetchRecordsParams = {},
): Promise<CompressionRecordListResult> {
  const query: Record<string, string | number> = {
    page: params.page ?? 1,
    size: params.size ?? 20,
  }
  if (params.status && params.status !== 'all') {
    query.status = params.status
  }
  if (params.provider) {
    query.provider = params.provider
  }
  if (params.keyword?.trim()) {
    query.keyword = params.keyword.trim()
  }
  const { data } = await axiosInstance.get<CompressionRecordListResult>(`${API_BASE}/records`, {
    params: query,
    mute: true,
  })
  return data
}

export async function fetchTinyImageTrash(
  params: FetchTrashParams = {},
): Promise<CompressionRecordListResult> {
  const query: Record<string, string | number> = {
    page: params.page ?? 1,
    size: params.size ?? 20,
  }
  if (params.keyword?.trim()) {
    query.keyword = params.keyword.trim()
  }
  const { data } = await axiosInstance.get<CompressionRecordListResult>(`${API_BASE}/trash`, {
    params: query,
    mute: true,
  })
  return data
}

export async function restoreTinyImageBackups(
  recordNames: string[],
): Promise<TrashActionResponse> {
  const { data } = await axiosInstance.post<TrashActionResponse>(
    `${API_BASE}/trash/-/restore`,
    { recordNames },
    { mute: true },
  )
  return data
}

export async function deleteTinyImageBackups(
  recordNames: string[],
): Promise<TrashActionResponse> {
  const { data } = await axiosInstance.post<TrashActionResponse>(
    `${API_BASE}/trash/-/delete`,
    { recordNames },
    { mute: true },
  )
  return data
}

export async function emptyTinyImageTrash(): Promise<EmptyTrashResponse> {
  const { data } = await axiosInstance.post<EmptyTrashResponse>(
    `${API_BASE}/trash/-/empty`,
    undefined,
    { mute: true },
  )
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

export async function cancelTinyImageJobs(): Promise<CancelJobsResponse> {
  const { data } = await axiosInstance.post<CancelJobsResponse>(
    `${API_BASE}/jobs/-/cancel`,
    undefined,
    { mute: true },
  )
  return data
}

export async function testTinyImageProvider(): Promise<ConnectionTestResult> {
  const { data } = await axiosInstance.post<ConnectionTestResult>(
    `${API_BASE}/providers/-/test`,
    undefined,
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
