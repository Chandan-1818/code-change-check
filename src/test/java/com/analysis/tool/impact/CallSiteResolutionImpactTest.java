package com.analysis.tool.impact;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.analysis.tool.graph.DependencyGraph;
import com.analysis.tool.graph.DependencyGraphBuilder;
import com.analysis.tool.graph.MemberId;
import com.analysis.tool.graph.MethodNode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 4 / Step 2B: call-site resolution exercised at GRAPH + IMPACT level for
 * every form the step enumerates. Each case builds a merged graph from inline
 * sources (no Git, no Maven), runs the reverse-BFS impact analysis from one
 * changed member, and asserts which callers are (and are not) reached.
 *
 * <p>The expectation in every case is the correct one where the call site is
 * resolvable, and the deliberately CONSERVATIVE one (keep the caller) where the
 * receiver form or the type is genuinely ambiguous/unresolved - the documented
 * behaviour of the tool, which can over-select but must never hide a change.
 */
class CallSiteResolutionImpactTest {

    private final ImpactAnalyzer analyzer = new ImpactAnalyzer();

    private static final int ANY = ImpactAnalyzer.UNLIMITED_DEPTH;

    // ------------------------------------------------------------------
    // 1. Direct instance call.
    // ------------------------------------------------------------------
    @Test
    void directInstanceCallReachesItsCaller() {
        DependencyGraph graph = graph(
                "package p;\n public class A { public void a() { } }",
                "package p;\n public class B { public void m() { A x = new A(); x.a(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("A", "p", "a", 0, List.of()));

        assertTrue(direct(impact).contains(node("B", "p", "m")),
                "B.m calls A.a directly; direct=" + direct(impact));
    }

    // ------------------------------------------------------------------
    // 2. Overloaded calls - only the changed overload's caller is reached.
    // ------------------------------------------------------------------
    @Test
    void overloadedCallReachesOnlyTheMatchingOverloadCaller() {
        DependencyGraph graph = graph(
                "package p;\n public class B {\n"
                        + "  public void m(int x) { }\n"
                        + "  public void m(String s) { }\n }",
                "package p;\n public class TInt { public void ti() { new B().m(1); } }",
                "package p;\n public class TStr { public void ts() { new B().m(\"x\"); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("B", "p", "m", 1, List.of("int")));

        Set<MethodNode> reached = direct(impact);
        assertTrue(reached.contains(node("TInt", "p", "ti")),
                "the m(int) caller must be reached: " + reached);
        assertFalse(reached.contains(node("TStr", "p", "ts")),
                "the m(String) caller must NOT be reached: " + reached);
    }

    // ------------------------------------------------------------------
    // 3. Static call.
    // ------------------------------------------------------------------
    @Test
    void staticCallReachesItsCaller() {
        DependencyGraph graph = graph(
                "package p;\n public class Svc { public static int stat() { return 1; } }",
                "package p;\n public class U { public int use() { return Svc.stat(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("Svc", "p", "stat", 0, List.of()));

        assertTrue(direct(impact).contains(node("U", "p", "use")),
                "a static call Svc.stat() must reach its caller: " + direct(impact));
    }

    // ------------------------------------------------------------------
    // 4. Same method name in two packages - no cross-package selection.
    // ------------------------------------------------------------------
    @Test
    void sameMethodNameAcrossPackagesDoesNotCollide() {
        DependencyGraph graph = graph(
                "package p1;\n public class Svc { public void f() { } }",
                "package p2;\n public class Svc { public void f() { } }",
                "package p1;\n public class C1 { public void go() { new p1.Svc().f(); } }",
                "package p2;\n public class C2 { public void go() { new p2.Svc().f(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("Svc", "p1", "f", 0, List.of()));

        Set<MethodNode> reached = names(direct(impact), impact);
        assertTrue(reached.contains(node("C1", "p1", "go")),
                "the p1.Svc.f caller must be reached: " + reached);
        assertFalse(reached.contains(node("C2", "p2", "go")),
                "the p2.Svc.f caller must NOT be reached: " + reached);
    }

    // ------------------------------------------------------------------
    // 5. Constructor overloads are kept apart by arity.
    // ------------------------------------------------------------------
    @Test
    void constructorOverloadsAreKeptApart() {
        DependencyGraph graph = graph(
                "package p;\n public class A {\n"
                        + "  public A(int x) { }\n"
                        + "  public A(String s) { }\n }",
                "package p;\n public class T { public void one() { new A(1); } public void two() { new A(\"x\"); } }");

        ImpactSet impact = change(graph,
                MemberId.forConstructor("A", "p", 1, List.of("int")));

        Set<MethodNode> reached = direct(impact);
        assertTrue(reached.contains(node("T", "p", "one")),
                "the new A(int) caller must be reached: " + reached);
        assertFalse(reached.contains(node("T", "p", "two")),
                "the new A(String) caller must NOT be reached: " + reached);
    }

    // ------------------------------------------------------------------
    // 6. Inheritance: a change to an override reaches a caller that dispatches
    //    through the SUPERCLASS reference.
    // ------------------------------------------------------------------
    @Test
    void inheritanceDispatchReachesCallerThroughSuperclassReference() {
        DependencyGraph graph = graph(
                "package p;\n public class Base { public int m() { return 1; } }",
                "package p;\n public class Sub extends Base { @Override public int m() { return 2; } }",
                "package p;\n public class U { public int use(Base b) { return b.m(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("Sub", "p", "m", 0, List.of()));

        assertTrue(allReached(impact).contains(node("U", "p", "use", "Base")),
                "changing Sub.m must reach a caller that dispatches through Base: " + allReached(impact));
    }

    // ------------------------------------------------------------------
    // 7. Interface dispatch: a change to the implementation reaches a caller
    //    that dispatches through the INTERFACE reference.
    // ------------------------------------------------------------------
    @Test
    void interfaceDispatchReachesCallerThroughInterfaceReference() {
        DependencyGraph graph = graph(
                "package p;\n public interface I { int run(); }",
                "package p;\n public class Impl implements I { public int run() { return 1; } }",
                "package p;\n public class U { public int use(I i) { return i.run(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("Impl", "p", "run", 0, List.of()));

        assertTrue(allReached(impact).contains(node("U", "p", "use", "I")),
                "changing Impl.run must reach a caller that dispatches through I: " + allReached(impact));
    }

    // ------------------------------------------------------------------
    // 8. Chained call: the outer receiver cannot be named syntactically, so the
    //    edge is recorded as UNKNOWN and matched conservatively (never hidden).
    // ------------------------------------------------------------------
    @Test
    void chainedCallIsMatchedConservatively() {
        DependencyGraph graph = graph(
                "package p;\n public class A {\n"
                        + "  public A a() { return this; }\n"
                        + "  public int b() { return 1; }\n }",
                "package p;\n public class U { public int use() { return new A().a().b(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("A", "p", "b", 0, List.of()));

        assertTrue(allReached(impact).contains(node("U", "p", "use")),
                "a chained call to A.b() must still reach its caller (conservative): " + allReached(impact));
    }

    // ------------------------------------------------------------------
    // 9. Varargs / array: f(int...) and f(int[]) share one identity, and a
    //    varargs call site of any arity is matched.
    // ------------------------------------------------------------------
    @Test
    void varargsAndArrayShareIdentityAndMatchAnyArity() {
        DependencyGraph graph = graph(
                "package p;\n public class V { public int f(int... xs) { return xs.length; } }",
                "package p;\n public class T3 { public int t3() { return new V().f(1, 2, 3); } }",
                "package p;\n public class T1 { public int t1() { return new V().f(new int[] {1}); } }");

        ImpactSet impact = change(graph,
                MemberId.forMethod("V", "p", "f", 1, List.of("int[]")));

        Set<MethodNode> reached = allReached(impact);
        assertTrue(reached.contains(node("T3", "p", "t3")),
                "a varargs call f(1,2,3) must be reached: " + reached);
        assertTrue(reached.contains(node("T1", "p", "t1")),
                "an array call f(new int[]{1}) must be reached: " + reached);
    }

    // ------------------------------------------------------------------
    // 10. Ambiguous simple name across packages: the change must not HIDE the
    //     caller; conservative over-selection is acceptable here.
    // ------------------------------------------------------------------
    @Test
    void ambiguousReferenceIsKeptNotHidden() {
        // Both packages declare Svc; the caller is in a third package and
        // receives a value of the ambiguous simple name with NO import choosing
        // one, so the receiver type is unresolvable and the call is recorded
        // against the UNKNOWN class. The change must still reach the caller.
        DependencyGraph graph = graph(
                "package p1;\n public class Svc { public void f() { } }",
                "package p2;\n public class Svc { public void f() { } }",
                "package q;\n public class U { public void go(Svc s) { s.f(); } }");

        ImpactSet impact = change(graph, MemberId.forMethod("Svc", "p1", "f", 0, List.of()));

        // An ambiguous reference cannot be attributed to p1.Svc or p2.Svc, so
        // the analysis must keep the caller rather than hide a possible change.
        Set<MethodNode> reached = allReached(impact);
        assertTrue(reached.contains(node("U", "q", "go", "Svc")),
                "an ambiguous receiver reference must not hide the caller (conservative): " + reached);
    }

    // ------------------------------------------------------------------
    // 11. Generics are erased: f(List<String>) is reached by a caller passing a
    //     List of anything.
    // ------------------------------------------------------------------
    @Test
    void genericParameterTypeIsErased() {
        DependencyGraph graph = graph(
                "package p;\n import java.util.List;\n"
                        + " public class G { public int f(List<String> xs) { return xs.size(); } }",
                "package p;\n import java.util.List;\n import java.util.ArrayList;\n"
                        + " public class U { public int use() { List<String> l = new ArrayList<String>(); "
                        + "return new G().f(l); } }");

        ImpactSet impact = change(graph,
                MemberId.forMethod("G", "p", "f", 1, List.of("java.util.List")));

        assertTrue(allReached(impact).contains(node("U", "p", "use")),
                "a caller passing a List must reach f(List): " + allReached(impact));
    }

    // ------------------------------------------------------------------
    // 12. Imported vs fully-qualified spelling of the same type agree.
    // ------------------------------------------------------------------
    @Test
    void importedAndFullyQualifiedReferenceAgree() {
        DependencyGraph graph = graph(
                "package com.alpha;\n public class Customer { }",
                "package com.alpha;\n public class Svc { public int f(Customer c) { return 1; } }",
                "package com.alpha;\n public class U { public int use() { "
                        + "return new Svc().f(new com.alpha.Customer()); } }");

        ImpactSet impact = change(graph,
                MemberId.forMethod("Svc", "com.alpha", "f", 1, List.of("com.alpha.Customer")));

        assertTrue(allReached(impact).contains(node("U", "com.alpha", "use")),
                "an equivalent spelling must still reach the caller: " + allReached(impact));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private DependencyGraph graph(String... sources) {
        return new DependencyGraphBuilder().buildFromSources(Arrays.asList(sources));
    }

    private ImpactSet change(DependencyGraph graph, MemberId changed) {
        return analyzer.analyzeMemberImpact(graph, Set.of(changed), ANY);
    }

    private static Set<MethodNode> direct(ImpactSet impact) {
        return impact.getDirectlyImpacted();
    }

    private static Set<MethodNode> allReached(ImpactSet impact) {
        return names(impact.getDirectlyImpacted(), impact);
    }

    private static Set<MethodNode> names(Set<MethodNode> acc, ImpactSet impact) {
        java.util.Set<MethodNode> all = new java.util.HashSet<>(acc);
        all.addAll(impact.getTransitivelyImpacted().keySet());
        all.addAll(impact.getChangedMethods());
        return all;
    }

    private static MethodNode node(String className, String packageName, String methodName,
                                   String... parameterTypes) {
        return new MethodNode(className, packageName, methodName,
                parameterTypes.length == 0 ? List.of() : List.of(parameterTypes));
    }
}
