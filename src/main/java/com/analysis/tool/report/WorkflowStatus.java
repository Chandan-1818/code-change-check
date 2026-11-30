package com.analysis.tool.report;

/**
 * Whether the regression-testing <em>application</em> completed its own
 * pipeline. This is deliberately independent of the target project's test
 * outcome: a repository whose tests fail still yields
 * {@link #COMPLETED}, because the workflow itself did everything it was asked
 * to do.
 */
public enum WorkflowStatus {
    /** The pipeline ran to the end (an analysis, selection, generation and/or execution result exists). */
    COMPLETED,
    /**
     * The workflow stopped on purpose before producing a result (preflight
     * refused the repository, an unresolvable revision, or execution was not
     * confirmed). Not a defect of the target project.
     */
    ABORTED,
    /**
     * The workflow could not complete for an environmental reason (clone or
     * network failure, an unexpected internal error, or an interrupted/timed-out
     * execution). Distinct from an ordinary run that reports failing tests.
     */
    INFRASTRUCTURE_ERROR
}
