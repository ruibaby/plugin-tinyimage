# 开发指南

本文档面向参与 TinyImage 插件开发或需要接入自定义压缩平台的开发者。

## 环境要求

- Halo >= 2.28.0
- Java 21+
- Node.js >= 22.12.0
- pnpm 12

## 本地开发

```bash
# 启动带插件的 Halo 开发实例
./gradlew haloServer

# 开发前端（实时编译输出至插件资源目录）
cd ui
pnpm install
pnpm dev
```

本地联调 TinyPNG 时，可在插件配置源 `workplace/plugins/configs/tinyimage.yaml` 中指定仅指向私有或回环地址的代理地址：

```yaml
tinyimage:
  tinypng:
    base-url: http://127.0.0.1:19080
```

## 构建与检查

```bash
# 重新生成前端 TypeScript API Client
# 需先启动 ./gradlew haloServer，或通过 -PapiDocsUrl 指定运行中的 Halo 服务地址
./gradlew generateApiClient

# 后端格式化检查、单测与完整打包（含前端构建）
./gradlew spotlessCheck check build

# 前端类型检查、单测、代码检查与格式检查
cd ui && pnpm run type-check && pnpm run test:unit && pnpm run lint && pnpm run format:check
```

构建产物位于 `build/libs/plugin-tinyimage-*.jar`，其中已包含编译后的 ESM 前端资源。

## 附件元数据约定

为了支持 Halo 索引查询与快速覆盖率统计，可筛选的低基数状态写入 `Attachment.metadata.labels`，展示与诊断明细写入 `Attachment.metadata.annotations`（统一前缀 `tinyimage.halo.run/`）。

### `Attachment.metadata.labels`（索引查询字段）

| 键 | 说明 |
| --- | --- |
| `status` | 压缩状态：`compressed`、`skipped`、`failed` 或 `restored`（已恢复原图；自动压缩与全量扫描会自动跳过，手动压缩不受影响） |
| `provider` | 执行压缩的平台 ID，如 `tinypng` |
| `resized` | 触发了最大宽高缩放时写入 `true` |

### `Attachment.metadata.annotations`（展示与诊断字段）

| 键 | 说明 |
| --- | --- |
| `original-size` | 压缩前的文件大小（字节） |
| `saved-bytes` | 节省的字节数；未减小或失败时为 `0` |
| `compressed-at` | 压缩完成或尝试完成的时间（ISO-8601） |
| `error-code` | 失败时的错误码，如 `invalid_api_key`、`quota_exhausted`、`rate_limited`、`disk_space_low` |
| `error-message` | 失败时的可读错误信息（最长 240 字符） |

从回收站恢复原图时，`labels` 中的 `status` 更新为 `restored`，并清除 `tinyimage.halo.run/*` 展示/诊断 annotations 以及 `provider` / `resized` labels。

插件同时维护带索引的 `CompressionRecord` 扩展记录，用于分页查询、筛选搜索、原图回收站管理、失败重试与用量统计；原图备份默认保存在插件私有目录 `<pluginsRoot>/tinyimage/trash/`。

## 权限模型

默认仅向超级管理员（`*`）开放，不注册额外自定义角色模板；后台压缩工作台与附件库操作入口均统一按 `*` 权限控制。

## 扩展新的压缩平台

压缩平台通过 `cc.ryanc.tinyimage.provider.CompressionProvider` SPI（同时实现 PF4J `ExtensionPoint`）接入，核心调度、存储抽象（`AttachmentContentStore`）、原图回收站（`OriginalBackupStore`）、回滚、元数据与统计逻辑与具体平台解耦：

1. 实现 `CompressionProvider` 接口：
   - `id()` / `displayName()`：平台唯一标识与展示名。
   - `capabilities()`：声明支持的媒体类型、单文件大小上限，以及是否支持缩放、保留元数据、连接测试、月度额度追踪。
   - `checkConfiguration()`：校验自身配置与凭据就绪状态（无需凭据的本地压缩可直接返回 `ProviderHealth.ready()`）。
   - `testConnection()`（可选）：提供凭据连通校验与实时用量刷新。
   - `compress(CompressionRequest)`：根据 `CompressionOptions` 执行压缩并返回 `Mono<CompressionResult>`。
2. 注册为 Spring Bean 或通过 Halo 插件扩展点暴露，`CompressionProviderRegistry` 会自动发现。
3. 在 `src/main/resources/extensions/settings.yaml` 的 `basic` 表单中为 `provider` 添加选项，并在下方追加对应 `$formkit: group`（`name: <providerId>`，`if: "$get(provider).value === '<providerId>'"`），后端通过 `TinyImageSettingsService.getProviderSettings(id(), ...)` 读取嵌套配置。
