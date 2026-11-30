package com.analysis.tool.impact;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.analysis.tool.graph.DependencyGraph;
import com.analysis.tool.graph.DependencyGraphBuilder;
import com.analysis.tool.graph.MemberId;
import com.analysis.tool.graph.MethodNode;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 4 / Step 2A: a member's signature identity must survive a dependency
 * chain BEYOND the first hop, not only at the hop that leaves the change.
 *
 * <p>A change to {@code A.a()} is reached through {@code B.m(A, int)}. One hop
 * further up, the callers of {@code B.m(A, int)} are impacted, but the callers
 * of the UNRELATED overload {@code B.m(A, String)} are not, even though it
 * shares the name, the declaring class and the arity. Before TASK 4 the second
 * hop fell back to name/class matching and over-selected the unrelated overload.
 */
class TransitiveOverloadIsolationTest {

    private static final String A =
            "package p;\n"
            + "public class A {\n"
            + "    public void a() { }\n"
            + "}\n";

    private static final String B =
            "package p;\n"
            + "public class B {\n"
            + "    public void m(A a, int x) { a.a(); }\n"
            + "    public void m(A a, String s) { }\n"
            + "}\n";

    private static final String TEST_B1 =
            "package p;\n"
            + "public class TestB1 {\n"
            + "    public void t1(A a) { new B().m(a, 1); }\n"
            + "}\n";

    private static final String TEST_B2 =
            "package p;\n"
            + "public class TestB2 {\n"
            + "    public void t2(A a) { new B().m(a, \"x\"); }\n"
            + "}\n";

    private final ImpactAnalyzer analyzer = new ImpactAnalyzer();

    @Test
    void overloadIdentityIsPreservedBeyondTheFirstHop() {
        DependencyGraph graph = new DependencyGraphBuilder()
                .buildFromSources(List.of(A, B, TEST_B1, TEST_B2));

        MemberId changed = MemberId.forMethod("A", "p", "a", 0, List.of());
        ImpactSet impact = analyzer.analyzeMemberImpact(
                graph, Set.of(changed), ImpactAnalyzer.UNLIMITED_DEPTH);

        MethodNode intOverload = new MethodNode("B", "p", "m", List.of("A", "int"));
        assertTrue(impact.getDirectlyImpacted().contains(intOverload),
                "the direct caller of a() must be the B.m(A,int) overload");

        Set<String> reached = names(impact);
        assertTrue(reached.contains("t1"),
                "the transitive caller of B.m(A,int) must be impacted");
        assertFalse(reached.contains("t2"),
                "the caller of the unrelated overload B.m(A,String) must not be selected "
                        + "one hop beyond the change");
    }

    private static Set<String> names(ImpactSet impact) {
        Set<String> names = new TreeSet<>();
        for (MethodNode node : impact.getChangedMethods()) {
            names.add(node.getMethodName());
        }
        for (MethodNode node : impact.getDirectlyImpacted()) {
            names.add(node.getMethodName());
        }
        for (MethodNode node : impact.getTransitivelyImpacted().keySet()) {
            names.add(node.getMethodName());
        }
        return names;
    }
}
