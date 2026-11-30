package com.analysis.tool.impact;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 2 Phase 6/7: end-to-end validation of signature-aware method identity and
 * package-aware type resolution through the WHOLE pipeline (change detection +
 * combined dependency graph + reverse-BFS impact + regression-test selection).
 *
 * A throwaway Git repository is created with a fully known structure:
 *
 *   com.example.alpha.Service
 *       int calculate(int value)   -> helper(value)   (OVERLOAD A, the change)
 *       int calculate(String value)                    (OVERLOAD B, untouched)
 *       int helper(int x)
 *   com.example.alpha.Manager
 *       runInt()    -> new Service().calculate(1)      (calls OVERLOAD A)
 *       runString() -> new Service().calculate("x")    (calls OVERLOAD B)
 *   com.example.alpha.Facade
 *       processInt()    -> new Manager().runInt()      (transitive chain)
 *       processString() -> new Manager().runString()
 *   com.example.beta.Service                            (same simple name!)
 *       int calculate(int value)                       (a DIFFERENT type)
 *   com.example.beta.Client
 *       runBeta() -> new Service().calculate(7)        (calls beta.Service)
 *
 * Exactly ONE method - alpha.Service.calculate(int) - is modified. The full
 * pipeline is run and the detected impact is compared against the known result.
 * Nothing is repository-specific: the structure is defined inline.
 */
class PackageOverloadImpactValidationTest {

    private static final PersonIdent IDENT = new PersonIdent("Test", "test@example.com");

    private static final String ALPHA_SERVICE = "src/main/java/com/example/alpha/Service.java";
    private static final String ALPHA_MANAGER = "src/main/java/com/example/alpha/Manager.java";
    private static final String ALPHA_FACADE = "src/main/java/com/example/alpha/Facade.java";
    private static final String BETA_SERVICE = "src/main/java/com/example/beta/Service.java";
    private static final String BETA_CLIENT = "src/main/java/com/example/beta/Client.java";
    private static final String ALPHA_TEST = "src/test/java/com/example/alpha/AlphaTest.java";
    private static final String BETA_TEST = "src/test/java/com/example/beta/BetaTest.java";

    @TempDir
    Path repoDir;

    // ------------------------------------------------------------------
    // 19/21/22: change ONE overload -> only its own callers/reaching tests
    // ------------------------------------------------------------------

    @Test
    void changingTheIntOverloadImpactsOnlyItsOwnChainAndExcludesTheOtherPackage()
            throws Exception {

        TestSelectionReport report = analyze(/* modify overload A = */ "int");

        // Only alpha.Service.calculate changed (one member).
        assertEquals(set("Service#calculate"), report.getChangedMembers(),
                "only the modified overload's class#name is a changed member");

        // The direct caller of alpha.Service.calculate(int)...
        assertEquals(set("Manager#runInt"), report.getDirectlyImpactedMethods(),
                "the int-overload caller is directly impacted");

        // ...and the method reached only through a chain.
        assertEquals(set("Facade#processInt"), report.getTransitivelyImpactedMethods(),
                "Facade#processInt reaches the change only via Manager#runInt");

        // 23: the combined set is exactly direct union transitive (disjoint).
        assertEquals(set("Manager#runInt", "Facade#processInt"), report.getImpactedMethods());
        assertEquals(report.getImpactedMethods().size(),
                report.getDirectlyImpactedMethods().size()
                        + report.getTransitivelyImpactedMethods().size(),
                "|impacted| == |direct| + |transitive| (the sets are disjoint)");

        // 19/20: the OVERLOAD B chain (calculate(String)) must be untouched.
        assertFalse(report.getImpactedMethods().contains("Manager#runString"),
                "a change to calculate(int) must not mark the calculate(String) caller: "
                        + report.getImpactedMethods());
        assertFalse(report.getImpactedMethods().contains("Facade#processString"),
                "the String-overload chain must not be impacted: " + report.getImpactedMethods());

        // 21: the same-named type in the OTHER package must be excluded.
        assertFalse(report.getImpactedMethods().contains("Client#runBeta"),
                "a change to alpha.Service must not reach a caller of beta.Service: "
                        + report.getImpactedMethods());
        assertFalse(report.getImpactedClasses().contains("Client"),
                "the unrelated package's class must not appear among impacted classes: "
                        + report.getImpactedClasses());

        // 22: test selection reflects the correct method identity.
        assertEquals(set("AlphaTest#testIntChain"),
                report.getSelectedTestIdentifiers(),
                "only the test that reaches the changed int overload is selected");
        assertTrue(report.getSelectedTests().contains("testIntChain"),
                "Selected: " + report.getSelectedTests());
        assertFalse(report.getSelectedTests().contains("testStringCall"),
                "the String-overload test must not be selected: " + report.getSelectedTests());
        assertFalse(report.getSelectedTests().contains("testBeta"),
                "the other package's test must not be selected: " + report.getSelectedTests());

        // 24: the change itself is never counted as an impacted method.
        assertFalse(report.getImpactedMethods().contains("Service#calculate"),
                "the changed method must not be counted as impacted");
        assertTrue(report.getUntestedChangedMethods().isEmpty(),
                "the changed overload is covered: " + report.getUntestedChangedMethods());
    }

    // ------------------------------------------------------------------
    // The mirror case: change the OTHER overload -> the other chain only.
    // ------------------------------------------------------------------

    @Test
    void changingTheStringOverloadImpactsOnlyTheStringChain() throws Exception {

        TestSelectionReport report = analyze(/* modify overload B = */ "String");

        assertEquals(set("Service#calculate"), report.getChangedMembers());
        assertEquals(set("Manager#runString"), report.getDirectlyImpactedMethods(),
                "only the String-overload caller is directly impacted");
        assertEquals(set("Facade#processString"), report.getTransitivelyImpactedMethods());

        assertFalse(report.getImpactedMethods().contains("Manager#runInt"),
                "the int-overload caller must not be impacted: " + report.getImpactedMethods());
        assertFalse(report.getImpactedMethods().contains("Client#runBeta"),
                "the other package must not be impacted: " + report.getImpactedMethods());

        assertEquals(set("AlphaTest#testStringCall"),
                report.getSelectedTestIdentifiers(),
                "only the test that reaches the changed String overload is selected");
        assertFalse(report.getSelectedTests().contains("testIntChain"),
                "Selected: " + report.getSelectedTests());
        assertFalse(report.getSelectedTests().contains("testBeta"),
                "Selected: " + report.getSelectedTests());
    }

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    private static final String ALPHA_SERVICE_TEMPLATE =
            "package com.example.alpha;\n"
                    + "public class Service {\n"
                    + "    public int calculate(int value) { return helper(value) + %s; }\n"
                    + "    public int calculate(String value) { return value.length() + %s; }\n"
                    + "    public int helper(int x) { return x * 2; }\n"
                    + "}\n";

    private static final String ALPHA_MANAGER_SRC =
            "package com.example.alpha;\n"
                    + "public class Manager {\n"
                    + "    public int runInt() { return new Service().calculate(1); }\n"
                    + "    public int runString() { return new Service().calculate(\"x\"); }\n"
                    + "}\n";

    private static final String ALPHA_FACADE_SRC =
            "package com.example.alpha;\n"
                    + "public class Facade {\n"
                    + "    public int processInt() { return new Manager().runInt(); }\n"
                    + "    public int processString() { return new Manager().runString(); }\n"
                    + "}\n";

    private static final String BETA_SERVICE_SRC =
            "package com.example.beta;\n"
                    + "public class Service {\n"
                    + "    public int calculate(int value) { return value + 100; }\n"
                    + "}\n";

    private static final String BETA_CLIENT_SRC =
            "package com.example.beta;\n"
                    + "public class Client {\n"
                    + "    public int runBeta() { return new Service().calculate(7); }\n"
                    + "}\n";

    private static final String ALPHA_TEST_SOURCE =
            "package com.example.alpha;\n"
                    + "import org.junit.jupiter.api.Test;\n"
                    + "public class AlphaTest {\n"
                    + "    @Test public void testIntChain() { new Facade().processInt(); }\n"
                    + "    @Test public void testStringCall() { new Facade().processString(); }\n"
                    + "}\n";

    private static final String BETA_TEST_SOURCE =
            "package com.example.beta;\n"
                    + "import org.junit.jupiter.api.Test;\n"
                    + "public class BetaTest {\n"
                    + "    @Test public void testBeta() { new Client().runBeta(); }\n"
                    + "}\n";

    /**
     * Builds the fixture, modifies exactly one overload of
     * alpha.Service.calculate (selected by its declared parameter type), and
     * runs the full pipeline.
     */
    private TestSelectionReport analyze(String modifiedParameterType) throws Exception {
        String oldAlphaService = String.format(ALPHA_SERVICE_TEMPLATE, "1", "0");
        String newAlphaService = replaceOverloadBody(oldAlphaService, modifiedParameterType);

        String oldCommit;
        String newCommit;
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            write(ALPHA_SERVICE, oldAlphaService);
            write(ALPHA_MANAGER, ALPHA_MANAGER_SRC);
            write(ALPHA_FACADE, ALPHA_FACADE_SRC);
            write(BETA_SERVICE, BETA_SERVICE_SRC);
            write(BETA_CLIENT, BETA_CLIENT_SRC);
            write(ALPHA_TEST, ALPHA_TEST_SOURCE);
            write(BETA_TEST, BETA_TEST_SOURCE);
            git.add().addFilepattern(".").call();
            oldCommit = commit(git, "V1");

            write(ALPHA_SERVICE, newAlphaService);
            git.add().addFilepattern(ALPHA_SERVICE).call();
            newCommit = commit(git, "V2");
        }

        // Every production file participates in the combined graph; test files
        // are discovered automatically from src/test/java.
        List<FileMapping> mappings = Arrays.asList(
                new FileMapping(ALPHA_SERVICE, ALPHA_TEST),
                new FileMapping(ALPHA_MANAGER, ALPHA_TEST),
                new FileMapping(ALPHA_FACADE, ALPHA_TEST),
                new FileMapping(BETA_SERVICE, BETA_TEST),
                new FileMapping(BETA_CLIENT, BETA_TEST));

        return new ChangeImpactAnalyzer().analyzeTransitively(
                repoDir.toString(), oldCommit, newCommit, mappings);
    }

    /**
     * Changes the body of the single overload whose parameter type equals
     * {@code parameterType}, leaving every other overload byte-for-byte intact.
     * A body-only change keeps the change precise (no non-method trigger).
     */
    private static String replaceOverloadBody(String source, String parameterType) {
        String oldBody = "(int value) { return helper(value) + 1; }";
        String newBody = "(int value) { return helper(value) + 42; }";
        if ("String".equals(parameterType)) {
            oldBody = "(String value) { return value.length() + 0; }";
            newBody = "(String value) { return value.length() + 42; }";
        } else if (!"int".equals(parameterType)) {
            throw new IllegalArgumentException("unexpected parameter type: " + parameterType);
        }
        return source.replace(oldBody, newBody);
    }

    private static Set<String> set(String... values) {
        return new TreeSet<>(Arrays.asList(values));
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = repoDir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String commit(Git git, String message) throws Exception {
        return git.commit().setMessage(message).setAuthor(IDENT).setCommitter(IDENT)
                .setSign(false).call().getName();
    }
}
