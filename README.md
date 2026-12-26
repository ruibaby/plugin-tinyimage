# TinyImage

为 Halo 附件库提供第三方平台图片压缩能力的插件，当前集成 [TinyPNG](https://tinypng.com/)。

## 功能

- 支持 PNG、JPEG、WebP 图片压缩。
- 附件列表支持单张压缩、失败重试与批量压缩；压缩详情页支持扫描并压缩全部未处理图片。
- 支持上传后自动压缩，可配置并发数，关闭后仅保留手动压缩。
- 压缩成功后替换本地存储中的原文件，更新 `Attachment.spec.size`，并写入压缩元数据。
- 提供仪表盘 Widget 与 `/console/tinyimage` 统计页，展示累计节省空间、已压缩数量、平均节省比例、本月用量与最近记录。
- 仅支持本地存储附件，不会修改图片格式或尺寸；GIF、SVG、AVIF 等格式不会进入压缩流程。

## 环境要求

- Halo >= 2.28.0
- Java 21+
- Node.js >= 22.12.0
- pnpm

## 配置

安装并启用插件后，在「插件 → TinyImage → 压缩设置」中配置：

- **压缩平台**：当前支持 `TinyPNG`。
- **API Key**：选择或新建包含 `apiKey` 字段的 Secret。未配置、Secret 不存在或缺少 `apiKey` 时，压缩任务会以失败关闭方式拒绝执行。
- **上传后自动压缩**：默认开启。上传完成后后台异步排队压缩，不阻塞上传请求。
- **并发压缩数**：1-4，默认 2。

## 附件元数据

压缩完成后会在 `Attachment.metadata.annotations` 中写入以下键（前缀为 `tinyimage.halo.run/`）：

| 键 | 说明 |
| --- | --- |
| `status` | 压缩状态：`compressed`、`skipped` 或 `failed` |
| `provider` | 执行压缩的平台 ID，如 `tinypng` |
| `original-size` | 压缩前的文件大小（字节） |
| `saved-bytes` | 节省的字节数；未减小或失败时为 `0` |
| `compressed-at` | 压缩完成或尝试完成的时间（ISO-8601） |
| `error-code` | 失败时的错误码，如 `invalid_api_key`、`rate_limited` |
| `error-message` | 失败时的可读错误信息（最长 240 字符） |

同时会为每个附件创建 `CompressionRecord` 扩展记录最近的压缩结果，包括原始大小、压缩后大小、耗时、平台、用量计数与错误信息，供统计页与仪表盘使用。

## 权限

插件提供两个角色模板，可在「用户 → 角色管理」中按需分配：

- `role-template-tinyimage-view`：查看压缩统计与最近记录，访问压缩详情页。
- `role-template-tinyimage-manage`：包含查看权限，并可触发单张压缩、重试、扫描全部未处理以及调用压缩接口。

注意：附件库列表的多选复选框由 Halo 核心控制，仅拥有 `system:attachments:manage` 的用户可见；只有插件管理权限的普通用户可通过附件操作菜单压缩单张图片，或在压缩详情页使用「压缩全部未处理」。

## 扩展新的压缩平台

压缩平台通过 `cc.ryanc.tinyimage.provider.CompressionProvider` SPI 接入，核心任务调度、存储替换、回滚、元数据与统计逻辑与具体平台解耦：

1. 实现 `CompressionProvider` 接口：
   - `id()`：平台唯一标识，与设置中的 `provider` 值对应。
   - `displayName()`：展示名称。
   - `supportedMediaTypes()`：支持的媒体类型集合。
   - `compress(CompressionRequest)`：返回 `Mono<CompressionResult>`，输出压缩后的临时文件或跳过结果；失败时抛出带错误码和错误作用域的 `CompressionException`。
2. 将实现注册为 Spring Bean，`CompressionProviderRegistry` 会自动发现。
3. 在 `src/main/resources/extensions/settings.yaml` 的「压缩平台」选项中添加对应选项。
4. 在 `src/main/java/cc/ryanc/tinyimage/core/AttachmentMetadata.java` 等位置复用通用错误码，按需补充平台错误映射。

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

构建产物位于 `build/libs/plugin-tinyimage-*.jar`，其中已包含编译后的前端资源。

## 许可证

[GPL-3.0](./LICENSE) © ryanwang
