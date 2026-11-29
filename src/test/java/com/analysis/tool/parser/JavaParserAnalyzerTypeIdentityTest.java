package com.analysis.tool.parser;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.analysis.tool.graph.MemberId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 3 Phase 6: the DECLARED parameter types that change detection carries are
 * extracted from real Java source with the canonical identity rules. This is the
 * front of the pipeline (source -> parse -> declaration identity), and it is
 * where the original defect (fully-qualified types reduced to simple names) was
 * fixed, so it is asserted directly here.
 *
 * Groups covered: 1, 2, 6, 7, 8, 9(parse-level), 10, 11, 12.
 */
class JavaParserAnalyzerTypeIdentityTest {

    private final JavaParserAnalyzer analyzer = new JavaParserAnalyzer();

    private List<MethodInfo> methodsNamed(String source, String name) {
        return analyzer.extractMethods(source).stream()
                .filter(m -> m.getName().equals(name))
                .collect(Collectors.toList());
    }

    /** Every parameter-type list of every method of the given name. */
    private List<List<String>> parameterTypesOf(String source, String name) {
        List<List<String>> result = new ArrayList<>();
        for (MethodInfo method : methodsNamed(source, name)) {
            result.add(method.getParameterTypes());
        }
        return result;
    }

    private static String method(String body) {
        return "package app;\n"
                + "import java.util.List;\n"
                + "public class S {\n"
                + body
                + "}\n";
    }

    // ------------------------------------------------------------------
    // Group 1 — same simple name, different packages
    // ------------------------------------------------------------------

    @Test
    void twoOverloadsWithSameSimpleNameInDifferentPackagesStayDistinct() {
        String source = method(
                "    public void process(com.alpha.Customer c) {}\n"
                        + "    public void process(com.beta.Customer c) {}\n");

        List<List<String>> types = parameterTypesOf(source, "process");
        assertEquals(2, types.size());
        assertEquals(List.of(List.of("com.alpha.Customer"), List.of("com.beta.Customer")), types,
                "each overload keeps its own fully-qualified parameter type");
        assertNotEquals(types.get(0), types.get(1));
    }

    @Test
    void theChangedFileCarriesItsPackageSoItsIdentityIsQualified() {
        String source = method("    public void process(com.alpha.Customer c) {}\n");

        MethodInfo process = methodsNamed(source, "process").get(0);
        assertEquals("S", process.getClassName());
        assertEquals("app", process.getPackageName());
        assertEquals(List.of("com.alpha.Customer"), process.getParameterTypes());
    }

    // ------------------------------------------------------------------
    // Group 2 — explicit import vs fully qualified name
    // ------------------------------------------------------------------

    @Test
    void anExplicitImportAndTheFullyQualifiedNameProduceTheSameParameterType() {
        String imported = "package app.service;\n"
                + "import com.alpha.Customer;\n"
                + "public class Service {\n"
                + "    public void process(Customer customer) {}\n"
                + "}\n";
        String fullyQualified = "package app.service;\n"
                + "public class Service {\n"
                + "    public void process(com.alpha.Customer customer) {}\n"
                + "}\n";

        List<String> importedTypes = methodsNamed(imported, "process").get(0).getParameterTypes();
        List<String> fqTypes = methodsNamed(fullyQualified, "process").get(0).getParameterTypes();

        assertEquals(List.of("com.alpha.Customer"), importedTypes);
        assertEquals(importedTypes, fqTypes,
                "an import and the fully-qualified spelling must agree on the identity");
    }

    // ------------------------------------------------------------------
    // Group 6 — arrays
    // ------------------------------------------------------------------

    @Test
    void arrayOverloadsKeepTheirDimensionsAndStayDistinct() {
        String source = method(
                "    public void process(Customer c) {}\n"
                        + "    public void process(Customer[] c) {}\n"
                        + "    public void process(Customer[][] c) {}\n");

        List<List<String>> types = parameterTypesOf(source, "process");
        assertEquals(List.of(List.of("Customer"), List.of("Customer[]"), List.of("Customer[][]")),
                types);
    }

    // ------------------------------------------------------------------
    // Group 7 — varargs is the array form
    // ------------------------------------------------------------------

    @Test
    void aVarargsParameterIsExtractedAsItsArrayForm() {
        String source = method(
                "    public void process(Customer[] c) {}\n"
                        + "    public void process(int... values) {}\n");

        List<MethodInfo> methods = methodsNamed(source, "process");
        List<List<String>> types = parameterTypesOf(source, "process");

        assertEquals(List.of(List.of("Customer[]"), List.of("int[]")), types,
                "Customer[] stays Customer[] and int... becomes int[]");

        MethodInfo arrayOverload = methods.get(0);
        MethodInfo varargsOverload = methods.get(1);
        assertFalse(arrayOverload.isVarargs());
        assertTrue(varargsOverload.isVarargs(), "the varargs flag is still reported");
        assertEquals("Customer[]", arrayOverload.getParameterTypes().get(0));
        assertEquals("int[]", varargsOverload.getParameterTypes().get(0));
    }

    @Test
    void varargsAndItsArrayFormYieldTheSameDeclaredParameterType() {
        String arrayForm = method("    public void process(Customer[] c) {}\n");
        String varargsForm = method("    public void process(Customer... c) {}\n");

        assertEquals(List.of("Customer[]"),
                methodsNamed(arrayForm, "process").get(0).getParameterTypes());
        assertEquals(methodsNamed(arrayForm, "process").get(0).getParameterTypes(),
                methodsNamed(varargsForm, "process").get(0).getParameterTypes(),
                "process(Customer[]) and process(Customer...) are one signature");
    }

    // ------------------------------------------------------------------
    // Group 8 — generics / erasure
    // ------------------------------------------------------------------

    @Test
    void genericParameterTypesAreErasedForIdentity() {
        String source = method(
                "    public void process(List<String> l) {}\n"
                        + "    public void process(List<Integer> l) {}\n");

        List<List<String>> types = parameterTypesOf(source, "process");
        assertEquals(List.of(List.of("java.util.List"), List.of("java.util.List")), types,
                "List<String> and List<Integer> erase to the same resolved raw type java.util.List");
    }

    @Test
    void anUnrelatedRawTypeWithTheSameSimpleNameStaysDistinct() {
        String source = method(
                "    public void process(java.util.List<String> l) {}\n"
                        + "    public void process(com.example.List<String> l) {}\n");

        List<List<String>> types = parameterTypesOf(source, "process");
        assertEquals(List.of(List.of("java.util.List"), List.of("com.example.List")), types);
        assertNotEquals(types.get(0), types.get(1));
    }

    // ------------------------------------------------------------------
    // Group 9 (parse level) — nested types
    // ------------------------------------------------------------------

    @Test
    void aNestedTypeReferenceResolvesThroughItsOuterImport() {
        String source = "package app;\n"
                + "import com.example.Outer;\n"
                + "public class S {\n"
                + "    public void process(Outer.Inner inner) {}\n"
                + "}\n";

        assertEquals(List.of("com.example.Outer.Inner"),
                methodsNamed(source, "process").get(0).getParameterTypes());
    }

    // ------------------------------------------------------------------
    // Group 10 — primitives
    // ------------------------------------------------------------------

    @Test
    void primitiveOverloadsStayDistinguishable() {
        String source = method(
                "    public void process(int a) {}\n"
                        + "    public void process(long a) {}\n"
                        + "    public void process(double a) {}\n"
                        + "    public void process(boolean a) {}\n");

        assertEquals(List.of(
                        List.of("int"), List.of("long"), List.of("double"), List.of("boolean")),
                parameterTypesOf(source, "process"));
    }

    // ------------------------------------------------------------------
    // Group 11 — constructors
    // ------------------------------------------------------------------

    @Test
    void constructorOverloadsCarryDistinctQualifiedParameterTypes() {
        String source = "package app;\n"
                + "public class C {\n"
                + "    public C(int a) {}\n"
                + "    public C(String b) {}\n"
                + "    public C(com.alpha.Customer c) {}\n"
                + "    public C(com.beta.Customer c) {}\n"
                + "}\n";

        List<MethodInfo> ctors = analyzer.extractConstructors(source);
        List<List<String>> types = ctors.stream()
                .map(MethodInfo::getParameterTypes).collect(Collectors.toList());

        assertEquals(4, types.size());
        assertEquals(List.of(List.of("int"), List.of("String"),
                List.of("com.alpha.Customer"), List.of("com.beta.Customer")), types);
        for (MethodInfo ctor : ctors) {
            assertEquals(MemberId.CONSTRUCTOR_NAME, ctor.getName(),
                    "a constructor uses the <init> sentinel name");
            assertEquals("app", ctor.getPackageName());
        }
    }

    // ------------------------------------------------------------------
    // Group 2.3 — a type variable is not resolved as a class
    // ------------------------------------------------------------------

    @Test
    void aGenericTypeVariableIsNotResolvedToAnImportedClassOfTheSameName() {
        String source = "package app;\n"
                + "import com.alpha.T;\n"
                + "public class S {\n"
                + "    public <T> void process(T value) {}\n"
                + "}\n";

        assertEquals(List.of("T"), methodsNamed(source, "process").get(0).getParameterTypes(),
                "the type variable T shadows the import and is kept as written");
    }

    // ------------------------------------------------------------------
    // Group 12 — unresolved / wildcard references
    // ------------------------------------------------------------------

    @Test
    void anUnresolvedOrWildcardImportedTypeIsPreservedNotInvented() {
        String unresolved = method("    public void process(Customer c) {}\n");
        assertEquals(List.of("Customer"),
                methodsNamed(unresolved, "process").get(0).getParameterTypes(),
                "no import: the bare name is kept, no package is invented");

        String wildcard = "package app;\n"
                + "import com.alpha.*;\n"
                + "public class S {\n"
                + "    public void process(Customer c) {}\n"
                + "}\n";
        assertEquals(List.of("Customer"),
                methodsNamed(wildcard, "process").get(0).getParameterTypes(),
                "a wildcard import does not pick one package arbitrarily");
    }
}
