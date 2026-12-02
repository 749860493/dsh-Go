# read-plan versus learned skill replay

[中文](skill-replay.md) · [Model-delay comparison](model-delay.en.md)

This benchmark adds replay to the existing single, run, read-plan and task routes:
learn from one execution, then repeat the task through `run {skill, params}`. It
retains the delay experiment's fixed 24 cases, with only the previously excluded
`login-code-refused-handoff` outside the cohort. Compilation failures, replay
deviations and unfinished goals remain in the report.

## The two passes

The first pass uniformly sets every main request to 2000 ms and groups requests
using `PhonePlanRequests.batch(..., BenchmarkPlanStrategy.READS_AND_ACTIONS)`. Requests pass
through production Core, the native interpreter, the original gates and the same
scripted device. Original response checks, transition order and final goals remain.

Actual RUN plans, results and trace cursors enter `PhoneSkillRuns`. After task
completion, the fixture checks the production `planCoverageComplete` condition
before calling `PhoneSkillScriptCompiler.compilePrepared`. Successful RUN fragments
cannot hide actions outside their coverage. Rejection reasons remain visible.
Parameters bind actual training inputs to the compiler's resulting references;
future screens, expected answers and stale element IDs do not create the script.

The second pass creates a fresh device, task, clock and gate state. Only the compiled
script and its parameters cross the boundary. The real `PhoneSkillStore.putDraft/accept`
stores the script, and production `run {skill,params}` executes it. Synthetic skill
description metadata and acceptance are explicit test setup: natural-language
proposals, acceptance UI and the complete automatic-learning process are not measured.
App versions and signatures remain unknown in this fixture; version-change checks
are outside this result's coverage.

Action coverage, compilation, script completion and original goal verification are
separate facts. Intermediate observations may add no action trace, so neither full
action coverage nor a final screen proves that every original checkpoint passed.

Deviation uses the initial native `stopped_at`, with the initial outcome preserved.
That position does not prove the failed action had no effect. The controller cannot
retry an uncertain write on that basis. Actual subsequent main requests are counted
separately; later recovery cannot erase the initial failure. Unverified goals stay failed.
The controller makes at most one public `screen` request and retries no write; results
cover only this read-only recovery policy.

## Counts and time

Only profile B runs: main delay 2000 ms and fast delay setting 500 ms, without the
57-point matrix. Both read-plan and replay use the main model and native tools. Paths
that make no fast request record an observed zero; the 500 ms setting is not an event.

| Metric | Scope |
|---|---|
| Main requests | Actual scripted requests, including necessary setup, verification and recovery; not real provider POSTs |
| Output characters | UTF-16 length of actual model-visible tool bodies; excludes unsent internal steps, skill files, transport wrappers and tokens |
| Elapsed time | Actual advancement of that pass's device-fixture logical clock |
| Six phases | Main model, fast model, capture, dispatch, device wait and user wait; unallocated time remains separate and totals are reconciled |
| Replay success | The initial script and its original goal checks, separate from the final goal after recovery |
| Recovery requests | Actual additional main requests after the first deviation; unexecuted or unknown values remain null |

Training and second-pass costs are separate. Host compilation and script-storage
time are unmeasured and outside the logical ledger, not reported as zero. This
experiment does not establish real-device latency, provider/network time, token
savings or an amortization threshold.
Host CPU and file IO, including script lookup and reading during replay, do not advance
this logical clock.
If training stops early, raw records retain its observed prefix while full counts
and timing remain null. Known elapsed time on a failed replay row measures that
attempt and any recovery already performed, not the cost of completing the goal.

## Execution

In the separate [Phone delay benchmark workflow](../../.github/workflows/phone-delay-benchmark.yml),
select `measurement=replay` and the desired ref. It obtains the actual Gradle Test
classpath, then runs only this B comparison. It neither builds the Dart worker nor
runs the old matrix. Ordinary `ci.yml` does not execute this measurement. The Kotlin
entry point is test source, but normal compilation does not invoke its main method.

With runtime metadata from the same checkout:

```sh
python3 tooling/phone_task_benchmark/replay.py \
  --native-classpath /path/to/gradle-runtime.json \
  --out /path/to/new-replay-results
```

The runner checks the runtime's source head/tree against the checkout. It has no
standalone fallback with selected production classes. Outputs include raw training,
compilation and replay records, per-case `cases.tsv`, Chinese `summary.md`, source
identity and command receipts. All 24 cases remain. A separately named compiled
subset retains failed replays too. Its elapsed difference is reported only when both
routes pass every original goal and have complete timing.

## Measured results

**NOT_RUN.** Wiring and report checks are implemented; this entry point has not yet
produced an actual B measurement. The per-case read-plan/replay table, compilation
coverage, deviations and recovery requests will be filled from artifacts tied to a
specific source and run. Earlier c700 or5004 ordinary benchmark counts are not reused.
