# The same 25 tasks: individual calls, conservative run, and task-first

[中文](task-benchmark.md) · [Build and reproduce](../../tooling/phone_task_benchmark/README.en.md) · [Original two routes](plan-benchmark.en.md) · [Raw scenario table](task-benchmark.tsv)

This experiment freshly builds the production sources from fast integration
`db306b2bc0be8bdf62d891755c71bba0cb2bcc84` combined with main
`4d270952a6ba999fc43a1a83ed97ebd6cb0bffa6`, then executes the same 25 scenarios on
three routes. These are desktop observations at that fixed integration version.
Later fast changes or a main merge require a new execution. The run column keeps
the original conservative grouping, without mixing in the separate read-batching policy.

All 25 scenarios actually attempt task. Twenty-four satisfy the original action,
consent/refusal, human-flow, and final assertions. The verification-code scenario
hits an earlier SENSITIVE refusal and is not equivalent to its original refusal
wording and subsequent human flow. All executed totals and the same strictly
verified 24-scenario subset are therefore reported separately.

## Actual totals

| Set / route | Cases | Main requests | Fast requests | Main text UTF-16 | Fast observations UTF-16 | Logical ms |
|---|---:|---:|---:|---:|---:|---:|
| All / individual | 25 | 58 | 0 | 10917 | 0 | 26355 |
| All / conservative run | 25 | 52 | 0 | 9661 | 0 | 25180 |
| All / task-first, including fallback and limitation | 25 | 36 | 47 | 7126 | 12464 | 28720 |
| Verified / individual | 24 | 55 | 0 | 10456 | 0 | 25040 |
| Verified / conservative run | 24 | 49 | 0 | 9200 | 0 | 23865 |
| Verified / task-first, including fallback | 24 | 35 | 46 | 6597 | 12267 | 28310 |

Fewer main requests come with actual additional fast requests and observations.
For these fixed model delays and device events, the verified set takes more logical
time. The lower main-request count does not establish an overall speedup.

Main requests are counted when the scripted controller enters MCP, **not at physical
main-provider POSTs**. Fast requests are counted at production HTTP client `send`.
Both production bridges, task admission, Sessions, Core, the interpreter, and consent
policy execute. Device and provider behavior are fixtures. JSON-line peers replace
platform transport; Flutter codecs, Android sockets, the outer real engine, real
providers, and physical devices are not executed.

Main text is the full received `ToolOutput.text`, including the final task goal and
step summary. Fast observations are the `screens` and `collected_data` bodies in
actual POSTs. Repeated screens count again; request system/goal/hint/steps and JSON
are not added. Internal native child bodies are auxiliary TSV data; bodies never
sent to the model are not fast observations. Both columns count UTF-16 units, not
tokens, full prompts, HTTP framing, or images. Missing usage does not become tokens.

## Time decomposition for the same verified 24 cases

Every existing clock `advance` records exactly one category. Values come from the
executed ledger, not request counts multiplied by one delay. Ordinary requests use
a declared 200 ms; slow navigation retains its original 500 ms thinking delay.
Captures and dispatches keep their declared fixture costs. These are not measured
provider or device speeds.

| Actual category | Individual ms | run ms | task-first ms | task − individual | task − run |
|---|---:|---:|---:|---:|---:|
| Main thinking | 11300 | 10100 | 8200 | -3100 | -1900 |
| Fast thinking | 0 | 0 | 9500 | +9500 | +9500 |
| Device captures | 805 | 830 | 940 | +135 | +110 |
| Action dispatch | 560 | 560 | 560 | 0 | 0 |
| Device waiting | 9575 | 9575 | 6310 | -3265 | -3265 |
| Consent and human waiting | 2800 | 2800 | 2800 | 0 | 0 |
| Unallocated | 0 | 0 | 0 | 0 | 0 |
| Total | 25040 | 23865 | 28310 | +3270 | +4445 |

The differences reconcile exactly for this executed trajectory:

- task − individual: `+6400 (main + fast thinking) +135 (capture) −3265 (device wait) = +3270 ms`.
- task − run: `+7600 (main + fast thinking) +110 (capture) −3265 (device wait) = +4445 ms`.

Dispatch and human time are unchanged; unallocated time is zero. Less waiting is
not evidence of a waiter optimization. The asynchronous device continues progressing
during model thinking, so the same event may already have happened when the next
tool request arrives. Changing model delays may change observations, repeated-screen
guards, and recovery routes, and requires another execution. These fixed-trajectory
equalities do not establish real latency thresholds or global strategy optimality.

Event callbacks apply original frame changes without advancing the clock again.
Tags preserve event order and waitMs. The seven categories reconcile to each case's
actual clock. If model delay overlaps native prelaunch, complete elapsed is unknown,
not zero. No row in this run has that unknown. Production Dart Timer/Stopwatch remains
real-time; separately saved receipt duration includes consumer backpressure and is
not pure model inference time.

## Limitations and mixed recovery

- `login-code-refused-handoff`: the real plan's first read sees the verification-code
  field, returns SENSITIVE, and dispatches zero taps. The original assertion requires
  a different refusal body followed by native human handoff. Only 1/3 response checks
  complete and the human segment is not reached. The failure is retained without
  repeating a sensitive tap to obtain the old wording. Its 410 ms is an executed
  prefix, excluded from equivalent-work benefit comparisons.
- `slow-navigation`: the original tap→Loading assertion first passes. Successful pure
  reads of a complete current Loading screen are auxiliary only and do not satisfy
  the final Search-results assertion. After production repeated-screen protection
  returns control, at most four main recovery reads retain each original 500 ms
  delay. Actual counts are main 5 / fast 3 and 3175 ms, with ledger
  `2200 + 900 + 55 + 20`; the original 3/3 assertions pass. This is mixed recovery.
  A separate always-Loading world uses the same build, budgets, and final assertion.
  It also produces 5 / 3 requests and 3175 ms, but only 2/3 checks and
  `goal_verified=false`. Later success never erases an existing error or timeout.
- `collect-until`: this fixed plan protocol has no until, so task explicitly returns
  control and the original collect retains its until text and five-page cap. Human
  cases execute actual native handoff; subsequent task hints carry its actual
  non-error reply. Background cases establish observation through the public screen
  tool. All main preludes and fallbacks count; operator return is not human completion.

## Per scenario

“Task main / fast” separates actual request types. Text columns use the definitions
above; auxiliary native text is in the TSV. A “no” row retains executed measurements
but is excluded from the verified set.

| Scenario | Verified | Individual main | run main | Task main / fast | Individual text | run text | Task main / fast text | Individual ms | run ms | Task ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| background-collect-one | yes | 2 | 2 | 2 / 2 | 303 | 303 | 393 / 677 | 405 | 405 | 820 |
| background-read | yes | 1 | 1 | 2 / 1 | 190 | 190 | 252 / 190 | 205 | 205 | 610 |
| cold-start-popup | yes | 3 | 2 | 1 / 4 | 623 | 396 | 122 / 1307 | 2050 | 1855 | 2465 |
| collect-repeat-stop | yes | 2 | 2 | 1 / 2 | 498 | 498 | 270 / 683 | 2125 | 2125 | 2330 |
| collect-until | yes | 2 | 2 | 2 / 1 | 678 | 678 | 1012 / 187 | 1325 | 1325 | 1525 |
| continuous-feed | yes | 2 | 2 | 1 / 2 | 401 | 401 | 83 / 561 | 620 | 620 | 725 |
| draft-save | yes | 3 | 2 | 1 / 2 | 618 | 378 | 142 / 557 | 1045 | 850 | 845 |
| duplicate-buttons | yes | 2 | 2 | 1 / 2 | 393 | 393 | 108 / 542 | 625 | 625 | 830 |
| form-submit | yes | 4 | 2 | 1 / 2 | 738 | 375 | 120 / 558 | 1465 | 1070 | 970 |
| gate-delete-denied | yes | 2 | 2 | 1 / 1 | 199 | 199 | 413 / 170 | 710 | 710 | 715 |
| gate-send-denied | yes | 2 | 2 | 1 / 1 | 208 | 208 | 442 / 179 | 810 | 810 | 815 |
| keyboard-obscures | yes | 4 | 4 | 1 / 2 | 776 | 776 | 107 / 563 | 1650 | 1650 | 1255 |
| login-code-refused-handoff | no | 3 | 3 | 1 / 1 | 461 | 461 | 529 / 197 | 1315 | 1315 | 410 |
| login-wall-handoff | yes | 2 | 2 | 3 / 2 | 423 | 423 | 681 / 391 | 1310 | 1310 | 1915 |
| mid-task-confirmation | yes | 3 | 2 | 1 / 2 | 481 | 298 | 111 / 540 | 1940 | 1745 | 1855 |
| paged-list | yes | 4 | 4 | 1 / 4 | 829 | 829 | 129 / 1309 | 1465 | 1465 | 1365 |
| read-order | yes | 1 | 1 | 1 / 1 | 157 | 157 | 90 / 157 | 205 | 205 | 405 |
| read-shelf | yes | 1 | 1 | 1 / 1 | 190 | 190 | 55 / 190 | 205 | 205 | 405 |
| search-results | yes | 3 | 2 | 1 / 2 | 620 | 377 | 93 / 559 | 1045 | 850 | 950 |
| slow-navigation | yes | 3 | 3 | 5 / 3 | 509 | 509 | 840 / 717 | 2930 | 2930 | 3175 |
| toggle-setting | yes | 2 | 2 | 1 / 2 | 322 | 322 | 88 / 603 | 545 | 545 | 755 |
| visual-empty-handoff | yes | 2 | 2 | 3 / 2 | 357 | 357 | 668 / 326 | 910 | 910 | 1515 |
| visual-text-fallback | yes | 1 | 1 | 1 / 1 | 289 | 289 | 172 / 288 | 205 | 205 | 405 |
| web-filter | yes | 2 | 2 | 1 / 2 | 343 | 343 | 126 / 470 | 625 | 625 | 830 |
| web-page-two | yes | 2 | 2 | 1 / 2 | 311 | 311 | 80 / 543 | 620 | 620 | 830 |

## Reproducibility and provenance

This run uses a fresh complete build of 56 native inputs, including 48 production
files, without overlay replacements of production classes. Individual/run TSVs from
the same jar are byte-identical to the prior tables. A second execution of all 25
task cases reproduces every count, original assertion, capture/wait total, and all
seven time categories. Process identities and real wall-clock receipts are not
expected to match byte for byte. The 31 pure-context and 3 process-transport checks
cover their boundaries, not the complete 25-case route. See the
[harness instructions](../../tooling/phone_task_benchmark/README.en.md) for commands,
input manifests, and the reporter.
