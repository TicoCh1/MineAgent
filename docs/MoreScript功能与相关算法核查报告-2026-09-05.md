# MoreScript 功能与相关算法核查报告

核查日期：2026-09-05。仓库：[TangciSC/MoreScript](https://github.com/TangciSC/MoreScript)。

本次以实时获取的 `main` 分支源码为主，并另外读取 `mc/1.21.10` 分支的版本配置、模组元数据及形状模板定义。网页检索缓存仍展示较旧的 Lua API README；实时 README 已增加形状生成、建模、模型导入及版本分支说明，本文以实时源码为准。

仅进行了静态源码检查，没有安装、编译或运行 MoreScript，也没有向 MineAgent 接入代码或修改开发 scope。以下“已实现”表示存在可追踪的代码路径，不等于已经验证游戏运行效果。

## 1. 最重要的发现

MoreScript 是 Axiom 编辑器的附属模组，客户端实际注册了四个工具：`RunTool`、`ModellingTool`、`ShapeTool`、`ImportTool`。除了扩展 Lua，它还包含 Rust 原生几何拟合引擎。[工具注册入口](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/client/MoreScriptClient.java)

**它确实实现了“几何转非完整方块组合”的核心步骤。** 这补充了前一份开源调查的缺口：此前没有找到经源码确认的合适实现，而这个仓库能够根据目标几何，在多种预设方块形状之间自动选择。因此应该将它列为第二类需求的重点候选，而不是仅当作脚本插件。

不过，它不是任意 Minecraft 方块模型的通用搜索器：当前几何候选没有栅栏或漏斗；配色仍以贴图均值为基础；墙、楼梯等最终状态在游戏邻居更新后的稳定性，以及用户指定的 2:1 构造效果，仍需实测。

## 2. 实际功能清单

### Lua 脚本与运行工具

- 画笔、单点、多控制点三种执行模式。
- 支持拖动控制点、执行时传入控制点数组，以及预览相关交互。
- 方块修改先进入暂存区域，再通过 Axiom 的区域修改接口提交。
- 可传入当前坐标、迭代索引、玩家位置和朝向、活动方块，以及方块名称表。
- 模块导入、通配符导入和控制台/聊天输出。

源码直接注册的函数名去重后为 **70 个**，这是静态统计，不包含 Lua 标准库。功能包括：

| 类别 | 代表能力 |
| --- | --- |
| 世界查询 | 读取方块、完整状态、最高非空气高度、固体判断、标签判断。 |
| 方块状态 | 读写单个或多个属性，列出允许属性，邻居查询，同类型方块六向连通搜索。 |
| 楼梯辅助 | `inferStairState` 根据周围同类方块布置推断部分形态和朝向。 |
| 光照 | 综合光照、方块光照、天空光照。 |
| 颜色 | RGB 打包/解包，HSL/HSV 转换，方块代表色与近色查询。 |
| 数学与变换 | 插值、映射、限制范围、角度转换、距离、轴向旋转、朝向向量。 |
| 编辑 | 填补空隙、侵蚀暴露区域、泛洪填充。 |
| 程序纹理 | Perlin、Simplex、Worley、Voronoi、分形、湍流、山脊、域扭曲、旋度及其他命名噪声接口。 |

`inferStairState` 是基于局部邻居布置的规则函数，不能等同于通用几何优化器；真正的几何匹配在 Rust 模块中。另外，`isSelected()` 当前直接返回 `true`，并非真实选区检查。[脚本内置接口](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/exec/ScriptBuiltins.java)、[方块分析接口](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/api/block/BlockApi.java)、[运行工具](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/RunTool.java)

### 内置脚本编辑器

包含脚本文件浏览、新建、编辑、保存、保存全部、自动保存、导入检查、输出控制台，以及与脚本工具同步的相关逻辑。脚本目录为 `config/morescript/scripts/`。没有据此认定其具备完整 IDE 的调试器、语言服务器或智能补全。[IDE 源码](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/ide/MoreScriptIDE.java)

### 形状生成器

源码分派到 12 类形状：球、盒体、八面体、圆柱、超球体、超圆柱、胶囊、管、棱锥、二十面体、环、圆锥/截锥相关形状。支持对应参数调整，以及旋转、轴向拉伸、空心厚度、分段等控制；具体可用参数随形状而异。

可以显示线框、调整位置与形状，并将结果交给非完整方块拟合引擎。不是仅画出视觉网格。[ShapeTool 源码](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/ShapeTool.java)

### 控制点建模

提供凸包、多点曲面、三角带、三角扇、双线性曲面、Catmull–Rom 曲面和 Bézier 曲面模式。支持控制点编辑、曲面细分与厚度设置，以及实时线框预览。建模结果最终可转换为方块结构。[ModellingTool 源码](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/ModellingTool.java)

### OBJ 模型导入

从 `config/morescript/models/` 读取 OBJ，解析顶点、面、UV、MTL 材质中的 `Kd` 和 `map_Kd`。可以调整位置、缩放/轴向拉伸和旋转，预览线框，再生成方块结构。

纹理着色会寻找相关三角面，通过重心坐标取得 UV/材质颜色，再匹配方块。当前没有发现 GLB、FBX 等格式的相应导入器；不能把 OBJ 支持扩大为任意模型格式支持。[ImportTool](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/ImportTool.java)、[OBJ 解析器](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/ObjParser.java)、[颜色采样器](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/shared/MeshColorSampler.java)

## 3. 非完整方块拟合：支持范围和算法

Java 与 Rust 共享一套 **70 种形状模板**，不是 70 种材质，也不是所有可能的原版 blockstate：

| 形状类别 | 模板数 | 状态范围 |
| --- | ---: | --- |
| 整块 | 1 | 完整立方体。 |
| 半砖 | 2 | 上、下半砖。 |
| 楼梯 | 24 | 直形、内角、外角的不同朝向和半部组合。 |
| 活板门 | 6 | 水平上/下，以及竖向状态。 |
| 伸出活塞底座 | 6 | 六个朝向。 |
| 墙 | 15 | 预设连接臂组合；不是所有合法墙状态。 |
| 玻璃板 | 15 | 预设连接方向组合。 |
| 阳光探测器 | 1 | 薄矮模型。 |

当前没有 fence 或 hopper 的独立候选模板。普通脚本可以操作其他方块 ID，不代表几何拟合器就能利用那些方块的实际几何。[模板定义](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/shared/VoxelBlockStates.java)

引擎实现了三类入口：一般网格体素化、多边形挤出、带厚度曲面。其主要过程是：

1. 将候选世界格子分类为空气、内部和边界；内部采用整块处理。
2. 在边界格子内采样目标几何的占据情况。
3. 比较开启的形状模板与目标的重合度，对伸出目标之外的体积施加惩罚。
4. 在得分接近时进一步细化，代码包含每轴 16、32、64 的采样等级。
5. 返回方块位置、模板类型和填充比例，再映射到实际方块状态。

关键基础分数为 `3 × inside − 2 × total`，其中 `inside` 是候选形状与目标的采样重合量，`total` 是候选形状的采样体积；随后还有方向相关的惩罚修正。墙是否参与也受到局部表面方向条件影响。实现使用三维前缀和、BVH/凸体判定和 Rayon 并行等手段。[Rust 几何引擎](https://github.com/TangciSC/MoreScript/blob/main/rust/voxel_lib/src/lib.rs)

因此，它已经超出“整块体素化后统一替换材质”的层次，是与你的第二类需求直接相关的实际实现。但核查的流程主要按格子独立选模板，没有发现对相邻输出状态进行全局联合优化或完整的邻居更新后验证闭环。性能数字和具体拟合质量未实测。

对于“2:1 斜面用墙与整块交替”，源码具备尝试产生这种组合的基础能力，但本次没有运行该输入，不能承诺它会生成指定模式，或所有坡向都得到同样好的结果。

## 4. 配色功能：两套路径不能混为一谈

### Lua 路径使用 Axiom 的颜色索引

`getBlockRGB` 调用 Axiom 的 `BlockColourMap.getLab`，再转换回 RGB；`findClosestBlockToRGB` 转到 Lab 后调用 Axiom 的近邻查询。这些是对 Axiom 现有能力的接口封装，不能仅根据 MoreScript 源码推断 Axiom 色卡的全部覆盖与采样质量。[调用源码](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/exec/ScriptBuiltins.java)

### OBJ 配色使用自己的色卡和形状/颜色权重

`BlockColorPalette` 遍历注册方块，筛选合适的默认整块状态；排除非完整碰撞形状与方块实体，并提供流体、玻璃和发光方块的可配置过滤。

代表色来自方块模型的粒子贴图，对不透明程度足够的像素求平均。它不是按多个视角渲染完整方块模型，也没有在这条路径中计算轮廓覆盖、纹理分布或设计语义。

源码的 `OklabColor` 包含 sRGB 线性化、矩阵变换和立方根步骤，结构符合标准 Oklab 转换，而不是之前部分项目中的简单加权差值近似。[色卡](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/shared/BlockColorPalette.java)、[Oklab 实现](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/shared/OklabColor.java)

楼梯、半砖、墙通过原版材料家族关联到基材颜色。也就是说，它可以保留楼梯形状并寻找近色的楼梯材料，但并没有独立测量该楼梯状态的实际外观。活板门、活塞、玻璃板及阳光探测器不在这一材料家族近色替换接口中。

`TextureColorResolver` 比较两个方向：保留几何模板并选择近色材料家族，或者改成颜色更接近的整块。可调权重决定更偏形状还是颜色。这个机制是已实现的有用功能，但不是把所有材质、状态和相邻格子一起做全局最优搜索。[形状/颜色决策源码](https://github.com/TangciSC/MoreScript/blob/main/src/client/java/com/morescript/tools/shared/TextureColorResolver.java)

## 5. 版本、依赖与需要实测的限制

- `main` 配置为 Minecraft 1.21.4，模组版本 `1.1.1-beta`。实际存在 `mc/1.21.10` 分支，该分支配置 Minecraft 1.21.10、Fabric API `0.138.4+1.21.10`、Loader `0.19.3`，元数据覆盖 1.21.9–1.21.10。分支存在不等于本次已验证兼容运行。[1.21.10 配置](https://github.com/TangciSC/MoreScript/blob/mc/1.21.10/gradle.properties)
- 工具、界面、区域修改和部分颜色查询直接使用 Axiom API；不是一个可以脱离 Axiom 直接使用的独立编辑器。
- 几何引擎通过 JNI 调用 Rust 原生库。构建脚本要求 Cargo 编译，并打包当前构建环境产生的原生库；没有进行各平台运行验证。[构建配置](https://github.com/TangciSC/MoreScript/blob/main/build.gradle)
- 仓库许可文件明确为 GPL-3.0-or-later。GitHub 元数据识别为 `Other`，不能因此误判没有开源许可证。[许可证](https://github.com/TangciSC/MoreScript/blob/main/LICENSE.txt)
- 墙模板显式指定连接臂并设置 `up=false`，活塞模板使用伸出状态。这些结果在正常连接、红石和邻居更新后的表现应作为游戏测试重点，不宜仅凭模板存在就认定稳定。
- 噪声函数有实际代码，但函数名不能替代算法质量验证。例如命名为 `blue_noise` 的实现是邻近哈希特征点的距离响应；本次没有验证它具备严格蓝噪声频谱性质。[对应实现](https://github.com/TangciSC/MoreScript/blob/main/rust/noise_lib/src/noise/spectral/blue.rs)

## 6. 对前面两个需求的重新判断

| 需求 | MoreScript 的实际匹配程度 |
| --- | --- |
| 方块与 RGB 关联 | 有，两条实现路径；一条依赖 Axiom，一条自行构建贴图均值色卡。 |
| 楼梯、半砖、墙的配色 | 有材料家族关联和保留形状的近色替换，但不独立测量每个状态的视觉效果。 |
| 栅栏、漏斗等全面覆盖 | 几何候选未覆盖，自己的配色色卡也不是全面非完整方块视觉索引。 |
| 按实际视觉效果排序分类 | 部分相关：有正确结构的 Oklab 转换及形状/颜色权衡；没有确认多视角渲染、纹理语义、背景覆盖等完整机制。 |
| 小型几何自动使用非完整方块 | 有关键实现，值得重点测试。 |
| 2:1 墙/整块交替的具体效果 | 有相关候选及几何匹配基础，尚未实测确认输出。 |
| 邻居耦合后的稳定通用拟合 | 没有确认完整实现。 |

相比上一轮候选，MoreScript 对第二类需求更直接、更值得深入。若要与朋友算法比较，应重点对照：70 模板之外的覆盖、实际游戏状态稳定性、小尺寸斜面/曲面的多视角效果，以及在相同运行预算下的结果。第一类则仍需明确朋友算法是否超出了贴图均值与颜色距离。
