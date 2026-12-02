# read-plan 与技能脚本回放

[English](skill-replay.en.md) · [模型延时对照](model-delay.md)

这项基准在原有逐步、run、read-plan、task 四条路线之外，增加先学习一次、再用
`run {skill, params}` 执行同一任务的 replay 路线。固定沿用延时实验的24题，只有
预先排除的 `login-code-refused-handoff` 不在集合内。编不出脚本、回放偏离或目标
未完成的题仍保留，不按运行结果筛成一个全成功题集。

## 两遍如何执行

第一遍把每次主请求的思考时间统一设为2000 ms，再使用现有
`PhonePlanRequests.batch(..., BenchmarkPlanStrategy.READS_AND_ACTIONS)` 分组。每条请求经过生产 Core、原生解释器、
原门禁和同一脚本设备。原有响应检查、迁移顺序和最终目标继续执行。

实际 RUN 的 plan、result 和 trace 游标进入 `PhoneSkillRuns`；任务收尾后，先检查
生产流程要求的 `planCoverageComplete`，再调用 `PhoneSkillScriptCompiler.compilePrepared`。
RUN 外的动作不能被几个成功片段掩盖；拒绝原因保留在报告中。编译参数按实际训练
输入与最终脚本的参数引用对应，不从未来屏幕、目标答案或旧元素编号制造脚本。

第二遍新建设备、任务、时钟和门禁状态。只把编译出的脚本及参数带过去，经过真实
`PhoneSkillStore.putDraft/accept` 保存，再调用生产 `run {skill,params}`。技能说明
元数据与接受操作是合成测试前置；这不代表自然语言提案、用户接受界面或完整自动
学习过程已经测过。应用版本和签名在该夹具中未知，不声称覆盖版本变更校验。

动作覆盖、编译成功、脚本完成与原目标通过分别记录。中间读屏不一定增加动作
trace，因此不能只凭覆盖完整或最后一屏宣称所有原检查点均已通过。

偏离位置取首次回放的原生 `stopped_at`，保留首次 outcome。该位置不证明失败动作
尚未发生；测试控制器不能据此重发结果不明的写操作。实际交回后的主模型请求另计，
恢复成功也不改写首次回放的失败记录。未能证明原目标完成的行保持失败。
当前恢复控制器至多执行一次公开 `screen`，不重试写操作；结果只覆盖这项只读恢复策略。

## 计数和时间

这里只执行 B 组：主模型2000 ms、快模型设置500 ms，不运行57点矩阵。read-plan
和 replay 都走主模型与原生工具；没有调用快档的路径记录实际零次，不能把500 ms
配置值当作已经发生过一次快档请求。

| 指标 | 口径 |
|---|---|
| 主模型请求 | 实际执行的脚本请求，包括必要的准备、核验及交回后请求；非真实provider POST |
| 下发字符 | 实际返回给模型的工具正文UTF-16长度；不含未发送的内部步骤、技能文件、网络包装或token |
| 总时长 | 该遍设备夹具逻辑钟的实际推进 |
| 六段时间 | 主模型、快模型、读屏、派发、设备等待、人工等待；另列未分配，并核对总和 |
| 回放成功 | 首次脚本及相应原目标检查的结果；与恢复后最终目标分开 |
| 恢复请求 | 首次偏离之后实际新增的主模型请求；未执行或未知保留空值 |

训练成本与第二遍成本分别展示。编译与保存脚本的宿主耗时未测，不进入六段逻辑账，
也不将其写成零。这里不报告真实设备延迟、模型网络耗时、token收益或摊销次数。
宿主CPU与文件IO（包括回放时查询和读取脚本）均不推进这只逻辑钟。
提前中止的训练只在原始记录中保留已执行前缀，完整计数和时间为空。失败回放行若有
已知时长，它表示失败尝试及已经发生的恢复成本，不表示完成整题的耗时。

## 执行入口

在独立 [Phone delay benchmark 工作流](../../.github/workflows/phone-delay-benchmark.yml)
选择 `measurement=replay` 和需要测试的 ref。它先取得真实 Gradle Test classpath，
再只运行这项 B 组对照，不编译 Dart worker，不执行旧矩阵。普通 `ci.yml` 没有增加
这项测量；新的 Kotlin main 位于测试源中，正常编译不会自动执行它。

已有本次 Gradle runtime JSON 时，也可以从同一 checkout 执行：

```sh
python3 tooling/phone_task_benchmark/replay.py \
  --native-classpath /path/to/gradle-runtime.json \
  --out /path/to/new-replay-results
```

运行器核对 runtime 的 source head/tree 与当前 checkout，不提供手工挑选生产类的
standalone 回退。输出包括原始训练／编译／回放记录、逐题 `cases.tsv`、中文
`summary.md`、来源与命令回执。全部24行保留；另列明确名单的可编译子集，该子集的
失败回放也不删除。只有同一子集两边全部目标通过且时间完整，才给出总时长差。

## 实际结果

**NOT_RUN。** 当前仅完成接入实现与报告逻辑检查；尚无此入口的实际 B 组结果。
待取得固定源码的执行产物后，在此填入 read-plan 对比 replay 的逐题表、编译覆盖、
偏离与恢复请求，并引用对应运行。此前 c700 或5004的普通基准数字不替代本次执行。
