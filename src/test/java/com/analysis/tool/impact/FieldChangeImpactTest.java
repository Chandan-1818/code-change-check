package com.analysis.tool.impact;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.analysis.tool.graph.DependencyGraph;
import com.analysis.tool.graph.DependencyGraphBuilder;
import com.analysis.tool.graph.MethodNode;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TASK 4 / Step 2C: a change to a field must reach the members that read or
 * write it, even when those members call NO method of the field's declaring
 * class - the gap the call graph alone cannot bridge.
 *
 * The analysis is deliberately shallow and syntactic (see
 * DependencyGraphBuilder#addFieldAccesses): it attributes an access to the
 * field's declaring type. It is NOT data-flow analysis.
 */
class FieldChangeImpactTest {

    private static final PersonIdent IDENT =
            new PersonIdent("Test", "test@example.com");

    // ------------------------------------------------------------------
    // Graph-level: the read is recorded as a field accessor edge.
    // ------------------------------------------------------------------

    @Test
    void fieldReadIsRecordedAsAFieldAccessor() {
        DependencyGraph graph = new DependencyGraphBuilder().buildFromSources(Arrays.asList(
                "package demo; public class Holder { public static final int LIMIT = 1; }",
                "package demo; public class Consumer { int read() { return Holder.LIMIT; } }"));

        Set<MethodNode> accessors =
                graph.getFieldAccessors(Collections.singleton("Holder#LIMIT"));
        assertTrue(accessors.contains(new MethodNode("Consumer", "read")),
                "Holder.LIMIT must register Consumer#read as a field accessor; got " + accessors);
    }

    @Test
    void inheritedFieldReadIsAttributedToTheDeclaringSuperclass() {
        DependencyGraph graph = new DependencyGraphBuilder().buildFromSources(Arrays.asList(
                "package demo; public class Base { protected int limit; }",
                "package demo; public class Sub extends Base { int read() { return limit; } }"));

        Set<MethodNode> accessors =
                graph.getFieldAccessors(Collections.singleton("Base#limit"));
        assertTrue(accessors.contains(new MethodNode("Sub", "read")),
                "an inherited field read must be attributed to the declaring superclass Base; got "
                        + accessors);
    }

    // ------------------------------------------------------------------
    // End-to-end: a field change selects the test of the reader even though
    // the reader never calls a method of the declaring class.
    // ------------------------------------------------------------------

    private static final String HOLDER = "src/main/java/demo/Holder.java";
    private static final String CONSUMER = "src/main/java/demo/Consumer.java";
    private static final String TEST = "src/test/java/demo/ConsumerTest.java";

    @TempDir
    Path repoDir;

    private static String holder(int limit) {
        return "package demo;\n"
             + "public class Holder {\n"
             + "    public static final int LIMIT = " + limit + ";\n"
             + "}\n";
    }

    private static final String CONSUMER_SRC =
            "package demo;\n"
          + "public class Consumer {\n"
          + "    public int read() { return Holder.LIMIT; }\n"
          + "}\n";

    private static final String TEST_SRC =
            "package demo;\n"
          + "import org.junit.jupiter.api.Test;\n"
          + "public class ConsumerTest {\n"
          + "    @Test public void testRead() { new Consumer().read(); }\n"
          + "}\n";

    @Test
    void fieldChangeReachesAReaderThatCallsNoMethodOfTheDeclaringClass() throws Exception {
        String oldCommit;
        String newCommit;
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            write(HOLDER, holder(1));
            write(CONSUMER, CONSUMER_SRC);
            write(TEST, TEST_SRC);
            git.add().addFilepattern(".").call();
            oldCommit = commit(git, "V1");

            write(HOLDER, holder(2));
            git.add().addFilepattern(HOLDER).call();
            newCommit = commit(git, "V2");
        }

        // The real workflow maps EVERY repository file (via
        // FileMappingDiscoverer), so the combined graph covers the whole
        // project; only Holder actually changed.
        List<FileMapping> mappings = new FileMappingDiscoverer().discover(
                Arrays.asList(HOLDER, CONSUMER, TEST));

        TestSelectionReport report = new ChangeImpactAnalyzer().analyzeTransitively(
                repoDir.toString(), oldCommit, newCommit, mappings);

        assertTrue(report.getSelectedTests().contains("testRead"),
                "a field change must select the reader's test even though the reader calls no "
                        + "method of the declaring class; selected=" + report.getSelectedTests());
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
