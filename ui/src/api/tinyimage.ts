import { axiosInstance } from '@halo-dev/api-client'
import axios from 'axios'
import {
  Configuration,
  TinyImageV1alpha1ConsoleApi,
  type CancelJobsResponse,
  type CompressAttachmentsRequest,
  type CompressAttachmentsResponse,
  type CompressionRecordView,
  type CompressionRecordViewList,
  type ConnectionTestResult,
  type EmptyTrashResponse,
  type FormatBreakdown,
  type ProviderCapabilities,
  type ProviderSummary,
  type TinyImageStats,
  type TinyImageV1alpha1ConsoleApiListTinyImageRecordsRequest,
  type TinyImageV1alpha1ConsoleApiListTinyImageTrashRequest,
  type TrashActionResponse,
  type TrashRecordsRequest,
} from './generated'

export type {
  CancelJobsResponse,
  CompressAttachmentsRequest,
  CompressAttachmentsResponse,
  CompressionRecordView,
  CompressionRecordViewList,
  ConnectionTestResult,
  EmptyTrashResponse,
  FormatBreakdown,
  ProviderCapabilities,
  ProviderSummary,
  TinyImageStats,
  TrashActionResponse,
  TrashRecordsRequest,
}

export type CompressionRecordListResult = CompressionRecordViewList
export type FetchRecordsParams = TinyImageV1alpha1ConsoleApiListTinyImageRecordsRequest
export type FetchTrashParams = TinyImageV1alpha1ConsoleApiListTinyImageTrashRequest

export const tinyImageConsoleApi = new TinyImageV1alpha1ConsoleApi(
  new Configuration({ baseOptions: { mute: true } }),
  '',
  axiosInstance,
)

export async function fetchTinyImageStats(limit = 0): Promise<TinyImageStats> {
  const { data } = await tinyImageConsoleApi.getTinyImageStats({ limit })
  return data
}

export async function fetchTinyImageRecords(
  params: FetchRecordsParams = {},
): Promise<CompressionRecordListResult> {
  const { data } = await tinyImageConsoleApi.listTinyImageRecords({
    page: params.page ?? 1,
    size: params.size ?? 20,
    status: params.status && params.status !== 'all' ? params.status : undefined,
    provider: params.provider || undefined,
    keyword: params.keyword?.trim() || undefined,
  })
  return data
}

export async function fetchTinyImageTrash(
  params: FetchTrashParams = {},
): Promise<CompressionRecordListResult> {
  const { data } = await tinyImageConsoleApi.listTinyImageTrash({
    page: params.page ?? 1,
    size: params.size ?? 20,
    keyword: params.keyword?.trim() || undefined,
  })
  return data
}

export async function restoreTinyImageBackups(
  recordNames: string[],
): Promise<TrashActionResponse> {
  const { data } = await tinyImageConsoleApi.restoreTinyImageTrash({
    trashRecordsRequest: { recordNames },
  })
  return data
}

export async function deleteTinyImageBackups(recordNames: string[]): Promise<TrashActionResponse> {
  const { data } = await tinyImageConsoleApi.deleteTinyImageTrash({
    trashRecordsRequest: { recordNames },
  })
  return data
}

export async function emptyTinyImageTrash(): Promise<EmptyTrashResponse> {
  const { data } = await tinyImageConsoleApi.emptyTinyImageTrash()
  return data
}

export async function compressAttachments(
  payload: CompressAttachmentsRequest,
): Promise<CompressAttachmentsResponse> {
  const { data } = await tinyImageConsoleApi.compressTinyImageAttachments({
    compressAttachmentsRequest: payload,
  })
  return data
}

export async function cancelTinyImageJobs(): Promise<CancelJobsResponse> {
  const { data } = await tinyImageConsoleApi.cancelTinyImageJobs()
  return data
}

export async function testTinyImageProvider(): Promise<ConnectionTestResult> {
  const { data } = await tinyImageConsoleApi.testTinyImageProvider()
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
