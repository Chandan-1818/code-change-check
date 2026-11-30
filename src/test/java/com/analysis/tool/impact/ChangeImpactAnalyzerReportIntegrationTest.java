package com.analysis.tool.impact;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end test of ChangeImpactAnalyzer.analyzeTransitively and the
 * untested-method report, using real Git history from the sample project.
 *
 * Uses pinned commit hashes (never HEAD-relative refs):
 *   V4 = a3d0163 (compute() added)
 *   V5 = 268a165 (multiply() refactored)
 *   V6 = cc0d769 (negate() added, no test)
 */
public class ChangeImpactAnalyzerReportIntegrationTest {

    private static final String SAMPLE_PROJECT_PATH =
            com.analysis.tool.testsupport.SamplePaths.SAMPLE_PROJECT_PATH;

    private static final List<FileMapping> MAPPINGS = Arrays.asList(
            new FileMapping(
                    "src/main/java/com/sample/Calculator.java",
                    "src/test/java/com/sample/CalculatorTest.java"),
            new FileMapping(
                    "src/main/java/com/sample/Multiplier.java",
                    "src/test/java/com/sample/MultiplierTest.java"));

    private static final String VERSION_4_COMMIT = "a3d0163";
    private static final String VERSION_5_COMMIT = "268a165";
    private static final String VERSION_6_COMMIT = "cc0d769";

    private TestSelectionReport analyze(String oldRevision, String newRevision) throws Exception {
        return new ChangeImpactAnalyzer().analyzeTransitively(
                SAMPLE_PROJECT_PATH, oldRevision, newRevision, MAPPINGS);
    }

    @Test
    public void shouldReportNegateAsUntestedAndSelectNoTestsWhenOnlyNegateIsAdded() throws Exception {
        TestSelectionReport report = analyze(VERSION_5_COMMIT, VERSION_6_COMMIT);

        assertTrue(report.getSelectedTests().isEmpty(),
                "Expected no tests to be selected, since no test reaches negate()");
        assertTrue(report.getUntestedChangedMethods().contains("negate"),
                "Expected negate to be reported as an untested changed method");
        assertEquals(1, report.getUntestedChangedMethods().size(),
                "Expected negate to be the only untested changed method");
    }

    @Test
    public void shouldReportNothingUntestedWhenEveryChangedMethodIsCovered() throws Exception {
        TestSelectionReport report = analyze(VERSION_4_COMMIT, VERSION_5_COMMIT);

        assertTrue(report.getSelectedTests().contains("testMultiply"),
                "Expected testMultiply to be selected (direct)");
        assertTrue(report.getSelectedTests().contains("testCompute"),
                "Expected testCompute to be selected (transitive via compute())");
        assertEquals(2, report.getSelectedTests().size(),
                "Expected exactly two selected tests");
        assertTrue(report.getUntestedChangedMethods().isEmpty(),
                "Expected no untested changed methods when multiply() is covered");
    }

    @Test
    public void shouldReportCoveredAndUncoveredChangesTogether() throws Exception {
        TestSelectionReport report = analyze(VERSION_4_COMMIT, VERSION_6_COMMIT);

        assertTrue(report.getSelectedTests().contains("testMultiply"),
                "Expected testMultiply to be selected");
        assertTrue(report.getSelectedTests().contains("testCompute"),
                "Expected testCompute to be selected");
        assertEquals(2, report.getSelectedTests().size(),
                "Expected exactly two selected tests");
        assertTrue(report.getUntestedChangedMethods().contains("negate"),
                "Expected negate to be reported as untested");
        assertEquals(1, report.getUntestedChangedMethods().size(),
                "Expected negate to be the only untested changed method");
    }

    /**
     * Regression for the live-demo inconsistency where the summary claimed
     * "1 impacted method" while the report printed 0 directly and 0
     * transitively impacted. The changed method is the change, not an impact:
     * it must never appear in the impacted set, and the impacted set must be
     * exactly the union of the direct and transitive subsets.
     */
    @Test
    public void shouldNeverCountAChangedMethodAsImpactedAndSplitMustAgree() throws Exception {
        TestSelectionReport report = analyze(VERSION_4_COMMIT, VERSION_5_COMMIT);

        assertTrue(report.getChangedMembers().contains("Multiplier#multiply"),
                "Expected multiply to be the analysed change; actual: " + report.getChangedMembers());
        assertFalse(report.getImpactedMethods().contains("Multiplier#multiply"),
                "A changed method must never be counted as impacted; actual: "
                        + report.getImpactedMethods());

        Set<String> union = new TreeSet<>();
        union.addAll(report.getDirectlyImpactedMethods());
        union.addAll(report.getTransitivelyImpactedMethods());
        assertEquals(union, report.getImpactedMethods(),
                "impactedMethods must equal direct union transitive");
        assertFalse(report.getImpactedMethods().isEmpty(),
                "The V4->V5 change reaches compute() transitively, so the impacted set is non-empty");
    }

    @Test
    public void shouldReportNothingWhenComparingRevisionToItself() throws Exception {
        TestSelectionReport report = analyze(VERSION_6_COMMIT, VERSION_6_COMMIT);

        assertTrue(report.getSelectedTests().isEmpty(),
                "Expected no selected tests when nothing changed");
        assertTrue(report.getUntestedChangedMethods().isEmpty(),
                "Expected no untested changed methods when nothing changed");
    }
}
