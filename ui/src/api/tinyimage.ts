import { axiosInstance } from '@halo-dev/api-client'
import { TinyImageV1alpha1ConsoleApi } from './generated'

export * from './generated'

export const tinyImageConsoleApi = new TinyImageV1alpha1ConsoleApi(undefined, '', axiosInstance)
