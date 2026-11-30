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
 * T1 Phase 6: end-to-end validation on a small, fully controlled Java project.
 *
 * A throwaway Git repository is created with a KNOWN dependency structure:
 *
 *   ServiceTest.testManager -> Manager.run -> Service.compute -> Service.helper
 *   ServiceTest.testComputeChain -> Service.compute -> Service.helper
 *   Service.unrelated and ServiceTest.testUnrelated are independent.
 *
 * Exactly ONE method (Service.helper) is modified, then the full pipeline
 * (change detection + combined dependency graph + reverse-BFS impact) is run.
 * The detected impact is compared against the known structure, and the
 * unrelated method and its test are asserted NOT to be impacted.
 *
 * Nothing here is repository-specific: the structure is defined inline.
 */
class ControlledProjectImpactValidationTest {

    private static final String SERVICE = "src/main/java/demo/Service.java";
    private static final String MANAGER = "src/main/java/demo/Manager.java";
    private static final String SERVICE_TEST = "src/test/java/demo/ServiceTest.java";
    private static final PersonIdent IDENT = new PersonIdent("Test", "test@example.com");

    @TempDir
    Path repoDir;

    @Test
    void changingHelperImpactsComputeAndItsTransitiveCallerButNothingElse() throws Exception {
        String serviceOld =
                "package demo;\n"
                        + "public class Service {\n"
                        + "    public int helper(int x) { return x * 2; }\n"
                        + "    public int compute(int x) { return helper(x) + 1; }\n"
                        + "    public int unrelated(int x) { return x - 1; }\n"
                        + "}\n";
        String serviceNew =
                "package demo;\n"
                        + "public class Service {\n"
                        + "    public int helper(int x) { return x * 3; }\n"
                        + "    public int compute(int x) { return helper(x) + 1; }\n"
                        + "    public int unrelated(int x) { return x - 1; }\n"
                        + "}\n";
        String manager =
                "package demo;\n"
                        + "public class Manager {\n"
                        + "    public int run(int x) { return new Service().compute(x); }\n"
                        + "}\n";
        String serviceTest =
                "package demo;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "public class ServiceTest {\n"
                        + "    @Test public void testComputeChain() { new Service().compute(2); }\n"
                        + "    @Test public void testManager() { new Manager().run(2); }\n"
                        + "    @Test public void testUnrelated() { new Service().unrelated(2); }\n"
                        + "}\n";

        TestSelectionReport report = analyze(
                serviceOld, serviceNew, manager, serviceTest);

        // The change itself.
        assertEquals(set("Service#helper"), report.getChangedMembers(),
                "only Service.helper changed");

        // Directly impacted: the method that calls the changed one.
        assertEquals(set("Service#compute"), report.getDirectlyImpactedMethods(),
                "Service.compute directly calls Service.helper");

        // Transitively impacted: the method reached only through a chain.
        assertEquals(set("Manager#run"), report.getTransitivelyImpactedMethods(),
                "Manager.run reaches Service.helper only via Service.compute");

        // The combined set is exactly the union, and the invariant holds.
        assertEquals(set("Service#compute", "Manager#run"), report.getImpactedMethods());
        assertEquals(report.getImpactedMethods().size(),
                report.getDirectlyImpactedMethods().size()
                        + report.getTransitivelyImpactedMethods().size(),
                "|impacted| == |direct| + |transitive|");

        // Impacted classes: the changed class and the class of the transitive caller.
        assertEquals(set("Service", "Manager"), report.getImpactedClasses());

        // The tests that reach the change are selected...
        assertTrue(report.getSelectedTests().contains("testComputeChain"),
                "Selected: " + report.getSelectedTests());
        assertTrue(report.getSelectedTests().contains("testManager"),
                "Selected: " + report.getSelectedTests());

        // ...and the unrelated method / its test are NOT.
        assertFalse(report.getSelectedTests().contains("testUnrelated"),
                "testUnrelated must not be selected: " + report.getSelectedTests());
        assertFalse(report.getImpactedMethods().contains("Service#unrelated"),
                "Service.unrelated does not depend on the changed method");

        assertFalse(report.isTruncated(), "an unlimited run must not be truncated");
    }

    private TestSelectionReport analyze(
            String serviceOld, String serviceNew, String manager, String serviceTest)
            throws Exception {

        String oldCommit;
        String newCommit;
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            write(SERVICE, serviceOld);
            write(MANAGER, manager);
            write(SERVICE_TEST, serviceTest);
            git.add().addFilepattern(".").call();
            oldCommit = commit(git, "V1");

            write(SERVICE, serviceNew);
            git.add().addFilepattern(SERVICE).call();
            newCommit = commit(git, "V2");
        }

        // Both production files must be mapped so that the combined graph spans
        // them; the test file is shared.
        List<FileMapping> mappings = Arrays.asList(
                new FileMapping(SERVICE, SERVICE_TEST),
                new FileMapping(MANAGER, SERVICE_TEST));

        return new ChangeImpactAnalyzer().analyzeTransitively(
                repoDir.toString(), oldCommit, newCommit, mappings);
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
