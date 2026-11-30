package com.analysis.tool.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.analysis.tool.execution.TestResult;
import com.analysis.tool.execution.TestRunResult;
import com.analysis.tool.execution.TestResult.Status;

/**
 * The failure-detection-rate (FDR) contract of regression test selection
 * (task sections 9 and 11).
 *
 * <p>These tests pin the classification rules that must never be weakened:
 * identity-based failure matching, the 90% default threshold, the N/A
 * (zero-denominator) case, the NOT_EVALUATED case, and threshold
 * reclassification without rerunning anything.
 */
class FailureDetectionTest {

    private static final double T90 = 90.0;

    // ---------------------------------------------------------------- helpers

    private static TestResult passing(String className, String method) {
        return new TestResult(className, method, Status.PASSED, 0.0);
    }

    private static TestResult failing(String className, String method, String message) {
        return new TestResult(className, method, Status.FAILED, 0.0,
                "org.opentest4j.AssertionFailedError", message, "at " + className + "." + method);
    }

    private static TestRunResult run(List<TestResult> results) {
        int passed = 0;
        int failed = 0;
        int errors = 0;
        int skipped = 0;
        for (TestResult r : results) {
            switch (r.getStatus()) {
                case PASSED -> passed++;
                case FAILED -> failed++;
                case ERROR -> errors++;
                case SKIPPED -> skipped++;
            }
        }
        return new TestRunResult(results.size(), passed, failed, errors, skipped,
                0L, true, false, false, results);
    }

    /** A run whose named tests all fail, plus {@code passingCount} passing tests. */
    private static TestRunResult failingRun(int passingCount, String... failingIds) {
        List<TestResult> results = new ArrayList<>();
        for (int i = 0; i < passingCount; i++) {
            results.add(passing("demo.Suite", "testPass" + i));
        }
        for (String id : failingIds) {
            int hash = id.indexOf('#');
            results.add(failing(id.substring(0, hash), id.substring(hash + 1), "boom"));
        }
        return run(results);
    }

    private static String[] ids(String className, int count) {
        String[] ids = new String[count];
        for (int i = 0; i < count; i++) {
            ids[i] = className + "#test" + i;
        }
        return ids;
    }

    private static String[] concat(String[] a, String[] b) {
        String[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    // ------------------------------------------------- 1. all tests pass

    @Test
    void allTestsPassing_yieldsSuccessWithNA_rateNeverInventsOneHundred() {
        FailureDetection d = FailureDetection.evaluate(
                run(List.of(passing("A", "a"), passing("A", "b"), passing("B", "c"))),
                run(List.of(passing("A", "a"))),
                T90);

        assertEquals(RegressionDetectionStatus.SUCCESS, d.getStatus());
        assertNull(d.getFailureDetectionRatePercent(),
                "A zero denominator must yield N/A, never 100%.");
        assertTrue(d.isNotApplicable());
        assertTrue(d.isFullSuiteAvailable());
        assertEquals(0, d.getFullSuiteFailureCount());
    }

    // ------------------------------------------------- 2-5. detection rates

    @Test
    void allFullSuiteFailuresDetected_yieldsOneHundredPercent() {
        String[] failures = ids("T", 3);
        FailureDetection d = FailureDetection.evaluate(
                failingRun(0, failures), failingRun(0, failures), T90);

        assertEquals(RegressionDetectionStatus.SUCCESS, d.getStatus());
        assertEquals(100.0, d.getFailureDetectionRatePercent(), 1e-9);
        assertEquals(3, d.getDetectedFailureCount());
        assertEquals(0, d.getMissedFailureCount());
    }

    @Test
    void nineOfTenFailuresDetected_isExactlyAtTheThreshold_boundarySucceeds() {
        String[] ten = ids("T", 10);
        String[] nine = Arrays.copyOf(ten, 9);
        FailureDetection d = FailureDetection.evaluate(
                failingRun(0, ten), failingRun(1, nine), T90);

        assertEquals(90.0, d.getFailureDetectionRatePercent(), 1e-9);
        assertEquals(RegressionDetectionStatus.SUCCESS, d.getStatus(),
                "Exactly 90% meets a 90% threshold (>= comparison).");
        assertEquals(9, d.getDetectedFailureCount());
        assertEquals(1, d.getMissedFailureCount());
    }

    @Test
    void eightOfTenFailuresDetected_isBelowTheThreshold() {
        String[] ten = ids("T", 10);
        String[] eight = Arrays.copyOf(ten, 8);
        FailureDetection d = FailureDetection.evaluate(
                failingRun(0, ten), failingRun(1, eight), T90);

        assertEquals(80.0, d.getFailureDetectionRatePercent(), 1e-9);
        assertEquals(RegressionDetectionStatus.BELOW_THRESHOLD, d.getStatus());
        assertEquals(8, d.getDetectedFailureCount());
        assertEquals(2, d.getMissedFailureCount());
        assertEquals(2, d.getMissedFailures().size());
    }

    @Test
    void noFailuresDetected_yieldsZeroPercentAndBelowThreshold() {
        String[] ten = ids("T", 10);
        FailureDetection d = FailureDetection.evaluate(
                failingRun(0, ten), failingRun(10), T90);

        assertEquals(RegressionDetectionStatus.BELOW_THRESHOLD, d.getStatus());
        assertEquals(0.0, d.getFailureDetectionRatePercent(), 1e-9);
        assertEquals(0, d.getDetectedFailureCount());
        assertEquals(10, d.getMissedFailureCount());
        assertEquals(10, d.getMissedFailures().size());
    }

    // --------------------------------------- 6. identity, not raw counts/text

    @Test
    void failuresAreMatchedByIdentity_notBySharedMessage() {
        TestRunResult full = run(List.of(failing("A", "alpha", "shared message")));
        TestRunResult selected = run(List.of(failing("B", "beta", "shared message")));

        FailureDetection d = FailureDetection.evaluate(full, selected, T90);

        assertEquals(RegressionDetectionStatus.BELOW_THRESHOLD, d.getStatus());
        assertEquals(0.0, d.getFailureDetectionRatePercent(), 1e-9,
                "Two distinct tests must not be treated as the same failure because they share a message.");
        assertEquals(1, d.getMissedFailureCount());
        assertTrue(d.getMissedFailures().contains("A#alpha"));
        assertTrue(d.getExtraSelectedFailures().contains("B#beta"));
    }

    @Test
    void failuresOnlyInTheSelectedRun_areReportedSeparatelyAndNotCountedAsDetected() {
        TestRunResult full = run(List.of(failing("A", "alpha", "boom")));
        TestRunResult selected = run(List.of(failing("A", "alpha", "boom"), failing("B", "beta", "boom")));

        FailureDetection d = FailureDetection.evaluate(full, selected, T90);

        assertEquals(RegressionDetectionStatus.SUCCESS, d.getStatus());
        assertEquals(100.0, d.getFailureDetectionRatePercent(), 1e-9);
        assertEquals(1, d.getDetectedFailureCount());
        assertEquals(1, d.getExtraSelectedFailures().size());
        assertTrue(d.getExtraSelectedFailures().contains("B#beta"));
        assertTrue(d.getMissedFailures().isEmpty());
    }

    // --------------------------------------- 7. full suite unavailable

    @Test
    void missingFullRun_isNotEvaluated() {
        FailureDetection d = FailureDetection.evaluate(null, failingRun(0, "A#a"), T90);
        assertEquals(RegressionDetectionStatus.NOT_EVALUATED, d.getStatus());
        assertNull(d.getFailureDetectionRatePercent());
        assertFalse(d.isFullSuiteAvailable());
    }

    @Test
    void fullRunWithoutPerTestDetail_isNotEvaluated() {
        TestRunResult noDetail = new TestRunResult(5, 5, 0, 0, 0, 100L,
                true, false, false, List.of());
        FailureDetection d = FailureDetection.evaluate(noDetail, failingRun(0, "A#a"), T90);
        assertEquals(RegressionDetectionStatus.NOT_EVALUATED, d.getStatus());
        assertFalse(d.isFullSuiteAvailable());
    }

    @Test
    void compilationFailureInTheFullRun_isNotEvaluated() {
        TestRunResult compiledBadly = new TestRunResult(0, 0, 0, 0, 0, 100L,
                false, false, true, List.of(failing("A", "a", "boom")));
        FailureDetection d = FailureDetection.evaluate(compiledBadly, failingRun(0, "A#a"), T90);
        assertEquals(RegressionDetectionStatus.NOT_EVALUATED, d.getStatus());
        assertNull(d.getFailureDetectionRatePercent());
    }

    // --------------------------------------- 11. threshold configuration

    @Test
    void thresholdIsClampedIntoTheSupportedRange() {
        String[] ten = ids("T", 10);
        String[] nine = Arrays.copyOf(ten, 9);
        TestRunResult full = failingRun(0, ten);
        TestRunResult selected = failingRun(1, nine);

        assertEquals(50.0, FailureDetection.evaluate(full, selected, 10).getThresholdPercent(), 1e-9);
        assertEquals(100.0, FailureDetection.evaluate(full, selected, 200).getThresholdPercent(), 1e-9);
    }

    @Test
    void changingTheThresholdReclassifiesWithoutChangingTheRuns() {
        String[] ten = ids("T", 10);
        String[] nine = Arrays.copyOf(ten, 9);
        TestRunResult full = failingRun(0, ten);
        TestRunResult selected = failingRun(1, nine);

        FailureDetection atNinety = FailureDetection.evaluate(full, selected, 90);
        FailureDetection atOneHundred = FailureDetection.evaluate(full, selected, 100);

        assertEquals(90.0, atNinety.getFailureDetectionRatePercent(), 1e-9);
        assertEquals(RegressionDetectionStatus.SUCCESS, atNinety.getStatus());
        assertEquals(RegressionDetectionStatus.BELOW_THRESHOLD, atOneHundred.getStatus(),
                "The same runs must classify differently under a stricter threshold.");
        assertEquals(90.0, atOneHundred.getFailureDetectionRatePercent(), 1e-9);
    }

    @Test
    void zeroFailuresDefaultThresholdIsNinety() {
        assertEquals(90.0, FailureDetection.DEFAULT_THRESHOLD_PERCENT, 1e-9);
        assertEquals(50.0, FailureDetection.MIN_THRESHOLD_PERCENT, 1e-9);
        assertEquals(100.0, FailureDetection.MAX_THRESHOLD_PERCENT, 1e-9);
    }
}
