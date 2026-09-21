# MineAgent 项目分析：WorldEdit / FastAsyncWorldEdit 架构与优化参考

日期：2026-05-12\
范围：`../git-reference/WorldEdit` 与 `../git-reference/FastAsyncWorldEdit` 只读分析。\
目标：为 MineAgent 的 Minecraft 1.21.10 Fabric / Java 21 / Mojang mappings 架构设计提供源码导航、功能框架、性能策略和雷点记录。

## 项目约束

- MineAgent 主 mod 项目目录 `../mineagent-1.21.10/` 需要保持传统 Fabric mod 开发结构整洁。
- `../git-reference/` 只作为参考源码，不能修改，不能直接 vendor 代码。
- MineAgent 固定目标为 Minecraft `1.21.10`、Fabric Loader `0.19.2`、Fabric API `0.138.4+1.21.10`、Loom `1.16-SNAPSHOT`、Java `21`、Mojang mappings。
- 参考 WorldEdit / FAWE 教程时，如果教程使用 Yarn 名称，需要先翻译到 Mojang mappings 再落入 MineAgent。
- WorldEdit 与 FAWE 代码许可需要单独核查；不要把 GPL 实现直接复制进 MineAgent，优先吸收架构思想和边界设计。

## 一句话结论

WorldEdit 的核心是“命令/工具生成操作，操作写入 `EditSession`，`EditSession` 通过一串 `Extent` 完成限制、历史、重排、side effects、最终 world native setBlock”。FAWE 的核心优化不是简单把 `setBlock` 丢到异步线程，而是“尽量把大量 block change 转成 chunk/section 粒度的紧凑 buffer，在异步 worker 中计算与排队，在受控时机批量提交，并把 lighting、heightmap、block entity、fluid tick、chunk packet 等副作用拆成 batch processor/post processor”。

对 MineAgent 来说，最值得借鉴的是：

- 保留 WE 风格的高层语义：selection、region op、brush、clipboard、history、side-effect policy。
- placement backend 一开始用安全的 server-thread 分批 setBlock，后续再演进为 chunk queue 与 section-level backend。
- agentic 层不要直接逐块修改世界；应输出可检查、可撤销、可切 chunk 的 operation plan。

## 源码导航索引

| 主题 | WorldEdit / FAWE 入口 |
| --- | --- |
| Fabric 命令注册 | `../git-reference/WorldEdit/worldedit-fabric/src/main/java/com/sk89q/worldedit/fabric/internal/FabricWorldEdit.java:83` |
| 平台命令集中注册 | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/extension/platform/PlatformCommandManager.java:156`, `:436`, `:462` |
| WorldEdit `EditSession` 主链路 | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSession.java:163`, `:245`, `:796`, `:812`, `:827`, `:836`, `:1022` |
| WorldEdit side effects | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/extent/world/SideEffectExtent.java:49`, `:90`, `:109` |
| SideEffect / SideEffectSet | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/util/SideEffect.java:24`, `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/util/SideEffectSet.java:35` |
| World native block update | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/internal/wna/WorldNativeAccess.java:42`, `:44`, `:89`, `:169` |
| Minecraft core native access | `../git-reference/WorldEdit/worldedit-core-mc/src/main/java/com/sk89q/worldedit/coremc/internal/CoreMcWorldNativeAccess.java:80`, `:88` |
| 普通 batching / chunk ordering | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/extent/buffer/internal/BatchingExtent.java:36`, `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/extent/reorder/ChunkBatchingExtent.java:42` |
| 多阶段重排 | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/extent/reorder/MultiStageReorder.java:51`, `:229` |
| Block type / state / legacy id | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/world/block/BlockTypes.java:30`, `:1211`; `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/world/block/BlockType.java:45`, `:117`; `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/world/block/BlockState.java:36`, `:62`; `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/world/registry/LegacyMapper.java:52` |
| FAWE `EditSession` | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSession.java:194`, `:993`, `:1025`, `:1080`, `:1335` |
| FAWE builder 快速路径 | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSessionBuilder.java:93`, `:441`, `:497`, `:504`, `:513`, `:593`, `:596` |
| FAWE queue abstraction | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/IQueueExtent.java:28`, `:160`, `:208` |
| FAWE single-thread queue/backpressure | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/implementation/SingleThreadQueueExtent.java:49`, `:74`, `:320`, `:343`, `:481` |
| FAWE parallel queue | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/implementation/ParallelQueueExtent.java:52`, `:139`, `:156`, `:177`, `:232` |
| FAWE queue handler / tick budget | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/implementation/QueueHandler.java:44`, `:237`, `:387`, `:391` |
| Chunk buffer / char ordinal | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/IChunkSet.java:24`, `:35`; `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/implementation/blocks/CharSetBlocks.java:27`, `:133` |
| Chunk holder 提交链 | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/queue/implementation/chunk/ChunkHolder.java:38`, `:1134` |
| Batch processor 链 | `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/fastasyncworldedit/core/extent/processor/MultiBatchProcessor.java:29`, `:79`, `:181`, `:238` |
| Bukkit/Paper section 替换参考 | `../git-reference/FastAsyncWorldEdit/worldedit-bukkit/adapters/adapter-1_21_11/src/main/java/com/sk89q/worldedit/bukkit/adapter/impl/fawe/v1_21_11/PaperweightGetBlocks.java:330`, `:407`, `:415`, `:799` |
| Palette packing 参考 | `../git-reference/FastAsyncWorldEdit/worldedit-bukkit/adapters/adapter-1_21_11/src/main/java/com/sk89q/worldedit/bukkit/adapter/impl/fawe/v1_21_11/PaperweightPlatformAdapter.java:399`, `:422`, `:444`, `:458` |
| WNA fallback async cache | `../git-reference/FastAsyncWorldEdit/worldedit-bukkit/adapters/adapter-1_21_11/src/main/java/com/sk89q/worldedit/bukkit/adapter/impl/fawe/v1_21_11/PaperweightFaweWorldNativeAccess.java:40`, `:97`, `:240`, `:268` |
| Fluid tick post processor | `../git-reference/FastAsyncWorldEdit/worldedit-bukkit/adapters/adapter-1_21_11/src/main/java/com/sk89q/worldedit/bukkit/adapter/impl/fawe/v1_21_11/PaperweightPostProcessor.java:21`, `:31`, `:95` |

## WorldEdit 的功能框架

WorldEdit 把功能分成几层：

1. 平台层负责注册命令、绑定玩家和 world。Fabric 入口在 `FabricWorldEdit.java:83`，核心命令管理在 `PlatformCommandManager.java`。
2. 命令层解析参数，生成 selection、pattern、mask、region、operation。
3. 工具/brush 层把玩家交互变成 operation，比如 wand、navigation wand、brush item。
4. `EditSession` 层负责真正编辑：限制、历史、block bag、reorder、side effects、native world access。
5. world native 层把抽象 `BlockStateHolder` 转成 Minecraft 原生 `BlockState` 并调用 chunk/world 更新。

### 命令表与实现入口

下面是 MineAgent 需要理解的 WorldEdit 基本功能域。命令名来自 `@Command` 标注，推荐后续继续以这些文件为功能索引，不要只从 wiki 反推实现。

| 功能域 | 代表命令 | 实现入口 |
| --- | --- | --- |
| 生成类 | `/cyl`, `/hcyl`, `/cone`, `/sphere`, `/hsphere`, `forestgen`, `pumpkins`, `/feature`, `/structure`, `/pyramid`, `/hpyramid`, `/generate`, `/generatebiome` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/GenerationCommands.java:76` |
| 选区类 | `/pos`, `/pos1`, `/pos2`, `/hpos1`, `/hpos2`, `/chunk`, `/wand`, `toggleeditwand`, `/contract`, `/shift`, `/outset`, `/inset`, `/trim`, `/size`, `/count`, `/distr`, `/sel`, `/desel`, `/deselect` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/SelectionCommands.java:116` |
| 区域编辑 | `/set`, `/line`, `/curve`, `/replace`, `/overlay`, `/center`, `/naturalize`, `/walls`, `/faces`, `/smooth`, `/snowsmooth`, `/move`, `/stack`, `/regen`, `/deform`, `/hollow`, `/forest`, `/flora`, `/update` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/RegionCommands.java:106` |
| Brush | `none`, `sphere`, `cylinder`, `splatter`, `clipboard`, `smooth`, `snowsmooth`, `extinguish`, `gravity`, `butcher`, `heightmap`, `deform`, `set`, `forest`, `feature`, `raise`, `lower`, `snow`, `biome`, `morph`, `erode`, `dilate` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/BrushCommands.java:119` |
| 工具绑定 | `selwand`, `navwand`, `info`, `tree`, `stacker`, `repl`, `cycler`, `floodfill`, `deltree`, `farwand`, `/lrbuild` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/ToolCommands.java:175` |
| Clipboard | `/copy`, `/cut`, `/paste`, `/rotate`, `/flip`, `clearclipboard`, `/revolve` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/ClipboardCommands.java:86` |
| Schematic | `load`, `save`, `share`, `delete`, `formats`, `list` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/SchematicCommands.java:105` |
| History | `undo`, `redo`, `clearhistory` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/HistoryCommands.java:57` |
| Navigation | `unstuck`, `ascend`, `descend`, `ceil`, `thru`, `jumpto`, `up` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/NavigationCommands.java:58` |
| Biome | `biomelist`, `biomeinfo`, `/setbiome`, `/replacebiome` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/BiomeCommands.java:78` |
| Utility | `/fill`, `/fillr`, `/drain`, `fixlava`, `fixwater`, `removeabove`, `removebelow`, `removenear`, `replacenear`, `snow`, `thaw`, `green`, `extinguish`, `butcher`, `remove`, `/calc`, `/help` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/UtilityCommands.java:88` |
| 全局设置 | `/limit`, `/timeout`, `/fast`, `/perf`, `/reorder`, `/drawsel`, `/world`, `/watchdog`, `gmask`, `toggleplace`, `placement`, `searchitem`, `/registry` | `../git-reference/WorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/command/GeneralCommands.java:154` |

MineAgent 的 agentic 层可以把这些功能视为“能力原语”：先支持 selection、set/replace/line/sphere/clipboard/history，再向 terrain/brush/generation 扩展。关键不是复刻命令文本，而是复刻这些操作背后的 operation contract。

### `EditSession` 与 Extent 链

WorldEdit 的 `EditSession` 是编辑事务中心，源码入口为 `EditSession.java:163`。它不是简单的 world wrapper，而是把多个 `Extent` 串起来：

- `SideEffectExtent(world)`：最终 world 写入和副作用控制。
- `WatchdogTickingExtent`：长操作期间维持 watchdog。
- `SurvivalModeExtent`、`BlockBagExtent`：生存模式和背包消耗。
- `ChunkLoadingExtent`、`LastAccessExtentCache`：chunk 加载与访问缓存。
- `DataValidatorExtent`：状态/NBT 校验。
- `BatchingExtent`、`MultiStageReorder`、`ChunkBatchingExtent`：批处理与重排。
- `ChangeSetExtent`：历史记录。
- `MaskingExtent`、`BlockChangeLimiter`：mask 和 max-block 限制。

`EditSession.Stage` 有三个关键入口，见 `EditSession.java:171` 与 `:796`：

- `BEFORE_HISTORY`：正常 `setBlock`，经过历史、限制、mask、reorder、side effects。
- `BEFORE_REORDER`：`smartSetBlock`，跳过历史，但仍可走 reorder。
- `BEFORE_CHANGE`：`rawSetBlock`，跳过历史和重排，直接接近底层写入。

MineAgent 需要类似概念，但命名可以更贴近项目：例如 `TransactionPath.NORMAL`、`NO_HISTORY`、`RAW_BACKEND`。重点是任何跳过历史、限制、side effects 的入口都必须在 API 上显式，不要让 agentic planner 无意间绕过保护。

### WorldEdit 的放置与更新策略

WorldEdit 的普通写入路径大致是：

```mermaid
flowchart LR
  A["Command / Brush / Clipboard"] --> B["EditSession.setBlock"]
  B --> C["Limit / Mask / History"]
  C --> D["Batching / Reorder"]
  D --> E["SideEffectExtent"]
  E --> F["WorldNativeAccess.setBlock"]
  F --> G["Chunk.setBlockState"]
  G --> H["Lighting / Neighbors / Network / POI"]
```

关键点：

- `SideEffectExtent.setBlock` 最终调用 `world.setBlock(location, block, sideEffectSet)`，见 `SideEffectExtent.java:90`。
- `WorldNativeAccess.setBlock` 做 get chunk、取旧状态、转换新状态、可选 validation、写 block state、处理 tile entity，然后按 `SideEffectSet` 调 `markAndNotifyBlock`，见 `WorldNativeAccess.java:44`, `:89`, `:169`。
- Mojang/Paper/Fabric 等平台具体实现会调用原生 chunk setBlock。core MC 版本在 `CoreMcWorldNativeAccess.java:80` 和 `:88`。
- `SideEffect` 包括 lighting、neighbors、update、validation、entity AI、events、POI、network 等，入口在 `SideEffect.java:24`。

这说明 WE 的“快”主要来自：

- 通过 extent 链统一控制写入，不在命令里散落 world mutation。
- 可配置 side effects。
- batching/reorder 改善局部性和方块依赖顺序。

但 WE 仍偏向逐 block native setBlock，面对百万级修改时瓶颈明显在 per-block 原生调用、neighbor update、light/network 传播。

### Batching 与重排

`BatchingExtent` 把修改先存进 `BlockMap<BaseBlock>`，commit 时再逐个 set，见 `BatchingExtent.java:36`, `:63`, `:92`。\
`ChunkBatchingExtent` 会按 chunk locality 排序后提交，见 `ChunkBatchingExtent.java:42`, `:69`, `:99`。\
`MultiStageReorder` 根据水、岩浆、沙、树苗、门、牌子等方块类型划分阶段，避免物理/依赖顺序导致结果错误，见 `MultiStageReorder.java:51`, `:229`。

MineAgent 借鉴点：

- 即使第一版不用 section 替换，也要把 operation 内部按 chunk 分桶。
- 易受依赖影响的 blocks 需要 placement phase 或 post simulation，例如流体、重力方块、门、床、牌子、红石、植物。
- 未来如果提供“最快模式”，必须让用户理解它可能跳过一部分邻居/物理副作用。

### Block ID / BlockState 模型

WorldEdit 以 namespaced block id 和 block state 为核心：

- `BlockTypes` 是静态 block type 索引，`BlockTypes.get(String id)` 查 registry，见 `BlockTypes.java:30`, `:1211`。
- `BlockType` 持有 namespaced id，缺省 namespace 会补 `minecraft:`，见 `BlockType.java:90`, `:117`。
- `BlockState` 持有 block type、属性状态和 `internalId` cache，见 `BlockState.java:36`, `:62`。
- `BaseBlock` 在 `BlockState` 基础上带 block entity NBT，见 `BaseBlock.java:47`, `:130`。
- `LegacyMapper` 仍支持旧 numeric id/data 兼容，见 `LegacyMapper.java:52`。

MineAgent 不应把旧 numeric id 当主模型。推荐：

- 公共 API 使用 `minecraft:stone`、`minecraft:oak_log[axis=y]` 这类 namespaced state string。
- 内部可以维护短整数/ordinal cache，但只作为当前运行时优化，不写入长期存档格式。
- Block entity 必须是单独路径：普通 block state 与带 NBT 的 block 不能混成一个简单 enum。

## FAWE 的快速异步框架

FAWE 保持 WorldEdit API 表面相似，但替换了底层写入模型。它的关键思想是：把大范围编辑从“逐 block 立即触发原生更新”转换成“chunk/section buffer + processor + queue + 受控 flush”。

### FAWE `EditSessionBuilder` 如何选择快路径

入口在 `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSessionBuilder.java`：

- `FAST_SIDE_EFFECTS` 默认关闭多数 side effects，只保留 heightmaps 和 lighting 默认值，见 `:93`。
- `compile()` 里决定 fast mode、history、side effects、backend，见 `:441`。
- `placeChunks = (fastMode || limit.FAST_PLACEMENT) && (wnaMode == null || !wnaMode)`，见 `:497`。
- 如果 `placeChunks` 为 true，会选择 queue backend：多线程可用时包一层 `ParallelQueueExtent`，否则取 `QueueHandler.getQueue(world)`，见 `:504`, `:513`。
- 如果不走 queue，则 `wnaMode = true`，退回 world native access，见 `:517`。
- queue backend 会挂载 relight、heightmap、platform placement/entity/limit/history 等 processors，见 `:593`, `:596` 以及周边逻辑。

MineAgent 需要类似“backend selection”：

- 小编辑、交互刷子：安全低延迟 backend。
- 大范围生成/粘贴：chunk queue backend。
- 明确用户启用 fast mode 后：允许减少 side effects，提供进度、取消、undo。

### FAWE `EditSession` 与 setBlock 热路径

FAWE 的 `EditSession` 在 `../git-reference/FastAsyncWorldEdit/worldedit-core/src/main/java/com/sk89q/worldedit/EditSession.java:194`，相较 WE 有几个重要差异：

- 继承 `PassthroughExtent`，并把编辑强制通过自己的 extent 管线。
- 保存 `bypassAll`、`bypassHistory`、`wnaMode`、`Relighter`、limits 等状态。
- `setBlock(BlockVector3, ..., Stage)` 在 `:993` 仍支持 WE 风格 stage，但注释和实现显示行为已有 FAWE 特化。
- `setBlock(int x, int y, int z, B block)` 在 `:1080` 避免频繁创建 vector，是大循环里的重要微优化。
- `flushQueue()` 在 `:1335` 完成提交、失败统计、wna flush、relight、preloader cancel、history close 等收尾。

MineAgent 的热路径也应该提供 `int x, int y, int z` 版本，不要让大型生成操作在内层循环反复创建坐标对象。

### Queue / Chunk / Processor 结构

FAWE queue 的核心数据流：

```mermaid
flowchart TD
  A["Operation / Pattern / Filter"] --> B["IQueueExtent.apply or setBlock"]
  B --> C["getOrCreateChunk"]
  C --> D["IChunkSet compact section buffers"]
  D --> E["MultiBatchProcessor"]
  E --> F["QueueHandler submit"]
  F --> G["Platform chunk/section mutation"]
  G --> H["Relight / Heightmap / Packets / Post processors"]
```

主要源码：

- `IQueueExtent` 定义 queue extent、chunk apply、flush，见 `IQueueExtent.java:28`, `:160`, `:208`。
- `SingleThreadQueueExtent` 用 `Long2ObjectLinkedOpenHashMap` 保存待提交 chunk，有 `targetSize` 和低内存/backpressure 逻辑，见 `SingleThreadQueueExtent.java:49`, `:74`, `:320`, `:343`, `:481`。
- `ParallelQueueExtent` 把 region 按 chunk 并行 apply，完成后 flush processor 和 extent，见 `ParallelQueueExtent.java:52`, `:139`, `:156`, `:177`, `:232`。
- `QueueHandler` 管理 primary/secondary fork-join pools 和 blocking executor，chunk submit 在 `QueueHandler.java:387`, `:391`。
- `IChunkSet` 是 chunk-local output buffer，见 `IChunkSet.java:24`, `:35`。
- `CharSetBlocks` 用 `char` ordinal 存每个 section 的 block state，`setBlock` 只是在 buffer 里写 ordinal 和 tile entity，见 `CharSetBlocks.java:27`, `:133`。
- `MultiBatchProcessor` 串联 heightmap、relight、limit、history、platform processor 等，支持 filter fork，见 `MultiBatchProcessor.java:29`, `:79`, `:181`, `:238`。

FAWE 相比 WE 的大优化：

- 内层循环写 chunk buffer，而不是每次都进 Minecraft 原生 setBlock。
- 以 chunk/section 为提交单位，减少随机访问和重复通知。
- processors 可以批量处理 heightmap、lighting、history、mask、entity、biome。
- queue 有 backpressure，避免一次性提交过多 chunk 或让主线程被无限任务淹没。
- 并行发生在“计算/准备 chunk set”阶段，真正需要主线程或平台安全点的事情集中同步。

### Section 替换与 palette packing

FAWE 在 Bukkit/Paper 适配器中展示了最激进的路径：不是对 4096 个 block 调 `setBlockState`，而是从 `char[]` section buffer 构造新的 `LevelChunkSection` 并原子替换。

关键参考：

- `PaperweightGetBlocks.internalCall` 处理 chunk 已加载后如何应用 `IChunkSet`，见 `PaperweightGetBlocks.java:330`。
- 对每个 section 调 `PaperweightPlatformAdapter.newChunkSection` 构造新 section，见 `PaperweightGetBlocks.java:407`, `:483`, `:547`。
- 通过 `setSectionAtomic` 替换 section，见 `PaperweightGetBlocks.java:415`, `:491`, `:556`。
- 发送 chunk packet 在 `PaperweightGetBlocks.java:799`。
- `PaperweightPlatformAdapter.newChunkSection` 用 palette cache、`BitArrayUnstretched`、`PalettedContainerRO.PackedData` 构造 packed section，见 `PaperweightPlatformAdapter.java:399`, `:422`, `:444`, `:458`。

这是 FAWE 快的核心之一：大面积同 chunk 修改时，从“4096 次 Java/Minecraft 方法调用 + 4096 次副作用检查”变成“构造一次 packed section + 一次 section swap + 批量后处理”。

对 Fabric 1.21.10 的 MineAgent 要谨慎：

- Bukkit/Paperweight 代码不能直接套到 Fabric。
- Mojang mappings 下的 `LevelChunkSection`、`PalettedContainer`、heightmap、lighting、block entity 更新都要重新定位。
- 如果需要访问私有字段，应优先用 Fabric mixin/access widener 并集中封装，别让反射/版本细节散在业务逻辑中。
- 先实现 chunk queue，再考虑 section swap。section swap 是性能终局之一，但也是兼容性和 correctness 风险最高的路径。

### WNA fallback 不是主要快路径

FAWE 仍有 world native access fallback。以 Paperweight 为例：

- `PaperweightFaweWorldNativeAccess.setBlockState` 在非主线程时把 change 缓存起来，见 `PaperweightFaweWorldNativeAccess.java:97`。
- `flushAsync` / `flush` 再同步到主线程设置并发送 chunk，见 `:240`, `:268`。

这比完全同步逐块 setBlock 更可控，但仍不是 FAWE 最强的性能路径。MineAgent 第一阶段可以用类似“缓存 + per tick flush”的安全模型，但不应误以为这就是最终 fast async 方案。

### Fluid tick / lighting / heightmap 是单独问题

FAWE 把这些 expensive side effects 拆出来处理：

- `RelightProcessor` 和 `HeightmapProcessor` 在 builder 中挂到 queue，见 `EditSessionBuilder.java:593`, `:596`。
- `PaperweightPostProcessor` 在 section 修改后检查 fluid/ticking blocks，决定是否补 tick，见 `PaperweightPostProcessor.java:21`, `:31`, `:95`。

MineAgent 如果跳过这些处理，会出现：

- 光照不刷新或黑块。
- 水/岩浆不流动或异常流动。
- mob/pathfinding、POI、村民工作站、红石更新不一致。
- 客户端看不到改动，或 relog 后才正常。

## WE 与 FAWE 的对比

| 维度 | WorldEdit | FAWE |
| --- | --- | --- |
| 高层 API | `EditSession` + commands + operations | 尽量保持 WE API 兼容 |
| 默认写入 | per-block extent chain 到 native setBlock | queue/chunk backend 或 WNA fallback |
| 批处理 | `BatchingExtent`, `ChunkBatchingExtent`, reorder | chunk/section buffer、processor、queue、parallel apply |
| side effects | `SideEffectSet` 比较清晰 | fast mode 下更激进，部分 side effects 实现/语义不同 |
| history | `ChangeSetExtent` per-block 语义清晰 | 支持 disk/memory/rollback/combined stages，性能和语义更复杂 |
| 性能关键 | 减少无效操作、排序、可配置 side effects | 减少 native setBlock 调用、section-level mutation、异步准备、批量后处理 |
| 风险 | 大编辑慢，主线程压力高 | 版本适配、并发、lighting/entity/packet correctness 风险高 |

## MineAgent 建议框架

### 分层建议

```mermaid
flowchart TD
  A["Agentic Planner"] --> B["Operation DAG"]
  C["Commands / Tools / Brush UI"] --> B
  B --> D["Selection / Mask / Pattern"]
  D --> E["Edit Transaction"]
  E --> F["History / Limits / Permissions"]
  F --> G["Placement Backend"]
  G --> H1["Safe Per-block Backend"]
  G --> H2["Chunk Queue Backend"]
  G --> H3["Future Section Backend"]
  H1 --> I["Server World"]
  H2 --> I
  H3 --> I
```

### 推荐里程碑

1. Phase 1：实现 WE-like 的安全路径。
   - Selection：cuboid、poly/cylinder/sphere 可以后置。
   - Operation：set、replace、line、walls、copy/paste、undo/redo。
   - Backend：server thread per-block，按 chunk 分桶，每 tick 限量 flush。
   - History：先做 block-level before/after journal。

2. Phase 2：实现 chunk queue。
   - `ChunkBatch`：按 chunk + section 保存 compact block states。
   - `PlacementBackend`：支持 submit、flush、cancel、progress。
   - Processor：limit、mask、history、heightmap hint、block entity queue。
   - Backpressure：限制 pending chunks 和每 tick 主线程预算。

3. Phase 3：探索 section-level backend。
   - Fabric/Mojang mappings 下封装 `LevelChunkSection` / palette / lighting / packets。
   - 用 mixin/access widener 集中处理版本相关代码。
   - 保留 feature flag，默认走稳定 backend。

4. Phase 4：agentic building。
   - Agent 输出 operation plan，而不是直接输出 block list。
   - Plan 需要 preview、diff、成本估算、可撤销边界和安全确认。
   - 大型建筑按 chunk/section 拆包，天然适配 queue backend。

### MineAgent 内部接口方向

建议先定义概念，不急着锁具体 Java 类名：

- `BlockChange`：位置、目标 block state、可选 NBT。
- `BlockPattern`：从位置/上下文产生目标 state。
- `Region` / `Selection`：可迭代、可估算、可按 chunk 切分。
- `EditTransaction`：history、limit、permission、side-effect policy、progress。
- `PlacementBackend`：安全 per-block、chunk queue、未来 section swap 的共同接口。
- `SideEffectPolicy`：lighting、neighbor、network、block entity、fluid、physics 的显式策略。
- `HistorySink`：内存、磁盘、压缩、chunk journal 的抽象。

## 坑点与雷区

- “async” 不是把 Minecraft world mutation 放到任意线程。FAWE 的异步主要在准备 chunk buffer、filter、history、queue；真正碰 world 的部分仍需要平台保证或同步点。
- 不要默认关闭所有 side effects。lighting、neighbor、network、POI、block entity、fluid tick、entity AI 都可能影响结果。fast mode 必须是显式策略。
- Section swap 必须处理 heightmap、lighting、block entity、entity-in-block、biome、dirty/save state、chunk packet。少一个就可能出现视觉或存档错乱。
- Fabric 1.21.10 与 Bukkit/Paperweight 内部不同。FAWE 的 Bukkit adapter 只能作为架构参考，不能直接映射类名/字段。
- Mojang mappings 是 MineAgent 标准。阅读 Yarn 教程时，必须把 `WorldChunk`、`ChunkSection` 等名字翻译到 Mojang 类名。
- 旧 numeric block ID 只用于兼容老格式；新逻辑必须使用 namespaced id + state properties。
- `rawSetBlock` / `smartSetBlock` 这类捷径会跳过历史、重排或校验。MineAgent 要把这些能力藏在 backend/transaction 内，不要暴露给 agentic planner 随意调用。
- Undo/history 很快会成为内存大户。大型粘贴/生成需要 chunk journal、压缩、磁盘 spill 或可配置 history。
- Region limit、permission、mask 需要在 per-block 和 chunk-vectorized 两条路径都生效；否则 fast backend 会绕过保护。
- Block entity NBT 不是普通 block state。箱子、告示牌、刷怪笼、命令方块、装饰罐等都需要额外处理坐标、id、加载和客户端同步。
- 流体和可 tick block 需要 post processing。忽略它们会让水/岩浆、农作物、红石、火等行为异常。
- 光照刷新成本高，不能简单每块刷新。要么批量 relight，要么延后，要么让用户选择 fast/no-light mode。
- 网络包不能无限发。大编辑应按 chunk 合并发送，必要时延后到 flush。
- Palette/ordinal cache 是运行时优化，不要把 ordinal 写进长期文件。Minecraft registry 变化会让 ordinal 不稳定。
- Queue 需要 backpressure。没有 pending chunk 上限、tick budget、取消机制时，大操作会把服务器内存或主线程拖死。
- 并行 filter/pattern 必须线程安全。FAWE 的 `MultiBatchProcessor` 会为 filter fork；MineAgent 的 pattern 如果闭包捕获 mutable 状态，容易出现竞态。
- Agentic planner 需要安全沙箱：计划必须可估算体积、可预览、可撤销，并受权限/区域限制。
- `../git-reference` 是参考，不是源码依赖目录。不要让 Gradle 或 IDE 把它纳入 MineAgent 编译源集。

## 后续阅读顺序

建议以后继续深入时按这个顺序读：

1. WorldEdit command 到 operation：从 `GenerationCommands.java`、`RegionCommands.java`、`BrushCommands.java` 读到 `EditSession` 调用。
2. WorldEdit `EditSession` extent 链：重点看 constructor、`setBlock`、`commit`、`close`。
3. WorldEdit `SideEffectExtent` + `WorldNativeAccess`：理解一次 block update 的所有副作用。
4. FAWE `EditSessionBuilder.compile()`：理解何时走 queue，何时走 WNA fallback。
5. FAWE `IQueueExtent`、`SingleThreadQueueExtent`、`ParallelQueueExtent`：理解 chunk queue 和 backpressure。
6. FAWE `CharSetBlocks`、`IChunkSet`、`ChunkHolder`：理解 compact chunk mutation。
7. FAWE Paperweight adapter：只作为 section swap 和 palette packing 的性能参考。

## 对 MineAgent 的当前建议

当前最稳的设计方向是：先做一个清晰、可撤销、可限速的 WE-like `EditTransaction`，让 agentic 层只能提交高层 operation plan；等功能语义稳定后，再把 placement backend 从 per-block flush 替换为 chunk queue。这样既能早期保持正确性，也不会把未来的 FAWE-style 快路径堵死。
