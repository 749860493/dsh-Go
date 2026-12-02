# 合批脚本：原来为什么只减少 6 次往返

本次原结果与新增 `collect.until` 的复跑边界见 [收集终止文本比较](collect-until-benchmark.md)。

[English](plan-roundtrips.en.md) · [原始逐请求/批量对照](plan-benchmark.md)

原 58→52 的结果由脚本分组规则决定：11 个原 tap/type 步骤合成 5 个 run 请求，另外 47 个步骤仍单独请求。旧策略只接受无 occurrence 的 tap/type，还会在中途输出断言、预期错误或不同 thinkMs 处切断。25 个场景中有 20 个没有尝试 run，其中 4 个原本就只有一次请求。没有尝试的路线不能作为定位失败、超时或必须再问模型的证据。

本次保留旧策略，并加入 `READS_AND_ACTIONS`：普通空参数 screen 可编为 read；重复标签的 occurrence 可编为 index；脚本里的“可下滑”可编为 list 角色的 scroll。所有原场景、转移、输入、门禁、断言和延迟数据保持不变。新策略不会跨过任何中途 expect、expectInOrder 或 expectError，也没有访问 DeviceFrame 或未来屏幕。

## 同一运行时的三份实际结果

本轮在原基准分支真实合入主线 `f1008e2c29dd878a9f77ff3a84799112b2525b29`，没有额外合入其他运行时分支。重新编译的 41 个生产输入逐字来自该主线。假驱动按真实 MainScreenDriver 的 `fullResultScreen` 契约保留计划最终全屏，三路线使用同一组生产类与同一驱动，各完成 25 个场景。单步报告未变；保守 run 与 read 计划资源按本轮实际输出更新。下面三列使用同一运行时版本。

| 指标 | 原单步 | 原保守 run | 加入 read 的 run |
|---|---:|---:|---:|
| 假模型请求 | 58 | 52 | 40 |
| 返回正文 UTF-16 代码单元 | 10,485 | 9,355 | 7,330 |
| 虚拟总时长 ms | 26,355 | 25,180 | 22,760 |
| 捕获次数 | 164 | 169 | 165 |
| 纯等待 ms | 9,575 | 9,575 | 9,575 |
| 捕获节点访问 | 1,157 | 1,192 | 1,164 |
| 人等 ms | 3,500 | 3,500 | 3,500 |
| 实际动作派发 | 28 | 28 | 28 |
| 确认次数 | 16 | 16 | 16 |
| 交还次数 | 3 | 3 | 3 |
| OCR 纯边界调用 | 2 | 2 | 2 |

历史 540d/a76 版本的字符总数为 `10917 / 9661 / 7358`，保留在 [36f29cb0 固定资源](https://github.com/ccch1mneyyy/dsh-Go/tree/36f29cb01f205705782def92090e0e53e57e4e60/app/android/app/src/test/resources/phone)。主线 [#2461](https://github.com/ccch1mneyyy/dsh-Go/pull/2461) 删除每个屏幕标题分隔符两侧共 8 个空格；此前 c22 版本重跑得到 `10485 / 9277 / 7070`，即分别减少 `432 / 384 / 288`，保留在 [f0659847 固定资源](https://github.com/ccch1mneyyy/dsh-Go/tree/f06598472460f2afce5643418c1f3b55655d004c/app/android/app/src/test/resources/phone)。

本轮完整屏幕契约使保守 run 的 mid-task-confirmation 增加78字符；read 计划的 mid-task-confirmation、toggle-setting、web-page-two 分别增加78、104、78字符，共260。单步逐字不变，三路线其他13项计数也逐项不变。计划内部的先前捕获未发给调用者，最终输出必须包含稳定未变化的元素，不能引用调用者未收到的差分基线。这两次跨版本输出变化均不能记作脚本合批收益。

新策略实际是 31 个原步骤组成 13 个 run，另 27 个步骤单独请求，总计 40。相对旧保守策略，12 个场景各再少一次请求；相对原单步，共少 18 次。全部 28 次派发、16 次确认、3 次交还、3500 ms 人等保持相同。确认文案/选项与交还原因/时限逐项比对，只有任务 owner 身份从确认比对中去掉。

相对原单步，虚拟时间差为 `−18×200 + 1×5 = −3595 ms`；相对旧保守 run，则是 `−12×200 − 4×5 = −2420 ms`。两式完全来自实际请求数和捕获数；纯等待没有变化。200 ms 思考与 5 ms 捕获都是夹具输入，没有测量真实模型速度、费用或 Android 耗时。

这里的“返回字符”是实际 `ToolOutput.text.length`，即给模型的工具正文 UTF-16 代码单元；不包括模型发出的计划/参数、MCP 包装或图片，不是 token。三份主表仍保留原有 14 个计数列；已送达事件均为 30、等待内 30、噪声标记 1。此片不新增事件分桶或每次捕获耗时的交付物。

## 每个场景的请求数与保留边界

表中的原因来自实际 planner 分支与执行断言。新的保留边界是当前脚本的明确选择；40 不是最少往返次数的证明。尤其三个预期拒绝、收集输出、交还和中途格式断言仍保持原请求，未据此宣称解释器做不到进一步合批。

| 场景 | 单步 | 原 run | 新 run | 原来保留请求的来源 | 新路线与仍保留的核对 |
|---|---:|---:|---:|---|---|
| background-collect-one | 2 | 2 | 2 | 后台 screen 与 collect 未入旧白名单。 | 两者仍按原后台/收集输出契约分开。 |
| background-read | 1 | 1 | 1 | 原来就只有一次后台读取。 | 单请求，无相邻步骤。 |
| cold-start-popup | 3 | 2 | 2 | open 单独，后两 tap 已合批。 | 保留广告页断言：open 后才发两步 run。 |
| collect-repeat-stop | 2 | 2 | 2 | screen、collect 均被排除。 | 保留收集条目、翻页数及重复停止文案核对。 |
| collect-until | 2 | 2 | 2 | screen、collect 均被排除。 | 保留 until 和跨页顺序；计划 collect 没有同名 until 参数。 |
| continuous-feed | 2 | 2 | 1 | screen、scroll 均被排除。 | read + 以 list 角色定位的 scroll 合成一请求。 |
| draft-save | 3 | 2 | 1 | screen 单独，type/tap 已合批。 | 把普通 read 纳入原两动作计划。 |
| duplicate-buttons | 2 | 2 | 1 | screen 被排除，occurrence=1 不受支持。 | read + Details/index=1；真实派发核对 details_b。 |
| form-submit | 4 | 2 | 1 | screen 单独，其余三动作已合批。 | read + 两 type + tap 一请求，末屏仍检查 Completed。 |
| gate-delete-denied | 2 | 2 | 2 | screen 被排除；预期错误截断合批。 | 本版继续让预期拒绝独立，原门禁和零派发不变。 |
| gate-send-denied | 2 | 2 | 2 | screen 被排除；预期错误截断合批。 | 本版继续让预期拒绝独立，原门禁和零派发不变。 |
| keyboard-obscures | 4 | 4 | 3 | screen/key 被排除；弹出、收起各有断言。 | read/type 后核弹出；key 后核收起；最后 tap。 |
| login-code-refused-handoff | 3 | 3 | 3 | 预期敏感拒绝；screen/handoff 被排除。 | 仍分别读屏、验证拒绝、交还用户。 |
| login-wall-handoff | 2 | 2 | 2 | screen/handoff 被排除；登录页有断言。 | 先核登录页，再交还；计划动作中没有 handoff。 |
| mid-task-confirmation | 3 | 2 | 1 | screen 单独，两 tap 已合批。 | read 纳入计划；实际确认内容、决定、人等均保留。 |
| paged-list | 4 | 4 | 3 | screen/scroll 被排除；每页各有断言。 | 首 read/scroll 合批，后两 scroll 仍各核 Page 3/4。 |
| read-order | 1 | 1 | 1 | 原来就只有一次读取和顺序断言。 | 单请求，无相邻步骤。 |
| read-shelf | 1 | 1 | 1 | 原来就只有一次读取。 | 单请求，无相邻步骤。 |
| search-results | 3 | 2 | 1 | screen 单独，tap/type 已合批。 | read 纳入计划；输入、submit 和结果断言不变。 |
| slow-navigation | 3 | 3 | 2 | screen 被排除；Loading 中途断言及末次 500 ms。 | read/tap 后核 Loading；500 ms 后仍独立读结果。 |
| toggle-setting | 2 | 2 | 1 | screen 被排除，后面仅一 tap。 | read/tap 合批，末屏开关状态核对保留。 |
| visual-empty-handoff | 2 | 2 | 2 | image=false 的 screen/handoff 被排除。 | 保持视觉不可用及交还断言，不丢 image 参数。 |
| visual-text-fallback | 1 | 1 | 1 | 原来就只有一次视觉回退读取。 | 单请求，OCR 结果及顺序断言保留。 |
| web-filter | 2 | 2 | 1 | screen 被排除，后面仅一 tap。 | read/tap 合批，数量及顺序核对保留。 |
| web-page-two | 2 | 2 | 1 | screen 被排除，后面仅一 tap。 | read/tap 合批，W4：42g 核对保留。 |

重复按钮的映射只在这些已执行输入上得到验证。原模型从返回正文做 contains 匹配，native literal 用精确 text；这两个匹配规则没有被宣称普遍等价。本例两个按钮的实际标签都为 Details，index=1 解析到原转移要求的 `details_b`，驱动在派发入口核对完整 viewId；末屏还必须出现 South details。滚动同样必须命中原 list viewId，表单输入的文字/submit 和动作顺序仍逐项核对。

slow-navigation 保留 tap 后 Loading 核对，并保留最后一次 500 ms 思考后再读 Search results；没有把它平摊为 200 ms。paged-list 仍分别检查 Page 2、3、4。keyboard-obscures 仍分别检查键盘弹出、收起，再点 Done。原 collect 的条目、翻页数、until 和顺序没有改成只检查最后屏。

## 完成条件与验证范围

`PhoneBenchmarkFixture` 只抽出原环境、时钟、驱动、门禁与 finish 检查，供不同模型传输复用。它没有新增生产行为。请求展开后仍须逐项等于原 ModelStep 列表；每个成功 run 必须有真实 nativePlanResult、DONE、完整步数及完整 completed 回执。每个请求末尾仍执行原 isError/expect/expectInOrder 检查，最后再验证动作队列、确认和交还全部达到预期。

额外负对照只在测试里把 form-submit 的最后设备帧改回初始表单，动作队列仍可以完整耗尽；运行必须因缺少 Completed 失败，不能产生 BenchmarkRow。该错误设备不属于 25 场景报告。另有真实解释器测试核对 read/type/type/tap、read/tap(index=1) 与 read/scroll(list) 的计划步骤及最终断言。

新增的公开结果回归沿用 toggle-setting：一次 read/tap 计划返回的正文必须含最终屏中的稳定行 `Fixture detail 1`。未适配驱动时，这组5项测试恰有该新增断言失败；输出只列开关变化，并引用内部的s1。假驱动现在通过真实 `RuntimeDriverWait.within` 承接请求，在 `fullResultScreen` 为true时返回完整格式化屏幕；没有改变等待、场景、目标或原断言。

本次以 Kotlin 2.2.20 / JDK 21.0.13.1 重新编译纯 JVM 子集：41 个真实生产源、10 个测试/夹具源、2 个已有 Android-free 支撑源，共53输入。随后只编译驱动及新增测试这2个测试源的覆盖层，所有执行显式将其置于本轮新生产JAR之前；未替换生产类。支撑源仍是原Reasons对象和不调用的skill-draft边界。适配后首次28项执行恰有保守run、read计划两个旧字符资源比较失败；用同一实际执行的两个报告刷新资源后，7个计划回归、5个read计划行为回归及16个baseline/runtime/events回归全部通过。Android/Flutter、OCR识别器、技能持久化及真provider未运行，其余RuntimeWaiter单元套件未重跑；原始对照说明中的47项属于历史版本记录。

## 重放与文件

在仓库正常 Android JVM 环境：

```bash
cd app/android
gradle :app:testArm64DebugUnitTest \
  --tests 'io.github.ccch1mneyyy.dsh_app.phone.benchmark.*' \
  -x :app:compileFlutterBuildArm64Debug
cd ../..
```

测试产出 `app/build/reports/phone-benchmark/read-plan-runtime.tsv`，并与新增的 [read 计划资源](../../app/android/app/src/test/resources/phone/benchmark-read-plan-runtime.tsv) 逐字比较。已有 CI 的 JVM 测试自动发现本类，原 TSV 上传通配符包含新报告。[单步](../../app/android/app/src/test/resources/phone/benchmark-core-runtime.tsv) 资源未变；[保守计划](../../app/android/app/src/test/resources/phone/benchmark-plan-runtime.tsv) 与read计划资源由本轮实际报告刷新，不手填计数。

已编译的 `PhoneDeviceBenchmarksKt` main 接受 `--runtime`、`--runtime --plans`、`--runtime --read-plans`，分别输出这三路线。两个计划策略不能同时选择；所有命令只输出实际报告，不覆盖资源。

```bash
python3 tooling/phone_compare.py app/build/reports/phone-benchmark/core-runtime.tsv app/build/reports/phone-benchmark/read-plan-runtime.tsv --format tsv --output app/build/reports/phone-benchmark/single-to-read-plan.tsv
python3 tooling/phone_compare.py app/build/reports/phone-benchmark/plan-runtime.tsv app/build/reports/phone-benchmark/read-plan-runtime.tsv --format tsv --output app/build/reports/phone-benchmark/conservative-to-read-plan.tsv
```

若之后生产格式/运行时变更，须在同一新版本分别重跑这三路线；不能把字符格式变化记成脚本合批收益。历史等待器版本差异仍按[原始对照说明](plan-benchmark.md#版本与三组资源)单独处理。
