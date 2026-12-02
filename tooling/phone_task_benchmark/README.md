# task 基准的进程通道

[English](README.en.md)

`rpc.py` 为 JVM 与 Dart 测试进程提供双向 JSON 行通道。原生等待
`operatorStart` 的最终结果时，仍可接收 Dart 发回的 `operatorStep`，
再将真实原生子调用的结果送回 Dart。通道只负责传递方法、参数与结果；
设备、任务准入、操控器、模型传输和计数由各自的实际执行入口负责。

每行是一份 JSON。请求为 `{"id":1,"method":"方法名","arguments":{}}`，
返回为 `{"id":1,"result":{}}` 或 `{"id":1,"error":"错误"}`。
每个方向分别关联自己的请求编号。标准输出只承载协议，诊断输出写入标准错误。

执行通道检查：

```sh
python3 -m unittest discover -s tooling/phone_task_benchmark -p 'test_rpc.py'
```

这些检查启动真实子进程，验证嵌套回调、Unicode 和未知值保真，以及错误和
进程退出后的请求收尾。目前只验证通道，不生成 task 的模型调用数、字符数或耗时。
