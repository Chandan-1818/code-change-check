package com.analysis.tool.graph;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * TASK 3 Phase 4: method identity separates overloads that differ ONLY by the
 * package of a parameter type, while treating two spellings of the SAME Java
 * type as one identity. Java's real overload rules are respected (varargs is
 * the array form; a type variable is not a class).
 *
 * The Phase 4 example list is validated as a whole: nine spellings that reduce
 * to exactly eight distinct identities.
 */
class QualifiedOverloadIdentityTest {

    private static final String PKG = "com.example";

    private static String canonical(String type, String... imports) {
        return MemberId.canonicalParameterType(type, List.of(imports));
    }

    private static MethodNode node(String type, String... imports) {
        return new MethodNode("Service", PKG, "calculate",
                List.of(MemberId.canonicalParameterType(type, List.of(imports))));
    }

    // ------------------------------------------------------------------
    // The Phase 4 example list
    // ------------------------------------------------------------------

    @Test
    void phaseFourOverloadListHasExactlyEightDistinctIdentities() {
        // Each entry: the declared spelling -> its canonical parameter type.
        // "Customer" is left unresolved (no import), so it is distinct from the
        // fully-qualified com.alpha.Customer / com.beta.Customer.
        Map<String, String> spellings = new LinkedHashMap<>();
        spellings.put("int", "int");
        spellings.put("long", "long");
        spellings.put("String", "String");
        spellings.put("Customer", "Customer");
        spellings.put("com.alpha.Customer", "com.alpha.Customer");
        spellings.put("com.beta.Customer", "com.beta.Customer");
        spellings.put("Customer[]", "Customer[]");
        spellings.put("Customer[][]", "Customer[][]");
        spellings.put("Customer...", "Customer[]"); // same as the array form

        List<MethodNode> nodes = new ArrayList<>();
        for (Map.Entry<String, String> entry : spellings.entrySet()) {
            assertEquals(entry.getValue(), canonical(entry.getKey()),
                    "canonical form of " + entry.getKey());
            nodes.add(node(entry.getKey()));
        }

        // 9 spellings -> 8 distinct identities (varargs collapses onto array).
        assertEquals(8, distinctCount(nodes), "distinct identities: " + nodes);
    }

    @Test
    void varargsAndArrayOverloadsAreTheVerySameNode() {
        assertEquals(node("Customer[]"), node("Customer..."),
                "Customer[] and Customer... are one Java signature");
    }

    @Test
    void theTwoQualifiedCustomerOverloadsAreDistinctNodes() {
        assertNotEquals(node("com.alpha.Customer"), node("com.beta.Customer"));
        assertNotEquals(node("com.alpha.Customer").getParameterTypes(),
                node("com.beta.Customer").getParameterTypes());
        assertEquals(List.of("com.alpha.Customer"),
                node("com.alpha.Customer").getParameterTypes());
        assertEquals(List.of("com.beta.Customer"),
                node("com.beta.Customer").getParameterTypes());
    }

    // ------------------------------------------------------------------
    // Same-simple-name classes in different packages, qualified parameters
    // ------------------------------------------------------------------

    @Test
    void identicalSignaturesInSameNamedClassesOfDifferentPackagesStayDistinct() {
        MethodNode alpha = new MethodNode("Service", "com.alpha", "process",
                List.of("com.alpha.Customer"));
        MethodNode beta = new MethodNode("Service", "com.beta", "process",
                List.of("com.beta.Customer"));

        assertNotEquals(alpha, beta, "alpha.Service and beta.Service are different nodes");
        assertNotEquals(alpha.toIdentifier(), beta.toIdentifier());
    }

    @Test
    void equalNodesAgreeOnHashCodeSoHashCollectionsWork() {
        MethodNode a = node("com.alpha.Customer");
        MethodNode b = node("com.alpha.Customer");
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode(),
                "equal nodes must share a hash bucket (HashSet/HashMap correctness)");
    }

    @Test
    void distinctQualifiedOverloadsSeparateThroughEqualsEvenInOneBucket() {
        MethodNode alpha = node("com.alpha.Customer");
        MethodNode beta = node("com.beta.Customer");

        // hashCode is intentionally className+methodName only, so these share a
        // bucket; they must still separate as distinct set elements.
        assertEquals(alpha.hashCode(), beta.hashCode(),
                "distinct overloads may share a bucket - that is allowed");
        assertNotEquals(alpha, beta, "but equals must still distinguish them");
        assertEquals(2, new java.util.HashSet<>(List.of(alpha, beta)).size(),
                "a HashSet must keep both overloads");
    }

    // ------------------------------------------------------------------
    // Constructors
    // ------------------------------------------------------------------

    @Test
    void qualifiedConstructorOverloadsAreDistinctAndNeverEqualAMethod() {
        MemberId alphaCtor = MemberId.forConstructor("C", PKG, 1, List.of("com.alpha.Customer"));
        MemberId betaCtor = MemberId.forConstructor("C", PKG, 1, List.of("com.beta.Customer"));

        assertNotEquals(alphaCtor, betaCtor);
        assertEquals(alphaCtor, MemberId.forConstructor("C", PKG, 1, List.of("com.alpha.Customer")));
        assertNotEquals(alphaCtor,
                MemberId.forMethod("C", PKG, MemberId.CONSTRUCTOR_NAME, 1,
                        List.of("com.alpha.Customer")),
                "a constructor must never equal a method, even with the sentinel name");

        MethodNode alphaCtorNode = new MethodNode("C", PKG, MemberId.CONSTRUCTOR_NAME,
                List.of("com.alpha.Customer"));
        MethodNode betaCtorNode = new MethodNode("C", PKG, MemberId.CONSTRUCTOR_NAME,
                List.of("com.beta.Customer"));
        assertNotEquals(alphaCtorNode, betaCtorNode);
    }

    // ------------------------------------------------------------------
    // Type variables are not class identities
    // ------------------------------------------------------------------

    @Test
    void aTypeVariableOverloadIsNotAQualifiedClassOverload() {
        String typeVar = MemberId.canonicalParameterType("T",
                Collections.<String>emptyList(), List.of("T"));
        assertEquals("T", typeVar);

        MethodNode generic = new MethodNode("Service", PKG, "process", List.of(typeVar));
        MethodNode realClass = new MethodNode("Service", PKG, "process",
                List.of(MemberId.canonicalParameterType("com.alpha.T",
                        Collections.<String>emptyList(), List.of("T"))));

        assertNotEquals(generic, realClass,
                "<T> process(T) and process(com.alpha.T) keep distinct identities");
    }

    private static int distinctCount(List<MethodNode> nodes) {
        return new java.util.HashSet<>(nodes).size();
    }
}
