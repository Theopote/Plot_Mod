# Plot Bridge Designer — Codex 连续开发启动指令

日期：2026-12-17  
主规范：`Plot_Bridge_Designer_Complete_Development_v2.0.md`  
跟踪模板：`Plot_Bridge_Designer_Development_Tracker.md`  
仓库：https://github.com/Theopote/Plot_Mod

## 使用方法

将这三份文件放入本地仓库的 `docs/bridge/`，把下面执行指令整体交给 Codex。主规范是产品、算法、架构及验收的唯一任务合同，跟踪模板用于记录进度，不用反复让 ChatGPT 审查每个小阶段。

## 指令（直接执行，不要只回复计划）

你是 Plot_Mod 资深 Java / Fabric / ImGui 工程师。用户授权你完成整个 Bridge Designer 的剩余开发。请完整阅读 docs/bridge/Plot_Bridge_Designer_Complete_Development_v2.0.md、对应 Tracker 及现有 AGENTS.md/桥梁阶段文档，并在真实仓库中实施。

1. 先核查 HEAD 和未提交修改。文档基准是 master 630b08ff0c71ec53e0b9b9b5d7818dafb8690e54，已到 Phase 1.3A.3.2B.3A（挖方生命周期集成，用户侧冻结）。若仓库更靠后，先对照当前实现更新任务矩阵，不回退、重复造轮子或覆盖用户修改。
2. 执行主规范 R0–R10：基线 → 挖方安全闭环 → 完整梁桥与横断面 → 曲线/纵断面/跨径 → 拱/刚构 → 桁架 → 斜拉 → 悬索 → 栈桥/廊桥/附属/预设 → 道路协作 → 全量质量与交付。
3. 每个工作包完成生产代码、相关测试、证据记录与回归后，自动进入下一包。不用等待我或 ChatGPT 逐阶段验收。每个阶段以实际行为为门槛，不以测试数或类数为完成标准。不要因为旧阶段的历史停止线就结束此次任务。
4. 保护唯一正式 BridgePlacementPlan、世界准入、依赖施工批次、Ghost、共享 scheduler/History/Recovery、项目身份和旧数据。禁止破坏原道路、建筑、电力、图案、土方插件，禁止删除旧测试或跳过 guard。
5. 不能因为此次允许全部开发而提前解除挖方/道路接管的安全冻结。完整实现、真实 GameTest/异步生命周期/客户端验收和最终发布确认分开；条件缺失保持实际生产拒绝，继续独立任务。无 GUI 或依赖环境无法运行时，真实记录 BLOCKED/NOT RUN，不能报告 PASS。
6. 如果 Codex 的单次运行长度受限，先保存已验证修改、状态表和下一任务，结束在完整的工作包边界。下次按 `BRIDGE_DEVELOPMENT_STATUS.md` 中最先未关闭且无阻塞的任务续作，不重新从 Phase 0 开始，也不声称尚未完成的任务已完成。
7. 最终运行 Gradle 定向与全量 test/build、runServerSmoke、runGameTest、适用 benchmark、git diff --check。根据主规范交付 as-built 架构、预设目录、用户教程、测试和基准报告、最终验收与 BRIDGE_FINAL_REVIEW_HANDOFF.md。提交/推送/合并和发布遵循用户明确授权，不自行执行破坏性 git 操作。
8. 开发全部完成后返回最终状态、HEAD、关键文件及测试证据，列出必要真机和安全门禁。我会将完成后的 GitHub 最新仓库交给 ChatGPT 做一次全面的独立复核。不要自动发布。

现在开始实际检查仓库并实施 R0；不要只复述本指令或重新写另一份开发计划。
