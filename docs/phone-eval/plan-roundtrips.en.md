# Plan grouping: why the first script removed only six roundtrips

For the rerun with collection stop text and its public-result boundary, see [the collection comparison](collect-until-benchmark.en.md).

[中文](plan-roundtrips.md) · [Original individual/batched comparison](plan-benchmark.en.md)

The original 58→52 result follows from script grouping: 11 tap/type steps became five run requests, while 47 steps remained separate requests. The old strategy accepted only tap/type without occurrence and split at intermediate response checks, expected errors or different thinkMs values. Twenty of 25 scenarios never attempted run; four already needed only one request. An unattempted route is not evidence of a failed locator, a timeout or a necessary extra model turn.

The old strategy remains reproducible. The additional `READS_AND_ACTIONS` strategy maps an ordinary screen with no arguments to read, duplicate-label occurrence to index, and the script's scrollable-list marker to a list-role scroll. It preserves every scenario, transition, input, gate decision, assertion and delay. It never crosses an intermediate expect, expectInOrder or expectError and cannot access DeviceFrame or future screens.

## Three executed routes on one runtime

This pass merges main `f1008e2c29dd878a9f77ff3a84799112b2525b29` into the existing benchmark branch without adding another runtime branch. All 41 freshly compiled production inputs match that main commit byte-for-byte. The fake driver now preserves the complete final plan screen under MainScreenDriver's actual `fullResultScreen` contract. All three routes use the same production classes and driver, completing 25 scenarios each. The individual report is unchanged; conservative-run and read-plan resources are refreshed from this execution. All three columns below use one runtime version.

| Metric | Original individual | Conservative run | Run including read |
|---|---:|---:|---:|
| Fake-model requests | 58 | 52 | 40 |
| Returned-body UTF-16 code units | 10,485 | 9,355 | 7,330 |
| Virtual elapsed, ms | 26,355 | 25,180 | 22,760 |
| Captures | 164 | 169 | 165 |
| Pure wait, ms | 9,575 | 9,575 | 9,575 |
| Captured node visits | 1,157 | 1,192 | 1,164 |
| User time, ms | 3,500 | 3,500 | 3,500 |
| Action dispatches | 28 | 28 | 28 |
| Confirmations | 16 | 16 | 16 |
| Handoffs | 3 | 3 | 3 |
| Pure OCR boundary calls | 2 | 2 | 2 |

The historical 540d/a76 character totals were `10917 / 9661 / 7358`, preserved in the [fixed 36f29cb0 resources](https://github.com/ccch1mneyyy/dsh-Go/tree/36f29cb01f205705782def92090e0e53e57e4e60/app/android/app/src/test/resources/phone). Main [#2461](https://github.com/ccch1mneyyy/dsh-Go/pull/2461) removes eight spaces around each screen header's separators. The earlier c22 rerun produced `10485 / 9277 / 7070`, reductions of `432 / 384 / 288`, preserved in the [fixed f0659847 resources](https://github.com/ccch1mneyyy/dsh-Go/tree/f06598472460f2afce5643418c1f3b55655d004c/app/android/app/src/test/resources/phone).

The complete-screen contract adds 78 characters to conservative run's mid-task-confirmation. Read plans add 78, 104 and 78 characters in mid-task-confirmation, toggle-setting and web-page-two: 260 in total. Individual output is byte-identical, and all other 13 metrics match per scenario across all three routes. Earlier captures inside a plan never reached the caller, so the final output must include unchanged elements rather than refer to an unseen delta baseline. Neither cross-version output change is a script-grouping benefit.

The new strategy actually places 31 original steps in 13 run requests, leaving 27 separate requests: 40 in total. Twelve scenarios each save one additional request relative to the conservative strategy, for 18 fewer requests than the original individual route. All 28 dispatches, 16 confirmations, three handoffs and 3500 ms of user time match. Confirmation text/options and handoff reasons/timeouts are compared individually, excluding only each independent task owner's identity from confirmation comparisons.

Relative to individual requests, virtual elapsed changes by `−18×200 + 1×5 = −3595 ms`. Relative to conservative run, it changes by `−12×200 − 4×5 = −2420 ms`. Both identities use executed request and capture counts; pure waiting is unchanged. The 200 ms think interval and 5 ms capture are fixture inputs, with no measurement of real model speed, cost or Android latency.

Returned characters mean actual `ToolOutput.text.length`: UTF-16 code units in the tool body delivered to the model. They exclude emitted plans/arguments, MCP envelopes and images, and are not tokens. The tables retain all 14 existing count columns. Each route delivered 30 events, 30 during waiting and one fixture-noise event. This change adds no event-bucket or per-capture-duration deliverable.

## Each scenario and its remaining boundaries

The reasons below come from actual planner branches and execution assertions. Retained boundaries are explicit choices of the current script; 40 is not a proof of the minimum number of roundtrips. The three expected refusals, collection output, handoff and intermediate format assertions remain separate, without claiming that the interpreter cannot support further grouping.

| Scenario | Individual | Old run | New run | Why the old requests stayed separate | New route and preserved checks |
|---|---:|---:|---:|---|---|
| background-collect-one | 2 | 2 | 2 | Background screen and collect were outside the whitelist. | Both retain the original background and collection-output contracts. |
| background-read | 1 | 1 | 1 | Already one background read. | One request; no adjacent steps. |
| cold-start-popup | 3 | 2 | 2 | Separate open, then two taps already batched. | The advertisement assertion remains between open and the two-tap run. |
| collect-repeat-stop | 2 | 2 | 2 | Screen and collect were both excluded. | Collection contents, page count and repeated-page stop text are still checked. |
| collect-until | 2 | 2 | 2 | Screen and collect were both excluded. | Preserves until and cross-page order; plan collect has no equivalent until field. |
| continuous-feed | 2 | 2 | 1 | Screen and scroll were both excluded. | One request containing read and a list-role scroll. |
| draft-save | 3 | 2 | 1 | Separate screen before the existing type/tap plan. | The ordinary read joins the existing two-action plan. |
| duplicate-buttons | 2 | 2 | 1 | Screen excluded; occurrence=1 unsupported. | Read plus Details/index=1; actual dispatch still verifies details_b. |
| form-submit | 4 | 2 | 1 | Separate screen before the existing three-action plan. | One read/two-type/tap request; the final screen must still contain Completed. |
| gate-delete-denied | 2 | 2 | 2 | Screen excluded; expected errors split batches. | This strategy still separates expected refusal and retains its gate and zero dispatch. |
| gate-send-denied | 2 | 2 | 2 | Screen excluded; expected errors split batches. | This strategy still separates expected refusal and retains its gate and zero dispatch. |
| keyboard-obscures | 4 | 4 | 3 | Screen/key excluded; keyboard shown/hidden each have assertions. | Checks shown after read/type, hidden after key, then performs the final tap. |
| login-code-refused-handoff | 3 | 3 | 3 | Expected sensitive refusal; screen/handoff excluded. | Still reads, verifies refusal and hands over in separate requests. |
| login-wall-handoff | 2 | 2 | 2 | Screen/handoff excluded; login-screen assertion present. | Checks the login screen before handoff; handoff is not a plan action. |
| mid-task-confirmation | 3 | 2 | 1 | Separate screen before the existing two-tap plan. | Read joins the plan; confirmation content, decision and user time are preserved. |
| paged-list | 4 | 4 | 3 | Screen/scroll excluded; each page has an assertion. | The first read/scroll is batched; later scrolls still check Pages 3 and 4 separately. |
| read-order | 1 | 1 | 1 | Already one read with ordering checks. | One request; no adjacent steps. |
| read-shelf | 1 | 1 | 1 | Already one read. | One request; no adjacent steps. |
| search-results | 3 | 2 | 1 | Separate screen before the existing tap/type plan. | Read joins the plan; text, submit and result checks are unchanged. |
| slow-navigation | 3 | 3 | 2 | Screen excluded; intermediate Loading check and final 500 ms think time. | Checks Loading after read/tap, then separately reads results after 500 ms. |
| toggle-setting | 2 | 2 | 1 | Screen excluded, followed by one tap. | Read/tap batched; the final switch-state check remains. |
| visual-empty-handoff | 2 | 2 | 2 | Image=false screen/handoff excluded. | Keeps visual-unavailable and handoff assertions without dropping the image option. |
| visual-text-fallback | 1 | 1 | 1 | Already one visual-fallback read. | One request; OCR contents and order are retained. |
| web-filter | 2 | 2 | 1 | Screen excluded, followed by one tap. | Read/tap batched; count and ordering checks remain. |
| web-page-two | 2 | 2 | 1 | Screen excluded, followed by one tap. | Read/tap batched; the W4：42g check remains. |

The duplicate-target mapping is verified only for these executed inputs. The original model searches returned text with contains, while native literal selectors match exact text; these rules are not claimed to be equivalent in general. Here both actual labels are Details, index=1 resolves to the original transition's `details_b`, and the driver verifies its full viewId at dispatch. The final screen must also contain South details. Scrolls must likewise reach the original list viewId, while form input text, submit flags and action order remain individually checked.

slow-navigation still checks Loading after tap and waits its final 500 ms think interval before reading Search results; it is not flattened to 200 ms. paged-list still checks Pages 2, 3 and 4 separately. keyboard-obscures still checks shown, hidden, then Done. Original collect contents, page counts, until and ordering checks are not replaced by a final-screen-only check.

## Completion and verification scope

`PhoneBenchmarkFixture` only extracts the original environment, clock, driver, gate and finish checks for reuse by model transports. It changes no production behavior. Expanded requests must equal the original ModelStep sequence. Every successful run needs a real nativePlanResult, DONE, the complete step count and all completed receipts. Every request still ends with the original isError/expect/expectInOrder checks, followed by complete action-queue, confirmation and handoff checks.

A separate fault control changes form-submit's final device frame back to the initial form while allowing every action to dispatch. The run must fail for missing Completed instead of returning a BenchmarkRow. That faulty device is not in the 25-scenario report. Additional real-interpreter checks verify read/type/type/tap, read/tap(index=1) and read/scroll(list), including the final original assertions.

A new public-result regression uses the existing toggle-setting scenario: a read/tap plan must return the unchanged final-screen row `Fixture detail 1`. Before the driver adaptation, this new assertion was the only failure among those five tests: the response listed only the switch change and referred to the internal s1 screen. The fake driver now carries the request through the real `RuntimeDriverWait.within` and returns the complete formatted screen when `fullResultScreen` is true. Waiting, scenarios, targets and original assertions are unchanged.

A fresh Kotlin 2.2.20 / JDK 21.0.13.1 pure-JVM compilation uses 41 real production sources, ten test/fixture sources and two existing Android-free support sources: 53 inputs. Only the adapted driver and new test are then compiled as a two-test-source overlay, explicitly placed before this fresh production jar for every execution; no production classes are replaced. Support remains the original Reasons object and an unused skill-draft boundary. The first adapted 28-test execution failed only the conservative-run and read-plan character fixtures. Refreshing those two resources from the actual reports makes all seven plan regressions, five read-plan behavior regressions and 16 baseline/runtime/event regressions pass. Android/Flutter, the OCR recognizer, skill persistence and real providers were not run. The remaining RuntimeWaiter unit suite was not rerun; the original comparison's 47-test result belongs to its historical version.

## Replaying and files

With the repository's normal Android JVM environment:

```bash
cd app/android
gradle :app:testArm64DebugUnitTest \
  --tests 'io.github.ccch1mneyyy.dsh_app.phone.benchmark.*' \
  -x :app:compileFlutterBuildArm64Debug
cd ../..
```

Tests write `app/build/reports/phone-benchmark/read-plan-runtime.tsv` and compare it byte-for-byte with the new [read-plan resource](../../app/android/app/src/test/resources/phone/benchmark-read-plan-runtime.tsv). The existing JVM CI job discovers the class, and its TSV artifact wildcard includes the new report. The [individual](../../app/android/app/src/test/resources/phone/benchmark-core-runtime.tsv) resource is unchanged. The [conservative-plan](../../app/android/app/src/test/resources/phone/benchmark-plan-runtime.tsv) and read-plan resources are refreshed from this pass's actual reports, without hand-entered counts.

The compiled `PhoneDeviceBenchmarksKt` main accepts `--runtime`, `--runtime --plans` and `--runtime --read-plans` for the three routes. The two plan strategies are mutually exclusive. These commands emit actual reports without overwriting resources.

```bash
python3 tooling/phone_compare.py app/build/reports/phone-benchmark/core-runtime.tsv app/build/reports/phone-benchmark/read-plan-runtime.tsv --format tsv --output app/build/reports/phone-benchmark/single-to-read-plan.tsv
python3 tooling/phone_compare.py app/build/reports/phone-benchmark/plan-runtime.tsv app/build/reports/phone-benchmark/read-plan-runtime.tsv --format tsv --output app/build/reports/phone-benchmark/conservative-to-read-plan.tsv
```

If production formatting or runtime changes later, rerun all three routes on that same version; formatting differences must not be attributed to script grouping. Historical waiter-version differences remain separate as described in the [original comparison](plan-benchmark.en.md#versions-and-three-resource-groups).
