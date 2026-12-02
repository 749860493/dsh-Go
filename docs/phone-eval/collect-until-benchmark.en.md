# Collection stop text and three request strategies

This run merges the fixed [runtime collection stop-text change](https://github.com/ccch1mneyyy/dsh-Go/pull/2476), `8893b31944e4e94e761224473c4eec0c26daffff`, with main `c22bf75cecb3222990691ce1dc0424c4b5fe5562` (phone inputs unchanged from `0197ea1b`). It executes the original 25 scenarios through individual calls, conservative `run`, and `read` plus actions in `run`. Original action queues, target identities, confirmations, handoffs and public-response checks remain in place.

**The three original scripts still make 58, 52 and 40 requests.** Collection remains a separate `collect` call in those scripts. Updated tool guidance does not rewrite this deterministic caller. An actual attempt using the new `collect.until` support is reported separately and judged against the original task goal.

## The same 25 scenarios on one runtime

Each cell is **model requests / UTF-16 characters in returned tool text / total virtual milliseconds**. Characters count `ToolOutput.text` received by the model, excluding outbound plan arguments, MCP framing, images and tokens. A fake-model request usually advances 200 ms. The final 500 ms request in `slow-navigation`, 5 ms per capture, and original action, waiting and human delays are retained. These are neither Android device nor real model latency measurements.

| Scenario | Individual | Conservative run | Read + actions in run |
|---|---:|---:|---:|
| background-collect-one | 2 / 295 / 405 | 2 / 295 / 405 | 2 / 295 / 405 |
| background-read | 1 / 182 / 205 | 1 / 182 / 205 | 1 / 182 / 205 |
| cold-start-popup | 3 / 599 / 2050 | 2 / 380 / 1855 | 2 / 380 / 1855 |
| collect-repeat-stop | 2 / 482 / 2125 | 2 / 482 / 2125 | 2 / 482 / 2125 |
| collect-until | 2 / 662 / 1325 | 2 / 662 / 1325 | 2 / 662 / 1325 |
| continuous-feed | 2 / 385 / 620 | 2 / 385 / 620 | 1 / 187 / 420 |
| draft-save | 3 / 594 / 1045 | 2 / 362 / 850 | 1 / 192 / 645 |
| duplicate-buttons | 2 / 377 / 625 | 2 / 377 / 625 | 1 / 196 / 425 |
| form-submit | 4 / 706 / 1465 | 2 / 359 / 1070 | 1 / 195 / 865 |
| gate-delete-denied | 2 / 191 / 710 | 2 / 191 / 710 | 2 / 191 / 710 |
| gate-send-denied | 2 / 200 / 810 | 2 / 200 / 810 | 2 / 200 / 810 |
| keyboard-obscures | 4 / 744 / 1650 | 4 / 744 / 1650 | 3 / 546 / 1450 |
| login-code-refused-handoff | 3 / 445 / 1315 | 3 / 445 / 1315 | 3 / 445 / 1315 |
| login-wall-handoff | 2 / 407 / 1310 | 2 / 407 / 1310 | 2 / 407 / 1310 |
| mid-task-confirmation | 3 / 457 / 1940 | 2 / 282 / 1745 | 1 / 116 / 1540 |
| paged-list | 4 / 797 / 1465 | 4 / 797 / 1465 | 3 / 599 / 1265 |
| read-order | 1 / 149 / 205 | 1 / 149 / 205 | 1 / 149 / 205 |
| read-shelf | 1 / 182 / 205 | 1 / 182 / 205 | 1 / 182 / 205 |
| search-results | 3 / 596 / 1045 | 2 / 361 / 850 | 1 / 185 / 645 |
| slow-navigation | 3 / 485 / 2930 | 3 / 485 / 2930 | 2 / 285 / 2730 |
| toggle-setting | 2 / 306 / 545 | 2 / 306 / 545 | 1 / 97 / 345 |
| visual-empty-handoff | 2 / 341 / 910 | 2 / 341 / 910 | 2 / 341 / 910 |
| visual-text-fallback | 1 / 281 / 205 | 1 / 281 / 205 | 1 / 281 / 205 |
| web-filter | 2 / 327 / 625 | 2 / 327 / 625 | 1 / 168 / 425 |
| web-page-two | 2 / 295 / 620 | 2 / 295 / 620 | 1 / 107 / 420 |
| **Total** | **58 / 10485 / 26355** | **52 / 9277 / 25180** | **40 / 7070 / 22760** |

The actual reports match the [individual-call resource](../../app/android/app/src/test/resources/phone/benchmark-core-runtime.tsv), [conservative-plan resource](../../app/android/app/src/test/resources/phone/benchmark-plan-runtime.tsv) and [read-plan resource](../../app/android/app/src/test/resources/phone/benchmark-read-plan-runtime.tsv). Each contains the same 25 sorted scenario names and 14 nonnegative integer counter columns.

Within this runtime, individual calls to read plans still remove 18 fake-model requests. The elapsed difference reconciles as `-18 × 200 + 1 × 5 = -3595 ms`: 18 fewer ordinary think delays and one additional capture. Conservative plans to read plans reconcile as `-12 × 200 - 4 × 5 = -2420 ms`. These identities describe this fixed discrete-event model only.

## collect-until: native completion and the public result

The original scenario reads the screen, then calls `collect(max_pages=5, until="Page 3 item 4")`. Its public-response check requires `收集到 15 条（翻了 3 页` and, in order, `Page 1 item 1`, `Page 2 item 1`, `Page 3 item 1`. The separate attempt only combines the same known inputs:

```json
{"steps":[{"do":"read"},{"do":"collect","on":{"role":"list"},"max_pages":5,"until":"Page 3 item 4"}]}
```

| Executed route | Requests | Returned characters | Virtual ms | Original public goal |
|---|---:|---:|---:|---|
| Original individual / conservative / read-plan route, each | 2 | 662 | 1325 | Passed |
| Separate read + collect.until attempt | 1 | 187 | 1125 | **Not passed; not equivalent** |

The attempt goes through the real `PhoneCore`, interpreter and collection path. It returns `DONE` with two completed steps, exhausts the original driver actions and passes confirmation/handoff checks. The native collection body equals the current individual collection body byte-for-byte. However, successful `run` text passed to the fake model contains `完成 2 步` and the final page-3 screen, without the 15-item/3-page summary or the first two pages' items.

The unchanged `ScriptedPhoneModel.receive` actually throws at the count-summary check. That short-circuits its later ordering check, so the JSON separately evaluates `additional_public_order_check` on **the same actual response**; the first two pages' items are absent. The report retains `goal_verified=false`. Native data cannot replace text received by the caller. **1 / 187 / 1125 therefore describes execution of a non-equivalent attempt, and is excluded from savings and the 25-scenario totals above.**

`until` is collection stop text, distinct from a `wait.until` condition. Reaching the page limit or a repeated page can also end collection. Here the original checks and actual body establish the specific three-page result; accepting a parameter alone does not establish task completion.

## Differences from the earlier frozen tables

A separate [control without S10](https://github.com/ccch1mneyyy/dsh-Go/commit/f06598472460f2afce5643418c1f3b55655d004c) merged the same main `c22bf75c` with the same read-plan fixtures (`36f29cb0`) and actually executed all three routes. Its three 25-row TSV files are byte-identical to these reports: S10 changes no metric for these fixed scripts. This does not measure how a real model responds to revised tool guidance or chooses to batch requests.

The earlier [read-plan comparison](plan-roundtrips.en.md), frozen at `defe96c9c78e0fb3158428c72a2988a6e0844bc1`, totals 10917 / 9661 / 7358 characters. The current totals are 10485 / 9277 / 7070, decreases of 432 / 384 / 288. Aligning every scenario shows all other counter columns unchanged. Each original `collect-until` route changes from 678 to 662 characters, with requests and elapsed time unchanged.

This runtime also inherits main's [screen-header formatting change](https://github.com/ccch1mneyyy/dsh-Go/commit/0197ea1b468f178b8ce449d068aead3f1cc33ed5): four ` · ` separators become `·`, removing eight UTF-16 characters from each full header. That is consistent with the observed total differences. This run did not retain per-response header counts, so it does not claim a response-by-response attribution. Cross-version character decreases are not additional savings from `until` or request batching.

The old commit and tables remain available. This change leaves the four resources already refreshed on main untouched. It refreshes only the read-plan resource from actual output. The original 27-test run failed only on that stale character baseline; that failure was retained before refreshing the resource.

## Reproduction and scope

From the repository root, with the normal Android JVM build environment:

```bash
cd app/android
gradle :app:testArm64DebugUnitTest \
  --tests 'io.github.ccch1mneyyy.dsh_app.phone.benchmark.*' \
  -x :app:compileFlutterBuildArm64Debug
cd ../..
```

Reports go under repository-root `app/build/reports/phone-benchmark/`: `core-runtime.tsv`, `plan-runtime.tsv`, `read-plan-runtime.tsv`, plus `collect-until-attempt.json`. Existing JVM CI discovers the new test and uploads the TSV reports and JSON. Passing this test confirms the current native/public-result boundary and original checks; **it does not turn the unsuccessful attempt in the JSON into a completed task**.

On an already compiled test classpath, `PhoneDeviceBenchmarksKt --runtime`, `--runtime --plans` and `--runtime --read-plans` emit the three tables. `PhoneCollectUntilBenchmarkTestKt` emits the additional JSON. Its process exit status describes execution; `goal_verified` describes equivalence to the original task.

Local verification uses a pure-JVM subset with Kotlin 2.2.20 / JDK 21: 41 production sources, 10 existing test/fixture sources and two explicit Android-free support sources were freshly compiled. The new single-scenario test was then compiled against that jar. The final 28 behavior/baseline checks passed; all three 25-scenario runs and the separate attempt have actual commands and raw outputs. No complete Android/Flutter build or device measurement was performed. Driver behavior and time remain synthetic inputs.
