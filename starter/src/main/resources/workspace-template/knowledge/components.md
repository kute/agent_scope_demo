# AgentScope Java 2.0.5 组件清单

## 核心组件

| 组件 | 说明 |
| - | - |
| 智能体（Agent） | `ReActAgent` / `HarnessAgent`，负责推理-行动循环 |
| 消息与事件（Message & Event） | `Msg` / `ContentBlock` 负责通信，`AgentEvent` 负责流式事件 |
| Middleware | 五个钩子：`onAgent` / `onReasoning` / `onActing` / `onModelCall` / `onSystemPrompt` |
| Model | `pom` 引入模型扩展模块，通过 `provider:model` 或显式 Builder 创建 |
| Permission System | 规则 + 模式 + 内置检查，产出 ALLOW / DENY / ASK |
| Tool | `@Tool` 反射工具或继承 `ToolBase`，由 `Toolkit` 统一注册 |
| 上下文与 AgentState | 无状态引擎 + `RuntimeContext` + `AgentStateStore` 自动持久化 |

## Harness 能力

Harness 架构、上下文压缩、工作区、记忆、文件系统、沙箱、子 Agent、技能、计划模式、Channel。
