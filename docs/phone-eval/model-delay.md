# 模型延时参数的三路线实验

[English](model-delay.en.md) · [task 基准](task-benchmark.md)

本实验固定原有 24 个共同目标场景，分别执行逐步调用、保守 run 和 task 起步路线。
原有验证码场景 login-code-refused-handoff 只在 legacy 的 25 场景控制中保留；
它不会随参数变化加入或移出比较集合。新的失败、未知和未完成都保留在该参数点，
不能筛掉后再宣称整组提速。

## 输入与时间口径

| 组 | 每次主侧请求 M | 每次快档请求 F |
|---|---:|---:|
| A | 200 ms | 200 ms |
| B | 2,000 ms | 500 ms |
| C | 5,000 ms | 800 ms |
| D | 8,000 ms | 1,200 ms |

这四组是统一覆盖规则：主侧所有 MCP 请求，包括后台预读、handoff、再次 task 和恢复读取，
都使用 M；每次真实 localhost HTTP 请求都使用 F。原慢导航主侧读取的 500 ms 和
第 2 个快请求的 500 ms 也被替换。legacy 单独重新执行，保留这两条旧规则；
因此 A 与 legacy 是两个不同实验，不能把旧数字换成 A 标签。

只改变模型延时输入。设备、动作、确认决定、人工等待、停止条件、原目标与返回断言不变。
异步设备可以在思考期间继续推进，所以读取次数、等待量、返回结果和路径都可能变化。
所有这些变化按真实运行记录，不能由旧请求数乘新延时推算。

每例记录六项互斥时间：主侧思考、快档思考、设备捕获、动作派发、设备等待、确认/人工等待；
漏标时间另列未分配。账本取实际逻辑钟推进，和总时间核对。模型推进与原生执行发生
无法完整计时的重叠时，elapsed 保持未知。真实 Dart Timer/Stopwatch 仍作为生产
宿主期限和回执时间来源；它们不是六项夹具时间。真机、真实 provider 和 Flutter codec
仍不在本实验范围。

## 执行

从仓库根目录运行，使用本 checkout 的实际 Gradle Test 运行类路径。
init 脚本只导出 :app:testArm64DebugUnitTest 已配置的类路径、测试类目录、
Java 启动器和 Git 来源；不猜编译输出目录，不将独立编译的旧生产类混入。

~~~sh
PHONE_MATRIX_BUILD="$PWD/../phone-delay-build"
PHONE_MATRIX_OUT="$PWD/../phone-delay-results"
(cd app/android && gradle --stacktrace \
  -I ../../tooling/phone_task_benchmark/ci-runtime.init.gradle \
  -PphoneBenchmarkRuntimeFile="$PHONE_MATRIX_BUILD/gradle-runtime.json" \
  :app:testArm64DebugUnitTest -x :app:compileFlutterBuildArm64Debug)
python3 tooling/phone_task_benchmark/build.py --part dart \
  --packages app/.dart_tool/package_config.json --out "$PHONE_MATRIX_BUILD"
python3 tooling/phone_task_benchmark/delay_sensitivity.py \
  --build "$PHONE_MATRIX_BUILD" --native-classpath "$PHONE_MATRIX_BUILD/gradle-runtime.json" \
  --out "$PHONE_MATRIX_OUT" --suite mandatory
~~~

每次使用新的结果目录。mandatory 实际执行 legacy 三路线 25 场景、四组各 24 场景
和持续 Loading 负控；同一 M 的逐步/run 基线在一次批次内只执行一次。
负控必须真的尝试 task，且原最终 Search results 仍不能通过。
基线目标失败的 M 仍输出所有行，但不报告比较收益。

CI 保留原 Android JVM 检查的退出状态。即使某项 JUnit 失败，已生成运行类路径时，
仍可执行测量并保存失败记录；测量不会把原检查变绿。
产物保存原始请求、返回、计数、断言、参数、账本、命令和源码标识，
同时把紧凑参数结果与逐题快请求排序输出到 job 日志。尚未实际执行的参数点没有数值结果。

## 输出与判断

results.json 保存每组的固定 24 键、三路线描述性总量和是否可比较。
cases.tsv 保留逐题三路的成功/失败、null、计数和七项账本；
fast-requests.tsv 在每组内按快档请求次数降序排列全部 24 题，未知排最后。
summary.md 汇总总时间和各分项。

只有三路线在固定 24 题上全部通过原目标，而且全部 elapsed 已知、账本完整时，
才计算 task−逐步和 task−run。任务失败但仍有计数的行属于描述性前缀，不能算完整收益；
未知不会转成 0。主请求是脚本 MCP 入口计数；快请求来自生产 HTTP client.send。
正文范围沿用 task 基准的主侧 ToolOutput UTF-16 和快档实际观测正文两列，不以完整
prompt、JSON 包装或 token 替换。

## 实际寻找平衡区间

先运行四组必跑点。下一批粗网格固定 M 为 200、2000、5000、8000，
对每个 M 实际测试 F/M 为 0、0.1、0.25、0.5、0.75、1、1.5、2，并加入 C、D 的必跑值，
合计 34 个不同参数点。以下命令只列计划，不产生测量数据：

~~~sh
python3 tooling/phone_task_benchmark/delay_sensitivity.py --suite coarse --plan-only
~~~

获准执行粗网格后，使用新的输出目录运行 --suite coarse。对每个固定 M，
报告只列相邻有效实测点之间发生符号变化的区间，以及真正测到差值为 0 的点。
遇到无效点不会跳过去连接区间；多个反复变号区间都保留。未测区间仍未知，
不假定快档延时与总时间、请求数或完成率全域单调。

要加密一个区间，必须用 --suite points --point MAIN_MS:FAST_MS 实际运行新点。
例如 --point 200:150 只是新增一次实验输入，不代表该值已接近平衡点。
所有阈值结论都应附已测边界与分辨率，不从固定轨迹公式外推真实手机速度。
