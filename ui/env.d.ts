/// <reference types="vite/client" />
/// <reference types="unplugin-icons/types/vue" />

import 'axios'
import type { DefineComponent } from 'vue'

declare module 'axios' {
  export interface AxiosRequestConfig {
    mute?: boolean
  }
}

declare module 'vue' {
  export interface GlobalComponents {
    PluginDetailModal: DefineComponent<{
      name?: string
      onClose?: () => void
    }>
  }
}
