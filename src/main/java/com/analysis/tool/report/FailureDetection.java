package com.analysis.tool.report;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

import com.analysis.tool.execution.TestResult;
import com.analysis.tool.execution.TestRunResult;

/**
 * Failure-detection effectiveness of regression test selection.
 *
 * <p>The failure-detection rate (FDR) answers one question only: of the
 * failures the <em>full</em> test suite observed at the target commit, how many
 * were observed again by the selected <em>subset</em>?
 *
 * <pre>
 *   FDR = (Failures detected by the selected suite
 *          / Failures observed in the full suite) x 100
 * </pre>
 *
 * <p>Failures are compared by test <b>identity</b> (class + method), never by
 * raw counts and never by exception/assertion text: two different failing
 * tests are never treated as the same failure just because they share a
 * message. A "failure" here means a Surefire failure <em>or</em> an execution
 * error, matching how the full-suite failure set is counted.
 *
 * <p>The comparison is only meaningful when both runs were executed against the
 * same target commit with the same configuration. When the full-suite result
 * is unavailable (not run, no per-test detail, or a compilation failure) the
 * rate is {@link RegressionDetectionStatus#NOT_EVALUATED} rather than guessed.
 * When the full suite observed no failures the rate is <b>N/A</b> (the
 * denominator is zero and is never divided by anything).
 */
public final class FailureDetection {

    /** Default failure-detection threshold, per the project requirement. */
    public static final double DEFAULT_THRESHOLD_PERCENT = 90.0;
    /** Lowest threshold a user may configure. */
    public static final double MIN_THRESHOLD_PERCENT = 50.0;
    /** Highest threshold a user may configure. */
    public static final double MAX_THRESHOLD_PERCENT = 100.0;

    private final RegressionDetectionStatus status;
    /** The FDR as a percentage, or null when it is N/A or not evaluated. */
    private final Double failureDetectionRatePercent;
    private final double thresholdPercent;
    private final boolean fullSuiteAvailable;
    private final int fullSuiteFailureCount;
    private final int detectedFailureCount;
    private final int missedFailureCount;
    private final Set<String> missedFailures;
    private final Set<String> extraSelectedFailures;
    private final String message;

    private FailureDetection(RegressionDetectionStatus status,
                             Double failureDetectionRatePercent,
                             double thresholdPercent,
                             boolean fullSuiteAvailable,
                             int fullSuiteFailureCount,
                             int detectedFailureCount,
                             int missedFailureCount,
                             Set<String> missedFailures,
                             Set<String> extraSelectedFailures,
                             String message) {
        this.status = status;
        this.failureDetectionRatePercent = failureDetectionRatePercent;
        this.thresholdPercent = thresholdPercent;
        this.fullSuiteAvailable = fullSuiteAvailable;
        this.fullSuiteFailureCount = fullSuiteFailureCount;
        this.detectedFailureCount = detectedFailureCount;
        this.missedFailureCount = missedFailureCount;
        this.missedFailures = Collections.unmodifiableSet(new TreeSet<>(missedFailures));
        this.extraSelectedFailures =
                Collections.unmodifiableSet(new TreeSet<>(extraSelectedFailures));
        this.message = message;
    }

    /**
     * Evaluates the failure-detection rate of {@code selectedRun} against
     * {@code fullRun} at the given threshold.
     *
     * @param fullRun          the full-suite run at the target commit, or null
     * @param selectedRun      the selected-subset run at the target commit, or null
     * @param thresholdPercent the FDR threshold (clamped into
     *                         [{@value #MIN_THRESHOLD_PERCENT},
     *                         {@value #MAX_THRESHOLD_PERCENT}])
     */
    public static FailureDetection evaluate(TestRunResult fullRun,
                                            TestRunResult selectedRun,
                                            double thresholdPercent) {
        double threshold = clampThreshold(thresholdPercent);

        if (fullRun == null || !fullRun.hasPerTestResults() || fullRun.isCompilationFailed()) {
            return notEvaluated(threshold,
                    "Full-suite comparison unavailable: the full test suite did not produce "
                            + "per-test results at the target commit.");
        }
        if (selectedRun == null || !selectedRun.hasPerTestResults()) {
            return notEvaluated(threshold,
                    "Full-suite comparison unavailable: the selected-test run did not produce "
                            + "per-test results.");
        }

        Set<String> fullFailures = failingIdentities(fullRun);
        Set<String> selectedFailures = failingIdentities(selectedRun);

        if (fullFailures.isEmpty()) {
            // Nothing failed in the full suite: FDR is N/A, never 100% from a
            // zero denominator. Any selected-subset failure is an anomaly
            // (non-determinism) and is reported separately.
            return new FailureDetection(
                    RegressionDetectionStatus.SUCCESS,
                    null, threshold, true, 0, 0, 0,
                    Collections.<String>emptySet(),
                    selectedFailures,
                    "No failures were observed in the full test suite, so failure-detection "
                            + "effectiveness cannot be measured from this run.");
        }

        Set<String> detected = new TreeSet<>(fullFailures);
        detected.retainAll(selectedFailures);
        Set<String> missed = new TreeSet<>(fullFailures);
        missed.removeAll(selectedFailures);
        Set<String> extra = new TreeSet<>(selectedFailures);
        extra.removeAll(fullFailures);

        double fdr = (100.0 * detected.size()) / fullFailures.size();
        RegressionDetectionStatus status =
                fdr >= threshold ? RegressionDetectionStatus.SUCCESS
                        : RegressionDetectionStatus.BELOW_THRESHOLD;

        StringBuilder message = new StringBuilder();
        message.append("The selected regression tests detected ").append(detected.size())
                .append(" of ").append(fullFailures.size())
                .append(" failure(s) observed in the full suite (")
                .append(String.format(java.util.Locale.ROOT, "%.1f", fdr))
                .append("% versus a ").append(formatThreshold(threshold)).append("% threshold).");
        if (!extra.isEmpty()) {
            message.append(" ").append(extra.size())
                    .append(" failure(s) appeared only in the selected run and are reported "
                            + "separately (they are not counted as detected full-suite failures).");
        }

        return new FailureDetection(status, fdr, threshold, true,
                fullFailures.size(), detected.size(), missed.size(), missed, extra,
                message.toString());
    }

    private static FailureDetection notEvaluated(double threshold, String message) {
        return new FailureDetection(RegressionDetectionStatus.NOT_EVALUATED,
                null, threshold, false, 0, 0, 0,
                Collections.<String>emptySet(), Collections.<String>emptySet(), message);
    }

    private static Set<String> failingIdentities(TestRunResult run) {
        Set<String> identities = new TreeSet<>();
        for (TestResult result : run.getTestResults()) {
            if (result.getStatus() == TestResult.Status.FAILED
                    || result.getStatus() == TestResult.Status.ERROR) {
                identities.add(normalize(result.getClassName()) + "#" + result.getMethodName());
            }
        }
        return identities;
    }

    private static String normalize(String className) {
        return className == null ? "" : className.trim();
    }

    private static double clampThreshold(double threshold) {
        if (Double.isNaN(threshold)) {
            return DEFAULT_THRESHOLD_PERCENT;
        }
        if (threshold < MIN_THRESHOLD_PERCENT) {
            return MIN_THRESHOLD_PERCENT;
        }
        if (threshold > MAX_THRESHOLD_PERCENT) {
            return MAX_THRESHOLD_PERCENT;
        }
        return threshold;
    }

    private static String formatThreshold(double threshold) {
        return String.format(java.util.Locale.ROOT, "%.0f", threshold);
    }

    public RegressionDetectionStatus getStatus() {
        return status;
    }

    /** The FDR as a percentage, or null when it is N/A or not evaluated. */
    public Double getFailureDetectionRatePercent() {
        return failureDetectionRatePercent;
    }

    /** True when a real, comparable full-suite result was available. */
    public boolean isFullSuiteAvailable() {
        return fullSuiteAvailable;
    }

    /** True when the full suite ran but observed no failures (FDR is then N/A). */
    public boolean isNotApplicable() {
        return fullSuiteAvailable && failureDetectionRatePercent == null;
    }

    public double getThresholdPercent() {
        return thresholdPercent;
    }

    /** Number of failures observed in the full suite. */
    public int getFullSuiteFailureCount() {
        return fullSuiteFailureCount;
    }

    /** Number of full-suite failures detected again by the selected suite. */
    public int getDetectedFailureCount() {
        return detectedFailureCount;
    }

    /** Number of full-suite failures missed by the selected suite. */
    public int getMissedFailureCount() {
        return missedFailureCount;
    }

    /** Identities ("Class#method") of the full-suite failures the selection missed. */
    public Set<String> getMissedFailures() {
        return missedFailures;
    }

    /** Identities that failed only in the selected run (not in the full suite). */
    public Set<String> getExtraSelectedFailures() {
        return extraSelectedFailures;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return "FailureDetection{status=" + status
                + ", fdr=" + (failureDetectionRatePercent == null
                        ? "N/A" : failureDetectionRatePercent + "%")
                + ", threshold=" + thresholdPercent + "%"
                + ", fullSuiteFailures=" + fullSuiteFailureCount
                + ", detected=" + detectedFailureCount
                + ", missed=" + missedFailureCount + "}";
    }
}
