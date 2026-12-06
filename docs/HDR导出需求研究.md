# HDR 导出需求研究

日期：2026-12-04 · 范围：直装 Android 版（`app.spektrafilm`）· 结论为研究建议，未改代码

## 0. 结论先行

1. **当前导出是严格的 SDR**：JPEG 8 位、PNG16、TIFF16 全部编码为 sRGB，引擎输出在 0–1 处截断，没有 HDR 余量，也没有 HDR 预览、gain map 或 10 位编码路径。
2. **「HDR 效果」至少有三种不同需求**，代价和价值差很多：真 HDR 文件（高光超过白）、HDR 兼容文件（Ultra HDR / gain map / 10 位）、以及只是「更通透」的 SDR 调色。**先确认要哪一种，再谈实现**。
3. 上游引擎对相纸高光的实测上限是 **2.103×–2.599× 线性（约 1.07–1.38 档）**，不是手机 HDR 那种 3–5 档。即使做真 HDR，观感提升也集中在夜景灯、霓虹、水面反光等少数高光，**不会让普通照片「亮一大截」**。
4. 技术上最现实的路线是 **Ultra HDR JPEG（SDR 基图 + gain map）**：老设备/微信退化为 SDR 图，HDR 屏和 Chrome/Safari/Google Photos 能看到高光。前提是引擎新增「输出 headroom」并能在一次导出里同时产出 SDR 基图与 HDR 层，当前没有这个能力。
5. **不建议默认开启 HDR 导出**：微信普通聊天/朋友圈会剥离 gain map 或压缩成 SDR；小红书较新版本已支持 HDR，但受机型和版本限制。预览仍是 SDR，会造成「导出比预览亮」的预期差。建议作为可选导出格式，默认关闭，明确标注适用场景。
6. 如果目标只是「照片更通透、高光更好看」，**先做 SDR 高光/对比调校或 HDR 屏预览，成本远低于真 HDR 导出**，也更符合胶片高光肩部的美学。

## 1. 现状核查（代码级）

### 1.1 渲染与导出链路

- 引擎输出为 **ProPhoto RGB + CCTF 编码** 的 16 位数据；Android 端在打开会话时请求 `output_color_space = "sRGB"`、`output_cctf_encoding = true`（`android/app/src/main/java/app/spektrafilm/MainActivity.java:6050`）。
- 渲染结果写入 `Image16` 前执行 `clamp(..., 0, 1)`（`android/app/src/main/cpp/bridge.cpp:394`）；GPU 侧打包 `rgba16` 时同样 clamp 到 0–1（`SpektraLab/engine/src/shaders/util.metal:126`）。**0–1 之外的信息在进入 Java 之前已经丢失。**
- 导出写入 `write_image()`（`android/app/src/main/cpp/edit_pipeline.cpp:1343`）：
  - JPEG：8 位 sRGB，嵌入 sRGB ICC 与 EXIF；
  - PNG：16 位 RGB，写 `sRGB` chunk 与 `eXIf`；
  - TIFF：16 位 RGB，嵌入 sRGB ICC 与 EXIF。
  - 三种格式都是 SDR，16 位只提供量化精度，不提供 HDR 动态范围。
- 导出格式 UI 只有三项：`JPEG 8 位 / PNG 16 位 / TIFF 16 位`（`ExportSheet.java:186`）。没有 HDR 相关开关。
- 代码库中没有 `Gainmap`、`Bitmap.setGainmap`、`Window.setColorMode(COLOR_MODE_HDR)`、`HeifWriter` 或 AVIF 编码调用（全项目检索为空）。

### 1.2 引擎的 HDR 上限与既有结论

上游 PRD 已经做过一轮 HDR 分析（`SpektraLab/PRD/PRD-v1.4.0.md` §2）：

- 相纸的实测 HDR 峰值（相对参考白）：Crystal Archive 2.211×、Vision 2383 2.278×、Vision Premier 2393 2.384×、Ektacolor Edge 2.292×、Endura Premier 2.506×、Portra Endura 2.103×、Supra Endura 2.231×、Ultra Endura 2.599×。
- 换算成档数：`log2(2.103)–log2(2.599)` ≈ **1.07–1.38 档**。PRD 的原话是「HDR ceiling is a limit, not a brightness target」。
- 引擎现有的 `node_edr` 是 **SDR 可编辑性曲线**，ceiling 固定 1.0，不是 HDR；PRD 明确把「HDR export files（HEIF/AVIF gain map, HDR PNG, 10-bit）」列为该期范围之外，并记录作者在 2026-10-16 把「导出文件是否 HDR」留作开放问题。
- 上游方案是「display first」：给引擎加 `display_headroom_stops` 参数，0 时与旧版逐字节一致，按屏幕 headroom 和相纸 ceiling 分配高光；这为 Android 端提供了一个可复用的引擎方向，但目前**尚未实现**。

**结论：当前不存在可用的 HDR 输出路径；真 HDR 导出必须改引擎和端上编码。**

## 2. 「HDR 效果」的三种含义

| 类型 | 用户看到什么 | 文件/显示 | 主要问题 |
| --- | --- | --- | --- |
| A. 真 HDR 文件 | HDR 屏上高光比白更亮，暗部层次更多 | Ultra HDR JPEG / 10-bit HEIF / AVIF / HDR PNG | 引擎没有 headroom；预览是 SDR；分享链路普遍不支持 |
| B. HDR 兼容文件 | 普通查看器看 SDR 基图，HDR 设备自动增强 | JPEG + gain map（Ultra HDR / ISO 21496-1） | 需要生成 gain map；微信会剥离，小红书支持但受限；文件更大 |
| C. HDR 观感 | 照片更通透、对比更强、高光不灰 | 仍是 SDR 文件 | 不是 HDR，只是调色；可能与胶片肩部冲突 |

用户说「支持 HDR 效果」时，通常想要的是 **A 的观感**，但实际能落地且兼容性最好的是 **B**；如果只想「好看」，**C** 最便宜。三者不能混为一谈。

## 3. 产品价值判断

### 3.1 收益

- 本地相册、Google Photos、Chrome/Safari 打开时，夜景灯牌、霓虹、水面、金属反光等高光会更有「光」的感觉。
- 对胶片模拟来说，这和 halation、glare、高光肩部是同一类审美诉求，方向一致。
- 可作为「专业导出」能力，与普通 JPEG 区分。

### 3.2 局限

- 相纸 ceiling 只有 1.07–1.38 档：普通室内人像、阴天风景几乎看不出差别；只有真实高光才有收益。
- 微信普通聊天/朋友圈会把图片重新编码并剥离 gain map（iOS「原图」在 iOS 之间例外）；小红书较新版本已支持 HDR/gain map，但受机型、版本和上传路径限制，不能保证所有用户看到。
- 预览链路是 8 位 SDR Bitmap，导出 HDR 后「所见非所得」；要 WYSIWYG 就得连预览一起做 HDR surface，工作量翻倍。
- HDR 文件在旧设备、旧浏览器、部分相册中只显示 SDR 基图；需要明确降级预期。
- 胶片边框、齿孔、日期、暗盒是纸白/印刷元素，HDR 化没有意义，应保持 SDR；gain map 只应作用于画面内容。

### 3.3 判断

- 如果目标是「发微信更亮更好看」：**不值得做**，链路通常会把 HDR 抹掉；小红书有支持但受机型和版本限制。
- 如果目标是「本地 HDR 屏和网页上看照片更接近真实光影」：**有价值，但收益有限**，适合作为可选的「HDR JPEG」导出。
- 如果目标是「照片整体更通透」：**优先做 SDR 调色/高光曲线**，不要用 HDR 文件解决。

## 4. 技术方案对比

| 方案 | 文件 | 兼容性 | 微信 / 小红书 | 引擎改动 | 端上改动 | 体积 | 建议 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 维持 SDR | JPEG/PNG16/TIFF16 | 全部 | 正常 | 无 | 无 | 基准 | 默认保留 |
| Ultra HDR JPEG | 8 位 SDR 基图 + gain map | Android 14+、Chrome/Edge 116+、Safari 26+、Google Photos；旧查看器显示 SDR | 会被剥离，退化为 SDR | 需要 headroom/双输出 | `Gainmap` 或 libultrahdr 编码、格式选项、估算 | +5–15% | **首选 HDR 方案** |
| 10-bit HEIF（PQ/HLG） | HEIC 10 位 | Android 10+ 编码（HeifWriter 1.2 / MediaCodec，10 位 YUV）；解码需 HEVC Main10，部分设备缺失 | 兼容性差，可能直接无法打开 | 需要 PQ/HLG 输出 | HeifWriter/MediaCodec、色彩标签 | 约为 JPEG 的 50–80% | 归档向，二期 |
| AVIF 10 位 | AVIF | 编码 Android 14+；解码 Android 12+（10 位可选） | 很差 | 同上 | MediaCodec AV1 | 小 | 暂不考虑 |
| HDR PNG（PQ/cICP） | PNG16+ | 查看器支持极少 | 差 | 需要 PQ | 自定义 chunk | 大 | 不考虑 |
| SDR HDR-look | 现有格式 | 全部 | 正常 | 无（调色） | 无 | 基准 | 若只要「好看」选它 |
| 仅 HDR 预览 | 文件仍 SDR | 仅 HDR 屏 | 无影响 | 需要 display headroom | Window/Surface HDR、预览链路 | — | 可选，后期 |

### 4.1 为什么 Ultra HDR 是首选

- 它是 **向后兼容** 的：SDR 基图就是一张普通 JPEG，任何查看器都能打开；HDR 能力以 gain map 附加，不会产生「打不开」的文件。
- Android 14 起系统原生支持 `Gainmap`，Google Photos、Chrome、Safari 26+ 都能渲染；ISO 21496-1 也已与 Apple 的 gain map 方案统一。
- 相比 10-bit HEIF/AVIF，不依赖设备是否有 10 位硬件编码器，失败时可静默退回 SDR JPEG。
- 文件增量小（gain map 通常 1/4 分辨率、单通道）。

### 4.2 Ultra HDR 的前提：引擎必须给出 headroom

当前引擎把输出 clamp 到 1.0，gain map 没有可编码的「高于白」的信息。可选做法：

1. **引擎新增输出 headroom 参数**（沿用上游 `display_headroom_stops` 思路，导出用固定值，例如按相纸 ceiling 或 2.0×），在 print 之后、transfer 之前分配高光；0 时与现状逐字节一致。
2. **一次导出同时拿到 SDR 基图与 HDR 层**（推荐）：否则需要渲染两次（SDR 一次 + HDR 一次），24MP 导出时间和内存都会接近翻倍。
3. gain map 由端上根据 SDR/HDR 两层计算，或由引擎直接输出；无论哪种，必须保证 **SDR 基图与现有导出逐字节一致**（关闭 HDR 时）。

> 不能简单把现有 SDR 图整体提亮或拉伸来伪造 gain map：那会改变胶片的高光肩部、肤色和颗粒，属于「假 HDR」，也会让同一配方在 HDR/SDR 下不一致。

## 5. 若立项：需求清单（Ultra HDR JPEG 路线）

### 5.1 引擎

- 新增导出用 headroom 参数，默认 0；0 时现有 SDR 输出逐字节不变。
- 按相纸 ceiling 限制最大 headroom，不把纸白当亮度目标；高光映射单调、无色相偏移。
- 单次渲染输出 SDR 基图 + HDR 层（或可证明等价的低开销方案）；给出 24MP 导出的时间/内存预算。
- 片边、齿孔、日期、暗盒、漏光在 HDR 层中保持 SDR 行为（纸白/印刷元素不发光）。
- 与 `edit_pipeline` 的空编辑快速通道、裁切/旋转、边框缓存兼容。

### 5.2 Android 端

- 新导出格式 `HDR JPEG`（仅 API 34+ 可选；低版本置灰并说明）。
- 编码路径二选一：
  - 系统 `Gainmap` + `Bitmap.setGainmap` + `Bitmap.compress(JPEG)`；**需先在目标机型验证 gain map 确实写入文件**（官方 `Bitmap.compress` 文档未明确承诺，社区实现依赖此行为）。
  - 或随包引入 libultrahdr（native），在 API 29+ 自行封装 Ultra HDR JPEG；体积与维护成本更高，但行为确定。
- 输出仍是 `.jpg`，SDR 查看器看到基图；EXIF/ICC 保持现有规则。
- 导出面板增加说明：「HDR 屏上高光更亮；微信通常显示为普通照片，小红书较新版本支持但受机型限制」。
- 文件大小估算、内存预检、导出记录、分享 MIME 类型同步更新；`ExportOptions` 测试覆盖新格式。
- 默认关闭；不改变现有 JPEG/PNG16/TIFF16 的行为。

### 5.3 预览（可分期）

- 一期可以只做导出，预览保持 SDR，但在导出面板明确标注「预览为 SDR，HDR 效果需在 HDR 屏查看」。
- 若要求 WYSIWYG，需要：
  - `Window.setColorMode(ActivityInfo.COLOR_MODE_HDR)`；
  - 预览改用能承载 HDR 的 Surface/GL/Vulkan 路径（当前是 8 位 Bitmap）；
  - 屏幕 HDR 能力检测与降级；
  - 这将显著扩大范围，不建议与导出同期做。

### 5.4 质量与验收

- 关闭 HDR：现有 SDR 导出逐字节一致。
- 开启 HDR：SDR 基图与关闭时一致；HDR 层在参考 HDR 屏上高光不超过相纸 ceiling；gain map 元数据（ratioMin/ratioMax/gamma/epsilon/displayRatio）可被 Android/Chrome 正确解析。
- 非 HDR 查看器打开文件与 SDR 基图一致；微信发送后仍能正常显示（HDR 丢失可接受）。
- 中性灰阶单调、无色调偏移、无 banding；24MP 导出内存与耗时在预算内。
- 覆盖 Pixel / Samsung / 小米等 API 34+ 机型；模拟器不作为 HDR 验收依据。

## 6. 分期与工作量（粗估）

| 阶段 | 内容 | 工作量 | 风险 |
| --- | --- | --- | --- |
| P0 需求验证 | 目标确认、机型矩阵、用 libultrahdr 做一张样片验证 HDR 观感；确认微信/小红书降级行为 | 1–2 天 | 观感收益可能低于预期 |
| P1 引擎 headroom | 参数、相纸 ceiling、SDR/HDR 双输出、像素测试 | 2–3 周 | 改动核心渲染，回归面大 |
| P2 Ultra HDR 导出 | 编码、格式 UI、估算、分享、测试 | 1–2 周 | `Bitmap.compress` 行为需实机确认 |
| P3 10-bit HEIF/AVIF | 归档格式（可选） | 2–4 周 | 兼容性差，优先级低 |
| P4 HDR 预览 | HDR surface 与色彩管理 | 3–6 周 | 范围大，建议单独立项 |

## 7. 开关位置（2026-12-04 已确认）

开关放在**单张导出的底部面板**，位于「文件格式 / JPEG 画质」之后，作为「HDR 高光」一行：

- 只在选中 JPEG 且系统为 API 34+ 时出现；PNG16 / TIFF16 不显示。
- 默认关闭，记住上一次选择（`hdr_export`），不需要在设置页再放一份。
- 说明文案：「HDR 屏上高光更亮；微信通常显示为普通照片，小红书较新版本支持但受机型限制」。
- 首版只作用于「保存到相册」，「分享 JPEG」仍输出 SDR，避免分享端看起来没有变化。
- 观片台海报导出不含 HDR（海报含 SDR 品牌铭牌）。

### 7.1 当前实现进度

- 已完成（2026-12-04）：`ExportOptions` 增加 `hdr` 字段、`HDR_MIN_SDK` 与格式校验；导出面板增加 HDR 行与偏好持久化；API < 34 隐藏，编码未接通时开关置灰并提示「HDR 导出正在接入」。
- 已完成（2026-12-04，引擎）：新增 `io.output_headroom_stops`（0–2，默认 0，print 层，live）；0 时走原 SDR 路径。新增 `spk_reprint_pair()`：一次调用复用同一负片，返回 SDR 基图与 HDR 层；HDR 为线性扩展 sRGB，按 1/4 缩放装入 rgba16（App 乘 4）。通过 Android overlay 补丁 `patches/android-hdr-v0.1.patch` 落地，`scripts/prepare_engine.py` 在 GPU 补丁之后应用；默认导出回归通过。
- 已完成（2026-12-04，编辑管线）：新增 `apply_edits_hdr()`。SDR 仍走原 `apply_edits()`，逐字节不变；HDR 层以「编辑后 SDR 线性化 × 原片 HDR/SDR 高光比值」生成，几何、调色、漏光与 SDR 同步，比值上限 4×，输出仍按 1/4 缩放。新增 `check_hdr_edit()` 回归（SDR 确定性、HDR 高光恢复、1/4 载波）。边框/日期等 SDR 元素保持纸白，不发光。
- 已完成（2026-12-04，导出链路）：bridge 以 `"hdr"` 格式调用 `spk_reprint_pair` + `apply_edits_hdr`；native 写 16 位 SDR PNG 与 1/4 分辨率 8 位 gain map PNG，Java `UltraHdrWriter` 用 `Gainmap`（API 34+）封装 Ultra HDR JPEG。`HDR_ENCODING_READY` 已置 true，导出面板开关在 API 34+ 启用。内存预检为 HDR 追加 24 B/px。
- 静态确认（2026-12-04）：AOSP Android 14 `Bitmap::compress()` 在 `hasGainmap() && JPEG` 时直接调用 `SkJpegGainmapEncoder::EncodeHDRGM()`（`libs/hwui/hwui/Bitmap.cpp` L498–512），因此 API 34+ 的 `Bitmap.compress(JPEG)` 会写 gain map；暂不需要 libultrahdr。
- 检查入口已按作者要求隐藏（不在「关于」里暴露给用户）；HDR 导出把 `hdr` / `gainmap_ratio_max` / `gainmap_present` 写入 `last_export_diagnostic.json`，用户发来「处理诊断」即可核对。
- 真机（2026-12-04，Android API 37）：导出 `SpektraLens_20261204_205207_368.jpg`（0.95 MB，2000×3000）经测试包诊断确认 `hasGainmap=是`、`hdrgm` XMP 与 `MPF` 均存在，Ultra HDR 写入成立，不需要 libultrahdr。Google Photos 标签与 HDR 屏观感、24MP 内存峰值、边框/日期边缘仍待验收。

### 7.2 Apple HDR Gainmap 兼容性

- Apple 自 iOS 18 / macOS 15 起把这套能力命名为 Adaptive HDR，底层采用 ISO 21496-1 gain map，支持 JPEG、HEIC、AVIF、JXL、DNG、TIFF 等容器；更早的 iPhone 使用私有 `urn:com:apple:photo:2020:aux:hdrgainmap` 辅助图。
- Android Ultra HDR 的 JPEG 用 `hdrgm` XMP + MPF 第二张 JPEG；两者数学同源，但容器/元数据方言不同。iOS 18+ 在部分场景可以读取 Android Ultra HDR，但不能作为稳定承诺。
- 我们当前导出的是 Skia `EncodeHDRGM` 的 Ultra HDR JPEG。**2026-12-04 iPhone 实测不能显示 HDR**：iPhone 相册没有按 Apple gain map 识别这套 Android/Adobe `hdrgm` + MPF 方言。因此不能靠现有 JPEG 元数据达成 Apple 兼容；需要单独的 HEIC（ISO 21496-1 `tmap` / Apple 辅助图）导出。
- 导入 Apple HDR 也不在现有链路内：当前导入把 HEIC/JPEG 解成 SDR Bitmap，Apple gain map 会丢失；要保留需另做 ImageDecoder/libheif 路径。
- iPhone 实测：当前 Android Ultra HDR JPEG 不显示 HDR；改用 libultrahdr v2.0.1 生成带 `tmap`/`GMap` 与 ISO 21496-1 元数据的 HEIC（`-P` 返回 Ultra HDR Image: Yes），iPhone「照片」仍不显示。**Apple 不认 libultrahdr 的 HEIC 方言**，需要 Apple 专有辅助图/Adaptive HDR 路径。
- 结论：本版不接入 Apple 兼容 HEIC；导出面板的「HDR 格式」骨架保留但 HEIC 置灰，`HDR_HEIC_READY=false`。Apple 原生兼容列为独立 R&D，不作为本版承诺。

## 8. 建议

1. **先确认目标**：是要「微信/小红书更好看」，还是「本地 HDR 屏/网页上看更真实」，还是「照片整体更通透」。三者方案不同。
2. 如果要做真 HDR：**只做 Ultra HDR JPEG，可选、默认关闭、API 34+**；保留 SDR 文件为默认；不承诺微信 HDR。
3. 如果只是要「更好看」：优先评估 SDR 高光/对比调校，成本低、全设备生效、分享不丢。
4. 不建议在导出 HDR 的同时强行上 HDR 预览；先接受「预览 SDR、导出 HDR」的预期差，或用文案说明。
5. 立项前用一台真实 HDR 手机做 P0 样片对比：同一张夜景，SDR vs Ultra HDR，确认 1–1.4 档的收益是否值得这套工程。

## 9. 开放问题

- 目标设备与系统版本？API 34+ 占比多少？
- 主要分享渠道是微信/小红书，还是本地相册/网页？
- 是否接受「预览 SDR、导出 HDR」？
- 是否愿意为 HDR 增加 native 依赖（libultrahdr）？
- 相纸 ceiling 之外，是否需要「无相纸/扫描」模式的 HDR？

## 10. 参考

- 代码：`android/app/src/main/cpp/bridge.cpp:394`、`android/app/src/main/cpp/edit_pipeline.cpp:1343`、`android/app/src/main/java/app/spektrafilm/MainActivity.java:6050`、`ExportSheet.java:186`
- 上游 PRD：`SpektraLab/PRD/PRD-v1.4.0.md` §2（Apple-device HDR）、§9（HDR 导出开放问题）
- Android Ultra HDR 显示：<https://developer.android.com/media/grow/ultra-hdr/display>
- `Gainmap` API：<https://developer.android.com/reference/android/graphics/Gainmap>
- Android 支持的媒体格式（HEIF/AVIF 编码 API）：<https://developer.android.com/guide/appendix/media-formats>
- androidx HeifWriter：<https://developer.android.com/jetpack/androidx/releases/heifwriter>
- ISO 21496-1 gain map 与 Apple/Android 兼容性：<https://makehdr.com/learn/hdr-on-iphone>、<https://docs.imgix.com/apis/rendering/format/hdr>
- 微信 HDR 现状：<https://news.qq.com/rain/a/20250929A08R4H00>、<https://github.com/tianqiQWQ/sdr2hdr-gainmap/blob/main/docs/compatibility.md>
- Ultra HDR 导出实现参考（Photon Camera）：<https://blog.gitcode.com/9e971d36cc132a91b9063832de51b0ea.html>
