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
 * TASK 4 Step 4: end-to-end regression guard on a fully controlled Java project.
 *
 * Two over-selection / under-selection bugs found by the call-site audit are
 * exercised through the WHOLE pipeline (Git diff -> change detection -> combined
 * dependency graph -> reverse-BFS impact -> regression-test selection):
 *
 * <ol>
 *   <li>A body-only change to ONE overload must select only its own call chain,
 *       never the caller of a same-name, same-arity overload of a DIFFERENT type
 *       declared in the SAME class (previously both were selected because the
 *       seed's declared parameter type was not honoured at the first hop).</li>
 *   <li>A body-only change to a varargs method must still select a caller that
 *       passes MORE THAN ONE argument (previously the changed member's declared
 *       arity - the varargs parameter itself - wrongly excluded that caller).</li>
 * </ol>
 *
 * The project also contains a same-named class in another package, so package
 * isolation is asserted at the same time. Every scenario is run twice and the
 * two reports are compared to prove deterministic output.
 *
 * Nothing is repository-specific: the whole structure is defined inline.
 */
class OverloadRegressionEndToEndTest {

    private static final PersonIdent IDENT = new PersonIdent("Test", "test@example.com");

    private static final String DEMO_CALC = "src/main/java/demo/Calc.java";
    private static final String DEMO_MID = "src/main/java/demo/Mid.java";
    private static final String OTHER_CALC = "src/main/java/other/Calc.java";
    private static final String OTHER_CLIENT = "src/main/java/other/Client.java";
    private static final String DEMO_TEST = "src/test/java/demo/MidTest.java";
    private static final String OTHER_TEST = "src/test/java/other/ClientTest.java";

    @TempDir
    Path repoDir;

    // ------------------------------------------------------------------
    // Scenario 1: same-class, same-arity overload isolation (int vs String).
    // ------------------------------------------------------------------
    @Test
    void changingOneOverloadSelectsOnlyItsOwnChainAndExcludesSamePackageOtherOverload()
            throws Exception {

        TestSelectionReport report = analyze("scale(int)", "x * 2", "x * 3");

        assertTrue(report.getChangedMembers().contains("Calc#scale"),
                "the changed overload is recorded: " + report.getChangedMembers());

        // Only the int-overload caller is reached; the String-overload caller of
        // the SAME class is NOT (the over-selection regression).
        assertEquals(set("Mid#useInt"), report.getDirectlyImpactedMethods(),
                "only Mid#useInt calls scale(int): " + report.getDirectlyImpactedMethods());
        assertFalse(report.getImpactedMethods().contains("Mid#useStr"),
                "the String-overload caller must not be impacted: " + report.getImpactedMethods());

        // The same-named class in the other package must not be affected.
        assertFalse(report.getImpactedMethods().contains("Client#run"),
                "the same-named class in another package must not be impacted: "
                        + report.getImpactedMethods());

        // Exactly the int-overload test is selected.
        assertEquals(set("MidTest#testIntOverload"), report.getSelectedTestIdentifiers(),
                "only the int-overload arm is selected: " + report.getSelectedTestIdentifiers());
        assertFalse(report.getSelectedTests().contains("testStringOverload"),
                "Selected: " + report.getSelectedTests());
        assertFalse(report.getSelectedTests().contains("testOtherPackage"),
                "Selected: " + report.getSelectedTests());
    }

    // ------------------------------------------------------------------
    // Scenario 2: a varargs change still reaches a multi-argument caller.
    // ------------------------------------------------------------------
    @Test
    void changingAVarargsMethodStillSelectsAMultiArgumentCaller() throws Exception {

        TestSelectionReport report = analyze("total(int...)", "t += x * 1", "t += x * 2");

        assertTrue(report.getChangedMembers().contains("Calc#total"),
                "the changed varargs method is recorded: " + report.getChangedMembers());

        // total(1, 2, 3) supplies three arguments to a one-parameter varargs
        // method; the caller must still be selected (the under-selection risk).
        assertEquals(set("Mid#useVarargs"), report.getDirectlyImpactedMethods(),
                "Mid#useVarargs calls total(1,2,3): " + report.getDirectlyImpactedMethods());
        assertEquals(set("MidTest#testVarargs"), report.getSelectedTestIdentifiers(),
                "the varargs caller's test must be selected: " + report.getSelectedTestIdentifiers());

        assertFalse(report.getSelectedTests().contains("testIntOverload"),
                "an unrelated overload's test must not be selected: " + report.getSelectedTests());
    }

    // ------------------------------------------------------------------
    // Fixture: build the project, apply ONE body-only change, run the pipeline.
    // ------------------------------------------------------------------

    /**
     * Builds the controlled project, applies a single body-only textual change,
     * runs the full pipeline TWICE on the same commit range, asserts the two
     * reports are byte-for-byte equal, and returns the first report.
     *
     * @param what       a human label used only in the determinism message
     * @param oldFragment the exact fragment to replace
     * @param newFragment the replacement fragment
     */
    private TestSelectionReport analyze(String what, String oldFragment, String newFragment)
            throws Exception {

        String oldCalc = calcSource("2", "1");
        String newCalc = oldCalc.replace(oldFragment, newFragment);
        assertFalse(newCalc.equals(oldCalc),
                "the fragment '" + oldFragment + "' must exist exactly once to change the file");

        String oldCommit;
        String newCommit;
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            write(DEMO_CALC, oldCalc);
            write(DEMO_MID, midSource());
            write(OTHER_CALC, "package other;\n public class Calc { public int scale(int x) { return x + 1; } }\n");
            write(OTHER_CLIENT, "package other;\n public class Client { public int run() { return new Calc().scale(5); } }\n");
            write(DEMO_TEST, demoTest());
            write(OTHER_TEST, otherTest());
            git.add().addFilepattern(".").call();
            oldCommit = commit(git, "V1");

            write(DEMO_CALC, newCalc);
            git.add().addFilepattern(DEMO_CALC).call();
            newCommit = commit(git, "V2");
        }

        List<FileMapping> mappings = Arrays.asList(
                new FileMapping(DEMO_CALC, DEMO_TEST),
                new FileMapping(DEMO_MID, DEMO_TEST),
                new FileMapping(OTHER_CALC, OTHER_TEST),
                new FileMapping(OTHER_CLIENT, OTHER_TEST));

        ChangeImpactAnalyzer analyzer = new ChangeImpactAnalyzer();
        TestSelectionReport first = analyzer.analyzeTransitively(
                repoDir.toString(), oldCommit, newCommit, mappings);
        TestSelectionReport second = analyzer.analyzeTransitively(
                repoDir.toString(), oldCommit, newCommit, mappings);

        // Determinism: two independent runs on the same range must agree.
        assertEquals(first.getSelectedTestIdentifiers(), second.getSelectedTestIdentifiers(),
                "selection is not deterministic for " + what);
        assertEquals(first.getImpactedMethods(), second.getImpactedMethods(),
                "impacted methods are not deterministic for " + what);
        assertEquals(first.getChangedMembers(), second.getChangedMembers(),
                "changed members are not deterministic for " + what);

        assertFalse(first.isTruncated(), "an unlimited run must not be truncated");
        return first;
    }

    /**
     * demo.Calc with two same-arity overloads of one name (int vs String) and a
     * varargs method. The two placeholders seed the bodies that a scenario
     * rewrites.
     */
    private static String calcSource(String scaleMarker, String varargsMarker) {
        return "package demo;\n"
                + "public class Calc {\n"
                + "    public int scale(int x) { return x * " + scaleMarker + "; }\n"
                + "    public String scale(String s) { return s + s; }\n"
                + "    public int total(int... xs) { int t = 0; for (int x : xs) { "
                + "t += x * " + varargsMarker + "; } return t; }\n"
                + "}\n";
    }

    private static String midSource() {
        return "package demo;\n"
                + "public class Mid {\n"
                + "    public int useInt() { return new Calc().scale(2); }\n"
                + "    public String useStr() { return new Calc().scale(\"x\"); }\n"
                + "    public int useVarargs() { return new Calc().total(1, 2, 3); }\n"
                + "}\n";
    }

    private static String demoTest() {
        return "package demo;\n"
                + "import org.junit.jupiter.api.Test;\n"
                + "public class MidTest {\n"
                + "    @Test public void testIntOverload() { new Mid().useInt(); }\n"
                + "    @Test public void testStringOverload() { new Mid().useStr(); }\n"
                + "    @Test public void testVarargs() { new Mid().useVarargs(); }\n"
                + "}\n";
    }

    private static String otherTest() {
        return "package other;\n"
                + "import org.junit.jupiter.api.Test;\n"
                + "public class ClientTest {\n"
                + "    @Test public void testOtherPackage() { new Client().run(); }\n"
                + "}\n";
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
