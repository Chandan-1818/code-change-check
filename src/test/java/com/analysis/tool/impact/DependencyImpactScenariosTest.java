package com.analysis.tool.impact;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.analysis.tool.graph.DependencyGraph;
import com.analysis.tool.graph.DependencyGraphBuilder;
import com.analysis.tool.graph.MemberId;
import com.analysis.tool.graph.MethodNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1 regression suite for dependency detection and impact propagation.
 *
 * Every test asserts REAL graph edges and REAL impacted method identifiers
 * (rendered "Class#method"), not merely that a method runs without throwing.
 *
 * Direction: an edge is caller -> callee ("the caller depends on the callee"),
 * so impact analysis traverses the REVERSE edges from the changed method.
 */
class DependencyImpactScenariosTest {

    private static final ImpactAnalyzer ANALYZER = new ImpactAnalyzer();

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static DependencyGraph graph(String... sources) {
        return new DependencyGraphBuilder().buildFromSources(Arrays.asList(sources));
    }

    private static ImpactSet impactOf(DependencyGraph graph, MemberId changedMember) {
        return ANALYZER.analyzeMemberImpact(
                graph, Collections.singleton(changedMember), ImpactAnalyzer.UNLIMITED_DEPTH);
    }

    private static Set<String> directly(ImpactSet impact) {
        Set<String> ids = new TreeSet<>();
        for (MethodNode node : impact.getDirectlyImpacted()) {
            ids.add(label(node));
        }
        return ids;
    }

    private static Set<String> transitively(ImpactSet impact) {
        Set<String> ids = new TreeSet<>();
        for (MethodNode node : impact.getTransitivelyImpacted().keySet()) {
            ids.add(label(node));
        }
        return ids;
    }

    private static String label(MethodNode node) {
        return node.getClassName() + "#" + node.getMethodName();
    }

    private static Set<String> labels(String... ids) {
        Set<String> set = new TreeSet<>();
        Collections.addAll(set, ids);
        return set;
    }

    private static MemberId method(String className, String name, int arity, String... paramTypes) {
        return MemberId.forMethod(className, name, arity, Arrays.asList(paramTypes));
    }

    // ------------------------------------------------------------------
    // 1. Same-class method dependency
    // ------------------------------------------------------------------

    @Test
    void sameClassCallIsARecordedEdgeAndDirectImpact() {
        DependencyGraph graph = graph("class S { void a() {} void b() { a(); } }");

        assertTrue(graph.getCallees(new MethodNode("S", "b"))
                        .contains(new MethodNode("S", "a")),
                "b() must have an edge to a() (b depends on a)");

        ImpactSet impact = impactOf(graph, method("S", "a", 0));
        assertEquals(labels("S#b"), directly(impact));
        assertTrue(transitively(impact).isEmpty());
    }

    // ------------------------------------------------------------------
    // 2. Cross-class method dependency
    // ------------------------------------------------------------------

    @Test
    void crossClassCallResolvesToTheDeclaringClassAndIsDirectImpact() {
        DependencyGraph graph = graph(
                "class A { void m() { new B().n(); } }",
                "class B { void n() {} }");

        assertTrue(graph.getCallees(new MethodNode("A", "m"))
                        .contains(new MethodNode("B", "n")),
                "new B().n() must resolve to B#n, not an UNKNOWN callee");

        ImpactSet impact = impactOf(graph, method("B", "n", 0));
        assertEquals(labels("A#m"), directly(impact));
    }

    // ------------------------------------------------------------------
    // 3. Multiple callers of one changed method
    // ------------------------------------------------------------------

    @Test
    void everyCallerOfAChangedMethodIsDirectlyImpacted() {
        DependencyGraph graph = graph(
                "class M { void a() {} void b() { a(); } void c() { a(); } void d() { a(); } }");

        ImpactSet impact = impactOf(graph, method("M", "a", 0));
        assertEquals(labels("M#b", "M#c", "M#d"), directly(impact));
    }

    // ------------------------------------------------------------------
    // 4. Transitive dependency chain
    // ------------------------------------------------------------------

    @Test
    void transitiveChainIsFullyTraversed() {
        DependencyGraph graph = graph(
                "class C { void a() {} void b() { a(); } void c() { b(); } void d() { c(); } }");

        ImpactSet impact = impactOf(graph, method("C", "a", 0));

        assertEquals(labels("C#b"), directly(impact), "b() directly calls a()");
        assertEquals(labels("C#c", "C#d"), transitively(impact),
                "c() and d() reach a() only through a chain");
    }

    // ------------------------------------------------------------------
    // 5. Cyclic dependency
    // ------------------------------------------------------------------

    @Test
    @Timeout(2)
    void cyclicDependencyTerminatesAndExcludesTheChangedMethod() {
        DependencyGraph graph = graph("class Cyc { void x() { y(); } void y() { x(); } }");

        ImpactSet impact = impactOf(graph, method("Cyc", "x", 0));

        assertEquals(labels("Cyc#y"), directly(impact));
        assertFalse(directly(impact).contains("Cyc#x"),
                "the changed method must never be counted as impacted by its own change");
        assertFalse(transitively(impact).contains("Cyc#x"));
    }

    // ------------------------------------------------------------------
    // 6. Overloaded methods (same class, same arity, different parameter type)
    // ------------------------------------------------------------------

    @Test
    void changeToOneOverloadDoesNotSelectTheOtherSameArityOverload() {
        DependencyGraph graph = graph(
                "class T { "
                        + "void f(int x) {} void f(String x) {} "
                        + "void callInt() { f(1); } void callString() { f(\"s\"); } }");

        ImpactSet impact = impactOf(graph, method("T", "f", 1, "int"));

        assertEquals(labels("T#callInt"), directly(impact));
        assertFalse(directly(impact).contains("T#callString"),
                "a change to f(int) must not select a caller that only calls f(String)");
    }

    // ------------------------------------------------------------------
    // 7. Same method name in different classes (collision avoidance)
    // ------------------------------------------------------------------

    @Test
    void sameMethodNameInDifferentClassesDoesNotCollide() {
        DependencyGraph graph = graph(
                "class Aa { void m() {} }",
                "class Bb { void m() {} void callB() { m(); } }",
                "class Cc { void callA(Aa a) { a.m(); } }");

        // Sanity: the calls resolve to different declaring classes.
        assertTrue(graph.getCallees(new MethodNode("Cc", "callA"))
                .contains(new MethodNode("Aa", "m")));
        assertTrue(graph.getCallees(new MethodNode("Bb", "callB"))
                .contains(new MethodNode("Bb", "m")));

        ImpactSet impact = impactOf(graph, method("Aa", "m", 0));

        assertEquals(labels("Cc#callA"), directly(impact),
                "only the caller of the changed class is impacted");
        assertFalse(directly(impact).contains("Bb#callB"),
                "a change to Aa#m must NOT reach a caller of the unrelated Bb#m");
    }

    // ------------------------------------------------------------------
    // 8. Static method calls
    // ------------------------------------------------------------------

    @Test
    void staticCallResolvesToTheDeclaringType() {
        DependencyGraph graph = graph(
                "class Util { static void u() {} }",
                "class Client { void go() { Util.u(); } }");

        MethodNode caller = new MethodNode("Client", "go");
        MethodNode callee = new MethodNode("Util", "u");
        assertTrue(graph.getCallees(caller).contains(callee),
                "Util.u() must resolve to Util#u");
        assertEquals(DependencyGraph.Resolution.RESOLVED,
                graph.getEdgeResolution(caller, callee));

        assertEquals(labels("Client#go"), directly(impactOf(graph, method("Util", "u", 0))));
    }

    // ------------------------------------------------------------------
    // 9. Constructor / object creation dependency
    // ------------------------------------------------------------------

    @Test
    void objectCreationCreatesAConstructorDependency() {
        DependencyGraph graph = graph(
                "class A { A() {} }",
                "class Client { void make() { new A(); } }");

        MethodNode caller = new MethodNode("Client", "make");
        MethodNode ctor = new MethodNode("A", MemberId.CONSTRUCTOR_NAME);
        assertTrue(graph.getCallees(caller).contains(ctor),
                "new A() must create an edge to A's constructor");

        ImpactSet impact = impactOf(graph, MemberId.forConstructor("A", 0));
        assertEquals(labels("Client#make"), directly(impact));
    }

    // ------------------------------------------------------------------
    // 10. Inheritance-related dependency (override reached via a supertype)
    // ------------------------------------------------------------------

    @Test
    void changeToAnOverrideReachesACallerThroughTheSupertypeReference() {
        DependencyGraph graph = graph(
                "class Base { void m() {} }",
                "class Derived extends Base { void m() { helper(); } void helper() {} }",
                "class Client { void go(Base b) { b.m(); } }");

        // The call site is written against Base, so it is recorded on Base#m.
        assertTrue(graph.getCallees(new MethodNode("Client", "go"))
                .contains(new MethodNode("Base", "m")));

        ImpactSet impact = impactOf(graph, method("Derived", "m", 0));
        assertEquals(labels("Client#go"), directly(impact),
                "a call through a Base-typed reference may dispatch to the Derived override");
    }

    // ------------------------------------------------------------------
    // 11. Interface-based dependency
    // ------------------------------------------------------------------

    @Test
    void changeToAnImplementationReachesACallerThroughTheInterfaceReference() {
        DependencyGraph graph = graph(
                "interface I { void m(); }",
                "class Impl implements I { public void m() { helper(); } void helper() {} }",
                "class Client { void go(I i) { i.m(); } }");

        assertTrue(graph.getCallees(new MethodNode("Client", "go"))
                .contains(new MethodNode("I", "m")));

        ImpactSet impact = impactOf(graph, method("Impl", "m", 0));
        assertEquals(labels("Client#go"), directly(impact),
                "a call through an I-typed reference may dispatch to the Impl implementation");
    }

    // ------------------------------------------------------------------
    // 12. Unresolved external dependency (classified, not invented)
    // ------------------------------------------------------------------

    @Test
    void unresolvedExternalCallIsClassifiedUnresolvedAndStillFindsItsCaller() {
        DependencyGraph graph = graph(
                "class Client { void go() { StringBuilder sb = new StringBuilder(); sb.append(\"x\"); } }");

        MethodNode caller = new MethodNode("Client", "go");
        MethodNode callee = new MethodNode("UNKNOWN", "append");

        assertTrue(graph.getCallees(caller).contains(callee),
                "an external receiver keeps the UNKNOWN callee node");
        assertEquals(DependencyGraph.Resolution.UNKNOWN,
                graph.getEdgeResolution(caller, callee),
                "an external type must be reported UNKNOWN, never RESOLVED");

        assertTrue(graph.getCallersByMethodName("append").contains(caller),
                "the name-based fallback must still find the caller (recall preserved)");
    }

    // ------------------------------------------------------------------
    // 13. No dependencies
    // ------------------------------------------------------------------

    @Test
    void aMethodWithNoDependenciesImpactsNothing() {
        DependencyGraph graph = graph("class Solo { void only() {} }");

        ImpactSet impact = impactOf(graph, method("Solo", "only", 0));

        assertTrue(impact.getChangedMethods().isEmpty(),
                "a method with no calls and no callers is not even a graph node");
        assertTrue(directly(impact).isEmpty());
        assertTrue(transitively(impact).isEmpty());
        assertFalse(impact.isTruncated());
    }

    // ------------------------------------------------------------------
    // 14. Multiple changed methods
    // ------------------------------------------------------------------

    @Test
    void multipleChangedMethodsAggregateTheirIndependentImpacts() {
        DependencyGraph graph = graph(
                "class Multi { "
                        + "void a() {} void b() {} "
                        + "void x() { a(); } void y() { b(); } void z() {} }");

        Set<MemberId> changed = new HashSet<>();
        changed.add(method("Multi", "a", 0));
        changed.add(method("Multi", "b", 0));

        ImpactSet impact = ANALYZER.analyzeMemberImpact(
                graph, changed, ImpactAnalyzer.UNLIMITED_DEPTH);

        assertEquals(labels("Multi#x", "Multi#y"), directly(impact));
        assertFalse(directly(impact).contains("Multi#z"),
                "an unrelated method must not be marked impacted");
    }

    // ------------------------------------------------------------------
    // 15. Correct direct / transitive classification + invariant
    // ------------------------------------------------------------------

    @Test
    void directAndTransitiveSetsAreDisjointAndSatisfyTheInvariant() {
        DependencyGraph graph = graph(
                "class Chain { void a() {} void b() { a(); } void c() { b(); } void d() { c(); } }");

        ImpactSet impact = impactOf(graph, method("Chain", "a", 0));

        assertEquals(labels("Chain#b"), directly(impact));
        Map<MethodNode, Integer> transitiveMap = impact.getTransitivelyImpacted();
        assertEquals(Integer.valueOf(2), transitiveMap.get(new MethodNode("Chain", "c")),
                "c() is two hops from a()");
        assertEquals(Integer.valueOf(3), transitiveMap.get(new MethodNode("Chain", "d")),
                "d() is three hops from a()");

        Set<String> overlap = new TreeSet<>(directly(impact));
        overlap.retainAll(transitively(impact));
        assertTrue(overlap.isEmpty(), "direct and transitive sets must not overlap");

        Set<String> union = new TreeSet<>(directly(impact));
        union.addAll(transitively(impact));
        assertEquals(union.size(), directly(impact).size() + transitively(impact).size(),
                "|direct| + |transitive| must equal |union| (the sets are disjoint)");
    }

    // ------------------------------------------------------------------
    // 16. Maximum traversal depth
    // ------------------------------------------------------------------

    @Test
    void depthLimitStopsTheTraversalAndReportsTruncation() {
        DependencyGraph graph = graph(
                "class Chain { void a() {} void b() { a(); } void c() { b(); } void d() { c(); } }");

        MemberId changed = method("Chain", "a", 0);

        ImpactSet oneHop = ANALYZER.analyzeMemberImpact(
                graph, Collections.singleton(changed), 1);
        assertEquals(labels("Chain#b"), directly(oneHop));
        assertTrue(transitively(oneHop).isEmpty(), "depth 1 must not reach c() or d()");
        assertTrue(oneHop.isTruncated(),
                "reaching the limit while callers remain must be reported as truncated");

        ImpactSet twoHops = ANALYZER.analyzeMemberImpact(
                graph, Collections.singleton(changed), 2);
        assertEquals(labels("Chain#b"), directly(twoHops));
        assertEquals(labels("Chain#c"), transitively(twoHops));
        assertTrue(twoHops.isTruncated());

        ImpactSet unlimited = ANALYZER.analyzeMemberImpact(
                graph, Collections.singleton(changed), ImpactAnalyzer.UNLIMITED_DEPTH);
        assertEquals(labels("Chain#b"), directly(unlimited));
        assertEquals(labels("Chain#c", "Chain#d"), transitively(unlimited));
        assertFalse(unlimited.isTruncated());
    }

    // ------------------------------------------------------------------
    // Graph-accuracy guarantees (Phase 3)
    // ------------------------------------------------------------------

    @Test
    void duplicateCallSitesCollapseToASingleEdge() {
        DependencyGraph graph = graph("class Dup { void a() {} void x() { a(); a(); } }");

        Set<MethodNode> callees = graph.getCallees(new MethodNode("Dup", "x"));
        assertEquals(1, callees.size(), "repeated calls to the same method keep one edge");
        assertTrue(callees.contains(new MethodNode("Dup", "a")));
    }

    @Test
    void selfRecursionDoesNotMakeTheChangedMethodImpactItself() {
        DependencyGraph graph = graph("class Rec { void r() { r(); } }");

        assertTrue(graph.getCallees(new MethodNode("Rec", "r"))
                        .contains(new MethodNode("Rec", "r")),
                "a recursive call is a legitimate self-edge");

        ImpactSet impact = impactOf(graph, method("Rec", "r", 0));
        assertTrue(impact.getDirectlyImpacted().isEmpty(),
                "the changed recursive method must not be counted as impacted by itself");
        assertTrue(impact.getTransitivelyImpacted().isEmpty());
    }

    @Test
    void anUnparsableSourceDegradesGracefullyInsteadOfFailingTheBuild() {
        DependencyGraph graph = graph(
                "class Good { void a() {} void b() { a(); } }",
                "class Broken { void oops( { "); // syntactically invalid

        assertTrue(graph.getCallees(new MethodNode("Good", "b"))
                        .contains(new MethodNode("Good", "a")),
                "the parsable source is still analysed when a sibling source is invalid");

        ImpactSet impact = impactOf(graph, method("Good", "a", 0));
        assertEquals(labels("Good#b"), directly(impact));
    }

    @Test
    void overloadedSameAritySignaturesKeepASeparateMemberIdentity() {
        MemberId intOverload = method("T", "f", 1, "int");
        MemberId stringOverload = method("T", "f", 1, "String");

        assertFalse(intOverload.equals(stringOverload),
                "two same-arity overloads with different parameter types are distinct MemberIds");
        assertTrue(intOverload.equals(method("T", "f", 1, "int")));
    }

    @Test
    void reportImpactedClassesAreDerivedFromTheClassMemberIdentifiers() {
        Set<String> impactedMethods = new TreeSet<>(Arrays.asList("Calc#compute", "Calc#helper"));
        Set<String> changedMembers = new TreeSet<>(List.of("Multiplier#multiply"));

        TestSelectionReport report = new TestSelectionReport(
                Collections.<String>emptySet(), Collections.<String>emptySet(),
                Collections.<String>emptySet(), Collections.<String>emptySet(),
                Collections.<String>emptySet(), SelectionConfidence.HIGH,
                Collections.<String>emptySet(), Collections.<String>emptySet(), false,
                Collections.<String>emptySet(), Collections.<String, List<String>>emptyMap(),
                changedMembers, impactedMethods, impactedMethods, Collections.<String>emptySet());

        assertEquals(labels("Calc", "Multiplier"), report.getImpactedClasses());
    }
}
