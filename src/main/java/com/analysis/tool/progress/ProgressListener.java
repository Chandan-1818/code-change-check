package com.analysis.tool.progress;

/**
 * A minimal, truthful progress signal. The engine reports the <em>stage</em> it
 * has actually reached; it never invents a percentage. A UI can map the
 * sequence of stages it receives onto a progress display without fabricating
 * numbers.
 *
 * <p>Stage keys are the constants below so a listener can compare them reliably.
 */
public interface ProgressListener {

    /** A listener that does nothing; used when no progress reporting is requested. */
    ProgressListener NOOP = stageKey -> {
    };

    // -- Stage keys, in the order a full workflow reaches them ---------------

    /** Cloning the repository into a temporary workspace. */
    String CLONING = "cloning";
    /** Discovering the project structure. */
    String DISCOVERING = "discovering";
    /** Detecting the build system and test framework. */
    String BUILD_SYSTEM = "build-system";
    /** Analysing the change set between the two revisions. */
    String ANALYZING_CHANGES = "analyzing-changes";
    /** Building the dependency graph. */
    String BUILDING_GRAPH = "building-graph";
    /** Identifying the impacted methods. */
    String IDENTIFYING_IMPACTED = "identifying-impacted";
    /** Selecting the regression tests. */
    String SELECTING_TESTS = "selecting-tests";
    /** Generating JUnit tests locally. */
    String GENERATING = "generating";
    /** Compiling the tests in an isolated checkout. */
    String COMPILING = "compiling";
    /** Executing the tests. */
    String EXECUTING = "executing";
    /** Calculating the result metrics. */
    String CALCULATING_RESULTS = "calculating-results";
    /** Preparing the report. */
    String PREPARING_REPORT = "preparing-report";
    /** The workflow has finished (successfully or not). */
    String DONE = "done";

    /** Called when the workflow reaches a new stage. Must not throw. */
    void onStage(String stageKey);
}
