# 领域知识（KNOWLEDGE.md）

本文件会完整注入系统提示词；`knowledge/` 目录下的其他文件只会把路径清单提供给模型，
由模型在需要时通过 `read_file` / `grep_files` / `glob_files` 按需读取。

## 核心概念速查

- **HarnessAgent**：对 `ReActAgent` 的薄封装，叠加工作区、长期记忆、上下文压缩、子 Agent、技能、计划模式、沙箱与 Channel。
- **AgentState**：按 `(userId, sessionId)` 隔离的运行时状态，保存在 `AgentStateStore` 中（默认位于 `~/.agentscope/state/<agentId>/`）。
- **RuntimeContext**：单次调用内的上下文，承载 `userId`、`sessionId` 和自定义属性，不持久化。
- **Workspace**：Agent 的"事实来源"，包含 `AGENTS.md`、`MEMORY.md`、`knowledge/`、`skills/`、`subagents/`、`tools.json` 等。
