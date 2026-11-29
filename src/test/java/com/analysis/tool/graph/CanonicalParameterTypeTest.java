package com.analysis.tool.graph;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 3 Phase 2/3: the rules that canonicalise a declared parameter type for
 * IDENTITY. These are the rules the graph nodes and change detection rely on,
 * so every case asserts the EXACT canonical spelling (not merely a non-null
 * result) and, where the whole point is separation, that two spellings do NOT
 * collapse.
 *
 * Covered: fully-qualified identity, single-import equivalence, {@code java.lang}
 * folding, arrays, varargs, generic erasure, nested types, primitives, type
 * variables and the unresolved (wildcard/ambiguous) fallback.
 */
class CanonicalParameterTypeTest {

    /** No import context, no type variables. */
    private static String c(String type) {
        return MemberId.canonicalParameterType(type, Collections.<String>emptyList());
    }

    /** A single-type-import context. */
    private static String c(String type, String... singleImports) {
        return MemberId.canonicalParameterType(type, Arrays.asList(singleImports));
    }

    /** A type-variable context. */
    private static String ct(String type, String... typeVariables) {
        return MemberId.canonicalParameterType(type, Collections.<String>emptyList(),
                Arrays.asList(typeVariables));
    }

    // ------------------------------------------------------------------
    // Group 2.1 / 4 — fully qualified identity is PRESERVED
    // ------------------------------------------------------------------

    @Test
    void fullyQualifiedTypesKeepTheirPackageAndStayDistinct() {
        assertEquals("com.alpha.Customer", c("com.alpha.Customer"));
        assertEquals("com.beta.Customer", c("com.beta.Customer"));

        // The TASK 3 defect: both used to collapse to "Customer".
        assertNotEquals(c("com.alpha.Customer"), c("com.beta.Customer"),
                "com.alpha.Customer and com.beta.Customer are different Java types");

        // The same holds for every same-simple-name pair named by the task.
        for (String simple : List.of("User", "Request", "Response", "Service",
                "Manager", "Config", "Result", "Data")) {
            assertNotEquals(c("com.alpha." + simple), c("com.beta." + simple),
                    simple + ": same simple name in two packages must stay distinct");
        }
    }

    @Test
    void nestedPackageSegmentsAreNotConfusedWithNestedClasses() {
        // Every dot is preserved: the value is the real qualified type identity.
        assertEquals("com.example.service.internal.Customer",
                c("com.example.service.internal.Customer"));
    }

    // ------------------------------------------------------------------
    // Group 2.2 / 5 — equivalent representations resolve to one canonical form
    // ------------------------------------------------------------------

    @Test
    void explicitSingleImportResolvesToTheImportedQualifiedName() {
        assertEquals("com.alpha.Customer", c("Customer", "com.alpha.Customer"));
        assertEquals("com.alpha.Customer", c("com.alpha.Customer", "com.alpha.Customer"),
                "the import form and the fully-qualified form agree");
    }

    @Test
    void explicitImportWinsEvenWhenAnotherSameSimpleNameExists() {
        // Only the imported type is bound; com.beta.Customer is never selected.
        assertEquals("com.alpha.Customer", c("Customer", "com.alpha.Customer"));
        assertEquals("com.beta.Customer", c("Customer", "com.beta.Customer"),
                "the import, not the other same-simple-name type, decides the package");
    }

    @Test
    void javaLangTypesFoldToTheirSimpleSpelling() {
        assertEquals("String", c("java.lang.String"));
        assertEquals("String", c("String"));
        assertEquals(c("java.lang.String"), c("String"),
                "java.lang.String and String are the same Java type");

        assertEquals("Integer", c("java.lang.Integer"));
        assertEquals(c("java.lang.Integer"), c("Integer"));

        // ...even if the (redundant) explicit import is written.
        assertEquals("String", c("String", "java.lang.String"));
    }

    @Test
    void aNonJavaLangPackageIsNeverStripped() {
        assertEquals("com.alpha.String", c("com.alpha.String"),
                "only a java.lang. prefix is removed, never another package");
        assertNotEquals(c("java.lang.String"), c("com.alpha.String"));
    }

    // ------------------------------------------------------------------
    // Group 3 Case C/E/I — same-package, wildcard and unresolved references
    // ------------------------------------------------------------------

    @Test
    void unresolvedAndWildcardReferencesArePreservedNotInvented() {
        // No import context: the bare name is kept as written (unresolved), and
        // no package is invented. A wildcard import is deliberately NOT passed
        // here (JavaParserAnalyzer excludes asterisk imports), so it cannot pick
        // an arbitrary package.
        assertEquals("Customer", c("Customer"));
        assertEquals("Service", c("Service", "com.other.*"));

        // A declared type is NOT resolved to some unrelated same-simple-name
        // package merely because one exists elsewhere; resolution needs the
        // referencing file's own imports/package.
        assertEquals("Customer", c("Customer", "com.unrelated.Thing"));
    }

    // ------------------------------------------------------------------
    // Group 6 — arrays: every dimension is part of the identity
    // ------------------------------------------------------------------

    @Test
    void arrayDimensionsAreDistinctAndPreserved() {
        assertEquals("Customer", c("Customer"));
        assertEquals("Customer[]", c("Customer[]"));
        assertEquals("Customer[][]", c("Customer[][]"));

        assertNotEquals(c("Customer"), c("Customer[]"));
        assertNotEquals(c("Customer[]"), c("Customer[][]"));
        assertNotEquals(c("Customer"), c("Customer[][]"));
    }

    @Test
    void arrayOfAFullyQualifiedTypeKeepsThePackage() {
        assertEquals("com.alpha.Customer[]", c("com.alpha.Customer[]"));
        assertEquals("com.alpha.Customer[][]", c("com.alpha.Customer[][]"));
        assertNotEquals(c("com.alpha.Customer[]"), c("com.beta.Customer[]"));
    }

    // ------------------------------------------------------------------
    // Group 7 — varargs is the array form (no artificial difference)
    // ------------------------------------------------------------------

    @Test
    void varargsEqualsItsArrayForm() {
        assertEquals("Customer[]", c("Customer..."));
        assertEquals(c("Customer[]"), c("Customer..."),
                "Customer... and Customer[] are the SAME Java signature");

        assertEquals("int[]", c("int..."));
        assertEquals(c("int[]"), c("int..."));

        // ...but a varargs method is NOT the same as its element overload.
        assertNotEquals(c("Customer..."), c("Customer"));
        assertNotEquals(c("int..."), c("int"));
    }

    // ------------------------------------------------------------------
    // Group 8 — generic erasure, but the raw type keeps its package
    // ------------------------------------------------------------------

    @Test
    void genericsAreErasedSoParameterisationsAgree() {
        assertEquals("List", c("List<String>"));
        assertEquals("List", c("List<Integer>"));
        assertEquals(c("List<String>"), c("List<Integer>"),
                "type erasure: List<String> and List<Integer> are the same signature");

        assertEquals("Map", c("Map<String, Integer>"));
        assertEquals(c("List<String>"), c("List<Customer>"),
                "the type argument does not change the erased parameter type");
    }

    @Test
    void genericRawTypesKeepTheirPackageSoUnrelatedSameNamesStayDistinct() {
        assertEquals("java.util.List", c("java.util.List<String>"));
        assertEquals("com.example.List", c("com.example.List<String>"));
        assertNotEquals(c("java.util.List<String>"), c("com.example.List<String>"),
                "java.util.List and com.example.List are unrelated types");
    }

    // ------------------------------------------------------------------
    // Group 9 — nested types
    // ------------------------------------------------------------------

    @Test
    void nestedTypeResolvesThroughItsOuterImport() {
        assertEquals("com.example.Outer.Inner", c("Outer.Inner", "com.example.Outer"),
                "importing the outer type resolves the nested reference through it");
        assertEquals("com.example.Outer.Inner", c("com.example.Outer.Inner"),
                "the fully-qualified nested form is preserved as written");
        assertEquals(c("Outer.Inner", "com.example.Outer"), c("com.example.Outer.Inner"),
                "both spellings resolve to the same nested type");
    }

    @Test
    void importedNestedTypeResolvesByItsSimpleName() {
        assertEquals("com.example.Outer.Inner", c("Inner", "com.example.Outer.Inner"),
                "import com.example.Outer.Inner; makes the simple name Inner resolve to it");
    }

    @Test
    void sameSimpleNameNestedTypesInDifferentOutersStayDistinct() {
        assertEquals("com.example.A.Inner", c("Inner", "com.example.A.Inner"));
        assertEquals("com.example.B.Inner", c("Inner", "com.example.B.Inner"));
        assertNotEquals(c("Inner", "com.example.A.Inner"),
                c("Inner", "com.example.B.Inner"));
    }

    @Test
    void anUnresolvableNestedReferenceIsKeptAsWritten() {
        assertEquals("Outer.Inner", c("Outer.Inner"),
                "without an import the nested reference is preserved, not invented");
    }

    // ------------------------------------------------------------------
    // Group 10 — primitives stay distinguishable
    // ------------------------------------------------------------------

    @Test
    void everyPrimitiveKeepsItsOwnIdentity() {
        for (String primitive : List.of("int", "long", "double", "boolean",
                "char", "byte", "short", "float")) {
            assertEquals(primitive, c(primitive));
        }
        assertNotEquals(c("int"), c("long"));
        assertNotEquals(c("int"), c("double"));
        assertNotEquals(c("boolean"), c("int"));
    }

    // ------------------------------------------------------------------
    // Group 2.3 / 12 — type variables are not treated as class names
    // ------------------------------------------------------------------

    @Test
    void aTypeVariableIsNeverResolvedAsAClassOfTheSameName() {
        assertEquals("T", ct("T", "T"));
        assertNotEquals("com.alpha.T", ct("T", "T"),
                "a type variable T must not be resolved to an (unrelated) imported class");

        // Even with a matching import present, the type variable wins.
        assertEquals("T", MemberId.canonicalParameterType("T",
                List.of("com.alpha.T"), List.of("T")));

        // An array of a type variable keeps the dimension.
        assertEquals("T[]", ct("T[]", "T"));

        // A bounded type variable is still a type variable (its erasure/bound is
        // not computed; it is simply kept as written, conservatively).
        assertEquals("T", ct("T", "T"));
    }

    @Test
    void aRealClassIsStillResolvedWhenNoTypeVariableHasThatName() {
        assertEquals("com.alpha.T", MemberId.canonicalParameterType("T",
                List.of("com.alpha.T"), Collections.<String>emptyList()));
    }

    // ------------------------------------------------------------------
    // Robustness: null / empty never throw
    // ------------------------------------------------------------------

    @Test
    void nullAndEmptyAreHandledWithoutThrowing() {
        assertEquals("", MemberId.canonicalParameterType(null, Collections.<String>emptyList()));
        assertEquals("", c(""));
        assertTrue(MemberId.canonicalParameterType(" int ", Collections.<String>emptyList())
                .equals("int"));
    }
}
