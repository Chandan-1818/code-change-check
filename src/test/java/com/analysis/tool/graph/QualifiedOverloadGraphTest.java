package com.analysis.tool.graph;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 3 Phase 6 group 1/3/4 (graph level): two overloads that differ ONLY by
 * the package of a parameter type are two distinct graph nodes, and each call
 * site is connected to the node that matches its own argument type. Edges are
 * never conflated, so reverse traversal from one overload cannot reach the
 * caller of the other through the exact-node lookup.
 */
class QualifiedOverloadGraphTest {

    private static final String ALPHA_SERVICE =
            "package com.example.alpha;\n"
                    + "public class Service {\n"
                    + "    public int process(com.example.alpha.Customer c) { return 1; }\n"
                    + "    public int process(com.example.beta.Customer c) { return 2; }\n"
                    + "}\n";

    private static final String ALPHA_CALLER =
            "package com.example.alpha;\n"
                    + "public class Caller {\n"
                    + "    public int callAlpha() {\n"
                    + "        return new com.example.alpha.Service()"
                    + ".process(new com.example.alpha.Customer());\n"
                    + "    }\n"
                    + "    public int callBeta() {\n"
                    + "        return new com.example.alpha.Service()"
                    + ".process(new com.example.beta.Customer());\n"
                    + "    }\n"
                    + "}\n";

    private static final String BETA_SERVICE =
            "package com.example.beta;\n"
                    + "public class Service {\n"
                    + "    public int process(com.example.beta.Customer c) { return helper(c); }\n"
                    + "    private int helper(com.example.beta.Customer c) { return 3; }\n"
                    + "}\n";

    private DependencyGraph graph() {
        return new DependencyGraphBuilder()
                .buildFromSources(Arrays.asList(ALPHA_SERVICE, ALPHA_CALLER, BETA_SERVICE));
    }

    @Test
    void theTwoQualifiedOverloadsAreTwoDistinctGraphNodes() {
        DependencyGraph graph = graph();

        MethodNode alphaOverload = new MethodNode("Service", "com.example.alpha", "process",
                List.of("com.example.alpha.Customer"));
        MethodNode betaOverload = new MethodNode("Service", "com.example.alpha", "process",
                List.of("com.example.beta.Customer"));

        assertTrue(graph.getAllNodes().contains(alphaOverload),
                "the alpha-parameter overload is a node: " + graph.getAllNodes());
        assertTrue(graph.getAllNodes().contains(betaOverload),
                "the beta-parameter overload is a node: " + graph.getAllNodes());
        assertFalse(alphaOverload.equals(betaOverload),
                "the two overloads must not collapse into one node");
    }

    @Test
    void eachCallSiteIsConnectedToTheOverloadMatchingItsArgumentType() {
        DependencyGraph graph = graph();

        MethodNode callerAlpha = new MethodNode("Caller", "com.example.alpha", "callAlpha",
                List.of());
        MethodNode callerBeta = new MethodNode("Caller", "com.example.alpha", "callBeta",
                List.of());

        MethodNode alphaOverload = new MethodNode("Service", "com.example.alpha", "process",
                List.of("com.example.alpha.Customer"));
        MethodNode betaOverload = new MethodNode("Service", "com.example.alpha", "process",
                List.of("com.example.beta.Customer"));

        assertTrue(graph.getCallees(callerAlpha).contains(alphaOverload),
                "callAlpha -> alpha-parameter overload");
        assertTrue(graph.getCallees(callerBeta).contains(betaOverload),
                "callBeta -> beta-parameter overload");

        // The reverse direction is exact: each node has exactly its own caller.
        assertEquals(Set.of(callerAlpha), graph.getCallers(alphaOverload),
                "the alpha overload is called ONLY by callAlpha");
        assertEquals(Set.of(callerBeta), graph.getCallers(betaOverload),
                "the beta overload is called ONLY by callBeta");

        assertFalse(graph.getCallers(alphaOverload).contains(callerBeta),
                "the alpha overload must not acquire the beta caller");
        assertFalse(graph.getCallers(betaOverload).contains(callerAlpha),
                "the beta overload must not acquire the alpha caller");
    }

    @Test
    void theSameNamedTypeInAnotherPackageIsASeparateNode() {
        DependencyGraph graph = graph();

        MethodNode betaServiceNode = new MethodNode("Service", "com.example.beta", "process",
                List.of("com.example.beta.Customer"));
        MethodNode alphaServiceNode = new MethodNode("Service", "com.example.alpha", "process",
                List.of("com.example.beta.Customer"));

        assertTrue(graph.getAllNodes().contains(betaServiceNode));
        assertFalse(alphaServiceNode.equals(betaServiceNode),
                "com.example.alpha.Service and com.example.beta.Service are different nodes");
    }
}
