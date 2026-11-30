package com.analysis.tool.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.analysis.tool.execution.TestResult;
import com.analysis.tool.execution.TestRunResult;
import com.analysis.tool.execution.TestResult.Status;
import com.analysis.tool.report.FailureDetection;
import com.analysis.tool.report.RegressionDetectionStatus;
import com.analysis.tool.report.TestExecutionStatus;
import com.analysis.tool.report.WorkflowStatus;

/**
 * The status-classification contract of a single workflow run (task section 8).
 *
 * <p>The central rule: the workflow's own status and the target project's test
 * outcome are two independent facts about the same run. A repository whose
 * tests fail still yields a {@link WorkflowStatus#COMPLETED} workflow.
 */
class WorkflowClassificationTest {

    private static AnalysisWorkflow.Result completedRun() {
        AnalysisWorkflow.Result r = new AnalysisWorkflow.Result();
        r.executionRequested = true;
        r.executionRan = true;
        return r;
    }

    @Test
    void allTestsPassing_isCompletedAndPassed() {
        AnalysisWorkflow.Result r = completedRun();
        r.passed = 5;
        r.classify();

        assertEquals(WorkflowStatus.COMPLETED, r.workflowStatus);
        assertEquals(TestExecutionStatus.PASSED, r.testExecutionStatus);
    }

    @Test
    void failingTests_doNotDegradeTheWorkflowStatus() {
        AnalysisWorkflow.Result r = completedRun();
        r.passed = 3;
        r.failed = 2;
        r.classify();

        assertEquals(WorkflowStatus.COMPLETED, r.workflowStatus,
                "A target project's failing tests must not make the workflow fail.");
        assertEquals(TestExecutionStatus.FAILURES_DETECTED, r.testExecutionStatus);
    }

    @Test
    void executionErrors_yieldTestErrors() {
        AnalysisWorkflow.Result r = completedRun();
        r.passed = 1;
        r.errors = 2;
        r.classify();

        assertEquals(WorkflowStatus.COMPLETED, r.workflowStatus);
        assertEquals(TestExecutionStatus.TEST_ERRORS, r.testExecutionStatus);
    }

    @Test
    void compilationFailure_yieldsBuildOrCompilationError() {
        AnalysisWorkflow.Result r = completedRun();
        r.compilationFailed = true;
        r.buildSucceeded = false;
        r.classify();

        assertEquals(WorkflowStatus.COMPLETED, r.workflowStatus,
                "A compilation failure of the target project is a completed workflow, not an infrastructure error.");
        assertEquals(TestExecutionStatus.BUILD_OR_COMPILATION_ERROR, r.testExecutionStatus);
    }

    @Test
    void testsNeverExecute_yieldNotExecuted() {
        AnalysisWorkflow.Result r = new AnalysisWorkflow.Result();
        r.executionRequested = true;
        r.executionRan = false;
        r.classify();

        assertEquals(WorkflowStatus.COMPLETED, r.workflowStatus);
        assertEquals(TestExecutionStatus.NOT_EXECUTED, r.testExecutionStatus);
    }

    @Test
    void infrastructureFailure_yieldsInfrastructureError() {
        AnalysisWorkflow.Result r = new AnalysisWorkflow.Result();
        r.infrastructureFailure = true;
        r.failureMessage = "Repository cloning/network failure: unreachable host";
        r.classify();

        assertEquals(WorkflowStatus.INFRASTRUCTURE_ERROR, r.workflowStatus);
        assertEquals(TestExecutionStatus.NOT_EXECUTED, r.testExecutionStatus);
    }

    @Test
    void deliberateAbort_yieldsAborted() {
        AnalysisWorkflow.Result r = new AnalysisWorkflow.Result();
        r.failureMessage = "Execution was not confirmed by the user.";
        r.classify();

        assertEquals(WorkflowStatus.ABORTED, r.workflowStatus);
        assertEquals(TestExecutionStatus.NOT_EXECUTED, r.testExecutionStatus);
    }

    @Test
    void timedOutRun_isInfrastructureErrorRegardlessOfCounts() {
        AnalysisWorkflow.Result r = completedRun();
        r.timedOut = true;
        r.failed = 4;
        r.classify();

        assertEquals(WorkflowStatus.INFRASTRUCTURE_ERROR, r.workflowStatus);
        assertEquals(TestExecutionStatus.NOT_EXECUTED, r.testExecutionStatus,
                "An interrupted run has an unknown outcome, never PASSED.");
    }

    @Test
    void buildFailureWithoutCompilationError_isInfrastructureError() {
        AnalysisWorkflow.Result r = completedRun();
        r.buildSucceeded = false;
        r.compilationFailed = false;
        r.classify();

        assertEquals(WorkflowStatus.INFRASTRUCTURE_ERROR, r.workflowStatus);
        assertEquals(TestExecutionStatus.BUILD_OR_COMPILATION_ERROR, r.testExecutionStatus);
    }

    @Test
    void reclassifyRecalculatesAgainstANewThresholdWithoutRerunning() {
        AnalysisWorkflow.Result r = completedRun();
        r.fullRun = failingRun(10);
        r.selectedRun = failingRun(9);
        r.failureDetection = FailureDetection.evaluate(r.fullRun, r.selectedRun, 90);
        r.classify();

        assertEquals(RegressionDetectionStatus.SUCCESS, r.failureDetection.getStatus());
        assertEquals(90.0, r.failureDetection.getFailureDetectionRatePercent(), 1e-9);

        FailureDetection stricter = r.reclassify(100);
        assertEquals(RegressionDetectionStatus.BELOW_THRESHOLD, stricter.getStatus(),
                "Raising the threshold above the observed FDR must flip the classification.");
        assertEquals(r.failureDetection, stricter,
                "reclassify() must store the fresh detection on the result.");
        assertEquals(WorkflowStatus.COMPLETED, r.workflowStatus,
                "Reclassification never changes the workflow's own status.");
    }

    // ------------------------------------------------------------- helpers

    /** A full-suite-style run with {@code failures} failing tests and one passing test. */
    private static TestRunResult failingRun(int failures) {
        List<TestResult> results = new java.util.ArrayList<>();
        results.add(new TestResult("demo.Suite", "testPass", Status.PASSED, 0.0));
        for (int i = 0; i < failures; i++) {
            results.add(new TestResult("demo.Suite", "test" + i, Status.FAILED, 0.0,
                    "org.opentest4j.AssertionFailedError", "boom", "stack"));
        }
        return new TestRunResult(results.size(), 1, failures, 0, 0, 0L, true, false, false, results);
    }
}
