# Process transport for the task benchmark

[中文](README.md)

`rpc.py` provides a bidirectional JSON-line channel for the JVM and Dart test
processes. While native code awaits the final `operatorStart` result, it can
receive an `operatorStep` callback from Dart and return the actual native child
call result. The channel carries methods, arguments and results. Each real
execution entry point remains responsible for the device, task admission,
operator, model transport and counters.

Each line contains one JSON value. Requests use
`{"id":1,"method":"methodName","arguments":{}}`; replies use
`{"id":1,"result":{}}` or `{"id":1,"error":"message"}`. Each direction
correlates its own request IDs. Standard output carries the protocol only;
diagnostics belong on standard error.

Run the transport checks:

```sh
python3 -m unittest discover -s tooling/phone_task_benchmark -p 'test_rpc.py'
```

These checks start real subprocesses and cover nested callbacks, preservation of
Unicode and unknown values, and request completion after an error or process
exit. They currently validate only the transport and produce no task model-call,
character-count or duration results.
