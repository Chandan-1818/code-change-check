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
 * TASK 3 Phase 6, required test group 13: end-to-end regression test selection
 * over a controlled repository whose overloads differ ONLY by the PACKAGE of an
 * identically named parameter type.
 *
 * The fixture (fully known, created inline):
 *
 *   com.example.alpha.Customer            (marker type)
 *   com.example.beta.Customer             (same simple name, DIFFERENT type)
 *   com.example.alpha.CustomerService
 *       int process(com.example.alpha.Customer)   -> OVERLOAD A (the change)
 *       int process(com.example.beta.Customer)    -> OVERLOAD B (untouched)
 *   com.example.alpha.Caller
 *       runAlpha() -> new CustomerService().process(new Customer())            [imports alpha.Customer]
 *       runBeta()  -> new CustomerService().process(new com.example.beta.Customer())
 *   com.example.alpha.Facade
 *       processAlpha() -> new Caller().runAlpha()
 *       processBeta()  -> new Caller().runBeta()
 *   com.example.alpha.AlphaTest
 *       testAlpha() -> new Facade().processAlpha()
 *       testBeta()  -> new Facade().processBeta()
 *
 * Only the body of {@code process(com.example.alpha.Customer)} is modified. A
 * correct pipeline must follow ONLY the alpha chain. A coarse, simple-name
 * compatible check would treat the two reference parameter types as
 * interchangeable and wrongly select the beta caller and its test.
 */
class QualifiedOverloadEndToEndTest {

    private static final PersonIdent IDENT = new PersonIdent("Test", "test@example.com");

    private static final String ALPHA_CUSTOMER = "src/main/java/com/example/alpha/Customer.java";
    private static final String BETA_CUSTOMER = "src/main/java/com/example/beta/Customer.java";
    private static final String ALPHA_SERVICE =
            "src/main/java/com/example/alpha/CustomerService.java";
    private static final String ALPHA_CALLER = "src/main/java/com/example/alpha/Caller.java";
    private static final String ALPHA_FACADE = "src/main/java/com/example/alpha/Facade.java";
    private static final String ALPHA_TEST = "src/test/java/com/example/alpha/AlphaTest.java";

    @TempDir
    Path repoDir;

    // ------------------------------------------------------------------
    // 1-6: the changed method, overload, chain and selected tests are correct,
    //      and the unrelated (beta) chain is excluded.
    // ------------------------------------------------------------------

    @Test
    void changingTheAlphaOverloadSelectsOnlyTheAlphaChain() throws Exception {

        TestSelectionReport report = analyze(repoDir);

        // 1: the correct changed method is detected (the class#name of the
        //    modified overload).
        assertEquals(set("CustomerService#process"), report.getChangedMembers(),
                "only the modified overload's class#name is a changed member");

        // 3: the correct dependency chain is followed - the direct caller of
        //    process(alpha.Customer)...
        assertEquals(set("Caller#runAlpha"), report.getDirectlyImpactedMethods(),
                "only the alpha-overload caller is directly impacted");

        //    ...and the method reached only through a chain.
        assertEquals(set("Facade#processAlpha"), report.getTransitivelyImpactedMethods(),
                "Facade#processAlpha reaches the change only via Caller#runAlpha");

        // The combined set is exactly direct union transitive.
        assertEquals(set("Caller#runAlpha", "Facade#processAlpha"), report.getImpactedMethods());
        assertEquals(report.getImpactedMethods().size(),
                report.getDirectlyImpactedMethods().size()
                        + report.getTransitivelyImpactedMethods().size(),
                "|impacted| == |direct| + |transitive| (the sets are disjoint)");

        // 5: the beta chain (process(beta.Customer)) is untouched - resolution is
        //    definitive here, so these MUST be excluded.
        assertFalse(report.getImpactedMethods().contains("Caller#runBeta"),
                "a change to process(alpha.Customer) must not mark the "
                        + "process(beta.Customer) caller: " + report.getImpactedMethods());
        assertFalse(report.getImpactedMethods().contains("Facade#processBeta"),
                "the beta overload chain must not be impacted: " + report.getImpactedMethods());

        // 4: test selection reflects the correct method identity.
        assertEquals(set("AlphaTest#testAlpha"), report.getSelectedTestIdentifiers(),
                "only the test that reaches the changed alpha overload is selected");
        assertTrue(report.getSelectedTests().contains("testAlpha"),
                "Selected: " + report.getSelectedTests());
        assertFalse(report.getSelectedTests().contains("testBeta"),
                "the beta-overload test must not be selected: " + report.getSelectedTests());

        // The change itself is never counted as an impacted method, and the
        // changed overload is covered by a test.
        assertFalse(report.getImpactedMethods().contains("CustomerService#process"),
                "the changed method must not be counted as impacted");
        assertTrue(report.getUntestedChangedMethods().isEmpty(),
                "the changed overload is covered: " + report.getUntestedChangedMethods());
    }

    // ------------------------------------------------------------------
    // 2: the mirror case - change the OTHER overload -> the other chain only.
    // ------------------------------------------------------------------

    @Test
    void changingTheBetaOverloadSelectsOnlyTheBetaChain() throws Exception {

        TestSelectionReport report = analyzeChangingBeta(repoDir);

        assertEquals(set("CustomerService#process"), report.getChangedMembers());
        assertEquals(set("Caller#runBeta"), report.getDirectlyImpactedMethods(),
                "only the beta-overload caller is directly impacted");
        assertEquals(set("Facade#processBeta"), report.getTransitivelyImpactedMethods());

        assertFalse(report.getImpactedMethods().contains("Caller#runAlpha"),
                "the alpha-overload caller must not be impacted: " + report.getImpactedMethods());
        assertFalse(report.getImpactedMethods().contains("Facade#processAlpha"),
                "the alpha chain must not be impacted: " + report.getImpactedMethods());

        assertEquals(set("AlphaTest#testBeta"), report.getSelectedTestIdentifiers());
        assertFalse(report.getSelectedTests().contains("testAlpha"),
                "Selected: " + report.getSelectedTests());
    }

    // ------------------------------------------------------------------
    // 7: determinism across repeated runs.
    // ------------------------------------------------------------------

    @Test
    void resultIsDeterministicAcrossRepeatedRuns() throws Exception {
        Path first = Files.createDirectory(repoDir.resolve("run1"));
        Path second = Files.createDirectory(repoDir.resolve("run2"));

        TestSelectionReport firstRun = analyze(first);
        TestSelectionReport secondRun = analyze(second);

        assertEquals(firstRun.getChangedMembers(), secondRun.getChangedMembers(),
                "changed members must be identical across runs");
        assertEquals(firstRun.getImpactedMethods(), secondRun.getImpactedMethods(),
                "impacted methods must be identical across runs");
        assertEquals(firstRun.getSelectedTestIdentifiers(), secondRun.getSelectedTestIdentifiers(),
                "selected tests must be identical across runs");
        assertEquals(firstRun.getDirectlyImpactedMethods(), secondRun.getDirectlyImpactedMethods());
        assertEquals(firstRun.getTransitivelyImpactedMethods(),
                secondRun.getTransitivelyImpactedMethods());
    }

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    private static final String ALPHA_CUSTOMER_SRC =
            "package com.example.alpha;\n"
                    + "public class Customer { }\n";

    private static final String BETA_CUSTOMER_SRC =
            "package com.example.beta;\n"
                    + "public class Customer { }\n";

    private static final String ALPHA_SERVICE_TEMPLATE =
            "package com.example.alpha;\n"
                    + "public class CustomerService {\n"
                    + "    public int process(com.example.alpha.Customer customer) { return 1 + %s; }\n"
                    + "    public int process(com.example.beta.Customer customer) { return 2 + %s; }\n"
                    + "}\n";

    private static final String ALPHA_CALLER_SRC =
            "package com.example.alpha;\n"
                    + "import com.example.alpha.Customer;\n"
                    + "public class Caller {\n"
                    + "    public int runAlpha() { return new CustomerService().process(new Customer()); }\n"
                    + "    public int runBeta() { return new CustomerService()"
                    + ".process(new com.example.beta.Customer()); }\n"
                    + "}\n";

    private static final String ALPHA_FACADE_SRC =
            "package com.example.alpha;\n"
                    + "public class Facade {\n"
                    + "    public int processAlpha() { return new Caller().runAlpha(); }\n"
                    + "    public int processBeta() { return new Caller().runBeta(); }\n"
                    + "}\n";

    private static final String ALPHA_TEST_SOURCE =
            "package com.example.alpha;\n"
                    + "import org.junit.jupiter.api.Test;\n"
                    + "public class AlphaTest {\n"
                    + "    @Test public void testAlpha() { new Facade().processAlpha(); }\n"
                    + "    @Test public void testBeta() { new Facade().processBeta(); }\n"
                    + "}\n";

    private TestSelectionReport analyze(Path dir) throws Exception {
        return run(dir, /* modify alpha overload's body = */ true);
    }

    private TestSelectionReport analyzeChangingBeta(Path dir) throws Exception {
        return run(dir, /* modify beta overload's body = */ false);
    }

    /**
     * Builds the fixture, modifies exactly one overload of
     * CustomerService.process (selected by the PACKAGE of its parameter type),
     * and runs the full pipeline.
     */
    private TestSelectionReport run(Path dir, boolean modifyAlpha) throws Exception {
        String oldService = String.format(ALPHA_SERVICE_TEMPLATE, "1", "0");
        String oldMarker = "(com.example.alpha.Customer customer) { return 1 + 1; }";
        String newMarker = "(com.example.alpha.Customer customer) { return 1 + 42; }";
        if (!modifyAlpha) {
            oldMarker = "(com.example.beta.Customer customer) { return 2 + 0; }";
            newMarker = "(com.example.beta.Customer customer) { return 2 + 42; }";
        }
        String newService = oldService.replace(oldMarker, newMarker);

        String oldCommit;
        String newCommit;
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write(dir, ALPHA_CUSTOMER, ALPHA_CUSTOMER_SRC);
            write(dir, BETA_CUSTOMER, BETA_CUSTOMER_SRC);
            write(dir, ALPHA_SERVICE, oldService);
            write(dir, ALPHA_CALLER, ALPHA_CALLER_SRC);
            write(dir, ALPHA_FACADE, ALPHA_FACADE_SRC);
            write(dir, ALPHA_TEST, ALPHA_TEST_SOURCE);
            git.add().addFilepattern(".").call();
            oldCommit = commit(git, "V1");

            write(dir, ALPHA_SERVICE, newService);
            git.add().addFilepattern(ALPHA_SERVICE).call();
            newCommit = commit(git, "V2");
        }

        List<FileMapping> mappings = Arrays.asList(
                new FileMapping(ALPHA_SERVICE, ALPHA_TEST),
                new FileMapping(ALPHA_CALLER, ALPHA_TEST),
                new FileMapping(ALPHA_FACADE, ALPHA_TEST));

        return new ChangeImpactAnalyzer().analyzeTransitively(
                dir.toString(), oldCommit, newCommit, mappings);
    }

    private static Set<String> set(String... values) {
        return new TreeSet<>(Arrays.asList(values));
    }

    private static void write(Path dir, String relativePath, String content) throws Exception {
        Path file = dir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String commit(Git git, String message) throws Exception {
        return git.commit().setMessage(message).setAuthor(IDENT).setCommitter(IDENT)
                .setSign(false).call().getName();
    }
}
