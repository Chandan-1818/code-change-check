package com.analysis.tool.report;

/**
 * The outcome of executing the selected tests in the target project. This is
 * the <em>target project's</em> result, not the workflow's own status: a run
 * that reports {@link #FAILURES_DETECTED} still has a
 * {@link WorkflowStatus#COMPLETED} workflow status.
 */
public enum TestExecutionStatus {
    /** The selected tests ran and all of them passed. */
    PASSED,
    /** The selected tests ran and at least one assertion failure was observed. */
    FAILURES_DETECTED,
    /** The selected tests ran and execution errors occurred (no assertion failures). */
    TEST_ERRORS,
    /** The build did not compile (or otherwise failed before tests could be interpreted). */
    BUILD_OR_COMPILATION_ERROR,
    /** No test was executed (not requested, nothing selected, or not confirmed). */
    NOT_EXECUTED
}
