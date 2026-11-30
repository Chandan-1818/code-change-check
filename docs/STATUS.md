# Implementation status (evidence-based)

Latest (2026-11-30, branch feature/complete-live-demo): **FINAL TASK — local web dashboard, execution
reporting correction and the 90% failure-detection threshold** — VERIFIED. The core engine was left
intact; the task adds a loopback-only browser interface, separates workflow completion from the target
project's test result, and classifies regression-detection effectiveness against a configurable 90%
threshold. No architecture was rewritten, no dependency was added, and no existing test was weakened.

**Production changes (additive).** Three new packages plus the dashboard front end:

* `web/` — `WebServer` (JDK `com.sun.net.httpserver.HttpServer`, bound to `InetAddress.getLoopbackAddress()`
  only; JSON request/response; single-job model; `409` on a duplicate run), `WebMain` (entry point,
  `--port=`, `--no-open`), `WorkflowJob` (job state + truthful stage list) and `Json` (small parser/builder;
  no JSON dependency). Operations: analyze / analyze+select / generate / full — all driven through the
  existing `AnalysisWorkflow`.
* `report/` — `WorkflowStatus`, `TestExecutionStatus`, `RegressionDetectionStatus` and `FailureDetection`
  (FDR by test identity `Class#method`, default/min/max threshold 90/50/100, N/A on a zero denominator,
  NOT_EVALUATED when the full-suite comparison is unavailable).
* `progress/` — `ProgressListener` with the twelve real stage keys; the CLI stages are reported verbatim
  and **no percentage is fabricated**.
* Front end `src/main/resources/web/{index.html,styles.css,app.js}` — repository input, the four
  operations, the security-confirmation modal, the stage timeline, the A–E result panels, the four
  independent metrics, the threshold control and the log/report viewer.
* Modified: `workflow/AnalysisWorkflow` (`Result` now carries the two statuses, the full/selected
  `TestRunResult`s and the `FailureDetection`, with `classify()` / `reclassify(threshold)`),
  `execution/TestResult` + `execution/SurefireReportParser` (per-test failure type/message/detail read
  verbatim from Surefire XML), and `cli/DemoCli` (`--web` mode). The dashboard **re-implements no impact
  analysis, test selection or classification** — it is a thin serializer of the engine's result.

**Defect found and fixed during validation.** Launching `--web` from the packaged JAR printed its banner
and then exited immediately: `com.sun.net.httpserver`'s dispatcher thread does not keep the JVM alive on
every JDK, so returning from `main()` shut the loopback server down. `WebMain` now blocks the main thread
until the user stops it (Ctrl+C), and the packaged JAR was re-verified to stay up and serve `/`,
`/app.js` and `/api/health`.

**Tests added (34, all new).** `report/FailureDetectionTest` (13 — FDR identity matching, the 90%
boundary, 80% below, 0% missed-failure, N/A on zero failures, NOT_EVALUATED when the full run is absent /
has no per-test detail / failed to compile, threshold clamping and reclassification without rerunning),
`workflow/WorkflowClassificationTest` (10 — the four-way status separation of task §8) and
`web/WebServerTest` (11 — HTTP API: URL/revision/operation/confirmation validation, duplicate-run
rejection, a real temp-repo analyse returning the engine result, and threshold reclassification without
rerun). No previously passing test was modified, weakened or skipped.

**Validation (final task).** Focused batch `mvn -o test -Dtest=FailureDetectionTest,WorkflowClassificationTest,WebServerTest`
= **34 run, 0 failures, BUILD SUCCESS** (`docs/verification/2026-11-30-final-focused-tests.log`). Full
`mvn -o test` = **567 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**
(`docs/verification/2026-11-30-final-full-test.log`). `mvn -o clean package` = **567 run, 0 failures, 0
errors, 0 skipped, BUILD SUCCESS**, shaded JAR rebuilt (`docs/verification/2026-11-30-final-package.log`).
`jar tf` confirms `web/index.html`, `web/styles.css`, `web/app.js` and the `com/analysis/tool/web/*`
classes are packaged. Existing CLI behaviour is preserved (`DemoCli`, `RemoteWorkflowCli`, `InteractiveCli`
tests still pass) and `--help` shows the new `--web [--port=8080]` mode
(`docs/verification/2026-11-30-final-cli-help.txt`).

**Honest scope note.** Verification was automated (unit + HTTP-API integration + packaged-JAR launch
smoke check); no manual click-through of the browser UI was performed.

Previous (2026-11-30, branch feature/complete-live-demo): **TASK 4 — transitive impact identity,
call-site resolution, field-dependency edges and end-to-end validation** — VERIFIED. TASK 1–3 made
identity *signature-aware* and *package-aware* at the FIRST hop leaving a change. TASK 4 closes four
remaining correctness gaps without changing the architecture and without weakening the conservative
(over-select, never under-select) stance.

1. **Overload identity was lost beyond the first hop (root cause).** `ImpactAnalyzer.callersOf` used
   `arity = depth == 1 ? seedArities.get(current) : null` and `declaredTypes = depth == 1 ?
   seedParameterTypes.get(current) : null`, so from the second hop onward a node was matched by
   class + name only. A change to `A.a()` reached `B.m(A,int)` and then implicated the callers of the
   *unrelated* overload `B.m(A,String)` (same class, same name, same arity). Fix: beyond the first
   hop the current node **is** a known declaration, so its own declared parameter types
   (`current.getParameterTypes()`) are used to keep overloads apart, and arity is used as a filter
   only when the member cannot be varargs. Verified by
   `impact/TransitiveOverloadIsolationTest#overloadIdentityIsPreservedBeyondTheFirstHop` (the second
   hop selects `t1`, not `t2`).

2. **Varargs arity was an unsound narrowing filter (root cause).** A varargs parameter is
   canonically `T[]`, so a changed `f(int...)` has declared arity 1, but a call site may pass any
   number of arguments (`f(1,2,3)`). The seed-hop arity narrowing therefore wrongly excluded
   multi-argument call sites of a changed varargs method. Fix: the new
   `ImpactAnalyzer.lastParameterIsArrayLike` drops arity narrowing whenever the trailing declared
   parameter is an array/varargs — at the seed hop and beyond — while the type filter still applies.
   Verified by
   `impact/OverloadRegressionEndToEndTest#changingAVarargsMethodStillSelectsAMultiArgumentCaller`.

3. **Constructor overloads were matched by arity alone (root cause).** `A(int)` and `A(String)`
   share arity 1, so a change to one constructor selected the callers of both. Fix: a package-aware
   `DependencyGraph.getConstructorCallersByTypes(className, packageName, arity, declaredParameterTypes)`
   (the old 3-arg form now delegates to it with a `null` package), used by `ImpactAnalyzer` whenever
   the changed constructor's declared types are known. This separates same-arity overloads **and**
   same-simple-name constructors in different packages in one lookup. Verified by
   `impact/CallSiteResolutionImpactTest#constructorOverloadsAreKeptApart`.

4. **A field change could not reach code that only USES the field (new capability).** The call graph
   alone cannot bridge "field changed" → "member that reads/writes it but calls no method of the
   declaring class". TASK 4 adds a deliberately **shallow, syntactic** (NOT data-flow) field
   dependency: `DependencyGraph.addFieldAccess`/`getFieldAccessors` (keyed `SimpleClassName#field`,
   matching the tool's conservative simple-name stance); `DependencyGraphBuilder.addFieldAccesses`
   (records `f`, `this.f`, `super.f`, `Type.f`, and a resolvable `x.f` for a local/parameter/field
   receiver; a nested/array/chained receiver is skipped); `TypeIndex.declaringTypeOfField`
   (attributes an inherited read to the declaring superclass);
   `NonMethodChangeDetector.changedFields` (changed/removed fields only — a pure field addition is
   NOT reported, since it cannot alter existing behaviour); and seeding in `ChangeImpactAnalyzer`
   (the readers/writers of a changed field are added to the conservative superset, never used to
   narrow). A spurious key can never match a real changed field, so these edges can only
   over-select. Verified by `impact/FieldChangeImpactTest` (graph-level attribution, inherited-field
   attribution to the superclass, and an end-to-end field change selecting the reader's test).

**Call-site resolution (Step 2B).** `impact/CallSiteResolutionImpactTest` (12) exercises every
required form at the graph+impact level: direct, overloaded, same-name-across-packages (kept apart by
package), chained, constructor overloads, static calls, imported vs fully-qualified types, generic
types (erased), arrays/varargs, inheritance dispatch (change to `Sub.m` reaches a caller dispatching
through a `Base` reference), interface dispatch, and an ambiguous/unresolved receiver kept
conservatively (the caller is never hidden).

**Regression test selection (Step 2D).** Existing coverage (prior tasks) already verifies changed →
direct → transitive → tests, overload/package isolation, static/constructor/inheritance/interface
dispatch, deleted/added methods, added tests, no-test repositories, test-to-production mapping,
confidence levels, determinism and false-positive/false-negative behaviour. TASK 4 adds the
transitive-overload isolation and varargs/field cases above; no previously-passing test was modified,
weakened or skipped.

**Local JUnit generation (Step 3).** The generator is **template/rule-based, NOT AI**, and runs fully
locally (JavaParser + JDK compiler + a separate JVM for oracle capture; no external API, no cloud).
Its behaviour was re-audited: a source class with no existing tests is discovered and given a first
suite (`experiment/NoExistingTestsProofTest`); generated tests are stored separately under
`generated-tests/<project>/<revision>/` (`testgen/GeneratedTestWriter*Test`, which refuses to
overwrite); the emitted JUnit 5 suite compiles and executes locally
(`experiment/GeneratedSuiteRunnerIntegrationTest`); source changes drive add/modify/change/retire
classification (`testgen/IncrementalGeneratorTest`); manually written tests are never touched; an
un-capturable oracle and unsupported constructs are reported/skipped honestly rather than fabricated;
and generation is reproducible (seed 42). No critical defect was found; see the limitations below.

**Files changed (production, 6).** `graph/DependencyGraph.java`,
`graph/DependencyGraphBuilder.java`, `graph/TypeIndex.java`,
`impact/ChangeImpactAnalyzer.java`, `impact/ImpactAnalyzer.java`,
`impact/NonMethodChangeDetector.java`.

**Tests added (18, all new).** `impact/CallSiteResolutionImpactTest` (12),
`impact/FieldChangeImpactTest` (3), `impact/TransitiveOverloadIsolationTest` (1),
`impact/OverloadRegressionEndToEndTest` (2, the Step-4 controlled-repository regression).

**Validation (STEP 5).** 5.1 focused batch
`mvn -o test -Dtest=CallSiteResolutionImpactTest,OverloadRegressionEndToEndTest,TransitiveOverloadIsolationTest,FieldChangeImpactTest,ControlledProjectImpactValidationTest,PackageOverloadImpactValidationTest,QualifiedOverloadEndToEndTest,DependencyImpactScenariosTest,ImpactAnalyzerOverloadTypeTest,ChangeImpactAnalyzerNonMethodChangeTest,NonMethodChangeDetectorTest`
= **68 run, 0 failures, BUILD SUCCESS** (`docs/verification/2026-11-30-task4-focused-tests.log`).
5.2 full `mvn -o test` = **533 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**
(`docs/verification/2026-11-30-task4-after-impactfix-full-test.log`). 5.3 `mvn -o clean package` =
**533 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**, shaded JAR
(`CODE-CHANGE-ANALYSIS-1.0-SNAPSHOT.jar`) rebuilt (`docs/verification/2026-11-30-task4-package.log`).
5.4 deterministic end-to-end: `OverloadRegressionEndToEndTest` runs the full pipeline **twice** per
case and asserts the selected tests, impacted methods and changed members are identical; the whole
suite was also re-run with the same result. 5.5 `git diff --check` = clean (only LF→CRLF warnings).
5.6 no regression: the suite grew only by the 18 new tests (515 + 18 = 533) and every previously
passing test still passes.

**Remaining limitations (TASK 4 scope).** Field analysis is syntactic, not data-flow: a field reached
only through a nested/array/chained receiver, or through a getter the analysis cannot name, is not
linked (the call graph may still bridge it). Field keys use the SIMPLE class name, so same-simple-name
classes in different packages collapse into one key (over-select, never hide). Transitive hops still
narrow by class/hierarchy plus the node's own declared types; argument-type inference at an
unresolved call site remains coarse. Constructors/overloads resolved only when the declared types are
available — an unresolved spelling stays conservative. This is **not** Java-compiler-level resolution,
and external/arbitrary repositories are not claimed to be universally supported.

Previous (2026-11-29, branch feature/complete-live-demo): **TASK 3 — fully qualified type identity,
parameter normalisation and overload resolution** — VERIFIED. TASK 2 made identity *signature-aware*
(class + package + name + declared parameter types) and resolved types by JLS order, but the
comparison used to decide whether two DECLARED types are the same was still the coarse, package-blind
`MemberId.possiblyCompatible`. That check answered only "are these two categories interchangeable?"
(NUM/BOOL/STR/REF), so `com.alpha.Customer` and `com.beta.Customer` — the same simple name in
different packages — were treated as the same type and a change to one overload also implicated the
caller of the other. TASK 3 adds a package-aware comparison and routes every DECLARED-type decision
through it, without weakening the deliberately conservative behaviour used elsewhere.

1. **Same simple name, different packages were conflated (root cause).** TASK 3's reproduction
   (new `impact/QualifiedOverloadEndToEndTest`) declares
   `CustomerService.process(com.example.alpha.Customer)` and `process(com.example.beta.Customer)`
   with callers `Caller.runAlpha()` and `Caller.runBeta()`. Changing **only** the alpha overload
   reported `[Caller#runAlpha, Caller#runBeta]` before the fix, because
   `ImpactAnalyzer.signatureMatches` compared the seed's declared types to the node's declared types
   with `MemberId.possiblyCompatible(declared, declared)`, which returns `true` for any two reference
   types. Fix: a new `MemberId.sameOrCompatibleType(declared, actual)` performs the category check
   first and then, only when both sides name the **same** base type, requires the same array
   dimension and a matching (suffix-equal) package qualifier; a differing base name, an
   unqualified/unresolved spelling, or an unknown type stays compatible (conservative).
   `ImpactAnalyzer.signatureMatches` and `DependencyGraph.typesMatch` now call it. Verified by the
   reproduction test now reporting exactly `[Caller#runAlpha]` (and, mirrored, `[Caller#runBeta]`),
   with no regression in the full suite.

2. **The rule for "same actual Java type, different syntax" (Group 2).**
   `MemberId.normalizeParameterType` / the parser's `canonicalParameterType` already reduce every
   accepted spelling of one type to one string: an explicit single-type import
   (`import com.alpha.Customer;` + `Customer`) and the fully qualified name (`com.alpha.Customer`)
   agree; `java.lang.String` and `String` agree; generics are erased to the raw type
   (`List<String>` ≡ `List<Integer>` ≡ `java.util.List` after import resolution); a varargs parameter
   `T...` keeps its binary `T[]` form; array dimensions are preserved so `f(int)` and `f(int[])`
   (two legal overloads) stay distinct; nested types and type variables are handled
   (type variables are reduced to a single `UNKNOWN`-safe placeholder so they never *falsely*
   unify two concrete types). Primitives remain distinct from their boxed references and from each
   other.

3. **Import / package resolution cases A–I (covered by the new tests).** Fully-qualified reference;
   explicit single-type import; same-package (no import); `java.lang` (`String`); wildcard import
   (`import com.alpha.*;` → `Customer`) resolved only when it is *unique*; a conflicting simple name
   where the explicit single-type import **wins** (JLS 6.4.1); nested type via a qualified name;
   a static import does not introduce a type name; and a genuinely ambiguous or unresolved
   reference stays `UNKNOWN` and is matched conservatively (never hides a change).

4. **Conservative fallback preserved (not weakened).** The coarse `possiblyCompatible` is unchanged
   and still governs call-site argument inference (`DependencyGraphBuilder`) and any case where a
   spelling is unqualified or unresolved, so the tool can still over-select (never under-select)
   when it lacks package evidence. Only two DECLARED-type decision points were switched to the
   package-aware check. The TASK 1/2 behaviours — class/hierarchy scoping at every hop, disjoint
   direct/transitive labels, seed exclusion, `UNKNOWN` never dropped — are unchanged.

**Files changed (production).** `graph/MemberId.java` (new `sameOrCompatibleType` plus the private
helpers `baseType`/`arrayDimensions`/`qualifierOf`/`isQualifierSuffix`; `possiblyCompatible` Javadoc
now points at the package-aware variant), `impact/ImpactAnalyzer.java` (`signatureMatches` uses it),
`graph/DependencyGraph.java` (`typesMatch` uses it). No other production file changed for TASK 3; the
parser/builder changes that feed canonical declared types were already in place from TASK 2.

**Tests added (47, all new).** `graph/CanonicalParameterTypeTest` (20): primitive/boxed distinction,
`java.lang` equivalence, single-type import vs fully-qualified equivalence, generics erasure, array
dimensions preserved, varargs ≡ array, nested types, type variables, same-simple-name across packages
kept distinct, unqualified/unresolved kept conservative. `graph/QualifiedOverloadIdentityTest` (8):
the two `process(Customer)` overloads in different packages are distinct identities; import vs
fully-qualified spellings of the same type are the same identity; the mirror cases. `parser/
JavaParserAnalyzerTypeIdentityTest` (13): declaration-level extraction of canonical parameter types
for the A–I resolution cases plus constructors, `equals`/`hashCode` and enhanced-for. `graph/
QualifiedOverloadGraphTest` (3): the two same-simple-name overloads are two distinct graph nodes and
each call site connects to the matching node (edges never conflated). `impact/
QualifiedOverloadEndToEndTest` (3, the reproduction): a body-only change to one overload runs the
full `ChangeImpactAnalyzer` pipeline and selects only that arm's chain (changed =
{`CustomerService#process`}, direct = {`Caller#runAlpha`}, transitive = {`Facade#processAlpha`},
selected test = `AlphaTest#testAlpha`, the beta arm never implicated), the mirrored beta case, and
determinism across repeated runs.

**Validation (Phase 8).** 8.1 focused suite
`mvn -o test -Dtest=CanonicalParameterTypeTest,QualifiedOverloadIdentityTest,JavaParserAnalyzerTypeIdentityTest,QualifiedOverloadGraphTest,QualifiedOverloadEndToEndTest,MemberIdTest,MethodSignatureIdentityTest,PackageAwareTypeResolutionTest,DependencyGraphOverloadTypeTest,ImpactAnalyzerOverloadTypeTest,PackageOverloadImpactValidationTest,TypeIndexTest,MemberChangeDetectorTest`
= **88 run, 0 failures, BUILD SUCCESS** (`docs/verification/2026-11-29-task3-focused-tests.log`).
8.2 full `mvn -o test` = **515 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**
(`docs/verification/2026-11-29-task3-full-test.log`). 8.3 `mvn -o clean package` = **515 run, 0
failures, 0 errors, 0 skipped, BUILD SUCCESS**, shaded JAR rebuilt
(`docs/verification/2026-11-29-task3-package.log`). 8.4 repeatability: the end-to-end tests were run
twice with **identical** results (`docs/verification/2026-11-29-task3-end-to-end.log`). 8.5 no
regression: the full suite grew only by the 47 new tests (468 + 47 = 515) and every previously
passing test still passes.

**Remaining limitations.** A genuinely ambiguous or unresolved parameter type (two same-simple-name
declared types with no import selecting one, or an external type) stays `UNKNOWN` and is matched
conservatively, so it can still over-select — a measured, deliberate trade-off (never hides a
change). Transitive hops (depth ≥ 2) still narrow by class/hierarchy, not by argument type, because a
transitive caller's overload is unknown. Wildcard imports are honoured only when the simple name is
unique in that package. Field/data-dependency edges remain out of scope (as in TASK 1/2), and a
type-variable parameter is normalised to an `UNKNOWN`-safe placeholder, so two methods that differ
only in the bound of a type variable are not separated.

Previous (2026-11-29, branch feature/complete-live-demo): **TASK 2 — signature-aware method identity,
overload collisions and package-level type resolution** — VERIFIED. TASK 1 fixed *edge* targeting by
declaring class and hierarchy; two collision-prone name-only identities remained, and TASK 2 replaces
both with package/signature-aware ones used as the graph's real primary key (not a display-only change).

1. **Overloaded methods collapsed to one graph node (root cause).** `MethodNode` identity was
   `className + methodName`, so `f(int)` and `f(String)` produced the *same* node; a change to one
   overload therefore marked every caller of the name. Fix: `MethodNode` now carries the declaring
   **package** and the **declared parameter types**, and `equals` compares class *and* package *and*
   member name *and* parameter types. `f(int)`, `f(String)` and `f(int,int)` are three distinct nodes.
   `hashCode` is deliberately `className + methodName` only, so a legacy wildcard node (unknown
   package/parameter types) still lands in the same bucket as the concrete node it must match; distinct
   overloads then separate via `equals`. Return type is intentionally NOT part of identity (it cannot
   distinguish Java overloads).

2. **Parameter types were not part of the identity (root cause).** `MemberId` carried types, but the
   graph node - the actual primary key in `DependencyGraph`'s maps - did not, so overloads merged. Fix:
   the same signature identity is now used end-to-end: `MethodNode` (graph), `MemberId` (change
   detection) and `JavaParserAnalyzer`/`MethodInfo` (declaration) all derive parameter types through one
   normaliser.

3. **Types were identified by simple name (root cause).** `TypeIndex` keyed declarations by simple name,
   so `com.example.alpha.Service` and `com.example.beta.Service` could be conflated, and a single-type
   import did not shadow a same-package type. Fix: `TypeIndex.TypeInfo` now records the qualified name
   and package, each compilation unit's single/wildcard imports, and raw super-class/interface
   references; resolution goes through `resolveQualifiedTypeName(reference, package, singleImports,
   wildcardImports)` in JLS order - fully-qualified → single-type import (shadows same-package, JLS
   6.4.1) → same package → unique declared simple name → wildcard import - returning `null` when
   ambiguous/unresolved so the caller keeps its conservative fallback. `findType` now prefers an exact
   qualified-name match before falling back to an unambiguous simple name.

**New identity format.**

- Graph node: `MethodNode(className, packageName, methodName, parameterTypes)`; display identifier
  `Package.Class#method(param,param)` (`toIdentifier`). Constructors use the sentinel name `<init>`, so
  a constructor never collides with a method.
- Change identity: `MemberId(className, packageName, memberName, arity, kind, parameterTypes)` with
  `getQualifiedClassName()`.
- Parameter-type normalisation: `MemberId.normalizeParameterType` erases generics and the package
  qualifier (`java.lang.String` ≡ `String`) but **preserves** array/varargs decoration, so `f(int)` and
  `f(int[])` (two legal overloads) stay distinct; a varargs parameter `T...` normalises to `T[]`, its
  binary form, so `f(String...)` and `f(String[])` agree.
- Conservative wildcard: an unknown package or unknown parameter types on *either* side matches
  anything, so a name-only query, an unresolved receiver, or an older caller never hides a change.

**Files changed (production).** `graph/MethodNode.java` (package + parameter-type identity),
`graph/MemberId.java` (`normalizeParameterType`, `getQualifiedClassName`, package-aware factories),
`graph/TypeIndex.java` (per-CU imports, qualified-name + package `TypeInfo`, `resolveQualifiedTypeName`,
qualified hierarchy: `selfAndSupertypesQualified`/`subtypesOfQualified`/`supertypesDeclaringQualified`/
`directSubtypesQualified`, exact-match `findType`), `graph/DependencyGraphBuilder.java` (package-qualified
callee resolution, signature-bearing caller/callee nodes), `graph/DependencyGraph.java`
(`getConstructorCallers`/`constructorClasses` with package; `getCallersScoped` accepts a node by simple
*or* qualified class name), `impact/ImpactAnalyzer.java` (staged signature→class→name node matching;
package-aware `acceptableClasses` at every hop), `impact/ChangeImpactAnalyzer.java` and
`impact/MemberChangeDetector.java` (package-carrying `MemberId`), `impact/TestSourceProvider.java`
(test nodes carry the declaring package), `parser/JavaParserAnalyzer.java` and `parser/MethodInfo.java`
(extract the declaring package; normalise parameter types).

**Tests added (20).** `graph/MethodSignatureIdentityTest` (10): same name/different parameter types;
same arity/different reference types; different parameter counts; primitive vs boxed reference; array vs
element type; varargs normalised to the array form; constructor overloads distinct and never equal to a
method; recursive overloads resolve to their own overload; identical signatures in different
classes/packages; unknown parameter types degrade to a wildcard. `graph/PackageAwareTypeResolutionTest`
(8): same class name in two packages stays separate; same name in different packages with inheritance;
cross-package call resolves to the declaring package; imported identical simple names; fully-qualified
reference; same-package resolution without an import; ambiguous simple name stays unresolved yet still
finds the caller; unresolved external type is `UNKNOWN` and keeps the fallback.

**Phase 7 real-project validation.** `impact/PackageOverloadImpactValidationTest` (2) builds a throwaway
Git repo with `com.example.alpha.Service` (`calculate(int)`/`calculate(String)`/`helper(int)`),
`alpha.Manager` (`runInt`→`calculate(1)`, `runString`→`calculate("x")`), `alpha.Facade`
(`processInt`/`processString`), `com.example.beta.Service` (`calculate(int)`, same simple name) and
`beta.Client` (`runBeta`→`beta.Service.calculate(7)`), plus `AlphaTest.testIntChain`/`testStringCall`
and `BetaTest.testBeta`. Modifying **only** `alpha.Service.calculate(int)` the pipeline reports:
changed = {`Service#calculate`}; direct = {`Manager#runInt`}; transitive = {`Facade#processInt`};
`|impacted| == |direct| + |transitive|` (disjoint); the `calculate(String)` chain
(`Manager#runString`, `Facade#processString`), the same-named `beta.Service` caller (`Client#runBeta`)
and all unrelated classes/tests are excluded; the changed method is not counted as impacted; and only
`AlphaTest#testIntChain` is selected. The mirror test modifies only `calculate(String)` and symmetrically
selects only `AlphaTest#testStringCall`. The impact/type logic is exactly right here; the only
conservative case is an *unknown* call-site type (e.g. a parameter of unknown static type), which is
deliberately kept (never hides a change).

**Verification evidence.** Focused suite (MethodSignatureIdentityTest, PackageAwareTypeResolutionTest,
PackageOverloadImpactValidationTest, MemberIdTest, DependencyGraphArityTest, DependencyGraphOverloadTypeTest,
DependencyGraphBuilderIntegrationTest, ImpactAnalyzerOverloadTypeTest, TestSourceProviderTest) = 51 tests,
0 failures, BUILD SUCCESS. Full suite `mvn -o test` on JDK 23.0.2 (compiled to target 17): **468 run,
0 failures, 0 errors, 0 skipped, BUILD SUCCESS** (448 before + 20 new);
`docs/verification/2026-11-29-task2-full-test-final.log`. `mvn -o clean package`: **468 run, 0 failures,
0 errors, 0 skipped, BUILD SUCCESS**, shaded JAR rebuilt;
`docs/verification/2026-11-29-task2-package.log`. Remaining limitations: a genuinely ambiguous parameter
type (two same-named declared types, no import selecting one) is left `UNKNOWN` and matched
conservatively; transitive (depth ≥ 2) hops still narrow by class/hierarchy, not by argument type,
because a transitive caller's overload is unknown; field/data-dependency edges remain out of scope (as
in TASK 1); the `TestSourceProvider` Surefire identifier keeps the `Class#method` form (no package
prefix), which is unchanged from H7 and does not affect node identity or selection.

Previous (2026-11-29, branch feature/complete-live-demo): **TASK 1 — dependency analysis and change
impact detection** — VERIFIED. The engine now resolves call edges by declaring class and hierarchy at
EVERY hop, not only the first, so identically named methods in different classes no longer collide.
Weaknesses found and their root causes:

1. **Cross-class name collisions (root cause).** `DependencyGraph`/`MethodNode` identity is
   `className + methodName`, and the reverse lookups (`getCallersByMethodName*`) matched a callee by
   *name across every class*. Once the builder could resolve callee classes (M2), a change to
   `Aa.m` still reached a caller of an unrelated `Bb.m`, because the lookup never consulted the
   resolved class. Fix: a new class/hierarchy-scoped lookup `DependencyGraph.getCallersScoped(...)`,
   used by `ImpactAnalyzer` at every hop with an `acceptableClasses` set =
   {declaring class} ∪ {supertypes that declare the method} ∪ {`UNKNOWN`}. `UNKNOWN` is always kept,
   so recall is never reduced; only a caller that provably targets a *different declared class* is
   dropped.

2. **Only the first hop used arity/type precision (root cause).** `ImpactAnalyzer.callersOf` applied
   the seed arity/parameter types at depth 1 and fell back to plain by-name matching afterwards. With
   the scoped lookup, class/hierarchy narrowing now applies at every hop; arity/type narrowing remains
   limited to the first hop because a transitive caller's overload is not known.

3. **Inheritance/interface resolution was a side effect of over-matching (root cause).**
   `TypeIndex.subtypesOf`/`allDeclaredMethodNames` existed but were dead code, so a change to an
   override / an implementation was only reached because *every* same-named method was matched. Fix: a
   purpose-built `TypeIndex.supertypesDeclaring(type, method)` drives the hierarchy part of the
   acceptable-class set, so a call through a `Base`/interface reference is kept deliberately (an
   override may dispatch to the changed class), while unrelated classes are still excluded.

4. **The direct/transitive invariant could be violated (root cause).** The two label sets are disjoint
   per changed member, but a method directly impacted by one change and transitively by another was
   counted in both after aggregation, breaking `|impacted| == |direct| + |transitive|`. Fix:
   `ChangeImpactAnalyzer` removes the directly-impacted labels from the transitive set (a method
   directly affected by any change is reported as direct). The changed method itself is never counted
   as impacted — it is the seed and is pre-marked visited.

5. **The graph build was not robust to unparsable input (root cause).** `DependencyGraphBuilder`
   called `StaticJavaParser.parse` unguarded, so one invalid source aborted the whole build. Fix: the
   parse is wrapped per source and an unparsable file contributes no edges, matching `TypeIndex.build`;
   the orchestrator still records it and falls back conservatively. `DependencyGraph.UNKNOWN_CLASS` is
   now the single shared sentinel.

Preserved (verified, unchanged): cycle termination via the visited-set, seed exclusion, duplicate-edge
collapse, configurable depth with truncation reporting, and the `UNKNOWN` name-based fallback for
unresolved receivers.

Files changed (production): `graph/DependencyGraph.java` (shared `UNKNOWN_CLASS`, `getCallersScoped`,
`constructorClasses`; the three name/arity/type lookups and the two constructor lookups now delegate to
it), `graph/TypeIndex.java` (`supertypesDeclaring`), `graph/DependencyGraphBuilder.java` (shared
sentinel + graceful parse), `impact/ImpactAnalyzer.java` (class/hierarchy scoping at every hop via
`acceptableClasses`), `impact/ChangeImpactAnalyzer.java` (disjoint direct/transitive labels),
`impact/TestSelectionReport.java` (`getImpactedClasses`).

Regression tests added: `impact/DependencyImpactScenariosTest` (21 tests) covering same-class,
cross-class, multiple callers, A→B→C transitivity, cyclic (`@Timeout`), overloaded, same-name-in-
different-classes, static calls, constructor/object-creation, inheritance, interface, unresolved
external, no-dependency, multiple changed methods, direct/transitive classification + invariant, max
depth + truncation, plus duplicate-edge collapse, self-recursion, unparsable-source degradation,
same-arity overload identity and `getImpactedClasses`. Every test asserts real graph edges
(`getCallees`) and real `Class#method` impacted identifiers. `impact/ControlledProjectImpactValidationTest`
(1 test) is the Phase 6 end-to-end validation on a throwaway Git repo with a known structure
(`ServiceTest.testManager → Manager.run → Service.compute → Service.helper`): it modifies exactly
`Service.helper` and asserts direct = {`Service#compute`}, transitive = {`Manager#run`}, the invariant,
impacted classes = {Service, Manager}, the two reaching tests selected, and the unrelated method/test
NOT impacted.

Full suite `mvn -B test` on JDK 23.0.2 (compiled to target 17): **448 run, 0 failures, 0 errors, 0
skipped, BUILD SUCCESS** (426 before + 22 new). Evidence:
docs/verification/2026-11-29-dependency-impact-full-test.log. Remaining limitations: `MethodNode`
identity is still `className + methodName` (overloads collapse to one node; arity/type narrowing is
applied to the *edges*, not to node identity); `TypeIndex` identifies types by simple name, so two
same-named types in different packages can be conflated; there are no field/data-dependency edges (two
methods touching the same field have no statically-established ordering, so adding such edges would
inflate impact counts — recorded as a deliberate limitation, not a bug); and class/hierarchy scoping
relies on the revision-declared types, so a receiver whose type is external stays `UNKNOWN` (matched
by name, conservatively).

Previous (2026-11-29, branch feature/complete-live-demo): **Regression test execution and reporting
fixes** — VERIFIED. Diagnosed and fixed the inconsistencies observed when running the tool against
`https://github.com/Chandan-1818/java-sample-1.git` (base `5f54387`, target `c3c0d69`, changed method
`BankAccount#withdraw`) with `--generate --execute`. Root causes and fixes:

1. **The impact summary counted the change itself as an impact (Objective 6).** `ChangeImpactAnalyzer`
   built the reported `impactedMethods` from the full reverse-BFS set, which *includes the changed member
   (the seed)*, while the direct/transitive split deliberately excluded it — so the report printed
   "Directly impacted methods: 0" and "Transitively impacted methods: 0" yet the final summary claimed
   "1 impacted method". Fix: `impactedMethods` is now exactly
   `directlyImpactedMethods ∪ transitivelyImpactedMethods`, and the changed member is excluded
   (`ChangeImpactAnalyzer.java` L445–L465). The seed is still used for *test selection* through
   `impactedNodes(...)`, so selection is unchanged; `TestSelectionReport#impactedMethods` javadoc now
   states the invariant.

2. **Test generation characterised unrelated production classes (Objectives 1, 5).** `TestGenerator`
   generated characterisation tests for *every* production method (48 methods across 3 files), none of
   which the change affected, so no generated test was ever selected — and the run still copied one
   unrelated generated file into the checkout and reported "0 / 0 confirmed". Fix: `TestGenerator.generate`
   now takes an `includedClassNames` set; `AnalysisWorkflow` and `SelectTestsCli` first run a probe
   analysis (without generated tests), derive the eligible classes = changed ∪ impacted classes, and
   generate only for those. When there is no eligible class, generation is skipped with an explanation.

3. **The isolated checkout received unselected generated files (Objectives 7, isolation).** `runExecution`
   now copies only the generated files that hold a *selected* generated test
   (`selectedGeneratedFiles(...)`), so Maven never compiles a generated class the selection did not ask
   for and the execution report can never contradict the selection.

4. **The 21 generation failures (Objective 4)** are the generator's manifest `skipped` methods (13 it
   cannot characterise) plus `droppedCases` (8 cases with no usable oracle) summed across all production
   classes. After scoping they become 8 for the single eligible class (`BankAccount`), and 0 test methods
   are produced because `withdraw`/`deposit` are unsupported by the characteriser — reported truthfully.

5. **Maven output parsing (Objectives 8, 9).** `TestRunner`/`SurefireReportParser` already prefer the
   Surefire `TEST-*.xml` reports, fall back to the console summary, and only mark a generated test as
   executed when Surefire actually names it — verified correct, unchanged. The report therefore never
   claims a generated test ran without report evidence.

6. **The 5 execution failures/errors (Objective 10)** are genuine and come from the injected fault in the
   external sample (`BankAccount#withdraw` adds a flat `+1.0` fee), not from the tool; the run preserves
   its execution logs for inspection.

Regression tests added: `ChangeImpactAnalyzerReportIntegrationTest#shouldNeverCountAChangedMethodAsImpactedAndSplitMustAgree`,
`TestGeneratorTest#scopesEmissionToTheRequestedClasses`, `SelectTestsCliGeneratedFileSelectionTest`
(3 tests) and `RemoteWorkflowCliTest#shouldNotReportTheChangedMethodAsImpactedInTheSummary` — 6 new tests.
Full suite `mvn -B test` on JDK 23.0.2 (compiled to target 17): **426 run, 0 failures, 0 errors, 0 skipped,
BUILD SUCCESS, 10:39 min**; evidence: docs/verification/2026-11-29-regression-fix-full-test.log. Demo
re-run of java-sample-1 (`5f54387→c3c0d69`, `--generate --execute --yes`): the report is now consistent —
"Directly impacted methods: 0", "Transitively impacted methods: 0", FINAL RESULT "1 changed method(s) and
0 impacted method(s)", "Generated tests executed: 0 / 0 confirmed by Maven", and the selected run executes
9 tests (a subset of the 65) rather than the full suite; evidence:
docs/verification/2026-11-29-regression-fix-demo.txt. Remaining limitation: the characteriser still cannot
produce an oracle for `BankAccount`'s stateful/void methods, so no generated test yet covers the changed
method in this sample (a gap previously masked by 48 unrelated tests).

Latest (2026-11-03, branch feature/complete-live-demo, HEAD 3c15535): **M0 — repository audit and
baseline verification (MASTER prompt M0–M10)**. Read-only audit; no production code was modified.
Verified against the actual repository: branch `feature/complete-live-demo`, HEAD `3c15535`
"feat: improve test generation and Maven classpath resolution" (2026-11-03), remote
`https://github.com/Chandan-1818/code-change-check.git`, working tree clean and up to date with origin
(the MASTER prompt's recorded `5e3d978` is superseded). Baseline `mvn -B clean test` on JDK 23.0.2
(compiled to target 17): 407 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS, 9:20 min — matches the
historical 407, so the newest STATUS.md entry below (403) was stale. Evidence:
docs/verification/2026-11-03-m0-baseline-mvn-test.txt. Audit findings by area (concrete file:line
evidence): **(A) method/member impact** — IMPLEMENTED: constructors, added-method and deleted-method
detection; PARTIAL: member identity (`className+memberName+arity+kind`, no parameter types),
cross-class calls (callee class always `UNKNOWN` in `DependencyGraphBuilder`), class-level impact
(whole-file expansion), static methods (no static/instance distinction), unresolved handling
(`UNKNOWN` + name/arity fallback); NOT IMPLEMENTED: same-arity overload resolution by parameter type,
inheritance, overrides, interface implementations, static imports, method references, renamed-method
detection. Root cause: `javaparser-symbol-solver-core` is a declared dependency (pom.xml) but is not
used anywhere. **(B) dependency graph / selection** — 12 of 16 capabilities IMPLEMENTED (graph build,
method-to-method mapping, constructor deps, test-method deps, direct/transitive impact, configurable
depth + truncation, changed-method→test mapping, explanations, dependency paths, conservative FALLBACK,
added/modified/deleted/renamed files, build/resource handling); PARTIAL: explicit unresolved-dependency
reporting; NOT IMPLEMENTED: explicit class-to-class map and a test-class (as opposed to test-method)
dependency concept. Recorded ground truth (17 cases) TP=37/FP=18/FN=0, precision=0.6727, recall=1.0000,
produced only by the standalone `eval` package (the production pipeline reports reduction % and
confidence only). **(C) G1–G7** — all IMPLEMENTED with file evidence; `MavenClasspathResolver` is wired
into `OracleCapture` via `GenerateTestsCli`→`TestGenerator`→`OracleCapture`. Correction to the status
below: generated tests DO already flow through the same `TestSourceProvider` (`ChangeImpactAnalyzer`
records `extraTestSources` and calls `testSourceProvider.discover(...)`), so the "TestSourceProvider
(generated tests in selection) NOT STARTED" row is stale. Remaining real gap: `NoExistingTestsProofTest`
covers generate→compile→execute but not regenerate/incremental or retire, so the mandatory
"no-existing-tests" end-to-end requirement is PARTIAL. **(D) G8** — 4 of 17 metrics IMPLEMENTED (fault
detection before/after, additional detections, regressions): manual-only 15/17=0.8824, manual+generated
16/17=0.9412, additional=1 (`Calculator.negate`), regressions=0, undetected-in-both=1
(`CheckoutService.quote`); 1 PARTIAL (total test count); 12 NOT IMPLEMENTED/NOT STARTED (existing and
generated test counts, coverage before/after/improvement — `StaticCoverage` is not wired into any G8
report, generated-test compilation success rate, execution pass rate, supported/skipped method counts,
unsupported categories, generation time, incremental generation time). JSON+Markdown reports are written
(experiments/fault-detection-*.{md,json}); division-by-zero is guarded. No production code changed in
M0, so M0 is documentation + evidence only.

Latest (2026-11-03, branch feature/complete-live-demo): **M1 — method identity and overload
resolution (MASTER prompt M1)** — VERIFIED. Member identity is now type-aware: `MemberId` carries the
declared parameter type names (simple form) in addition to `className + memberName + arity + kind`, so
two overloads that share a name AND an arity but differ in parameter type (`f(int)` vs `f(String)`) are
distinct. When the declared types are unknown the identity degrades exactly to the previous behaviour
(empty type list) and can only over-select. Files changed (production): `graph/MemberId.java`
(type-aware identity, `simpleTypeName`, `possiblyCompatible`, `UNKNOWN_TYPE`), `parser/MethodInfo.java`
(carries `parameterTypes`), `parser/JavaParserAnalyzer.java` (extracts declared parameter types),
`impact/MemberChangeDetector.java` and `impact/ChangeImpactAnalyzer.java` (build type-aware MemberIds),
`graph/DependencyGraphBuilder.java` (infers literal/`new X(...)`/cast argument types at every call
site), `graph/DependencyGraph.java` (accumulates per-edge call-site arities AND argument-type lists;
adds `getCallersByMethodNameAndTypes`), `impact/ImpactAnalyzer.java` (narrows the FIRST hop by declared
parameter types when known). Conservative by construction: an unknown argument type, an edge with no
usable type evidence, or a caller that invokes several overloads all KEEP the caller, so type narrowing
can only remove a caller that provably passes incompatible arguments to a same-arity overload. Also
fixed a latent recall bug: call-site arity/type metadata was previously overwritten by the last call
site on an edge; it is now accumulated, so no earlier call site is lost. Tests added: `MemberIdTest`
(+5: same-arity type separation, degradation, `possiblyCompatible`, `simpleTypeName`),
`DependencyGraphOverloadTypeTest` (new, 5) and `ImpactAnalyzerOverloadTypeTest` (new, 3). Verification:
focused suite 19 tests (MemberIdTest 8, DependencyGraphOverloadTypeTest 5, ImpactAnalyzerOverloadTypeTest
3, DependencyGraphArityTest 3) BUILD SUCCESS; `mvn -B clean test` 420 run, 0 failures, 0 errors, 0
skipped, BUILD SUCCESS, 7:30 min; `mvn -B clean package` 420 run, 0 failures, BUILD SUCCESS (shaded JAR
rebuilt). Evidence: docs/verification/2026-11-03-m1-mvn-test.txt,
docs/verification/2026-11-03-m1-mvn-package.txt. Known limitations still open for later milestones:
cross-class callee resolution (callee class still `UNKNOWN`), inheritance/overrides/interfaces, static
imports, method references and renamed-method detection (M2/Area A); the explicit
RESOLVED/AMBIGUOUS/UNKNOWN/UNSUPPORTED resolution-state vocabulary is not yet modelled (target: M3).

Previous (2026-11-02, branch feature/complete-live-demo, extends T3 commit ac8ea52): PHASE 1-14 of the
MASTER prompt (interactive CLI + remote Git repository support + multi-language classification),
added by extending the existing implementation (nothing was replaced or duplicated). New
`cli/InteractiveCli` is a menu session (`--interactive`, or zero-argument from a real console):
it prompts `Enter Git repository URL (or 'exit' to quit):`, validates and clones the URL into a
temporary workspace, prints the repository/branch/latest/previous commit info, offers
`Select comparison:` (latest two commits, or custom base/target) and an operations menu of six items
(analyze / analyze+select / generate / analyze+generate+execute / full workflow / exit), returning to
the menu after every operation and never crashing on empty input, an invalid URL, an invalid selection
or end-of-input. New `cli/RemoteWorkflowCli` is the non-interactive remote form (`--url=<GIT_URL>
[--base= --target=] [--generate] [--execute] [--yes]`): it defaults to the latest two commits of the
default branch, requires `--yes` before running Maven from a cloned repository, and supports the full
workflow. New `remote/RemoteRepository` validates a URL (`https`/`http`/`ssh`/`git`/scp-like/`file`),
clones with a bounded timeout into a `rts-remote-*` temp directory, sanitises the project name against
path traversal, redacts credentials, reports the default branch and the latest/previous commit, and
deletes the workspace on close. New `workflow/AnalysisWorkflow` is the single orchestrator shared by
every entry point and produces the PHASE-11 consolidated terminal report (REPOSITORY INFORMATION,
PROJECT DISCOVERY, FILE CLASSIFICATION, CHANGE DETECTION, DEPENDENCY AND IMPACT ANALYSIS, REGRESSION
TEST SELECTION with the `((total - selected) / total) * 100` reduction, AUTOMATIC TEST GENERATION,
TEST EXECUTION, EXECUTION STATUS SUCCESS/PARTIAL SUCCESS/FAILED/NOT RUN, FINAL RESULT). PHASE 3
multi-language classification was added additively to `impact/ChangedFileClassifier` (`FileCategory`
A-H plus `categorize`, `isJavaChange`, `countByCategory`, `displayName`); the existing `Category`
enum/`classify`/`isUnanalysableChange` behaviour is unchanged, so `ChangedFileClassifierTest` and the
H4 FALLBACK behaviour are preserved. A change set with no Java change but a changed build/resource file
still falls through to the real pipeline (conservative FALLBACK, all tests selected); a change set with
only other-language/documentation/asset files prints the exact PHASE-10 sentence and reports NOT RUN
without fabricating success. Exit codes: the local `SelectTestsCli` contract is unchanged (0/1/2); the
remote and interactive entry points extend it with `3` (test execution failure) and `4` (repository
cloning/network failure). Verification: focused suite 39 tests (InteractiveCliTest 8,
RemoteWorkflowCliTest 10, RemoteRepositoryTest 9, ChangedFileClassifierCategoryTest 12) BUILD SUCCESS;
`mvn -B clean test` 403 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS; `mvn -B package` 403 run,
0 failures, BUILD SUCCESS (shaded JAR rebuilt). Live: remote `file://` workflow (1 changed file, 1
changed method `Multiplier#multiply`, 5 existing tests, 2 selected, 60.0% reduction, HIGH, NOT RUN as
`--execute` was not requested) exit 0; scripted interactive session exit 0; public
`https://github.com/Chandan-1818/code-change-check.git` cloned and analysed (9 changed files, 82
selected) exit 0; local T3 `--repo= --base= --target= --execute` still exit 0 (5/5 full, 2/2 selected,
60.0% reduction). The sample repository was verified unchanged throughout (`git rev-parse HEAD`
= 7059f4c, `git status --porcelain` empty) and the tool deletes its temporary workspace on close. Two
stale `%TEMP%\rts-remote-*` directories remain from earlier test runs that had to be killed before
their `finally` block ran; they are not produced by the current code. Evidence:
docs/verification/2026-11-02-remote-interactive-verification-summary.txt,
docs/verification/2026-11-02-remote-interactive-focused-tests.txt,
docs/verification/2026-11-02-remote-interactive-mvn-test-full.txt,
docs/verification/2026-11-02-remote-interactive-mvn-package.txt,
docs/verification/2026-11-02-remote-interactive-live-interactive.txt,
docs/verification/2026-11-02-remote-interactive-live-url.txt,
docs/verification/2026-11-02-remote-interactive-live-public-url.txt,
docs/verification/2026-11-02-remote-interactive-live-local-t3.txt and
docs/verification/2026-11-02-remote-interactive-live-help-version.txt.

Previous (2026-11-02, branch feature/complete-live-demo): T3 (end-to-end live Git-diff and regression
demo). `SelectTestsCli` now accepts the named arguments `--repo=<path> --base=<rev> --target=<rev>`
(the positional form is unchanged) and prints a visible Git diff (`Git diff       : N file(s) changed
between A and B (x added, y modified, z deleted)` followed by one `M`/`A`/`D`-marked path per changed
file), the changed members (`Class#member`) and impacted methods (`Class#method`) it derived, the
selected tests with their explanation chains, and a final report block (Repository, Revisions,
Git diff, Changed members, Impacted methods, Selected tests, Untested methods, Confidence, Execution).
Exit codes are 0 = success, 1 = invalid arguments (including an unresolvable revision) and 2 =
analysis failed (including a preflight refusal). Generated tests are no longer analysis-only: with
`--generate --out=<dir>` the generated sources are fed into the same pipeline, and when such a test is
selected for execution its file is copied into the isolated target-revision checkout
(`src/test/java/rts/generated`) before Maven runs, so it is compiled and executed there. The selection
and the final report clearly distinguish the two arms (`[generated]` marker and
`Selected tests   : N (E existing, G generated)`), and a generated test is reported `EXECUTED` /
counted as confirmed only when Surefire reports a matching `class#method`, otherwise
`NOT confirmed by Maven ... (not reported as executed)`. Execution never touches the caller's
repository: it happens inside the temporary JGit clone, and the original sample repository was
verified unchanged (`git status --porcelain` empty, HEAD still 7059f4c). Full suite 364 run,
0 failures, 0 errors, 0 skipped, BUILD SUCCESS; focused CLI/execution suite 50 tests, BUILD SUCCESS;
`mvn -B package` BUILD SUCCESS (364 tests, shaded JAR rebuilt). Live demo on the sample repository
V4 (a3d0163) -> V5 (268a165): 1 file changed (`M src/main/java/com/sample/Multiplier.java`), 1 changed
member (`Multiplier#multiply`), 2 impacted methods, 2 selected tests; `--execute` passed 5/5 full and
2/2 selected (60.0% test reduction); the generated variant selected 26 tests (2 existing + 24
generated) and confirmed 24/24 generated executed by Maven, exit code 0. Evidence:
docs/verification/2026-11-02-t3-live-report.txt (named-arg static run),
docs/verification/2026-11-02-t3-live-execute.txt (`--execute`),
docs/verification/2026-11-02-t3-live-generated-execute.txt (`--generate --execute`),
docs/verification/2026-11-02-t3-focused-tests.txt (50 focused tests),
docs/verification/2026-11-02-t3-mvn-test-full.txt (364 tests) and
docs/verification/2026-11-02-t3-mvn-package.txt (package).

Previous (2026-11-02, branch feature/complete-live-demo): T2 (isolated test-execution verification
and hardening). Verified that `--execute` checks out and executes tests against the exact analysed
target revision (V5 = 268a165) inside an isolated temporary Git clone, never touching the caller's
working tree or repository. Safety, cleanup, failure handling and timeout behaviour were exercised
end to end: 0 leaked `rts-checkout-*` temp directories before/after, sample repository left clean,
and a forced timeout (`--timeout=1`) reported `Timed out: yes` with `build FAILED` and preserved the
Maven log. Only one verified gap was fixed: `IsolatedRevisionCheckout` used the JGit 6.10-deprecated
`CheckoutCommand.setForce(true)` (which only forces ref updates) and now uses `setForced(true)`,
matching `git checkout --force`. No existing functionality was duplicated. Full suite 356 run,
0 failures, 0 errors, 0 skipped, BUILD SUCCESS; `mvn -B package` BUILD SUCCESS (shaded JAR).
Evidence: docs/verification/2026-11-02-t2-mvn-test-full.txt (356 tests),
docs/verification/2026-11-02-t2-focused-tests.txt (22 focused execution tests),
docs/verification/2026-11-02-t2-mvn-package.txt (package), docs/verification/2026-11-02-t2-live-execute.txt
(live --execute) and docs/verification/2026-11-02-t2-live-failure.txt (timeout/failure path).
Still open: three experiment classes (`GeneratedSuiteRunner`, `FaultInjectionRunner`,
`FaultDetectionExperiment`) still call the deprecated `setForce(true)`; this is outside T2's
"isolated execution only" scope and was left unchanged.

Previous (2026-11-02, branch feature/complete-live-demo): T1 (runnable live demo entry point,
packaging, and documentation). Full suite 356 run, 0 failures, 0 errors, 0 skipped,
BUILD SUCCESS. Executable shaded JAR built via maven-shade-plugin (target/CODE-CHANGE-ANALYSIS-1.0-SNAPSHOT.jar)
with main entry point DemoCli and exec-maven-plugin configured. Verified on sample repository
V4 (a3d0163) -> V5 (268a165): static demo selected 2 tests (testCompute transitive, testMultiply direct,
confidence HIGH); --execute verified in isolated checkout (5/5 full passed, 2/2 selected passed,
60.0% test reduction, 0 failures, 0 timeouts). Root README.md created and DemoCliTest added (8 tests).
Evidence: full suite 356 tests passed, mvn package successful, DemoCli live execution verified.

Previous (2026-11-01, branch safety-fixes-v3, HEAD 42f0966): G8 fault-detection gain measured;
Phase 8B G8 is PARTIAL (fault-detection gain DONE; coverage before/after and supported-vs-skipped
still NOT STARTED). Full suite 348 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS.
Evidence: docs/verification/2026-11-01-mvn-test-g8.txt (348 tests),
docs/verification/2026-11-01-g8-focused-tests.txt (14 focused tests) and
docs/verification/2026-11-01-g8-experiment.txt (17-fault two-arm experiment: manual-only mutation
score 15/17=0.8824, manual+generated 16/17=0.9412, additional detection = 1 (`Calculator.negate`),
regressions = 0, undetected in both = 1 (`CheckoutService.quote`)). Results:
experiments/fault-detection-report.md, experiments/fault-detection-results.json.

Previous (2026-11-01, branch safety-fixes-v3, HEAD 42f0966): H10 ground-truth precision/recall
evaluation added; GAP-17 closed. Full suite 334 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS.
Evidence: docs/verification/2026-11-01-mvn-test-h10.txt (334 tests) and
docs/verification/2026-11-01-h10-focused-tests.txt (40 focused tests) and
docs/verification/2026-11-01-h10-ground-truth-experiment.txt (17-case experiment, TP=37, FP=18,
FN=0, precision=0.6727, recall=1.0000). Results: experiments/ground-truth-report.md,
experiments/ground-truth-results.json.

Earlier (2026-11-01, branch safety-fixes-v3, HEAD 42f0966): H9 preflight validation added; full
suite 294 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS. Evidence:
docs/verification/2026-11-01-mvn-test-h9.txt (294 tests) and
docs/verification/2026-11-01-h9-focused-tests.txt (25 focused tests).

Date: 2026-10-30. Commit tested: 77fe866 (branch safety-fixes-v3).
Evidence: docs/verification/2026-10-30-mvn-test-full.txt
(mvn -B test, all tests: 164 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS, JDK 23.0.2,
compiled to target 17). Earlier runs: docs/verification/2026-10-26-mvn-test-*.txt (commit b0aa554).

H5 (selection confidence, typed parse errors, Java 17 language level) added 2026-11-01 on the
working tree (not yet committed). Evidence: docs/verification/2026-11-01-mvn-test-h5.txt
(180 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS).

H6 (configurable impact depth with truncation reporting) added 2026-11-01 on the working tree
(not yet committed). Evidence: docs/verification/2026-11-01-mvn-test-h6.txt
(192 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS). D-04 confirmed: unlimited depth is the
default; a configured finite limit reports truncation; 0 and negatives other than -1 are rejected.
Focused review accepted 2026-11-01: `hasUnexploredCaller` verified correct for branching, cycles,
already-visited nodes and finite limits; CLI/report truncation observable; public constructors and
overloads backward compatible; no defect found. GAP-07 closed; D-04 confirmed.

Status words follow the vocabulary in the handover documentation (CLAUDE.md is not present in this
repository and must not be assumed). A component is VERIFIED only where the recorded run
executes it and passes. Passing tests do not close a gap in the gap register.

H3 (Stage A identity: member ids, arity-aware selection, constructor participation) added
2026-11-01 on the working tree (not yet committed). Evidence:
docs/verification/2026-11-01-mvn-test-h3.txt (207 run, 0 failures, 0 errors, 0 skipped,
BUILD SUCCESS). Scope: `MemberId(className, memberName, arity, kind)` alongside the unchanged
`MethodNode`; `MemberChangeDetector`/`MemberChangeResult` (member-level, arity-aware); constructor
declarations become graph nodes and `new X(...)`/`this(...)` become edges with a resolved class;
the changed member's arity narrows only the FIRST reverse-BFS hop. Conservative fallbacks: callers
whose call-site arity is unknown are still included, varargs members have arity disabled, and a
non-member change (field/constant/header/import) still expands the whole file. Fix during the run:
constructor callers are matched by class, not by the shared "<init>" name, so a change to one class's
one-argument constructor no longer selects tests that construct a different class (`LargerSampleHistoryTest`
V11->V12 regression). Not resolved by H3: same-arity/different-type overloads still collapse (no type
resolution), and callee class names remain UNKNOWN (GAP-06 stays OPEN). GAP-20 and GAP-12 were already closed by H5; GAP-07 by H6.

H4 (class-level and non-method change triggers) added 2026-11-01 on the working tree (not yet
committed). Evidence: docs/verification/2026-11-01-mvn-test-h4.txt (225 run, 0 failures, 0 errors,
0 skipped, BUILD SUCCESS). Scope: `NonMethodChangeDetector` now also fingerprints record declarations
(header/components) and annotation types (whole declaration, since their elements are not methods);
new `ChangedFileClassifier` classifies each changed path (Java source/test, build, resource, other);
`ChangeImpactAnalyzer` gained a changed-files overload. A changed build file (e.g. pom.xml), resource,
or any other non-Java file cannot be analysed at member level, so the run returns FALLBACK confidence
and selects every discovered test (`TestSelectionReport.getBuildOrResourceChanges()`). A changed Java
file that no detector explained (e.g. an added import) is now an uncertainty trigger that expands the
whole file (REDUCED) instead of being silently ignored. Wired into `ExperimentRunner` and
`SelectTestsCli`. Comment-only changes still select nothing.

H2 (configurable sample path with a clear diagnostic) added 2026-11-01 on the working tree (not yet
committed). Evidence: docs/verification/2026-11-01-mvn-test-h2.txt (229 run, 0 failures, 0 errors,
0 skipped, BUILD SUCCESS). Scope: the sample-project directory is resolved in one place
(`testsupport/SamplePaths`) in the order system property `rts.sample` (preferred), environment variable
`RTS_SAMPLE_PROJECT`, then the original default path, so behaviour is unchanged when nothing is set.
`SamplePaths.sampleProject()` now validates the directory (Path-based, platform-portable) and fails with
an actionable message instead of an obscure git/parse error. The two negative CLI tests no longer
hard-code a Windows `D:/...` path. This is test support only and stays separate from the target-repository
path a user supplies to the CLIs at run time.

H7 (test discovery) added 2026-11-01 on the working tree (not yet committed). Evidence:
docs/verification/2026-11-01-mvn-test-h7.txt (249 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS).
Scope: new `impact/TestSourceProvider` discovers the tests of a test source, recognising every JUnit 5
test annotation (`@Test`, `@ParameterizedTest`, `@RepeatedTest`, `@TestFactory`, `@TestTemplate`);
lifecycle methods (`@BeforeEach`, `@BeforeAll`, `@AfterEach`, `@AfterAll`) are attributed to their own
class's tests and to those of nested classes, so a change reachable only through a lifecycle method still
selects the class's tests; a `@Nested` test keeps the enclosing-type identifier (`Outer$Inner#method`) and
is no longer also attributed to the enclosing class. `ChangeImpactAnalyzer` now discovers **every**
`src/test/java/**.java` file at the new revision (not only the `Foo`->`FooTest` pairs), so a
non-conventionally named test file is associated with production code through the call graph (GAP-08).
Added or modified test methods are selected unconditionally; tests that call a method removed between the
revisions are reported as potentially broken without changing the impact-based selection; and every
selected test carries an explanation chain via the new `parents` map in `ImpactSet`
(`ImpactSet.explanationChain`, `TestSelectionReport.getExplanations`). `SelectTestsCli` prints new
"Selection reasons" and "Potentially broken tests" sections. The Phase 8B split is preserved:
`TestSourceProvider` discovers manual test sources only; generated/`extraTestSources` are supplied by the
caller and are never treated as "modified in the repository" (MR-9 remains Phase 8B).
Still not resolved: enum/record test containers are not inspected (GAP-13 partial); callee class names
remain UNKNOWN, so an explanation chain's final node is rendered from the changed member's identity
(GAP-06 stays OPEN).

H8 (execution-pipeline hardening) added 2026-11-01 on the working tree (not yet committed). Evidence:
docs/verification/2026-11-01-mvn-test-h8.txt (269 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS)
and docs/verification/2026-11-01-h8-focused-tests.txt (24 focused tests, BUILD SUCCESS).
Scope: `--execute` now runs Maven in an isolated temporary checkout of the requested new revision
(`execution/IsolatedRevisionCheckout`, GAP-14), so the user's working tree is never modified and a stale
working directory can no longer decide the result; the clone is deleted on close, and on failure the
Maven log and Surefire reports are copied to a preserved directory whose path is printed. `TestRunner`
is bounded by a configurable timeout (`--timeout=<ms>`, default 300000 ms; GAP-15): a run that exceeds
it has its whole process tree terminated and is reported as `timedOut`, distinctly from a test failure,
with the partial output kept in `target/maven-execution.log`. Per-test results come from a new
`execution/SurefireReportParser` that reads the Surefire XML (GAP-16), so the summary names passed,
failed (assertion), errored (execution) and skipped tests and distinguishes a failure from an error; a
missing, malformed or partial report is skipped without crashing, and when no XML exists no per-test
detail is claimed (the console summary is used instead). A build that fails to compile is reported as
`compilationFailed` with zero tests, never as a run in which every test failed. `SelectTestsCli` prints
a summary of target revision, selected count, passed/failed/errored/skipped/timed-out counts,
compilation status and duration. The pinned `SelectTestsCliExecuteTest` was migrated (not removed) to
the new summary labels and to V5's real suite, with the GAP-14 justification documented in its Javadoc.
Still open: the general `mvn`-only assumption of `TestRunner`. GAP-17 is now closed by H10.

H9 (preflight validation) added 2026-11-01 on the working tree (not yet committed). Evidence:
docs/verification/2026-11-01-mvn-test-h9.txt (294 run, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS)
and docs/verification/2026-11-01-h9-focused-tests.txt (25 focused tests, BUILD SUCCESS).
Scope: new `preflight/Preflight` inspects the target repository on the filesystem **before** any
analysis, test selection or execution, and returns a structured `preflight/PreflightResult` whose
status is `SUPPORTED`, `REDUCED` or `UNSUPPORTED`, derived from the reason lists (so a caller cannot
report SUPPORTED while holding a rejection). It never returns console strings only. Rejections
(UNSUPPORTED): the repository path is missing/not a directory; no `.git` **directory**; a `.git`
that is a **file** (a linked worktree or submodule gitdir pointer — this is GAP-19, refused rather
than silently mis-read); a multi-module Maven project (`<modules>` in `pom.xml`); a JUnit 4 project
(`junit:junit` or `junit-vintage` dependency, or `org.junit.*` annotations/`Assert` in sources).
Reductions (REDUCED, analysis still runs): Spring (`org.springframework`), Mockito
(`org.mockito`), Lombok and reflection (`java.lang.reflect`, `Class.forName`, `getDeclared*`) usage
that can hide call edges, so selection reliability is lower. `SelectTestsCli` runs preflight before
its analysis `try` block: an UNSUPPORTED repository is refused with exit code 2 and the message
`Analysis failed: preflight validation refused this repository.` followed by one actionable line per
reason; a REDUCED repository prints a `Preflight` block (after the `Confidence` line) explaining
which detected usage lowers confidence. A missing `pom.xml` is **not** a rejection, so plain/temp
Git repositories without a build file remain SUPPORTED. Existing public signatures and all H2-H8
behaviour are unchanged. Open: the plain/temp-repo tests still pass and the general `mvn`-only
assumption remains. GAP-17 is now closed by H10.

H10 (ground-truth precision/recall evaluation) added 2026-11-01 on the working tree (not yet
committed). Evidence: docs/verification/2026-11-01-mvn-test-h10.txt (334 tests, BUILD SUCCESS),
docs/verification/2026-11-01-h10-focused-tests.txt (40 focused tests, BUILD SUCCESS), and
docs/verification/2026-11-01-h10-ground-truth-experiment.txt (17-case experiment executed).
Scope: new `eval` package — `GroundTruthCase`, `GroundTruthDataset`, `GroundTruthEvaluator`,
`PrecisionRecall`, `CaseResult`, `EvaluationReport` — provides a complete, standalone precision/recall
evaluation framework separate from normal production selection. `PrecisionRecall.of(selected, required)`
computes TP, FP, FN from set intersection; zero denominators return `null` (rendered `"n/a"`) so
an empty selection is never silently promoted to 100% precision. `GroundTruthDataset` is a
pipe-delimited text format with per-line error reporting; `GroundTruthEvaluator` drives the evaluation
through a `TestSelector` abstraction (fake implementations keep unit tests repository-free).
`EvaluationReport` produces deterministic Markdown and JSON output. The production adapter
`AnalysisTestSelector` implements `TestSelector` using the real `ChangeImpactAnalyzer`. The
reproducible experiment command is `FaultInjectionEvaluator.main()`:
`FaultInjectionEvaluator <repoPath> <baseRevision> [grown] [outputDir]`. It calls
`FaultInjectionRunner` (which injects faults and runs the full suite to establish ground truth),
maps each result to the `eval` model, prints the Markdown report, and writes
`experiments/ground-truth-report.md` and `experiments/ground-truth-results.json`.
Experiment result (17 faults at V16=7059f4c, grown sample): TP=37, FP=18, FN=0;
precision=0.6727 (lower bound, D-16), recall=1.0000 (exact — no required test was missed).
Two cases (`Calculator.negate`, `CheckoutService.quote`) had no failing tests and were not selected,
so both precision and recall are `n/a`. Dataset limitation: single-line faults only; cases where a
fault kills no test contribute `n/a` metrics but are still valid (the tool correctly selected
nothing). GAP-17 CLOSED.

| Component | Status | Evidence | Open gaps |
|---|---|---|---|
| Git access | VERIFIED | GitAnalyzerTest, GitAnalyzerListFilesTest in the full run | none (GAP-19 closed by H9) |
| Edge cases (untested, removed, deleted, new file) | VERIFIED | CLI and ChangeImpactAnalyzer tests in the full run, H7TestDiscoveryIntegrationTest (removed-method callers) | none (GAP-11 closed by H7) |
| Reduction metrics | VERIFIED | EvaluationMetricsIntegrationTest | time reduction unreliable on small suites |
| Sample project V1-V16 | VERIFIED | all 16 hashes resolve; tests pass at pinned revisions | repo is outside this repository |
| Method change detection | IN PROGRESS | MethodChangeDetectorSafetyTest, NonMethodChangeDetectorTest pass | name-only identity (GAP-01, 06) |
| Member identity + arity-aware selection + constructors (H3) | VERIFIED | MemberIdTest, DependencyGraphArityTest, MemberChangeDetectorTest, MemberAwareSelectionIntegrationTest in docs/verification/2026-11-01-mvn-test-h3.txt | same-arity overloads collapse (GAP-01 partial); callee UNKNOWN (GAP-06); inheritance/override edges (GAP-05 partial) |
| Class-level + build/resource triggers (H4) | VERIFIED | ChangedFileClassifierTest, NonMethodChangeDetectorTest, ChangeImpactAnalyzerBuildResourceFallbackTest in docs/verification/2026-11-01-mvn-test-h4.txt | build/resource changes only escalated, not analysed (GAP-04 partial); class-header triggers additive-only (GAP-03 partial) |
| Dependency graph, impact, selection | VERIFIED (TASK 2) | MethodSignatureIdentityTest (10) + PackageAwareTypeResolutionTest (8) + PackageOverloadImpactValidationTest (2) in docs/verification/2026-11-29-task2-full-test-final.log (468 tests green) | signature-aware node identity (overloads and same-named classes in different packages are distinct), package-qualified type resolution; still open: ambiguous/unresolved parameter types stay `UNKNOWN` (conservative), transitive hops narrow by class/hierarchy not argument type, no field/data edges |
| Test discovery (H7) | VERIFIED | TestSourceProviderTest, H7TestDiscoveryIntegrationTest, ImpactSetExplanationChainTest in docs/verification/2026-11-01-mvn-test-h7.txt | enum/record test containers not inspected (GAP-13 partial); callee UNKNOWN in explanation chain (GAP-06) |
| Impact depth configurable + truncation reporting (H6) | VERIFIED | ImpactAnalyzerDepthTest, SelectTestsCliTruncationTest in docs/verification/2026-11-01-mvn-test-h6.txt | GAP-07 closed by H6 |
| CLI tools, test execution | IN PROGRESS | tests pass | enum/record discovery (GAP-13 partial) |
| Execution hardening: isolated new-revision checkout, timeout, per-test results, compile-failure detection (H8) | VERIFIED | SurefireReportParserTest, TestRunnerParseResultTest, IsolatedRevisionCheckoutTest, TestRunnerExecutionHardeningTest, SelectTestsCliExecuteTest, TestRunnerIntegrationTest in docs/verification/2026-11-01-h8-focused-tests.txt | GAP-14, 15, 16 closed; timeout/compile/per-test proven on the sample project |
| Fault injection (9 at V8, 17 at V16) | VERIFIED for zero MISSED on these faults | FaultInjectionRunnerTest, FaultInjectionGrownSampleTest | single-line faults only |
| Ground-truth precision/recall evaluation (H10) | VERIFIED | PrecisionRecallTest, GroundTruthCaseTest, GroundTruthDatasetTest, EvaluationReportTest, GroundTruthEvaluatorTest, GroundTruthEvaluationIntegrationTest in docs/verification/2026-11-01-h10-focused-tests.txt; experiment in docs/verification/2026-11-01-h10-ground-truth-experiment.txt | GAP-17 closed; single-line faults only; 2 n/a cases (no failing tests) |
| Sample path configurable with clear diagnostic (H2) | VERIFIED | SamplePathsTest in docs/verification/2026-11-01-mvn-test-h2.txt | GAP-18 closed |
| Phase 8B test generation | IN PROGRESS | see below | G8 (fault-detection gain DONE), TestSourceProvider |
| Selection confidence, typed parse errors, Java 17 level (H5) | VERIFIED | SelectionConfidenceTest, JavaParserAnalyzerTest, SelectTestsCliTest in docs/verification/2026-11-01-mvn-test-h5.txt | GAP-12 closed by H5 |
| Preflight validation (H9) | VERIFIED | PreflightTest, PreflightResultTest, PreflightCliIntegrationTest in docs/verification/2026-11-01-h9-focused-tests.txt | GAP-19 closed by H9; multi-module/JUnit4/`.git` refusals and Spring/Mockito/Lombok/reflection REDUCED verified |
| Live demo entry point (T1) | VERIFIED | DemoCliTest (8 tests in docs/verification/2026-11-02-t1-tests.txt), mvn package (executable shaded jar), java -jar, and live demo --execute on sample repo V4->V5 | none |
| Isolated test execution verification & hardening (T2) | VERIFIED | 22 focused execution tests (IsolatedRevisionCheckoutTest, TestRunnerExecutionHardeningTest, SurefireReportParserTest, TestRunnerParseResultTest, SelectTestsCliExecuteTest) in docs/verification/2026-11-02-t2-focused-tests.txt; full suite + package in 2026-11-02-t2-mvn-test-full.txt / 2026-11-02-t2-mvn-package.txt; live runs in 2026-11-02-t2-live-execute.txt and 2026-11-02-t2-live-failure.txt | GAP-14, 15, 16 closed; deprecated `setForce` remains in 3 experiment classes (out of T2 scope) |
| End-to-end live Git-diff and regression demo (T3) | VERIFIED | SelectTestsCliNamedArgsTest, SelectTestsCliGeneratedExecuteTest, DemoCliTest in docs/verification/2026-11-02-t3-focused-tests.txt; live runs in 2026-11-02-t3-live-report.txt / 2026-11-02-t3-live-execute.txt / 2026-11-02-t3-live-generated-execute.txt | generated tests are characterization tests (pinned oracles); callee class names remain UNKNOWN (GAP-06) |
| Remote Git URL support (PHASE 2/12) | VERIFIED | RemoteRepositoryTest (9 tests), RemoteWorkflowCliTest (10 tests) in docs/verification/2026-11-02-remote-interactive-focused-tests.txt; live public clone in 2026-11-02-remote-interactive-live-public-url.txt and file:// in 2026-11-02-remote-interactive-live-url.txt | exit code 4 on clone/network failure; private repos need an external credential provider |
| Interactive CLI session (PHASE 1) | VERIFIED | InteractiveCliTest (8 tests) in docs/verification/2026-11-02-remote-interactive-focused-tests.txt; scripted live session in 2026-11-02-remote-interactive-live-interactive.txt | zero-arg opens the menu only from a real console (DemoCliTest keeps the static demo) |
| Multi-language classification A-H (PHASE 3) | VERIFIED | ChangedFileClassifierCategoryTest (12 tests) plus retained ChangedFileClassifierTest in docs/verification/2026-11-02-remote-interactive-focused-tests.txt | non-Java files are classified and reported, never parsed as Java |
| Shared orchestrator + consolidated report (PHASE 11) | VERIFIED | RemoteWorkflowCliTest asserts every PHASE-11 section header; live reports in 2026-11-02-remote-interactive-live-url.txt / 2026-11-02-remote-interactive-live-interactive.txt | analysis-only status is NOT RUN; SUCCESS requires confirmed execution |
| Backend, database, dashboard, report | NOT STARTED | none | GAP-26 |

## Phase 8B tasks

| Task | Status | Evidence |
|---|---|---|
| G1 spec, G2 discovery, G3 inputs and receivers, G4 oracle capture | VERIFIED | unit and integration tests in the full run |
| G5 emitter, manifest, writer | VERIFIED | TestEmitterTest, GeneratedTestWriterTest, TestGeneratorTest |
| G6 incremental update (hash, pinned oracle, accept, retire) | VERIFIED | IncrementalGeneratorTest and 4 other classes |
| G7 execution of generated suite | VERIFIED on the sample | GeneratedSuiteRunnerIntegrationTest: 98 generated tests, 5 methods skipped, 115 of 115 passed at V16 |
| G7 CLI (GenerateTestsCli) | VERIFIED | GenerateTestsCliTest, GenerateTestsCliRealHistoryTest |
| TestSourceProvider (generated tests in selection) | NOT STARTED | H7 implements the manual-test provider (`impact/TestSourceProvider` discovers and associates `src/test/java/**.java`); the Phase 8B component that feeds generated tests through the same provider is still absent (the `--generated` CLI path already adds generated sources to the selection) |
| G8 metrics (coverage before/after, validity, fault-detection gain) | PARTIAL — fault-detection gain DONE | `FaultDetectionExperimentTest` (14 tests) in docs/verification/2026-11-01-g8-focused-tests.txt; two-arm experiment in docs/verification/2026-11-01-g8-experiment.txt; results in experiments/fault-detection-report.md and experiments/fault-detection-results.json | coverage before/after and supported-vs-skipped still NOT STARTED |

Real-history result (GenerateTestsCliRealHistoryTest): initial suite at V13 (98 tests);
V13 to V14 reports TaxCalculator.calculateTax(int) as modified and BEHAVIOUR_CHANGED; V14 to V15
adds CheckoutService.quote(String,int) (110 tests); V15 to V16 retires Calculator.compute(int,int)
(98 tests). Running the V14 suite at V14: 116 tests, 113 passed, 3 failed, all three failing tests
being gen_TaxCalculator_calculateTax_02, _04, _05 (the intended behaviour-change signal).

Caveats: the sample already had tests, so the no-existing-tests case is covered only up to
compilation (TestGeneratorTest). Pinned oracles do not detect a change in a callee. Dependabot
reports 1 moderate alert; package not yet identified.

JDK 17 execution verification is OUTSTANDING. Every recorded baseline so far was produced on
JDK 23.0.2 compiling to target 17, so the required "JDK 17" runtime has never actually been
executed. H5 configures the JavaParser language level to Java 17 (records, text blocks, switch
expressions), but that is a parse-time setting, not proof that the suite runs on a JDK 17 VM.

G8 metrics are PARTIAL. Fault-detection gain is DONE and measured (`FaultDetectionExperiment`,
2026-11-01): on 17 single-line V16 faults, manual-only mutation score 15/17=0.8824 vs
manual+generated 16/17=0.9412, additional detection = 1 (`Calculator.negate`), regressions = 0,
undetected in both = 1 (`CheckoutService.quote`). Coverage-before/after and supported-vs-skipped
are still NOT STARTED; no coverage-before/after figure alone may be read as G8 completion.

## Slow tests (launch Maven; see SETUP_AND_EXECUTION_GUIDE.md section 4)
TestRunnerIntegrationTest, EvaluationMetricsIntegrationTest, SelectTestsCliExecuteTest,
SelectTestsCliGeneratedExecuteTest, ExperimentExecutorTest, ExperimentCliExecuteTest,
FaultInjectionRunnerTest, FaultInjectionGrownSampleTest, GeneratedSuiteRunnerIntegrationTest,
GenerateTestsCliRealHistoryTest.
