# TinyImage

为 Halo 附件库提供可扩展的图片压缩能力，当前内置集成 [TinyPNG](https://tinypng.com/)。

## 功能

- 支持 PNG、JPEG、WebP 图片压缩，可按需启用最大宽高自动等比缩放与图片元数据保留（版权、创建时间、GPS 位置）。
- 支持附件库单张压缩、失败重试、多选批量压缩，以及压缩工作台的一键扫描压缩全部未处理图片（附带二次确认、进度展示与取消排队）。
- 支持上传后自动后台压缩，可配置并发数、启用格式与最小文件体积阈值，关闭后仅保留手动压缩。
- 内置乐观锁重试、队列级异常自动熔断（如 API Key 无效、月度额度耗尽）与限流指数退避重试；删除附件时自动清理关联压缩记录。
- 压缩成功后原子替换本地存储原文件、更新 `Attachment.spec.size` 并写入压缩元数据。
- 提供 `/console/tinyimage` 一体化压缩工作台，展示附件库优化进度、累计节省空间、平均压缩率、本月用量、平台连通性测试，以及支持状态筛选、关键词搜索、分页与单条/批量重试的压缩记录列表。
- 当前默认内置本地存储实现，GIF、SVG 等非支持格式不会进入压缩流程。

## 环境要求

- Halo >= 2.28.0
- Java 21+
- Node.js >= 22.12.0
- pnpm

## 配置

安装并启用插件后，在「插件 → TinyImage」中分选项卡配置：

- **通用设置（`basic`）**
  - **压缩平台**：选择当前执行压缩的平台（默认 `TinyPNG`）。
  - **上传后自动压缩**：默认开启，上传完成后后台异步排队压缩，不阻塞上传请求。
  - **并发压缩数**：1-4，默认 2。
  - **压缩格式**：在当前平台支持的格式范围内勾选需要压缩的类型。
  - **最小文件体积（KB）**：小于该体积的图片跳过压缩，`0` 表示不限制。
  - **限制最大宽高**：启用后仅当原图超出阈值时执行等比缩放（TinyPNG 缩放会额外消耗 1 次额度）。
  - **保留图片元数据**：可选保留版权信息、创建时间、拍摄位置（PNG 自动忽略不支持的 GPS 位置）。
- **TinyPNG（`tinypng`）**
  - **API Key**：选择或新建包含 `apiKey` 字段的 Secret。未配置、Secret 不存在或缺少 `apiKey` 时，以失败关闭方式拒绝执行；支持在工作台点击「测试连接」验证凭据并刷新本月用量（不消耗额度）。
  - **月度额度上限**：免费账户默认 `500`，用于进度条展示；填 `0` 表示不设展示上限。

## 附件元数据

压缩完成后会在 `Attachment.metadata.annotations` 中写入以下键（前缀为 `tinyimage.halo.run/`）：

| 键 | 说明 |
| --- | --- |
| `status` | 压缩状态：`compressed`、`skipped` 或 `failed` |
| `provider` | 执行压缩的平台 ID，如 `tinypng` |
| `original-size` | 压缩前的文件大小（字节） |
| `saved-bytes` | 节省的字节数；未减小或失败时为 `0` |
| `compressed-at` | 压缩完成或尝试完成的时间（ISO-8601） |
| `resized` | 触发了最大宽高缩放时写入 `true` |
| `error-code` | 失败时的错误码，如 `invalid_api_key`、`quota_exhausted`、`rate_limited` |
| `error-message` | 失败时的可读错误信息（最长 240 字符） |

同时会为附件维护带索引的 `CompressionRecord` 扩展记录，支撑分页查询、筛选搜索、失败重试与用量统计。

## 权限

插件提供两个角色模板，可在「用户 → 角色管理」中按需分配：

- `role-template-tinyimage-view`：查看压缩统计与分页记录，访问压缩工作台。
- `role-template-tinyimage-manage`：包含查看权限，并可触发单张/批量/全量压缩、失败重试、取消排队与测试平台连接。

注意：附件库列表的多选复选框由 Halo 核心控制，仅拥有 `system:attachments:manage` 的用户可见；只有插件管理权限的普通用户可通过附件操作菜单压缩单张图片，或在压缩工作台操作全部未处理或失败记录。

## 扩展新的压缩平台

压缩平台通过 `cc.ryanc.tinyimage.provider.CompressionProvider` SPI（同时实现 PF4J `ExtensionPoint`）接入，核心调度、存储抽象（`AttachmentContentStore`）、回滚、元数据与统计逻辑与具体平台完全解耦：

1. 实现 `CompressionProvider` 接口：
   - `id()` / `displayName()` / `settingGroup()`：平台唯一标识、展示名及对应配置分组。
   - `capabilities()`：声明支持的媒体类型、单文件大小上限，以及是否支持缩放、保留元数据、连接测试、月度额度追踪。
   - `checkConfiguration()`：校验自身配置与凭据就绪状态（无需凭据的本地压缩可直接返回 `ProviderHealth.ready()`）。
   - `testConnection()`（可选）：提供凭据连通校验与实时用量刷新。
   - `compress(CompressionRequest)`：根据 `CompressionOptions` 执行压缩并返回 `Mono<CompressionResult>`。
2. 注册为 Spring Bean 或通过 Halo 插件扩展点暴露，`CompressionProviderRegistry` 会自动发现。
3. 在 `src/main/resources/extensions/settings.yaml` 中为新平台添加选项及独立配置分组。

## 开发

```bash
# 启动带插件的 Halo 开发实例
./gradlew haloServer

# 开发前端
cd ui
pnpm install
pnpm dev
```

本地联调 TinyPNG 时可在插件配置源
`workplace/plugins/configs/tinyimage.yaml` 中设置仅指向私有或回环地址的代理地址：

```yaml
tinyimage:
  tinypng:
    base-url: http://127.0.0.1:19080
```

## 构建

```bash
./gradlew build
```

构建产物位于 `build/libs/plugin-tinyimage-*.jar`，其中已包含编译后的 ESM 前端资源。

## 许可证

[GPL-3.0](./LICENSE) © ryanwang
