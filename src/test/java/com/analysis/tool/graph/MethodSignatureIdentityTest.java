package com.analysis.tool.graph;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 2 - method identity is signature-aware.
 *
 * Two members are the SAME node only when they agree on the declaring class
 * (simple name AND package when both are known), the member name and the
 * declared parameter types (when both are known). This separates Java
 * overloads - including overloads that share an arity - and separates members
 * of classes that share a simple name across packages. The return type is
 * deliberately excluded, because it cannot distinguish Java overloads.
 *
 * Unknown information (no package, no parameter types) is a wildcard: a
 * name-only query node still matches the concrete node it must find, so a
 * missing type never invents an identity nor loses a caller.
 *
 * Every test asserts exact identities, not merely non-null results.
 */
class MethodSignatureIdentityTest {

    private static final String PKG = "com.example.calc";

    private static MethodNode node(String name, String... params) {
        return new MethodNode("Calculator", PKG, name, List.of(params));
    }

    // ------------------------------------------------------------------
    // 1. Same method name, different parameter types
    // ------------------------------------------------------------------

    @Test
    void sameNameDifferentParameterTypesAreDistinctNodes() {
        MethodNode intOverload = node("calculate", "int");
        MethodNode stringOverload = node("calculate", "String");
        MethodNode twoArgs = node("calculate", "int", "int");

        assertNotEquals(intOverload, stringOverload);
        assertNotEquals(intOverload, twoArgs);
        assertNotEquals(stringOverload, twoArgs);

        // Three legal overloads -> three distinct display identities.
        assertNotEquals(intOverload.toIdentifier(), stringOverload.toIdentifier());
        assertNotEquals(intOverload.toIdentifier(), twoArgs.toIdentifier());
        assertNotEquals(stringOverload.toIdentifier(), twoArgs.toIdentifier());
    }

    // ------------------------------------------------------------------
    // 2. Same name, same parameter count, different parameter types
    // ------------------------------------------------------------------

    @Test
    void sameArityOverloadsWithDifferentReferenceTypesAreDistinctNodes() {
        MethodNode listArg = node("render", "List");
        MethodNode mapArg = node("render", "Map");

        assertNotEquals(listArg, mapArg);
        assertNotEquals(listArg.getParameterTypes(), mapArg.getParameterTypes());
        assertEquals(List.of("List"), listArg.getParameterTypes());
        assertEquals(List.of("Map"), mapArg.getParameterTypes());
    }

    // ------------------------------------------------------------------
    // 3. Same name, different parameter counts
    // ------------------------------------------------------------------

    @Test
    void differentParameterCountsAreDistinctNodes() {
        assertNotEquals(node("f"), node("f", "int"));
        assertNotEquals(node("f", "int"), node("f", "int", "int"));
    }

    // ------------------------------------------------------------------
    // 4. Primitive versus reference parameters
    // ------------------------------------------------------------------

    @Test
    void primitiveAndBoxedReferenceParametersAreDistinctIdentities() {
        MethodNode primitive = node("f", "int");
        MethodNode boxed = node("f", "Integer");

        assertNotEquals(primitive, boxed);
        assertNotEquals(
                MemberId.forMethod("C", PKG, "f", 1, List.of("int")),
                MemberId.forMethod("C", PKG, "f", 1, List.of("Integer")));

        // Distinct identities must not make the conservative compatibility check
        // reject a call: int and Integer share the numeric category, so the
        // caller is still kept (over-select, never under-select).
        assertTrue(MemberId.possiblyCompatible("int", "Integer"));
        assertTrue(MemberId.possiblyCompatible("Integer", "int"));
    }

    // ------------------------------------------------------------------
    // 5. Array parameters
    // ------------------------------------------------------------------

    @Test
    void arrayParametersAreDistinctFromTheirElementType() {
        assertNotEquals(node("f", "int[]"), node("f", "int"));
        assertNotEquals(
                MemberId.forMethod("C", PKG, "f", 1, List.of("int[]")),
                MemberId.forMethod("C", PKG, "f", 1, List.of("int")));

        assertEquals("int[]", MemberId.normalizeParameterType("int[]"));
        assertEquals("String[]", MemberId.normalizeParameterType("String[]"));
    }

    // ------------------------------------------------------------------
    // 6. Varargs
    // ------------------------------------------------------------------

    @Test
    void varargsNormalisesToTheArrayFormSoBothSpellingsAgree() {
        assertEquals("int[]", MemberId.normalizeParameterType("int..."));

        MethodNode varargsDeclared = new MethodNode(
                "C", PKG, "f", List.of(MemberId.normalizeParameterType("int...")));
        MethodNode arrayDeclared = new MethodNode(
                "C", PKG, "f", List.of(MemberId.normalizeParameterType("int[]")));
        assertEquals(varargsDeclared, arrayDeclared,
                "a varargs parameter and its array form are the SAME identity");

        // ...but a varargs method is NOT the same identity as its element overload.
        assertNotEquals(MemberId.normalizeParameterType("int..."),
                MemberId.normalizeParameterType("int"));
        assertNotEquals(varargsDeclared, node("f", "int"));
    }

    // ------------------------------------------------------------------
    // 7. Constructors with overloads
    // ------------------------------------------------------------------

    @Test
    void constructorOverloadsAreDistinctAndNeverEqualToAMethod() {
        MemberId intCtor = MemberId.forConstructor("C", PKG, 1, List.of("int"));
        MemberId stringCtor = MemberId.forConstructor("C", PKG, 1, List.of("String"));

        assertNotEquals(intCtor, stringCtor);
        assertEquals(MemberKind.CONSTRUCTOR, intCtor.getKind());
        assertEquals(MemberId.CONSTRUCTOR_NAME, intCtor.getMemberName());
        assertNotEquals(intCtor,
                MemberId.forMethod("C", PKG, MemberId.CONSTRUCTOR_NAME, 1, List.of("int")),
                "a constructor must never equal a method, even given the sentinel name");

        MethodNode intCtorNode = new MethodNode("C", PKG, MemberId.CONSTRUCTOR_NAME, List.of("int"));
        MethodNode stringCtorNode =
                new MethodNode("C", PKG, MemberId.CONSTRUCTOR_NAME, List.of("String"));
        assertNotEquals(intCtorNode, stringCtorNode);
    }

    // ------------------------------------------------------------------
    // 8. Recursive overloaded methods
    // ------------------------------------------------------------------

    @Test
    void recursiveOverloadsResolveToTheirOwnOverload() {
        String source = "package demo;\n"
                + "public class Rec {\n"
                + "    public int f(int n) { return n <= 0 ? 0 : f(1); }\n"
                + "    public String f(String s) { return s; }\n"
                + "}\n";

        DependencyGraph graph = new DependencyGraphBuilder().buildFromSource(source);

        MethodNode intOverload = new MethodNode("Rec", "demo", "f", List.of("int"));
        MethodNode stringOverload = new MethodNode("Rec", "demo", "f", List.of("String"));

        assertTrue(graph.getCallees(intOverload).contains(intOverload),
                "f(int) recurses through f(1), so it must have a self-edge to f(int)");
        assertTrue(graph.getCallees(stringOverload).isEmpty(),
                "f(String) declares no call and must not acquire f(int)'s self-edge");
    }

    // ------------------------------------------------------------------
    // 9. Identical signatures in different classes
    // ------------------------------------------------------------------

    @Test
    void identicalSignaturesInDifferentClassesOrPackagesAreDistinct() {
        assertNotEquals(
                new MethodNode("Alpha", PKG, "run", List.of("int")),
                new MethodNode("Beta", PKG, "run", List.of("int")));
        assertNotEquals(
                MemberId.forMethod("Alpha", PKG, "run", 1, List.of("int")),
                MemberId.forMethod("Beta", PKG, "run", 1, List.of("int")));
        assertNotEquals(
                MemberId.forMethod("Alpha", "pkg.one", "run", 1, List.of("int")),
                MemberId.forMethod("Alpha", "pkg.two", "run", 1, List.of("int")));
    }

    // ------------------------------------------------------------------
    // 10. Unknown parameter types
    // ------------------------------------------------------------------

    @Test
    void unknownParameterTypesDegradeConservativelyToAWildcard() {
        MethodNode unknown = new MethodNode("Calc", "compute");
        assertFalse(unknown.hasParameterTypes());

        // No type information is invented: the node still matches the concrete
        // node of the same class and name, whatever its signature.
        assertTrue(unknown.equals(new MethodNode("Calc", "example", "compute", List.of("int"))));
        assertTrue(unknown.equals(new MethodNode("Calc", "example", "compute", List.of())));

        // A name-only query matches every overload of that name.
        assertTrue(unknown.equals(new MethodNode("Calc", "demo", "compute", List.of("int"))));
        assertTrue(unknown.equals(new MethodNode("Calc", "demo", "compute", List.of("String", "int"))));

        MemberId unknownTypes = MemberId.forMethod("Calc", "compute", 1);
        assertFalse(unknownTypes.hasParameterTypes());
        assertTrue(unknownTypes.withoutParameterTypes().equals(unknownTypes));
    }
}
