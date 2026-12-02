# Three-route model-delay experiments

[中文](model-delay.md) · [Task benchmark](task-benchmark.en.md)

The experiment fixes the original 24 common-goal scenarios and executes individual
calls, conservative run plans, and a task-first route. The existing
login-code-refused-handoff case remains only in the 25-case legacy control.
The comparison cohort never changes with the parameters. New failures, unknowns,
and unfinished cases remain in their parameter point.

## Inputs and timing scope

| Group | Each main request M | Each fast request F |
|---|---:|---:|
| A | 200 ms | 200 ms |
| B | 2,000 ms | 500 ms |
| C | 5,000 ms | 800 ms |
| D | 8,000 ms | 1,200 ms |

These are uniform overrides. Every scripted main MCP request, including background
pre-reads, handoff, a resumed task, and recovery reads, uses M. Every actual localhost
HTTP request uses F. This also replaces the old slow-navigation 500 ms main-read rule
and the 500 ms second-fast-request rule. A fresh legacy control retains those rules.
A and legacy are different inputs; old results cannot simply be relabelled A.

Only model-delay inputs change. Devices, actions, confirmations, human waits, stopping
conditions, original goals, and response assertions remain unchanged. The asynchronous
device can advance during model thinking. Reads, waits, results, and routes may therefore
change; they must be executed rather than inferred from old counts and new delays.

Each case records six mutually exclusive elapsed components: main thinking, fast thinking,
capture, dispatch, device waiting, and confirmation/human waiting. Unallocated advancement
is a separate seventh column. The actual logical-clock ledger must reconcile with elapsed
time. An incompletely timed overlap between model advancement and native execution keeps
elapsed unknown. Production Dart Timer/Stopwatch behavior remains intact and is distinct
from this fixture ledger. Real devices, real providers, and the Flutter codec are not run.

## Execute

Run from the repository root with the actual Gradle Test runtime classpath.
The init script exports the configured :app:testArm64DebugUnitTest classpath, test-class
directories, Java launcher, and Git identity. It does not guess build directories or mix
older standalone production classes into the run.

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

Use a new result directory each time. The mandatory suite actually executes the 25-case
legacy three-route control, four 24-case parameter groups, and the persistent-Loading
negative control. Individual-call and run baselines with the same M are executed once
within a batch. The negative control must actually attempt task while the original final
Search-results assertion remains false. A failed baseline still emits every case, but
that M receives no whole-cohort performance comparison.

CI preserves the Android JVM check's original exit status. If runtime metadata was
produced, measurement can still record results after a JUnit failure; this does not turn
that failed check green. Artifacts retain raw requests, responses, counts, assertions,
parameters, ledgers, commands, and source identity. Compact parameter results and the
per-case fast-request ranking also appear in job logs. Unexecuted points have no results.

## Outputs and eligibility

results.json contains each fixed 24-case cohort, descriptive totals, and comparison
eligibility. cases.tsv retains every route/case, failure, null, count, and ledger component.
fast-requests.tsv sorts all 24 cases within each group by descending fast requests, with
unknowns last. summary.md contains totals and timing components.

task-minus-single and task-minus-run are calculated only when all three routes pass all
24 original goals with known elapsed values and complete ledgers. Counts from an unfinished
task describe a prefix, not completed performance. Unknown never becomes zero.
Main counts remain scripted MCP ingress; fast counts remain production HTTP client.send.
Character columns retain main ToolOutput UTF-16 and actually delivered fast observations,
not full prompts, JSON wrappers, or tokens.

## Find measured break-even intervals

Run the four required points first. A later coarse grid fixes M at 200, 2000, 5000, and
8000 and actually tests F/M at 0, 0.1, 0.25, 0.5, 0.75, 1, 1.5, and 2, adding the required
C and D values for 34 distinct points. This command prints the plan without measuring:

~~~sh
python3 tooling/phone_task_benchmark/delay_sensitivity.py --suite coarse --plan-only
~~~

When the coarse run is authorized, execute --suite coarse into another fresh directory.
For each fixed M, the report lists only adjacent valid measured points whose signs differ,
plus actual zero-difference points. Invalid points are not bridged. Multiple sign-change
intervals remain separate. Unmeasured regions stay unknown; elapsed time, request counts,
and completion are not assumed globally monotonic in the fast delay.

Refinement requires another actual run with --suite points --point MAIN_MS:FAST_MS.
For example, --point 200:150 is merely a new input, not evidence that 150 is near a boundary.
State measured endpoints and resolution; do not extrapolate real-phone thresholds from
one fixed trajectory.
