package com.analysis.tool.execution;

/**
 * A single test outcome read from a Surefire XML report (H8, GAP-16).
 *
 * The status distinguishes an assertion failure ({@link Status#FAILED}) from
 * an execution error ({@link Status#ERROR}), which Surefire reports through
 * different XML elements (&lt;failure&gt; versus &lt;error&gt;).
 *
 * <p>For a failed or errored case the parser also carries the failure/error
 * type, the message attribute and the stack-trace body, so the execution report
 * can show the individual failure detail instead of only an aggregate count.
 * These are read verbatim from the report; nothing is invented. For a passing
 * or skipped case they are null.
 */
public class TestResult {

    public enum Status { PASSED, FAILED, ERROR, SKIPPED }

    private final String className;
    private final String methodName;
    private final Status status;
    private final double timeSeconds;
    private final String failureType;
    private final String failureMessage;
    private final String failureDetail;

    /** Outcome without failure detail (used for passing/skipped cases). */
    public TestResult(String className, String methodName, Status status, double timeSeconds) {
        this(className, methodName, status, timeSeconds, null, null, null);
    }

    public TestResult(String className, String methodName, Status status, double timeSeconds,
                      String failureType, String failureMessage, String failureDetail) {
        this.className = className;
        this.methodName = methodName;
        this.status = status;
        this.timeSeconds = timeSeconds;
        this.failureType = failureType;
        this.failureMessage = failureMessage;
        this.failureDetail = failureDetail;
    }

    public String getClassName() {
        return className;
    }

    public String getMethodName() {
        return methodName;
    }

    public Status getStatus() {
        return status;
    }

    public double getTimeSeconds() {
        return timeSeconds;
    }

    /** The failure/error type attribute, e.g. {@code org.opentest4j.AssertionFailedError}; may be null. */
    public String getFailureType() {
        return failureType;
    }

    /** The failure/error message attribute (often carries expected/actual); may be null. */
    public String getFailureMessage() {
        return failureMessage;
    }

    /** The stack-trace body read from the report; may be null. */
    public String getFailureDetail() {
        return failureDetail;
    }

    /** True when this case is a failure or an execution error. */
    public boolean isFailure() {
        return status == Status.FAILED || status == Status.ERROR;
    }

    /** Identifier in the selector's own form (e.g. CalculatorTest#testCompute). */
    public String getDisplayName() {
        return className + "#" + methodName;
    }

    @Override
    public String toString() {
        return getDisplayName() + " [" + status + "]";
    }
}
