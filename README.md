# TinyImage

为 Halo 附件库提供可扩展的图片压缩与原图回收站恢复能力，当前内置集成 [TinyPNG](https://tinypng.com/)。

## 功能

- 支持 PNG、JPEG、WebP 图片压缩，可按需启用最大宽高自动等比缩放与图片元数据保留（版权、创建时间、GPS 位置）。
- 支持附件库单张压缩、失败重试、多选批量压缩，以及压缩工作台的一键扫描压缩全部未处理图片（附带二次确认、进度展示与取消排队）。
- 支持上传后自动后台压缩，可配置并发数、启用格式与最小文件体积阈值，关闭后仅保留手动压缩。
- 内置 **原图回收站**：默认在压缩前将原图保存到插件私有目录 `<pluginsRoot>/tinyimage/trash/`，支持配置自动清理保留天数（默认 30 天）、在工作台单张/批量恢复原图、单张/批量删除备份或一键清空回收站释放空间；附件删除时同步清理对应记录与备份，启动时自动校正失效备份索引。
- 内置乐观锁重试、磁盘空间预检查、异常与取消回滚、队列级异常自动熔断（如 API Key 无效、月度额度耗尽）与限流指数退避重试；压缩或恢复后原子替换本地存储文件、同步 `Attachment.spec.size` 并失效过期缩略图。
- 提供 `/console/tinyimage` 一体化压缩工作台，展示附件库优化进度、累计节省空间、平均压缩率、本月用量、平台连通性测试，以及支持状态筛选、关键词搜索、分页与操作的压缩记录列表和原图回收站。
- 支持按**存储策略**与**附件分组**配置排除范围（排除项不会进入上传自动压缩与全量扫描，但仍允许在附件库手动压缩）；当前仅支持 Halo 本地存储策略，对象存储（S3/OSS/COS 等）以及 GIF、SVG 等非支持格式会自动跳过。

## 环境要求

- Halo >= 2.28.0
- Java 21+
- Node.js >= 22.12.0
- pnpm

## 配置

安装并启用插件后，在「插件 → TinyImage → 通用设置」中统一配置（`group: basic`）：

- **压缩平台**：选择当前执行压缩的平台（默认 `TinyPNG`），下方按所选平台展示对应 FormKit 分组配置：
  - **TinyPNG（`tinypng` 分组）**：
    - **TinyPNG API Key**：选择或新建包含 `apiKey` 字段的 Secret。未配置、Secret 不存在或缺少 `apiKey` 时，以失败关闭方式拒绝执行；支持在工作台点击「测试连接」验证凭据并刷新本月用量（不消耗额度）。
    - **月度额度上限**：免费账户默认 `500`，仅用于仪表盘进度条与参考剩余额度展示；付费账户可按需调整或填 `0` 表示不设上限。
- **上传后自动压缩**：默认开启，上传完成后后台异步排队压缩，不阻塞上传请求（仅对本地存储策略附件生效）。
- **保留原图备份（回收站）**：默认开启，压缩前将原图备份至回收站，便于随时恢复或手动清空。
- **回收站自动清理天数**：开启原图备份后可见，默认 `30` 天，超出保留期的原图备份会在后台定期自动清理；填 `0` 表示永不自动清理。
- **排除存储策略**：多选需要跳过自动压缩与全量扫描的存储策略（当前仅支持本地存储策略，S3/OSS/COS 等对象存储策略会自动跳过）。
- **排除附件分组**：多选需要跳过自动压缩与全量扫描的附件分组（例如需要保留无损原图的分组）；被排除的附件仍支持在附件库手动压缩。
- **并发压缩数**：1–4，默认 2。
- **压缩格式**：在当前平台支持的格式范围内勾选需要压缩的类型。
- **最小文件体积（KB）**：小于该体积的图片跳过压缩，`0` 表示不限制。
- **限制最大宽高**：启用后仅当原图超出阈值时执行等比缩放（TinyPNG 缩放会额外消耗 1 次额度）。
- **保留图片元数据**：可选保留版权信息、创建时间、拍摄位置（PNG 自动忽略不支持的 GPS 位置）。

## 附件元数据

为了支持 Halo 索引查询与快速覆盖率统计，可筛选的低基数状态写入 `Attachment.metadata.labels`，展示与诊断明细写入 `Attachment.metadata.annotations`（统一前缀 `tinyimage.halo.run/`）：

**`Attachment.metadata.labels`（索引查询字段）**

| 键 | 说明 |
| --- | --- |
| `status` | 压缩状态：`compressed`、`skipped`、`failed` 或 `restored`（已恢复原图；自动压缩与全量扫描会自动跳过，防止重复压缩，手动压缩不受影响） |
| `provider` | 执行压缩的平台 ID，如 `tinypng` |
| `resized` | 触发了最大宽高缩放时写入 `true` |

**`Attachment.metadata.annotations`（展示与诊断字段）**

| 键 | 说明 |
| --- | --- |
| `original-size` | 压缩前的文件大小（字节） |
| `saved-bytes` | 节省的字节数；未减小或失败时为 `0` |
| `compressed-at` | 压缩完成或尝试完成的时间（ISO-8601） |
| `error-code` | 失败时的错误码，如 `invalid_api_key`、`quota_exhausted`、`rate_limited`、`disk_space_low` |
| `error-message` | 失败时的可读错误信息（最长 240 字符） |

当从回收站恢复原图时，`labels` 中的 `status` 会更新为 `restored`，并清除所有 `tinyimage.halo.run/*` 展示/诊断 annotations 以及 `provider`/`resized` labels。

同时会为附件维护带索引的 `CompressionRecord` 扩展记录，支撑分页查询、筛选搜索、原图回收站管理、失败重试与用量统计。

## 权限

插件提供两个角色模板，可在「用户 → 角色管理」中按需分配：

- `role-template-tinyimage-view`：查看压缩统计、压缩记录与原图回收站，访问压缩工作台。
- `role-template-tinyimage-manage`：包含查看权限，并可触发单张/批量/全量压缩、失败重试、取消排队、恢复/删除原图备份、清空回收站与测试平台连接。

注意：附件库列表的多选复选框由 Halo 核心控制，仅拥有 `system:attachments:manage` 的用户可见；只有插件管理权限的普通用户可通过附件操作菜单压缩单张图片，或在压缩工作台操作全部未处理、失败记录与回收站。

## 扩展新的压缩平台

压缩平台通过 `cc.ryanc.tinyimage.provider.CompressionProvider` SPI（同时实现 PF4J `ExtensionPoint`）接入，核心调度、存储抽象（`AttachmentContentStore`）、原图回收站（`OriginalBackupStore`）、回滚、元数据与统计逻辑与具体平台完全解耦：

1. 实现 `CompressionProvider` 接口：
   - `id()` / `displayName()`：平台唯一标识与展示名。
   - `capabilities()`：声明支持的媒体类型、单文件大小上限，以及是否支持缩放、保留元数据、连接测试、月度额度追踪。
   - `checkConfiguration()`：校验自身配置与凭据就绪状态（无需凭据的本地压缩可直接返回 `ProviderHealth.ready()`）。
   - `testConnection()`（可选）：提供凭据连通校验与实时用量刷新。
   - `compress(CompressionRequest)`：根据 `CompressionOptions` 执行压缩并返回 `Mono<CompressionResult>`。
2. 注册为 Spring Bean 或通过 Halo 插件扩展点暴露，`CompressionProviderRegistry` 会自动发现。
3. 在 `src/main/resources/extensions/settings.yaml` 的 `basic` 表单中为 `provider` 添加选项，并在下方追加对应 `$formkit: group`（`name: <providerId>`，`if: "$get(provider).value === '<providerId>'"`），后端通过 `TinyImageSettingsService.getProviderSettings(id(), ...)` 读取嵌套配置。

## 开发

```bash
# 启动带插件的 Halo 开发实例
./gradlew haloServer

# 开发前端
cd ui
pnpm install
pnpm dev
```

本地联调 TinyPNG 时可在插件配置源 `workplace/plugins/configs/tinyimage.yaml` 中设置仅指向私有或回环地址的代理地址：

```yaml
tinyimage:
  tinypng:
    base-url: http://127.0.0.1:19080
```

## 构建与检查

```bash
# 重新生成前端 TypeScript API Client（先启动 ./gradlew haloServer，或通过 -PapiDocsUrl 指定运行中的 Halo 服务地址）
./gradlew generateApiClient

# 后端格式化检查、单测与完整打包（含前端构建）
./gradlew spotlessCheck check build

# 前端类型检查、单测与代码检查
cd ui && pnpm run type-check && pnpm run test:unit && pnpm run lint
```

构建产物位于 `build/libs/plugin-tinyimage-*.jar`，其中已包含编译后的 ESM 前端资源。

## 许可证

[GPL-3.0](./LICENSE) © ryanwang
