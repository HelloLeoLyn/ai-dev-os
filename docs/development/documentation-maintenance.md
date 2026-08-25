# 文档维护（Documentation Maintenance）

## 规则

1. 代码修改必须同步更新权威文档（docs/），否则视为未完成。
2. 每个主题只有一个权威入口（docs/README.md 索引为准）。
3. 与当前主链冲突的文档：改写或移入 docs/archive/ 并加
   `HISTORICAL — NOT AN IMPLEMENTATION SOURCE` 标记。
4. 不保留两套架构说明；归档文档不得作为实现依据。
5. 文档一致性检查（每次文档变更后执行）：
   - 文档类名与源码一致（grep 校验）
   - API 与 Controller 一致（RequestMapping/方法）
   - 状态枚举一致（TaskStatus/PlanRunStatus/StepRunStatus/ExecutionRecord.status）
   - 配置键一致（aidevos.*）
   - 启动命令、端口、profile 一致
   - UI 与后端流程一致
   - 所有内部链接有效
   - 不包含任何密钥片段
   - 不宣称旧栈仍可执行
   - 不把 targeted 测试写成 runtime E2E
6. 新文档必须登记到 docs/README.md 索引。
