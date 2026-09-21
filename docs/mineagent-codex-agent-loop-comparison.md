# MineAgent 与 Codex Agent Loop 对照分析

本文基于 MineAgent 当前实现、`git-reference` 中的 Ponderer / mcp-agent / GitHub MCP server 参考实现，以及 OpenAI 文章《深入解析 Codex 智能体循环》（2026-01-23）：https://openai.com/zh-Hans-CN/index/unrolling-the-codex-agent-loop/

## 1. 参考实现是否每轮重发 system prompt

### MineAgent 当前实现

结论：是。MineAgent 每次 provider request 都会带系统级提示，但 OpenAI 和 Claude 的上下文承载方式不同。

- OpenAI Responses provider 每次 `next(...)` 都设置 `instructions = AgentSystemPrompt.TEXT`，并且在第二轮以后同时带 `previous_response_id`，只把新的 tool result / capture image 放进 `input`。相关代码：`mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/OpenAiResponsesProvider.java:31-74`。
- Claude provider 每次 `next(...)` 都设置 `system = AgentSystemPrompt.TEXT`，并发送本地累积的 `conversation.claudeMessages()`。相关代码：`mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/ClaudeMessagesProvider.java:38-73`。

这不是 OpenAI 强制要求的唯一形态，而是 MineAgent 为了保持安全规则、工具使用规则和视觉反馈规则稳定而采取的实现方式。对 OpenAI Responses API 来说，`previous_response_id` 已经提供了服务端上下文衔接；继续带 `instructions` 属于显式稳定前缀。

### Ponderer 的 AI 生成 Ponder 实现

结论：Ponderer 每次 LLM 请求都带 system prompt，但它不是 MineAgent/Codex 这种持续工具调用 agent loop。

Ponderer 的 `AiSceneGenerator` 是两段式生成：

- Pass 1：用 `buildOutlineSystemPrompt(...)` 生成场景 outline。
- Pass 2：用 `buildSystemPrompt(...)` 生成完整 JSON；JSON parse 失败时再重试一次。

相关代码：`git-reference/Ponderer/Common/src/main/java/com/nododiiiii/ponderer/ai/AiSceneGenerator.java:162-227`。Provider 层每次请求都会把传入的 `systemPrompt` 放进请求体：

- OpenAI-compatible Chat Completions：把 system prompt 作为 `role = system` 的第一条 message，见 `git-reference/Ponderer/Common/src/main/java/com/nododiiiii/ponderer/ai/OpenAiCompatProvider.java:25-38`。
- Anthropic Messages：把 system prompt 放进 top-level `system`，见 `git-reference/Ponderer/Common/src/main/java/com/nododiiiii/ponderer/ai/AnthropicProvider.java:25-31`。

所以它“每次请求都发 system prompt”，但不涉及“工具结果回来后继续下一轮”的 agent loop；它更像一次生成任务内的多次普通 LLM 调用。

### mcp-agent 参考实现

结论：mcp-agent 的普通工具循环也会在每次模型 API call 中携带系统指令，但具体机制随 provider 不同。

- OpenAI Chat Completions 路径：第一次构造 messages 时，如果 history 为空，会把 system prompt 插到 messages 开头；随后同一个 `generate(...)` 循环里每次 API call 都发送完整 `messages`，里面包含这条 system message。工具调用结果追加到 `messages` 后继续下一次采样。相关代码：`git-reference/mcp-agent/src/mcp_agent/workflows/llm/augmented_llm_openai.py:203-220`、`261-381`。
- Anthropic 路径：每次 iteration 都构造 `arguments`，其中包含完整 `messages`、tools，并在存在 system 时设置 `arguments["system"]`。相关代码：`git-reference/mcp-agent/src/mcp_agent/workflows/llm/augmented_llm_anthropic.py:251-260`、`280-381`。
- mcp-agent 默认 `use_history = True`，会把历史 message 纳入后续 generate 请求。相关代码：`git-reference/mcp-agent/src/mcp_agent/workflows/llm/augmented_llm.py:130-153`。

与 MineAgent OpenAI provider 的不同点是：mcp-agent Chat Completions 路径通常发送本地完整 message history；MineAgent OpenAI provider 使用 Responses API 的 `previous_response_id`，只发送增量 input。

### GitHub MCP server

结论：GitHub MCP server 本身不调用模型，所以“每轮是否重发 system prompt”不是它负责的事情。

它是 MCP 工具服务器，主要负责暴露 GitHub tools/resources/prompts 和 server instructions。它会根据启用的 toolsets 生成 server instructions，见 `git-reference/github-mcp-server/pkg/inventory/instructions.go:8-42` 与 `git-reference/github-mcp-server/pkg/inventory/builder.go:250-252`。这些 instructions 最终如何进入模型上下文、是否每轮重复发送，取决于宿主 agent/client，而不是 GitHub MCP server。

## 2. Codex Agent Loop 的关键设计点

OpenAI 文章把 Codex loop 描述为：用户输入进入 agent，agent 构建 prompt，请模型推理；模型要么给最终助手消息，要么发起工具调用；agent 执行工具，把结果追加进上下文，再进入下一次推理，直到模型停止调用工具。

文章里对 MineAgent 最有参考价值的点有五个：

1. Prompt 由角色化项目组成，优先级大致是 system / developer / user / assistant。
2. Codex 把 `instructions`、`tools`、`input` 分开传给 Responses API；工具既包括内置 shell/plan，也包括 MCP tools。
3. Codex 会把沙盒权限、审批模式、AGENTS/project docs、环境上下文等作为独立 input 项目组织，而不是都揉进一个大 prompt。
4. Codex 非常重视 prompt caching：静态指令和工具定义放在前面，动态内容追加在后面；工具列表顺序变化、模型变化、沙盒配置变化都会破坏缓存。
5. Codex 有上下文窗口管理和 compaction：当上下文超过阈值时，把旧对话压缩成较小的可继续状态。

## 3. MineAgent 与 Codex Loop 的主要差异

### 3.1 任务域不同

Codex 的工具世界是本地软件工程环境：文件、shell、git、测试、MCP server。主要风险是文件系统破坏、命令执行、网络和凭据泄露。

MineAgent 的工具世界是 Minecraft 世界状态：方块编辑、几何生成、复制粘贴、undo/redo、视觉截图、raycast、sandbox。主要风险是越界编辑、客户端看到的世界不同步、视觉反馈不足、一次世界编辑过重导致卡顿。

MineAgent 做得正确的一点是：provider adapter 不能直接改世界，所有写操作必须经过 tool registry 和 server-thread execution path。这个安全边界比单纯 prompt 约束更可靠。

### 3.2 上下文承载方式不同

Codex 的文章强调“完整历史会纳入下一轮提示”，同时借助 Responses API、prompt caching 和 compaction 控制成本。

MineAgent 当前分两种：

- OpenAI：使用 `previous_response_id` 续接上下文，只发送新的 tool result 和截图输入。
- Claude：本地维护并重发 `conversation.claudeMessages()`。

潜在问题是：Claude 路径会随着 tool result、截图说明、模型文本不断膨胀；OpenAI 路径虽然轻一些，但 MineAgent 还没有显式 compaction 策略，也没有稳定的“世界状态摘要”替代早期大量观察。

### 3.3 工具循环粒度不同

Codex 的工具循环以软件任务为中心：可以多次 shell/read/edit/test，工具结果自然成为下一次采样依据。Codex 还把计划更新作为工具，让用户和模型共享当前任务状态。

MineAgent 的工具循环有更强的物理反馈约束：每批 counted operations 后必须插入 capture，执行前做 batch validation，编辑后等客户端 sync，再进行 capture/query。相关代码在 `mineagent-1.21.10/src/main/java/com/tico/mineagent/agent/AgentRuntime.java:292-394` 和 `459-503`。

这个设计适合 Minecraft，因为“模型以为改了”和“玩家实际看到”之间有渲染/网络延迟。Codex 的 shell 输出是同步文本，MineAgent 的视觉反馈不是。

### 3.4 工具 schema 稳定性不同

Codex 明确把工具稳定顺序视为 prompt cache 命中前提。文章还提到 MCP 工具动态变化会导致缓存未命中。

MineAgent 的 tool registry 目前每次 provider request 都会传 tools。只要 registry 顺序和 schema 稳定，缓存友好；如果之后加入动态工具、动态 schema、按状态启停工具，就会伤害缓存，也可能让模型策略漂移。

### 3.5 终止与恢复不同

Codex 的一轮用户请求可能包含很多模型推理和工具调用；结束时总有一条助手消息交还控制权。Codex 还支持长对话后的上下文压缩与继续。

MineAgent 当前 run loop 在模型无 tool call 时结束；每 64 个 tool-loop step 要 UI continuation approval；日志写 JSONL。它有很好的审计基础，但还不是“可恢复的长期构建任务”：崩溃、断线、模型上下文过长后，缺少一份可重新喂给模型的 compact run state。

## 4. Codex 做得好的地方

### 4.1 把安全与环境作为显式上下文层

Codex 不只靠 system prompt；它把 sandbox 权限、approval policy、cwd/shell、project docs 都变成明确上下文项目。这样模型知道边界，runtime 也能执行边界。

MineAgent 可以学习这一点，把当前 sandbox、权限、可写范围、坐标约束、捕获规则、已知 palette/geometry 规则拆成更结构化的上下文层，而不是只依赖一个长 `AgentSystemPrompt.TEXT`。

### 4.2 重视 prompt caching 的工程细节

Codex 的一个重要经验是：静态内容必须保持完全相同的前缀，工具顺序也要稳定。对 agent 来说，缓存不是小优化，而是长任务能否顺滑运行的基础设施。

MineAgent 后续如果工具越来越多、palette 越来越大，要避免把大量动态状态放在 system/instructions 或 tools schema 里。动态内容应作为末尾 user/tool result 增量追加。

### 4.3 有上下文压缩策略

Codex 不假设上下文无限。它在超过阈值时 compact，把旧对话变成可继续的小状态。

MineAgent 很需要同类机制，尤其是建筑任务会天然变成长程任务：几十轮截图、几百个工具结果、undo/redo 历史和用户审美偏好都会挤占上下文。

### 4.4 工具结果是 loop 的一等公民

Codex 的 loop 简洁但关键：工具结果追加回上下文，模型基于真实观察继续。这点 MineAgent 已经在做，而且 Minecraft 里尤其重要。

MineAgent 下一步应把 tool result 的“可供模型使用的信息密度”做高：不要只返回 changed/skipped，也要返回 clipped bounds、实际影响范围、材料统计、capture 文件标签、可能的视觉问题提示。

### 4.5 用户可见计划与进度

Codex 有 plan 工具和持续进度反馈，让用户能看见 agent 正在做什么、是否卡住、下一步是什么。

MineAgent 现在已经实现了同类机制：内置 OpenAI/Claude host 会向模型提供 `mineagent_update_plan`，模型可维护一个用户可读的 `construction plan state`，客户端右侧 `Progress` 区域会显示 `pending`、`in_progress`、`completed` 状态。这个工具是 host-side 状态工具，不进入外部 MCP `tools/list`。

## 5. MineAgent 的潜在优化方向

### 5.1 建立 MineAgent run state / compact state

增加一个结构化 run state，定期由 runtime 或模型维护，内容包括：

- 用户目标和审美约束。
- sandbox bounds、anchors、mask、palette preferences。
- 当前建筑阶段、已完成区域、待办区域。
- 最近一次或最近几次关键视觉 capture 的摘要。
- 最近失败的工具调用及原因。
- undo/redo 历史摘要。

当 provider context 接近阈值时，用 compact state 替代早期大量 tool result 和截图说明。OpenAI 可参考 Responses compact 思路；Claude 路径可以先做本地摘要压缩。

### 5.2 拆分静态 prompt 与动态 world context

保持 `AgentSystemPrompt.TEXT` 尽量稳定，只放长期规则。动态内容作为单独上下文输入：

- 当前 sandbox 状态。
- 当前 biome / lighting / dimension。
- 当前 palette 文件版本。
- 当前 camera/capture labels。
- 当前用户修改过的约束。

这样既利于 prompt caching，也降低“为了更新一个动态值而改变整段 system prompt”的风险。

### 5.3 固定 tool schema 与工具顺序

MineAgent 应保证工具列表顺序稳定，工具 schema 不因当前状态频繁变化。状态变化用工具返回错误或上下文消息表达，而不是把工具加入/移出 registry。

例如 sandbox 未设置时，不要隐藏 edit tools；让工具返回“requires complete sandbox”。这对模型学习和缓存都更友好。

### 5.4 plan/status 工具已落地

`mineagent_update_plan` 已作为内置 host tool 实现，让模型在大任务里显式维护：

- 当前阶段。
- 下一批编辑目标。
- 需要观察的问题。
- 材料/颜色决策。
- 风险和未完成项。

这不是为了替代 tool calls，而是为了给用户和后续模型轮次一个稳定的任务脚手架。它不属于外部 MCP primitive，也不算世界编辑、查询或 capture；外部 Codex/Claude host 应使用自己的原生计划 UI。

### 5.5 改进视觉反馈策略

MineAgent 已经有“初始 8 方向 isometric capture”和“编辑后 capture cadence”。可进一步优化：

- 在 tool result 中返回 capture 的视角、bbox、投影方式、文件标签。
- 对大范围编辑自动建议或触发多视角 capture。
- 让模型在继续编辑前输出简短 self-review 结构，例如 `observed`, `issue`, `next_edit_intent`。
- 保留最近 N 张高价值截图，旧截图只保留摘要和文件索引。

### 5.6 区分审批、安全和性能限流

用户已经明确希望去掉“一次编辑候选方块数量上限”，只要在 sandbox 内就审批通过。后续可以把限制分成三层：

- 安全边界：sandbox hard clip，不能取消。
- 交互审批：长程任务每隔若干 step 暂停确认，可以保留。
- 性能保护：不是拒绝，而是分 tick 执行、进度上报、可取消。

这样不会因为估算算法误判而阻止合理建造，同时仍能保护游戏主线程。

### 5.7 引入 token / image budget 可观测性

MineAgent 日志已经记录 provider request/response，是很好的基础。建议再做聚合统计：

- 每轮 input/output tokens。
- 每轮工具 JSON 大小。
- 每轮图片数量和近似大小。
- 当前上下文预算状态。
- 触发 compact 的原因。

这会让“为什么模型变慢/变贵/忘记早期要求”可以被诊断。

## 6. 优先级建议

短期优先：

1. 固定 tool order/schema，避免未来动态工具破坏缓存。
2. 把当前 world/sandbox/palette context 从 system prompt 中拆出来，作为动态 input。
3. 持续打磨已实现的结构化 plan/status 工具，让长建筑任务更可见、可恢复。
4. 为 Claude 路径增加最简单的 history compaction：保留 system、用户目标、compact state、最近 tool/capture。

中期优先：

1. 建立正式 run state，写入 JSONL 并可用于恢复。
2. 对大编辑改为分 tick 执行和可取消进度，而不是预估拒绝。
3. 对 capture 做预算管理和摘要索引。
4. 将 provider request 日志里的 token/capture/工具调用统计做成汇总报告。

长期方向：

1. 类 Codex 的上下文压缩和恢复能力。
2. 类 Codex 的稳定分层 prompt 架构。
3. 面向建筑任务的多阶段 planner + executor loop：规划、材料选择、粗建、细节、视觉审查、修正。
4. 把 palette/color/geometry 知识作为可查询资料和少量高价值上下文，而不是每轮塞进大 prompt。

## 7. 一句话结论

Ponderer、mcp-agent、MineAgent 都倾向于在每次模型请求中显式携带系统级指令，只是上下文承载方式不同；GitHub MCP server 不负责模型请求。Codex 最值得 MineAgent 学的不是“每轮发不发 system prompt”这个表面问题，而是稳定 prompt 前缀、工具 schema 稳定、动态上下文追加、上下文压缩、计划可见和 runtime 安全边界这些 agent loop 工程纪律。
