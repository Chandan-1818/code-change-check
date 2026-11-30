# REQUIREMENTS_TRACEABILITY_MATRIX.md

Sources: synopsis sections 7, 9, 10, 18; blueprint sections 2, 12-14, 19; roadmap section 3; the TRAE handover prompt's mandatory list.
**Verification column:** VERIFIED (TASK 3/4) = implemented and covered by tests that pass in the recorded offline runs (`docs/verification/2026-11-30-task4-package.log`, 533 tests). "NV" = IMPLEMENTED — NOT VERIFIED (code and tests exist, never run with recorded output). "IP" = IN PROGRESS / PARTIAL. "NS" = NOT STARTED.
Test names are abbreviated; full lists are in `SOURCE_CODE_INVENTORY.md` section 5.

## A. Functional requirements (synopsis section 9)

| ID | Requirement | Implementation | Source files | Existing tests | Status | Remaining work |
|---|---|---|---|---|---|---|
| FR1 | Point to a Maven Java project | CLI takes a repo path; preflight validates the target repository first (single-module, JUnit 5, `.git` directory) and refuses/reduces otherwise (H9) | `SelectTestsCli`, `ExperimentCli`, `preflight/Preflight`, `preflight/PreflightResult` | `SelectTestsCliTest` (exit 2 on bad path), `ExperimentCliTest`, `PreflightTest`, `PreflightResultTest`, `PreflightCliIntegrationTest` | IP | Preflight DONE (H9, verified 2026-11-01-h9-focused-tests.txt / 2026-11-01-mvn-test-h9.txt); packaged entry (Ph. 12), API (Ph. 13) |
| FR2 | Detect changes between two versions | Git file diff, method and non-method detection; member-level (arity-aware) detection incl. constructors (H3); class-level (record/annotation-type) fingerprints and file classification for build/resource changes (H4) | `GitAnalyzer`, `JavaParserAnalyzer`, `MethodChangeDetector`, `MemberChangeDetector`, `MemberId`, `NonMethodChangeDetector`, `ChangedFileClassifier` | `GitAnalyzerTest`, `MethodChangeDetector*Test`, `MemberChangeDetectorTest`, `MemberIdTest`, `NonMethodChangeDetectorTest`, `ChangedFileClassifierTest` | IP | Stage A identity DONE (H3, verified 2026-11-01-mvn-test-h3.txt); class/record/build/resource triggers DONE (H4, verified 2026-11-01-mvn-test-h4.txt) |
| FR3 | Analyse call, inheritance, field-usage dependencies | Calls (name- and signature-based) plus constructor edges with resolved class (H3/TASK 4); syntactic field read/write edges keyed `ClassName#field`, incl. inherited fields attributed to the declaring superclass (TASK 4) | `DependencyGraph`, `DependencyGraphBuilder`, `TypeIndex`, `NonMethodChangeDetector` | `DependencyGraphBuilderIntegrationTest`, `DependencyGraphArityTest`, `FieldChangeImpactTest` | IP | Dispatch/inheritance DONE (TASK 1-3); shallow field edges DONE (TASK 4, syntactic NOT data-flow); full data-flow / Symbol Solver stage B remains a documented limitation |
| FR4 | Identify impacted classes/methods | Reverse BFS; configurable depth (unlimited default, H6); signature identity preserved at the seed hop AND beyond it (TASK 4: node's own declared types; varargs arity dropped); parent links for explanation chains (H7) | `ImpactAnalyzer`, `ImpactSet` | `ImpactAnalyzerIntegrationTest`, `ImpactAnalyzerDepthTest`, `MemberAwareSelectionIntegrationTest`, `ImpactSetExplanationChainTest`, `TransitiveOverloadIsolationTest`, `CallSiteResolutionImpactTest` | IP | Parent links and deleted-method callers DONE (H7); transitive overload identity DONE (TASK 4, verified 2026-11-30-task4-package.log) |
| FR5 | Identify related JUnit tests | Repo-wide discovery of `src/test/java/**.java` (`TestSourceProvider`); reachability to any JUnit 5 test-annotation node, including lifecycle attribution for `@Nested` (H7) | `ChangeImpactAnalyzer`, `TestSourceProvider`, `FileMappingDiscoverer` | `...TransitiveIntegrationTest`, `...OrderIntegrationTest`, `FileMappingDiscovererTest`, `TestSourceProviderTest`, `H7TestDiscoveryIntegrationTest` | IP | Discovery, other annotations and lifecycle DONE (H7, verified 2026-11-01-mvn-test-h7.txt) |
| FR6 | Select relevant subset | `analyzeTransitively` over `MemberId` changes (signature-aware, conservative fallback); a changed field also seeds its readers/writers (TASK 4); added/modified test methods selected unconditionally; removed-method callers reported (H7) | `ChangeImpactAnalyzer`, `TestSelectionReport`, `TestSourceProvider` | `ChangeImpactAnalyzer*Test`, `MemberAwareSelectionIntegrationTest`, `ExperimentRunnerTest`, `LargerSampleHistoryTest`, `H7TestDiscoveryIntegrationTest`, `FieldChangeImpactTest`, `OverloadRegressionEndToEndTest` | IP | Added/modified test selection DONE (H7); field-change seeds DONE (TASK 4, verified 2026-11-30-task4-package.log); Ph. 9 outstanding |
| FR7 | Execute selected tests via Maven/JUnit | `mvn test -Dtest=...` subprocess | `TestRunner`, `TestRunResult`, `IsolatedRevisionCheckout`, `ExperimentExecutor` | `TestRunnerIntegrationTest`, `TestRunnerExecutionHardeningTest`, `IsolatedRevisionCheckoutTest`, `SurefireReportParserTest`, `TestRunnerParseResultTest`, `ExperimentExecutorTest`, `SelectTestsCliExecuteTest` | VERIFIED (H8) | Timeout (configurable, process-tree kill), isolated temp checkout of the new revision, per-test Surefire XML, failure-vs-error, compile-failure detection all DONE and verified 2026-11-01-h8-focused-tests.txt / 2026-11-01-mvn-test-h8.txt |
| FR8 | Display changes, impact, selection, results | Console and Markdown tables | `SelectTestsCli`, `ExperimentRunner`, `ExperimentExecutor` | CLI and experiment tests | IP (console only) | Impact output, confidence, dashboard (Ph. 13, 15) |
| FR9 | Store/report results | CSV and Markdown only | `ExperimentRunner.toCsv` | `ExperimentCliTest` (CSV) | IP | DB or documented decision (Ph. 14); recorded result files |
| **FR10** | **Generate JUnit tests locally, including for projects with no tests** | Implemented: template/rule-based, fully local (JavaParser target discovery, JDK compiler + separate-JVM oracle capture). NOT AI-based | `testgen/*` (`TargetDiscoverer`, `CasePlanner`, `InputGenerator`, `OracleCapture`, `ReceiverBuilder`, `TestEmitter`, `GeneratedTestWriter`), `experiment/*` | `TargetDiscovererTest`, `TestGeneratorTest`, `TestEmitterTest`, `OracleCaptureTest`, `GeneratedSuiteRunnerIntegrationTest`, `NoExistingTestsProofTest` | VERIFIED (TASK 3/4) | Local acceptance DONE (TASK 4, verified 2026-11-30-task4-package.log); unsupported constructs skipped with a reason; not sophisticated AI generation |
| **FR11** | **Generate new/updated tests when source changes** | `IncrementalGenerator` classifies ADDED/MODIFIED/REMOVED/UNCHANGED, pins oracles (BEHAVIOUR_CHANGED keeps the old oracle), retires, refuses to overwrite accepted suites | `testgen/IncrementalGenerator`, `testgen/IncrementalPlanner`, `testgen/ManifestReader` | `IncrementalGeneratorTest`, `IncrementalPlannerTest`, `ManifestReaderTest` | VERIFIED (TASK 3/4) | G6 incremental rules DONE (TASK 4, verified 2026-11-30-task4-package.log) |
| **FR12** | **All generation and execution local; no external AI/cloud** | Satisfied: no AI/cloud/network dependency in `pom.xml` or in the generation/execution code; generation is template/rule-based and execution is local `mvn` | `pom.xml`, `testgen/*`, `TestRunner` | full suite (offline `mvn -o`) | VERIFIED (TASK 4) | No scanning test added; recheck performed by inspection and offline build |
| **FR13** | **Generated tests and manifest stored separately from tool's tests** | `generated-tests/<project>/<revision>/` (git-ignored); tool tests live in `com.analysis.tool.testgen` | `testgen/GeneratedTestWriter`, `.gitignore` | `GeneratedTestWriterTest`, `GeneratedTestWriterReplaceTest` | VERIFIED (TASK 4) | Layout + refusal to overwrite DONE |
| **FR14** | **Report methods that could not be generated, with reasons** | `DiscoveredMethod.skipped(..., reason)`; manifest `skipped` list; `TestEmitter` reports dropped/skipped counts | `testgen/DiscoveredMethod`, `testgen/TargetDiscoverer`, `testgen/TestEmitter` | `TargetDiscovererTest`, `TestEmitterTest` | VERIFIED (TASK 4) | Reason codes DONE |

## B. Objectives (synopsis section 7)

| ID | Objective | Implementation | Tests | Status | Remaining |
|---|---|---|---|---|---|
| O1 | Change detection | see FR2 | see FR2 | IP | see FR2 |
| O2 | Static impact analysis | see FR3/FR4 | | IP | |
| O3 | Test-to-code mapping | `ChangeImpactAnalyzer` test discovery + call graph; `TestSourceProvider` (H7) | `TestSourceProviderTest`, `H7TestDiscoveryIntegrationTest` | IP | H7 discovery DONE (2026-11-01-mvn-test-h7.txt); enum/record containers remain (GAP-13 partial) |
| O4 | Selection module | see FR6 | | IP | |
| O5 | Maven/JUnit integration | `TestRunner` in an isolated new-revision checkout; per-test Surefire XML parsing; timeout and compile-failure handling (H8) | `TestRunnerIntegrationTest`, `TestRunnerExecutionHardeningTest`, `IsolatedRevisionCheckoutTest` | VERIFIED (H8) | Correct-revision execution, timeout and per-test results DONE (2026-11-01-h8-focused-tests.txt); `mvn`-only assumption remains |
| O6 | Evaluate vs full suite | `EvaluationMetrics`, `ExperimentExecutor`, `FaultInjectionRunner` | `EvaluationMetricsIntegrationTest`, fault tests | IP | Record data (Ph. 18-19) |
| O7 | Reviewable report/interface | Console/Markdown | | IP | Dashboard (Ph. 15) |
| **O8** | **Local automatic test generation** | `testgen/` package (TASK 3): target discovery, case planning, oracle capture, JUnit 5 emission, separate storage | `NoExistingTestsProofTest`, `GeneratedSuiteRunnerIntegrationTest`, `IncrementalGeneratorTest` | VERIFIED (TASK 3/4) | template/rule-based, fully local; not AI |

## C. Non-functional requirements (synopsis section 10)

| Attribute | Current | Status | Remaining |
|---|---|---|---|
| Performance | O(N) caller scan; no measurement of analysis time | IP | Index reverse lookup; report analysis time with suite time |
| Accuracy | Name-based over-selects; safety gaps U under-select | IP | Close U gaps; fault-injection recall |
| Scalability | Untested beyond 16-revision sample | NS | Indexed graph; compatibility study |
| Maintainability | Packages loosely coupled; duplicate `discoverMappings` | IP | Deduplicate only as separate change |
| Usability | Console only | IP | Dashboard |
| Reliability (same input, same output) | `TreeSet`/sorted output in CLI; `HashSet` internally | IP | Determinism test |
| Determinism and locality (generator) | n/a | NS | G4/G5 byte-identical test |
| Isolation (generator) | n/a | NS | Separate JVM, timeout, separate storage |

## D. Mandatory requirements from the TRAE handover prompt

| ID | Requirement | Status | Implementation / remaining |
|---|---|---|---|
| MR-1 | Automatic test generation for Java source | VERIFIED (TASK 3/4) | `testgen/*`; template/rule-based, local |
| MR-2 | Generate tests when no existing suite | VERIFIED (TASK 3/4) | `experiment/NoExistingTestsProofTest` (temp repo, `src/test` stripped) |
| MR-3 | Additional/updated tests on source change | VERIFIED (TASK 3/4) | `IncrementalGenerator` + `IncrementalGeneratorTest` |
| MR-4 | Generation fully local | VERIFIED (TASK 4) | no external service; `pom.xml` clean; offline build |
| MR-5 | Execution fully local | VERIFIED (H8) | `TestRunner` local `mvn` in an isolated checkout |
| MR-6 | No external AI APIs / remote generation / cloud | VERIFIED (TASK 4) | satisfied by inspection + offline `mvn -o`; generation is not AI |
| MR-7 | Integration with Git change detection | VERIFIED (TASK 3/4) | `--generate` consumes the Git revision pair |
| MR-8 | Integration with impact analysis | VERIFIED (TASK 3/4) | generated sources are fed back through the analysis (`SelectTestsCliGeneratedFileSelectionTest`, `ChangeImpactAnalyzerExtraTestSourcesTest`) |
| MR-9 | Integration with dependency graph | VERIFIED (TASK 3/4) | manual + generated test sources both flow through `buildFromSources` |
| MR-10 | Integration with regression test selection | VERIFIED (TASK 3/4) | report separates manual and `[generated]` tests |
| MR-11 | Integration with test execution | VERIFIED (TASK 3/4) | selected generated tests copied into the temp checkout (`SelectTestsCliGeneratedExecuteTest`) |
| MR-12 | Generated tests separate from the tool's own tests | VERIFIED (TASK 3/4) | `generated-tests/<project>/<revision>/`, git-ignored; tool tests in `com.analysis.tool.testgen` |
| MR-13 | Never overwrite manual tests or accepted oracles | VERIFIED (TASK 3/4) | `GeneratedTestWriter` refuses to overwrite; pinned oracles in `IncrementalGenerator` |

## E. Evaluation metrics (synopsis section 18)

| Metric | Implementation | Tests | Status | Remaining |
|---|---|---|---|---|
| Test reduction % | `EvaluationMetrics` | `EvaluationMetricsIntegrationTest`, execute tests, `ExperimentExecutorTest` (60.0% at V5) | NV | "n/a" handling, synthetic unit test |
| Time reduction % | `EvaluationMetrics` | informational only | NV | 3-run average, larger target |
| Precision | `eval/PrecisionRecall` (exact); `FaultInjectionEvaluator` (experiment); `FaultInjectionRunner.percent` (legacy proxy) | `PrecisionRecallTest`, `EvaluationReportTest`, `GroundTruthEvaluatorTest`, `GroundTruthEvaluationIntegrationTest` | VERIFIED (H10) | Stated as lower bound (D-16); experiment result 0.6727 over 17 faults; docs/verification/2026-11-01-h10-ground-truth-experiment.txt |
| Recall | `eval/PrecisionRecall` (exact); `FaultInjectionEvaluator` (experiment) | same as Precision | VERIFIED (H10) | Recall=1.0000 exact (zero FN) across 17 faults; docs/verification/2026-11-01-h10-ground-truth-experiment.txt; GAP-17 CLOSED |
| Selection effectiveness | pass/fail compare via `ExperimentExecutor.isHealthy` | `ExperimentExecutorTest` | IP | Recorded runs |
| Method test coverage (generator) | none | none | NS | 13.4 |
| Generation success/validity | none | none | NS | 13.4 |
| Fault detection gain | `experiment/FaultDetectionExperiment` (two-arm, shared mutant) | `FaultDetectionExperimentTest` (14 tests, docs/verification/2026-11-01-g8-focused-tests.txt) | VERIFIED (fault-detection gain, G8 PARTIAL) | 17 single-line V16 faults: manual-only 15/17=0.8824, manual+generated 16/17=0.9412, additional detection = 1 (`Calculator.negate`), regressions = 0, undetected in both = 1 (`CheckoutService.quote`); docs/verification/2026-11-01-g8-experiment.txt, experiments/fault-detection-report.md, experiments/fault-detection-results.json. Coverage before/after and supported-vs-skipped still NS |

## F. Scenario matrix (roadmap TS-01..TS-26) with evidence from the code

| ID | Scenario | Existing related tests | Status |
|---|---|---|---|
| TS-01 | One method body changed | `ExperimentRunnerTest`, `...TransitiveIntegrationTest` | NV |
| TS-02 | Methods in different classes changed | `ChangeImpactAnalyzerIntegrationTest` (legacy) | NV |
| TS-03 | Changed method no test reaches | `SelectTestsCliWarningTest`, `...ReportIntegrationTest` | NV |
| TS-04 | New method added | `LargerSampleHistoryTest`, `...TransitiveIntegrationTest` (V3->V4) | NV |
| TS-05 | Method deleted | `SelectTestsCliRemovedTest`, `...DeletedFileIntegrationTest` | NV (flagging of referencing tests missing) |
| TS-06 | Class header/annotation/field/ctor changed | `NonMethodChangeDetectorTest`, `ChangeImpactAnalyzerNonMethodChangeTest`, `FieldChangeImpactTest` (a field change reaches its readers/writers, incl. an inherited field attributed to the declaring superclass) | IP (partial; H4 covers records + annotation types; TASK 4 adds shallow syntactic field-read/write edges and constructor-overload typing; enum/nested-class headers still whole-file) |
| TS-07 | Several methods in one class | partly `LargerSampleHistoryTest` | IP |
| TS-08 | Many tests reach one method | `...OrderIntegrationTest`, `LargerSampleHistoryTest` | NV |
| TS-09 | No change / no tests affected | compare-to-self tests | NV |
| TS-10 | Call chain depth >= 3 | `LargerSampleHistoryTest` (V13->V14) | NV |
| TS-11 | Multiple commits spanned | `ExperimentRunnerTest` | NV |
| TS-12 | Selected test fails | `FaultInjectionRunnerTest` | NV |
| TS-13 | Invalid repo or commit | `SelectTestsCliTest`, `ExperimentCliTest` (exit 2) | NV |
| TS-14 | `pom.xml`/resource changed | `ChangedFileClassifierTest`, `ChangeImpactAnalyzerBuildResourceFallbackTest` | VERIFIED (H4: FALLBACK + select-all, 2026-11-01-mvn-test-h4.txt) |
| TS-15 | Unparseable source | none | NS |
| TS-16 | Overloaded method modified | `MemberAwareSelectionIntegrationTest` (different-arity overload not selected), `MemberChangeDetectorTest`, `MethodChangeDetectorSafetyTest`, `QualifiedOverloadEndToEndTest` (same-arity, same-simple-name-different-package overloads stay separate), `QualifiedOverloadGraphTest`, `QualifiedOverloadIdentityTest`, `CanonicalParameterTypeTest`, `TransitiveOverloadIsolationTest` (identity beyond the first hop), `CallSiteResolutionImpactTest` (constructor overloads kept apart by type), `OverloadRegressionEndToEndTest` (controlled-repo over-selection regression + varargs) | VERIFIED (TASK 3/4: same-arity overloads separated by canonical parameter type incl. package; transitive-hop identity, constructor typing and varargs preserved; docs/verification/2026-11-30-task4-package.log) |
| TS-17 | Test file added/modified | `H7TestDiscoveryIntegrationTest` (`addedTestMethodIsSelectedUnconditionally`, `modifiedTestMethodIsSelectedUnconditionally`, `nonConventionallyNamedTestFileIsDiscoveredAndAssociated`) | VERIFIED (H7, 2026-11-01-mvn-test-h7.txt) |
| TS-18 | Change via `@BeforeEach` only | `H7TestDiscoveryIntegrationTest` (`changeReachableOnlyThroughBeforeEachSelectsTheClassTests`), `TestSourceProviderTest` | VERIFIED (H7, 2026-11-01-mvn-test-h7.txt) |
| TS-19..TS-26 | Generation scenarios (no tests, add, modify, remove, unsupported target, output location, determinism, uncompilable target) | `NoExistingTestsProofTest` (no tests), `IncrementalGeneratorTest` (add/modify/remove/retire, pinned oracle), `GeneratedTestWriterTest`/`GeneratedTestWriterReplaceTest` (location, no overwrite), `TargetDiscovererTest` (unsupported → skipped with reason), `TestGeneratorTest`/`GeneratedSuiteRunnerIntegrationTest` (compile + execute + reproducible) | VERIFIED (TASK 3/4, 2026-11-30-task4-package.log) for no-tests/add/modify/remove/unsupported/location/determinism/compile+execute; uncompilable-target reporting only partially covered |

## G. Traceability to gaps
FR2: GAP-01..04, 12, 20. FR3: 05, 06. FR4: 07, 24. FR5/FR6: 08-11, 13, 16. FR7: 14, 15, 16. FR9: 22. FR10-14 and O8: GAP-25. Backend/DB/UI: GAP-26. Tests env: GAP-18. Entry point: GAP-21.
H4 closes GAP-04 (build/resource changes → FALLBACK + select-all) and advances GAP-03 (record/annotation-type fingerprints, unexplained-change uncertainty trigger); verified by docs/verification/2026-11-01-mvn-test-h4.txt.
H2 closes GAP-18 (configurable sample path: system property `rts.sample` > env `RTS_SAMPLE_PROJECT` > default, with an actionable diagnostic for a missing/invalid path); verified by docs/verification/2026-11-01-mvn-test-h2.txt.
H7 closes GAP-08 (repo-wide test discovery instead of `Foo`->`FooTest` only), GAP-09 (lifecycle attribution), GAP-10 (added/modified tests selected unconditionally), GAP-11 (removed-method callers reported as potentially broken) and GAP-24 (parent links / explanation chain); it advances GAP-13 (nested types now use an enclosing-type identifier, but enum/record test containers are still not inspected, so GAP-13 stays partial); verified by docs/verification/2026-11-01-mvn-test-h7.txt (249 tests). GAP-06 (callee class UNKNOWN) stays OPEN, which also limits the explanation chain's terminal node.
H8 closes GAP-14 (`--execute` now runs in an isolated temporary checkout of the requested new revision via `IsolatedRevisionCheckout`, so stale working-tree sources can no longer be executed), GAP-15 (configurable `TestRunner` timeout with process-tree termination, reported distinctly as timed out and logged) and GAP-16 (per-test results from Surefire XML, with assertion failures distinguished from execution errors and compilation failures detected separately); verified by docs/verification/2026-11-01-h8-focused-tests.txt (24 focused tests) and docs/verification/2026-11-01-mvn-test-h8.txt (269 tests).
H10 closes GAP-17 (ground-truth precision/recall evaluation): new `eval` package establishes a reproducible evaluation framework; `FaultInjectionEvaluator` runs the experiment using fault-injection-established ground truth (failing tests at the mutant revision); 17-fault experiment at V16 produced TP=37, FP=18, FN=0, precision=0.6727 (lower bound, D-16), recall=1.0000 (exact); verified by docs/verification/2026-11-01-h10-focused-tests.txt (40 focused tests), docs/verification/2026-11-01-mvn-test-h10.txt (334 tests), and docs/verification/2026-11-01-h10-ground-truth-experiment.txt (experiment run). Remaining limitation: ground truth covers only single-line faults at V16; multi-line, logic-level, and cross-method faults are not yet evaluated.
TASK 4 advances GAP-05/06 partially and GAP-25: (a) overload/signature identity is now preserved BEYOND the first hop (a node's own declared parameter types), fixing a transitive over-selection regression
(`impact/TransitiveOverloadIsolationTest`, `impact/OverloadRegressionEndToEndTest`); (b) a varargs trailing parameter no longer narrows by arity (`ImpactAnalyzer.lastParameterIsArrayLike`); (c) constructor overloads are kept apart by declared type via the new package-aware `DependencyGraph.getConstructorCallersByTypes` (used by `impact/CallSiteResolutionImpactTest`); (d) shallow syntactic field read/write dependency edges were added (`DependencyGraph.addFieldAccess`,
`DependencyGraphBuilder.addFieldAccesses`, `TypeIndex.declaringTypeOfField`, `NonMethodChangeDetector.changedFields`, seeding in `ChangeImpactAnalyzer`), verified by `impact/FieldChangeImpactTest`. Every change is conservative (over-select, never under-select) and none of the previously-open limitations (GAP-06 callee class UNKNOWN, full data flow) is claimed closed. Verified by docs/verification/2026-11-30-task4-package.log (533 tests, offline `mvn -o clean package`).
