# MineAgent Agentic 功能需求与严苛评审

日期：2026-05-12\
范围：MineAgent 未来挂载 agent / MCP 工具层所需功能。\
状态：需求草案，偏架构与产品判断，不涉及代码实现。

## 总体评审结论

你的核心想法是成立的，而且方向很准确：如果 MineAgent 的目标是“给 Minecraft 建筑师使用的 agentic 辅助建筑 mod”，那么它不能只是 WorldEdit 命令的包装器。它必须同时提供三类能力：

1. 可控编辑边界：agent 能做事，但不能失控。
2. 世界理解接口：agent 知道自己在什么环境里改。
3. 结构化编辑工具：agent 通过低风险、高语义的工具改世界，而不是直接乱发自由文本命令。

但需要严苛地看：这三个方向里，**沙盒是 P0，没有它就不应该接 agent**；世界理解要先做“符号化查询”，视觉理解和像素映射不能放在第一阶段；编辑工具要先提供低自由度、高可验证的 MCP tools，`//gen` 这种高自由度生成必须晚一点，并且必须被严格限制在 bounded expression sandbox 里。

一句话产品判断：

**这个方向可以写入 MineAgent 的核心需求，但实现顺序必须保守。先让 agent 安全地看见和修改有限区域，再让它逐步获得更自由的生成能力。**

## 设计原则

- Agent 不能拥有裸写世界的能力，必须通过 MineAgent 的受控 tool API。
- 所有编辑都必须有 scope、预算、预览、历史记录和取消路径。
- Agent 的上下文应该是 compact world model，不应该把整个世界粗暴塞给模型。
- MCP 工具应该是结构化 schema，不应该只是把 `//set`, `//copy`, `//paste` 作为字符串转发。
- 高自由度工具要晚于低自由度工具，且每个高自由度工具都必须有执行边界。
- 视觉能力是辅助判断，不应成为唯一世界真相；真实方块数据仍以 server-side block query 为准。

## P0：沙盒与安全控制

### 评审

这个部分是必须做的，而且应该是 MineAgent 的第一核心。Agentic 编辑最可怕的问题不是“不会建”，而是“一次建错太多、不能撤、还把玩家手工改动混在一起”。如果没有沙盒，后续任何高阶能力都会变成风险放大器。

你提到的“玩家同时使用其他工具导致冲突，多半只能警告异步编辑无法回溯”这个判断基本现实。严格来说，Minecraft 世界不是一个数据库事务系统；如果 agent 编辑后，玩家或其他工具又改了同一批方块，那么完美撤回是不可靠的。MineAgent 应该提供冲突检测和保守撤回，而不是承诺绝对回滚。

### 需要实现的功能

- 编辑范围沙盒：
  - 每个 agent session 必须绑定允许编辑的 region。
  - 支持 cuboid selection，后续支持 polygon/cylinder/sphere region。
  - 所有 edit tool 都必须先检查 region containment。

- 操作预算：
  - max changed blocks。
  - max affected chunks。
  - max execution time。
  - per tick block/chunk budget。
  - 大操作需要 preview 或用户确认。

- Dry run / preview：
  - 在真正写入世界前估算会改多少 blocks、chunks、block entities。
  - 给出风险分类：小改动、中等改动、大规模改动、高风险改动。
  - 对超预算操作拒绝执行或要求人工确认。

- 历史记录：
  - 每个 edit session 记录 operation id、actor、时间、region、工具参数。
  - 保存 before/after block state。
  - 对 block entity 保存 NBT 快照。
  - 支持 undo / redo。
  - 历史记录必须能追溯到具体 agent 工具调用，而不是只记录“改了一片区域”。

- 冲突检测：
  - undo 时对比当前方块是否仍等于 agent 当时写入的 after state。
  - 如果当前状态已经被玩家或其他工具改过，标记 conflict。
  - 默认策略：跳过冲突方块并报告，避免覆盖玩家后续工作。
  - 可选策略：用户确认后强制恢复 before state。

- 中止与恢复：
  - 支持 cancel 当前运行中的大操作。
  - 支持暂停 queue。
  - 支持列出 pending operations。
  - 崩溃或退出后至少能识别未完成 operation，而不是静默遗留半成品。

- 权限与审计：
  - 单机也要保留 actor 概念，因为未来可能有局域网、服务端或多个 agent。
  - 所有 agent 修改写入 audit log。
  - 明确区分玩家手工操作、MineAgent 工具操作、其他 mod/工具造成的变化。

### 第一阶段必须有

- region sandbox。
- max changed blocks。
- dry run。
- operation history。
- undo with conflict warning。
- emergency cancel。

## P1：Minecraft 世界理解能力

### 评审

这个方向也是对的，但要拆成两条线：

1. **符号化世界理解**：什么方块在哪里、区域内有哪些材料、玩家手里有什么、可用库存是什么。
2. **视觉世界理解**：从截图判断视觉效果、角度、遮挡、配色和整体观感。

第一条应该尽快做，因为它可靠、可验证、对 agent 很有用。第二条有价值，但难度明显更高，尤其是你提到的“截图每个像素对应真实方块位置 mapping”。这个能力不是简单截图能解决的，它需要相机矩阵、视线 raycast、深度/遮挡处理，透明方块、流体、粒子、光照、shader 都会让结果变复杂。

所以结论是：**世界查询是 P1；截图是 P1/P2；精确像素到方块映射是 P2/P3，不应作为 MVP。**

### 需要实现的功能

- 区域方块查询：
  - 获取某个 region 内所有 block states。
  - 支持压缩输出：palette + positions，避免给 agent 巨量重复文本。
  - 支持按 block type 聚合统计。
  - 支持采样查询，适合大区域概览。

- 方块搜索：
  - 在 region 内搜索指定 block id 或 tag。
  - 支持搜索 block state 属性，例如朝向、含水、半砖类型。
  - 支持搜索 block entity 类型，例如 chest、sign、spawner。

- 环境摘要：
  - region 尺寸、中心点、边界。
  - 主要材料分布。
  - 空气/实心/透明/流体比例。
  - 地面高度或表面轮廓。
  - 关键结构候选：墙面、平面、空洞、边缘、重复 pattern。

- 玩家状态：
  - 玩家位置、朝向、所在维度。
  - 玩家当前 selection。
  - 主手/副手物品。
  - hotbar 和 inventory 中可用方块。
  - 当前目标方块 raycast。

- 视觉截图：
  - 从玩家当前视角截图。
  - 支持指定角度或围绕区域的固定视角截图。
  - 截图必须附带 metadata：维度、相机位置、yaw/pitch、FOV、时间、目标 region。
  - 截图只作为视觉判断输入，不作为真实方块状态的唯一来源。

- 像素到方块映射：
  - 高级功能，不能承诺第一阶段实现。
  - 理想形式是：给定截图像素或屏幕区域，返回 raycast 命中的 block position、face、距离。
  - 对每个像素做精确 mapping 成本较高，可以先做稀疏采样或用户点击点 mapping。
  - 对透明方块、玻璃、水、树叶、粒子、实体、shader、动态光源要明确标注“不一定可靠”。

- 颜色与方块映射：
  - 建立 block palette：block id、主色、材质类别、透明度、发光、是否自然/建筑/装饰。
  - 颜色不能只用单一 RGB，因为方块纹理、biome tint、光照、方向都会改变视觉效果。
  - 推荐以“候选材料排名”方式返回，而不是唯一答案。

### 第一阶段必须有

- region block query。
- block search。
- player held item / inventory query。
- current target block raycast。
- region material summary。

### 第一阶段不建议强求

- 每个截图像素精确对应真实方块位置。
- 完整视觉审美评价。
- 根据图片自动还原复杂建筑。

## P1/P2：编辑工具与 MCP 接口

### 评审

这个方向也应该写入核心需求。Agent 的优势确实在编程、规划、结构化推理和组合工具调用，而不是像玩家一样一格一格点方块。MineAgent 应该给 agent 一组“低自由度但高语义”的编辑工具，让它能稳定完成建筑任务。

但这里有一个重要边界：不要把 WorldEdit 命令原样暴露成字符串。比如让 agent 发 `"//set stone"` 很方便，但难以做参数校验、权限约束、dry run、历史记录和风险提示。更好的方式是把 WorldEdit 风格能力改成结构化 MCP tools。

### 低自由度编辑工具

这些工具应优先实现，因为它们容易验证、容易限制范围，也适合 agent 组合：

- Selection：
  - create_cuboid_selection
  - select_from_player_wand
  - expand_selection
  - contract_selection
  - shift_selection
  - get_selection_summary

- 基础形体：
  - fill_box
  - fill_hollow_box
  - fill_sphere
  - fill_hollow_sphere
  - fill_cylinder
  - fill_cone
  - fill_plane
  - draw_line
  - draw_curve

- 替换与混合：
  - replace_blocks
  - percentage_mix_fill
  - masked_fill
  - gradient_fill
  - palette_fill

- Clipboard：
  - copy_region
  - paste_clipboard
  - rotate_clipboard
  - flip_clipboard
  - stack_clipboard

- 建筑修复：
  - fill_holes
  - smooth_surface
  - thicken_surface
  - outline_region
  - build_walls
  - cap_openings

- 查询结合编辑：
  - find_and_replace_material。
  - detect_flat_surface_then_place。
  - trace_line_of_sight_then_build。
  - place_from_inventory_palette。

### 高自由度编辑工具

这些工具很强，但必须晚一点做：

- Formula / `//gen` 风格生成：
  - 允许表达式生成体素结构。
  - 必须限制 region、时间、内存、函数集合。
  - 表达式不能直接访问 world mutation，只能返回是否放置或返回 block choice。
  - 需要 dry run 估算。

- Procedural builder：
  - 输入参数生成墙、楼梯、穹顶、拱门、桥、屋顶、窗格、柱廊。
  - 这些比自由 `//gen` 更适合建筑师和 agent。

- Scripted operation：
  - 可以考虑提供受限 DSL。
  - 不建议早期允许 agent 运行任意 Java/JS/Python 风格代码直接控制世界。

### MCP 工具设计要求

- 每个 tool 都必须有：
  - `session_id`
  - `region` 或 `selection_id`
  - `dry_run`
  - `max_changes`
  - `side_effect_policy`
  - `history_policy`
  - `conflict_policy`

- 每个 tool 返回：
  - changed block count。
  - affected chunk count。
  - skipped block count。
  - conflict count。
  - warnings。
  - operation id。
  - undo availability。

- 对 agent 友好的错误：
  - 不只返回 failed。
  - 要告诉 agent 是越界、超预算、材料不存在、表达式非法、库存不足，还是冲突。

### 第一阶段必须有

- fill_box。
- replace_blocks。
- fill_sphere / fill_cylinder。
- draw_line。
- copy/paste/rotate/flip。
- percentage_mix_fill。
- magic-wand style selection。
- dry-run-first execution model。

## 逐项严苛漏洞评审

这一节按原始需求逐条拆解。每一条都先判断是否采纳，再列至少 3 个漏洞或失败模式。这里的“漏洞”不一定是安全漏洞，也包括产品承诺过度、数据不一致、回滚不可靠、agent 误用和 Minecraft 架构限制。

### 1. 沙盒：限制 agent 编辑范围

结论：必须采纳，P0。没有沙盒就不应该开放 agent 编辑能力。

主要漏洞：

- 范围定义可能不完整。只限制 block position 不够，流体、红石、邻居更新、树叶 decay、重力方块、方块实体加载、实体碰撞都可能把影响扩散到 region 外。
- 维度和坐标系容易出错。同一组坐标在 Overworld、Nether、End 或自定义维度里含义不同；agent 如果只拿到 x/y/z，没有 dimension，就可能改错世界。
- 沙盒可能被组合工具绕过。单个工具看似在范围内，但 copy、rotate、paste、stack、expand、line extrapolate 组合后可能把最终写入推到范围外。
- 选择范围和实际写入范围可能不一致。球体、线段、曲线、形态学膨胀、平滑、补洞工具都有计算边界，dry run 和 execute 若用不同算法会导致越界。
- 用户可见沙盒和真实沙盒可能不同步。客户端 selection 轮廓、服务端 region、agent session region 如果状态不一致，会造成“我以为只授权了这里”的信任问题。

必须补的验收条件：

- 每个 edit tool 在执行前和执行中都做 containment check。
- tool 返回实际触达的 bounding box 和 affected chunks。
- side effect 可能越界时必须报告，例如 fluid、neighbor update、lighting、entity。

### 2. 对大规模操作做安全保护

结论：必须采纳，P0，但不能只用“方块数量”当安全标准。

主要漏洞：

- block count 不能代表真实成本。1 万个普通石头和 1 万个带 NBT 的箱子、告示牌、红石、光源、流体，性能成本完全不同。
- chunk count 也不够。跨很多 chunk 的稀疏编辑和集中在少量 chunk 的 section 替换，瓶颈不同；lighting、packet、保存、heightmap 都有不同成本模型。
- dry run 估算可能不等于实际执行。随机填充、mask、`//gen` 表达式、依赖当前世界状态的工具，如果 dry run 和执行之间世界变化，结果会偏离。
- 取消操作会留下半成品。大操作如果跨 tick 执行，cancel 后必须能说明哪些部分已经完成，不能只说 cancelled。
- 安全预算可能被多次小操作绕过。agent 可以连续提交 100 个“安全的小操作”，总效果仍然是大规模破坏。

必须补的验收条件：

- 预算至少包括 block、chunk、block entity、lighting risk、estimated tick cost、operation chain total。
- 每个 agent session 需要累计预算，不只是单次 tool 预算。
- cancel 后必须返回 partial operation id 和已完成范围。

### 3. 历史编辑记录追溯和撤回

结论：必须采纳，P0，但只能承诺“有冲突检测的保守撤回”，不能承诺数据库级事务回滚。

主要漏洞：

- 撤回会覆盖玩家后续劳动。如果 undo 直接写回 before state，玩家或其他工具在 agent 之后做的修改会被误删。
- block entity 难以完整恢复。箱子库存、告示牌文本、命令方块、刷怪笼、装饰罐、banner 图案、modded block entity 都需要 NBT 和版本兼容。
- 世界副作用不一定可逆。流体扩散、树叶 decay、红石触发、实体移动、掉落物生成、方块更新产生的间接变化很难纳入同一个 undo。
- 历史记录体积可能爆炸。大型建筑操作保存 before/after state 会迅速吃内存和磁盘，尤其有大量 NBT 时。
- 版本和 registry 变化会破坏历史。未来 Minecraft 或 mod 更新后，历史里的 block id/state 可能无法解析。

必须补的验收条件：

- undo 前逐块检查 current == recorded after，冲突默认跳过。
- 历史记录保存 operation manifest、palette、seed、tool version、Minecraft version。
- block entity、biome、entity side effects 分级记录，不要假装都能完美恢复。

### 4. 玩家同时使用其他工具导致冲突

结论：必须采纳为风险模型。不能只靠警告，需要锁、检测和报告。

主要漏洞：

- 没有 ownership。Minecraft 世界方块本身没有“谁正在编辑”的锁，玩家、WorldEdit、其他 mod、命令方块都可能同时改同一区域。
- 冲突可能不可见。如果另一个工具把方块改成和 agent after state 一样，简单比较 current state 无法知道曾经发生过外部编辑。
- 异步操作时间窗口长。agent 大操作跨多个 tick，玩家可能在中间进入施工区，导致后半段覆盖玩家刚放的方块。
- 其他工具的副作用也会混入历史。例如玩家放水、红石触发、树生长、爆炸、实体破坏可能改变 agent region 内外状态。
- 只在 undo 时警告太晚。用户真正需要的是执行中就知道该区域被外部修改了。

必须补的验收条件：

- 支持 soft lock / lease：agent 编辑期间提示玩家该区域正在施工。
- 执行中采样检测 region 是否被外部改动。
- operation report 必须区分 written、skipped、conflicted、externally changed。

### 5. 了解“什么方块在哪”

结论：必须采纳，P1。它是 agent 的基本世界感知。

主要漏洞：

- 数据量会爆炸。一个 100x100x100 region 就是 100 万个方块，不能直接塞给模型。
- 查询可能加载未加载 chunk。为了“了解世界”而强行加载或生成 chunk，会造成卡顿、存档膨胀或意外探索。
- block state 比 block id 更复杂。楼梯朝向、半砖上下、水含量、红石电量、雪层厚度、门上下半部分都不能只用 `minecraft:xxx` 表示。
- block entity 信息不在普通 block state 里。只读方块 id 会漏掉箱子内容、告示牌文字、讲台书、命令方块命令。
- 查询结果可能过期。agent 查询后到执行前，玩家或世界 tick 已经改变了区域。

必须补的验收条件：

- 默认返回压缩摘要：palette、counts、bounding boxes、samples。
- 大体积完整查询需要用户确认或分页。
- 每个 query result 带 snapshot time / world tick / dimension / loaded status。

### 6. 了解视觉效果和“看起来怎么样”

结论：采纳，但不能作为 P0，也不能替代真实 block query。

主要漏洞：

- 视觉效果依赖客户端状态。resource pack、shader、FOV、亮度设置、biome tint、时间、天气、动态光都会改变观感。
- 截图和世界数据可能不同步。客户端可能还没收到最新 chunk update，或者渲染帧显示的是上一 tick 状态。
- agent 的审美判断不稳定。模型可能把风格、比例、材质协调性说得很自信，但没有可验证标准。
- 遮挡会误导判断。一个截图只能看到外表，看不到墙后、地下、内部结构。
- UI、手、粒子、实体、雾效会污染截图，影响视觉推理。

必须补的验收条件：

- 视觉分析必须附带 camera metadata 和截图时间。
- 视觉结论只作为 advisory，不得直接作为 edit truth。
- 关键编辑前仍要用 block query 验证目标区域。

### 7. 特定角度截图

结论：采纳为 P1/P2。对建筑审美有价值，但实现要避免干扰玩家。

主要漏洞：

- 相机控制会干扰玩家。如果为了截图强行移动玩家视角，体验很差，也可能导致玩家掉落、受伤或误操作。
- chunk 可能未渲染完成。截图时目标区域还没加载或还在 rebuild mesh，会得到空洞、低质量或错误画面。
- 固定角度并不一定覆盖问题。建筑缺陷可能在背面、顶部、内部或特定光照下才出现。
- 单机暂停、菜单、debug overlay、mod UI 可能进入截图。
- 不同分辨率和 FOV 会影响 agent 对比例和细节的判断。

必须补的验收条件：

- 截图工具应优先使用非侵入式 camera mode 或临时 spectator-like view，而不是直接劫持玩家。
- 截图结果需要标记 chunks ready / not ready。
- 支持多角度 preset：front、back、left、right、top、isometric。

### 8. 搜索特定方块在空间中的位置

结论：采纳，P1。对 agent 定位材料、结构和错误很重要。

主要漏洞：

- exact block id 搜索不够。用户可能想找“所有木头”“所有透明方块”“所有光源”，需要 tag/category 支持。
- 搜索 block state 容易漏。只找 `oak_stairs` 不区分朝向，会无法发现方向错误。
- 搜索范围过大时会卡顿。全世界搜索不现实，必须限制 loaded chunks 或指定 region。
- 缓存索引会过期。若维护空间索引，玩家和其他 mod 修改后必须 invalidation。
- modded blocks 和未来版本 block id 需要 registry-aware，不要硬编码。

必须补的验收条件：

- 搜索必须要求 region 或 loaded-chunk scope。
- 支持 id、tag、category、state predicate。
- 返回数量上限和分页。

### 9. 截图每个像素对应真实方块位置

结论：采纳为长期研究型功能，P3。不能作为基础能力承诺。

主要漏洞：

- 一个像素可能对应多个东西。玻璃、水、树叶、半透明方块、实体、粒子、手持物、云雾都可能叠在同一像素上。
- 没有深度信息很难精确映射。普通截图只有颜色，没有 depth buffer；raycast 只能给中心射线或采样射线的第一个碰撞。
- 方块模型不都是完整立方体。楼梯、栅栏、花、牌子、按钮、红石线、门、trapdoor 的视觉几何和 block position 不一一对应。
- resource pack 和 shader 会改变边缘、透明度和后处理，像素级映射会失真。
- 每像素 raycast 成本很高。1080p 就是 200 多万条射线，不适合频繁给 agent 调用。

必须补的验收条件：

- 第一阶段只做“点选像素到 raycast block”，不要承诺全图 dense mapping。
- 返回 confidence 和遮挡/透明警告。
- 需要记录 camera matrix、FOV、viewport、projection 参数。

### 10. 颜色和方块之间的映射

结论：采纳，P2。对 palette 建议有用，但不能做成单一答案。

主要漏洞：

- 同一方块颜色不固定。草、树叶、水、铜、红石灯、发光方块会受 biome、状态、光照、时间影响。
- 一个方块纹理有多种颜色。用平均色会让书架、矿石、砖块、木纹、玻璃等材质失去特征。
- resource pack 会改变所有颜色。默认材质下的映射不能代表玩家实际看到的画面。
- 颜色相似不等于建筑风格相似。石英、白混凝土、雪、白羊毛视觉用途完全不同。
- 生存模式库存会限制材料选择。agent 推荐了颜色匹配方块，但玩家可能没有。

必须补的验收条件：

- 返回候选列表和理由，不返回唯一 block。
- palette 条目包含颜色、纹理类别、透明/发光/自然/建筑标签。
- 颜色匹配要可选择 default texture 或 current client texture mode。

### 11. 获取世界中某个范围内的方块

结论：采纳，P1，但必须默认压缩、分页和带 scope。

主要漏洞：

- 完整 dump 太大。agent 不需要每个空气方块逐个列出，输出会超 token，也会拖慢游戏。
- 读取过程中世界可能变化。跨 tick 扫描大 region 得到的是混合时间点快照。
- 未加载 chunk 的处理很危险。是跳过、报错、加载，还是生成，需要明确策略。
- NBT、biome、light、entity 不在普通方块列表里。只返回 block state 会让 agent 对区域理解不完整。
- 压缩摘要可能丢失结构细节。只给 counts 会看不到门窗、轴线、重复 pattern。

必须补的验收条件：

- 提供三档输出：summary、palette+RLE、full paged。
- 明确 loaded chunk policy。
- 大 region 查询返回 snapshot consistency 等级。

### 12. 知道玩家手持和物品栏方块

结论：采纳，P1。它能让 agent 更贴近玩家当前材料和意图。

主要漏洞：

- 客户端和服务端 inventory 可能短暂不同步。必须以服务端状态为准。
- 物品不等于可放置方块。水桶、刷怪蛋、方块实体物品、工具、modded item 都有特殊语义。
- NBT 和损耗重要。带内容的 shulker box、命名物品、损坏工具、filled map 不能只看 item id。
- 创造模式和生存模式策略不同。创造模式可以推荐任意材料，生存模式要尊重库存和权限。
- 自动消耗物品会造成玩家不信任。agent 如果未经确认消耗珍贵材料，体验会很差。

必须补的验收条件：

- 区分 available for suggestion 和 available for consumption。
- 生存模式默认不自动消耗高价值或 NBT 物品。
- inventory query 返回 item id、count、NBT summary、placeable status。

### 13. 在沙盒范围内修改 Minecraft 世界

结论：采纳，P0/P1。它是 MineAgent 的执行核心。

主要漏洞：

- 写入范围内不代表影响范围内。邻居更新、光照、流体、红石、实体碰撞可能影响范围外。
- 当前世界状态可能和计划状态不同。agent 规划时看到的结构和执行时的结构不一致，会导致错误覆盖。
- 修改顺序影响结果。门、床、双高植物、楼梯、水、沙子、红石、支撑方块都可能因为顺序不同得到不同结果。
- block entity 写入需要主线程安全和 NBT 校验。错误 NBT 可能 crash 或导致数据损坏。
- 客户端同步是独立问题。服务端写成功不代表玩家立刻看到正确画面。

必须补的验收条件：

- 所有修改走统一 EditTransaction。
- 每个 transaction 有 side_effect_policy。
- 执行后返回 verify result：intended、actual、mismatch、needs repair。

### 14. 提供 WorldEdit 已有能力的 MCP 版

结论：采纳，但必须是结构化 API，不是命令字符串代理。

主要漏洞：

- 字符串命令难以审计。`//paste -a -o` 之类 flags 很容易绕过统一预算和 history。
- WorldEdit 语义不一定适合 agent。人类命令偏短，agent tool 需要明确 schema、返回结构化错误和 dry run。
- WorldEdit 工具之间的边界不清。copy/paste/rotate/stack/mask/history 如果散落成命令，很难统一 sandbox。
- 参数默认值危险。WorldEdit 里很多命令依赖玩家位置、朝向、clipboard origin；agent 如果没显式传参会出现意外。
- 命令兼容会限制 MineAgent 自己的设计。为了像 WorldEdit 而像 WorldEdit，可能牺牲 agent-friendly tool contract。

必须补的验收条件：

- 每个 MCP tool 必须有明确输入 schema 和输出 schema。
- 禁止 agent 直接提交 raw WorldEdit command，除非是 debug-only 且人工确认。
- 所有工具共享预算、历史、冲突、sandbox 中间件。

### 15. 低自由度工具：球体、方体、旋转、复制粘贴、连线、平面、补洞、魔棒选择

结论：采纳，P1。它们是 agent 最应该先用的能力。

主要漏洞：

- 几何定义有大量边界歧义。球体半径是否包含边界、方体坐标是否 inclusive、平面厚度是多少、线段如何栅格化，都需要固定。
- 旋转和粘贴容易越界。旋转后的 bounding box 可能比原 selection 大，clipboard origin 和 pivot 如果不明确会放错位置。
- 补洞和魔棒选择语义模糊。什么算洞、连通规则是 6 邻接还是 26 邻接、是否穿过玻璃/水/空气，都需要定义。
- 复制粘贴涉及 block entity 和实体。是否复制箱子内容、画、盔甲架、item frame、实体，必须明确。
- 低自由度不等于低风险。一个 fill_box 也可以清空整座山，必须仍走预算和确认。

必须补的验收条件：

- 每个几何工具定义坐标规则、pivot、inclusive/exclusive、connectivity。
- 每个 transform 先 dry run 新 bounding box。
- clipboard 必须声明是否包含 block entity、entity、biome。

### 16. 百分比混合填充

结论：采纳，P1。对建筑材质很实用，但要做成确定性工具。

主要漏洞：

- 随机性会破坏复现。没有 seed，history、preview、实际执行、redo 可能结果不一致。
- 百分比在小区域里不稳定。10 个方块里 33%/33%/34% 的结果会很粗糙，agent 可能误判美观。
- 均匀随机不一定好看。建筑材质通常需要噪声、团簇、渐变、边缘权重，而不是每个方块独立随机。
- 生存模式库存可能不足。70% 石头、30% 安山岩不代表玩家有足够材料。
- mask 与混合顺序影响结果。先 mask 后抽样和先抽样后 mask 的分布不同。

必须补的验收条件：

- 每次混合必须记录 seed。
- 支持 distribution mode：uniform、noise、gradient、clustered。
- dry run 返回预计材料消耗和实际比例。

### 17. 高自由度编辑，尤其是 `//gen` 风格生成

结论：采纳为 P3。它非常适合 agent，但也是最高风险工具之一。

主要漏洞：

- 表达式可能造成计算 DoS。复杂三角函数、递归、噪声、多层采样会让一个小 region 也很慢。
- 表达式沙盒可能被绕过。如果允许通用脚本，文件、网络、反射、线程、类加载都可能成为安全问题。
- 结果很难预估。表达式依赖坐标、随机数、世界状态、邻域采样时，dry run 成本接近实际执行。
- agent 容易写出数学上漂亮但建筑上不可用的结构。悬空、薄片、噪点、不可进入空间、过密细节都很常见。
- 错误表达式可能生成极端 block entity 或更新风险。比如大量光源、流体、红石、下落方块。

必须补的验收条件：

- 表达式语言必须是受限 DSL，不是任意宿主语言。
- 禁止表达式直接写世界，只能返回 block choice 或 mask result。
- 必须限制函数、循环、时间、内存、随机 seed、world query 半径。

## 新增的 3 个必要需求

下面 3 个不是你原始清单里明确提出的，但从 agentic Minecraft 编辑的风险看，应该作为核心需求加入。

### A. Capability 权限与人工审批模型

需求：每个 agent session 必须有 capability token，明确它能调用哪些工具、能改多大范围、是否允许消耗库存、是否允许高风险 block、是否需要玩家确认。

为什么必须有：

- 不同 agent 任务风险不同。修补墙面和生成 200 米城堡不应该拥有同样权限。
- 未来可能有多个 agent、局域网玩家、服务端权限和自动化任务。
- 没有 capability，所有安全都只能靠工具内部自觉，长期一定会漏。

最低验收：

- 工具分 risk level：read-only、preview-only、small-edit、large-edit、experimental。
- 高风险工具默认需要 human approval。
- 每次审批绑定 operation manifest，agent 不能审批后偷偷换参数。

### B. 执行后验证与修复报告

需求：每次编辑后必须做 verify pass，对比“计划写入结果”和“世界实际结果”，并输出 mismatch、skipped、side-effect warnings、repair suggestions。

为什么必须有：

- Minecraft 写入可能失败：越界、chunk 未加载、block 不可放置、block entity NBT 被拒绝、其他工具并发修改。
- Agent 需要反馈循环，否则它无法知道建筑是否真的完成。
- 用户需要知道“看似执行成功”背后有没有漏放、冲突或需要 relight/neighbor repair。

最低验收：

- 每个 edit operation 返回 verify summary。
- 支持 `verify_operation(operation_id)`。
- 对 mismatch 提供可选 repair tool，但 repair 仍需经过 sandbox 和预算。

### C. 可复现 Operation Manifest

需求：每个 agent 编辑都生成可复现 manifest，记录工具名、参数、selection、palette、随机 seed、版本、输入摘要、dry run 结果和执行结果。

为什么必须有：

- 没有 manifest，历史记录只能“撤回”，不能“解释为什么这么建”。
- agent 出错时，需要复盘是模型计划错、工具实现错，还是世界状态变化导致。
- 后续做分享、重放、协作、测试、bug report 都依赖可复现记录。

最低验收：

- manifest 使用稳定 JSON schema。
- 记录 Minecraft version、MineAgent version、mapping/versioned registry 信息。
- 随机工具必须记录 seed，clipboard/selection 必须记录 origin 和 transform。

## 功能优先级

### P0：没有就不能安全接 agent

- Region sandbox。
- Operation budget。
- Dry run。
- History journal。
- Undo with conflict detection。
- Emergency cancel。
- Structured MCP tool schema。

### P1：agent 能真正开始辅助建筑

- Region block query。
- Block search。
- Player/inventory query。
- Basic edit tools：box、sphere、cylinder、line、replace、copy/paste。
- Percentage mix fill。
- Selection tools。
- Operation audit log。

### P2：让 agent 更像建筑助手

- Visual screenshots with camera metadata。
- Sparse pixel/raycast mapping。
- Material palette and color-to-block candidates。
- Surface detection。
- Hole filling and smoothing。
- Procedural building components。
- Better clipboard transforms。

### P3：高风险高收益

- Formula / `//gen` style generation。
- Dense pixel-to-block mapping。
- Section/chunk-level fast placement backend。
- Advanced relight/side-effect batching。
- Multi-agent collaboration and merge/conflict tooling。

## 被采纳但需要修正的想法

- “沙盒 + 历史追溯 + 撤回”：采纳，且作为 P0。修正点是不要承诺完美异步撤回，只承诺带冲突检测的保守 undo。
- “agent 需要知道方块在哪、视觉效果如何”：采纳。修正点是先做真实 block query，再做截图；视觉不能替代世界数据。
- “截图每个像素对应真实方块位置”：采纳为长期高级功能。修正点是第一阶段只做 raycast point mapping 或稀疏 mapping。
- “颜色和方块映射”：采纳。修正点是返回候选材料和置信度，不做唯一映射。
- “获取范围内方块、玩家手持和库存”：采纳，且应尽早实现。
- “提供 WorldEdit 风格编辑能力的 MCP 版”：采纳。修正点是结构化 tool，不是字符串命令转发。
- “提供 `//gen` 这种高自由度编辑”：采纳为 P3。修正点是必须有表达式沙盒、预算和 dry run。

## 明确不建议第一阶段做的事

- 让 agent 直接执行任意 WorldEdit 字符串命令。
- 让 agent 直接运行任意代码修改世界。
- 没有 dry run 就执行大规模编辑。
- 没有 region sandbox 就提供编辑工具。
- 把截图当成真实世界状态。
- 承诺跨玩家/跨工具/异步修改后的完美撤回。
- 第一阶段就追求 FAWE-style section replacement。

## 推荐的 MVP

最小可用版本应该是一个“安全、可查询、可撤销的 agentic WorldEdit 子集”：

1. 玩家创建或确认 sandbox region。
2. Agent 查询 region 摘要、材料分布、玩家库存、目标方块。
3. Agent 发起 dry run 的结构化 edit tool。
4. MineAgent 返回预估影响和风险。
5. 玩家或策略允许后执行。
6. 所有修改写入 operation history。
7. 用户可以 undo；若发生外部修改，给出 conflict report。

这个 MVP 不炫，但它是后面所有高级能力的地基。等这个闭环稳定后，再上截图、视觉评估、procedural components、`//gen` 风格表达式和更快的 chunk backend。
