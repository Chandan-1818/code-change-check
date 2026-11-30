package com.analysis.tool.report;

/**
 * How well the selected regression suite detected the failures the full suite
 * observed, judged against the configured {@link FailureDetection#DEFAULT_THRESHOLD_PERCENT}
 * failure-detection threshold.
 *
 * <p>This is <em>not</em> a statement that the target project's tests passed.
 * A {@link #SUCCESS} can coexist with failing tests, a BUILD FAILURE and a
 * target test result of FAILURES DETECTED.
 */
public enum RegressionDetectionStatus {
    /** The selected suite detected at least the threshold share of the full-suite failures. */
    SUCCESS,
    /** The selected suite detected fewer than the threshold share of the full-suite failures. */
    BELOW_THRESHOLD,
    /**
     * Failure-detection effectiveness could not be measured (the full suite did
     * not run, produced no per-test detail, or its result is unavailable).
     */
    NOT_EVALUATED
}
