package com.analysis.tool.graph;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 2 - Phase 4/6: a type is resolved to its package-qualified identity.
 *
 * Two classes that share a simple name in different packages must stay
 * completely separate: {@code com.example.alpha.Service} is never
 * {@code com.example.beta.Service}. A reference is resolved using the
 * referencing file's own package and imports, so it resolves only when the
 * source actually selects one declared type; an ambiguous or external
 * reference stays unresolved and keeps the conservative fallback.
 *
 * Every test asserts exact qualified identities and exact graph edges.
 */
class PackageAwareTypeResolutionTest {

    private static final String ALPHA_SERVICE =
            "package com.example.alpha;\n"
                    + "public class Service { public void execute() {} }\n";
    private static final String BETA_SERVICE =
            "package com.example.beta;\n"
                    + "public class Service { public void execute() {} }\n";

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static TypeIndex index(String... sources) {
        return TypeIndex.build(Arrays.asList(sources));
    }

    private static DependencyGraph graph(String... sources) {
        return new DependencyGraphBuilder().buildFromSources(Arrays.asList(sources));
    }

    private static Set<String> set(String... values) {
        return new TreeSet<>(Arrays.asList(values));
    }

    // ------------------------------------------------------------------
    // 11. Same class name in two different packages
    // ------------------------------------------------------------------

    @Test
    void sameClassNameInTwoPackagesStaysSeparate() {
        TypeIndex index = index(ALPHA_SERVICE, BETA_SERVICE);

        assertEquals(set("com.example.alpha.Service", "com.example.beta.Service"),
                index.qualifiedNamesOf("Service"));
        assertTrue(index.isAmbiguousSimpleName("Service"),
                "a simple name declared in two packages is ambiguous");
        assertNull(index.findType("Service"),
                "a bare simple name shared by two packages must not resolve to one of them");
        assertEquals("com.example.alpha",
                index.findType("com.example.alpha.Service").getPackageName());
        assertEquals("com.example.beta",
                index.findType("com.example.beta.Service").getPackageName());

        assertEquals("com.example.alpha.Service", index.resolveQualifiedTypeName(
                "Service", "com.example.alpha", Set.of(), Set.of()));
        assertEquals("com.example.beta.Service", index.resolveQualifiedTypeName(
                "Service", "com.example.beta", Set.of(), Set.of()));
        assertNull(index.resolveQualifiedTypeName(
                        "Service", "com.example.gamma", Set.of(), Set.of()),
                "a reference from a third package with nothing selecting one type is unresolved");
    }

    // ------------------------------------------------------------------
    // 12. Same class name in different packages, with inheritance
    // ------------------------------------------------------------------

    @Test
    void sameClassNameInDifferentPackagesWithInheritanceResolvesPerPackage() {
        String alphaBase = "package com.example.alpha;\n"
                + "public class Base { public void run() {} }\n";
        String alphaSub = "package com.example.alpha;\n"
                + "public class Sub extends Base { }\n";
        String betaBase = "package com.example.beta;\n"
                + "public class Base { public void run() {} }\n";
        String betaSub = "package com.example.beta;\n"
                + "public class Sub extends Base { }\n";

        TypeIndex index = index(alphaBase, alphaSub, betaBase, betaSub);

        assertEquals(set("com.example.alpha.Sub"),
                index.subtypesOfQualified("com.example.alpha.Base"));
        assertEquals(set("com.example.beta.Sub"),
                index.subtypesOfQualified("com.example.beta.Base"));

        assertEquals(set("com.example.alpha.Base", "com.example.alpha.Sub"),
                index.selfAndSupertypesQualified("com.example.alpha.Sub"));
        assertFalse(index.selfAndSupertypesQualified("com.example.alpha.Sub")
                        .contains("com.example.beta.Base"),
                "beta.Base must never appear in the hierarchy of alpha.Sub");

        assertEquals(set("com.example.alpha.Base"),
                index.supertypesDeclaringQualified("com.example.alpha.Sub", "run"),
                "only the same-package supertype that declares run() is a dispatch target");
    }

    // ------------------------------------------------------------------
    // 13. Cross-package method calls
    // ------------------------------------------------------------------

    @Test
    void crossPackageCallResolvesToTheDeclaringPackage() {
        String alphaHelper = "package com.example.alpha;\n"
                + "public class Helper { public void help() {} }\n";
        String betaClient = "package com.example.beta;\n"
                + "import com.example.alpha.Helper;\n"
                + "public class Client { void go() { Helper h = new Helper(); h.help(); } }\n";

        DependencyGraph graph = graph(alphaHelper, betaClient);

        MethodNode caller = new MethodNode("Client", "com.example.beta", "go", List.of());
        MethodNode callee = new MethodNode("Helper", "com.example.alpha", "help", List.of());

        assertTrue(graph.getCallees(caller).contains(callee),
                "the imported cross-package receiver must resolve to alpha.Helper#help");
        assertEquals(DependencyGraph.Resolution.RESOLVED,
                graph.getEdgeResolution(caller, callee));
    }

    // ------------------------------------------------------------------
    // 14. Imported classes with identical simple names
    // ------------------------------------------------------------------

    @Test
    void importedIdenticalSimpleNamesSelectTheImportedPackage() {
        String gammaClient = "package com.example.gamma;\n"
                + "import com.example.beta.Service;\n"
                + "public class Client { void go() { new Service().execute(); } }\n";

        DependencyGraph graph = graph(ALPHA_SERVICE, BETA_SERVICE, gammaClient);

        MethodNode caller = new MethodNode("Client", "com.example.gamma", "go", List.of());
        MethodNode beta = new MethodNode("Service", "com.example.beta", "execute", List.of());
        MethodNode alpha = new MethodNode("Service", "com.example.alpha", "execute", List.of());

        assertTrue(graph.getCallees(caller).contains(beta),
                "the single-type import must select beta.Service");
        assertFalse(graph.getCallees(caller).contains(alpha),
                "alpha.Service must not be selected: the import shadows the same simple name");
        assertEquals(DependencyGraph.Resolution.RESOLVED,
                graph.getEdgeResolution(caller, beta));
    }

    // ------------------------------------------------------------------
    // 15. Fully qualified type references
    // ------------------------------------------------------------------

    @Test
    void fullyQualifiedTypeReferenceResolvesPackageExactly() {
        String gammaClient = "package com.example.gamma;\n"
                + "public class Client { void go() { new com.example.beta.Service().execute(); } }\n";

        DependencyGraph graph = graph(ALPHA_SERVICE, BETA_SERVICE, gammaClient);

        MethodNode caller = new MethodNode("Client", "com.example.gamma", "go", List.of());
        MethodNode beta = new MethodNode("Service", "com.example.beta", "execute", List.of());
        MethodNode alpha = new MethodNode("Service", "com.example.alpha", "execute", List.of());

        assertTrue(graph.getCallees(caller).contains(beta),
                "a fully-qualified reference must resolve to that exact declared type");
        assertFalse(graph.getCallees(caller).contains(alpha));
    }

    // ------------------------------------------------------------------
    // 16. Same-package resolution
    // ------------------------------------------------------------------

    @Test
    void samePackageResolutionNeedsNoImport() {
        String alphaClient = "package com.example.alpha;\n"
                + "public class Client { void go() { new Service().execute(); } }\n";

        DependencyGraph graph = graph(ALPHA_SERVICE, BETA_SERVICE, alphaClient);

        MethodNode caller = new MethodNode("Client", "com.example.alpha", "go", List.of());
        MethodNode alpha = new MethodNode("Service", "com.example.alpha", "execute", List.of());
        MethodNode beta = new MethodNode("Service", "com.example.beta", "execute", List.of());

        assertTrue(graph.getCallees(caller).contains(alpha),
                "a bare reference in the file's own package resolves to that package's type");
        assertFalse(graph.getCallees(caller).contains(beta),
                "the same-named type in another package must not be selected");
    }

    // ------------------------------------------------------------------
    // 17. Ambiguous type resolution
    // ------------------------------------------------------------------

    @Test
    void ambiguousSimpleNameIsKeptUnresolvedAndStillFindsTheCaller() {
        String gammaClient = "package com.example.gamma;\n"
                + "public class Client { void go(Service s) { s.execute(); } }\n";

        DependencyGraph graph = graph(ALPHA_SERVICE, BETA_SERVICE, gammaClient);

        MethodNode caller = new MethodNode("Client", "com.example.gamma", "go", List.of("Service"));
        MethodNode ambiguous = new MethodNode(DependencyGraph.UNKNOWN_CLASS, "execute");

        assertTrue(graph.getCallees(caller).contains(ambiguous),
                "an ambiguous reference keeps the UNKNOWN callee node");
        assertEquals(DependencyGraph.Resolution.AMBIGUOUS,
                graph.getEdgeResolution(caller, ambiguous),
                "an ambiguous reference must be reported AMBIGUOUS, never RESOLVED");
        assertTrue(graph.getCallersByMethodName("execute").contains(caller),
                "the name-based fallback must still find the caller (recall preserved)");
    }

    // ------------------------------------------------------------------
    // 18. Unresolved external types
    // ------------------------------------------------------------------

    @Test
    void unresolvedExternalTypeIsClassifiedUnknownAndKeepsTheFallback() {
        String gammaClient = "package com.example.gamma;\n"
                + "public class Client { void go() { StringBuilder sb = new StringBuilder(); "
                + "sb.append(\"x\"); } }\n";

        DependencyGraph graph = graph(gammaClient);

        MethodNode caller = new MethodNode("Client", "com.example.gamma", "go", List.of());
        MethodNode external = new MethodNode(DependencyGraph.UNKNOWN_CLASS, "append");

        assertTrue(graph.getCallees(caller).contains(external),
                "an external receiver keeps the UNKNOWN callee node");
        assertEquals(DependencyGraph.Resolution.UNKNOWN,
                graph.getEdgeResolution(caller, external),
                "an external type must be reported UNKNOWN, never RESOLVED");
        assertTrue(graph.getCallersByMethodName("append").contains(caller),
                "the name-based fallback must still find the caller (recall preserved)");
    }
}
