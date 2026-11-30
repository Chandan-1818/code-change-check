package com.analysis.tool.web;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.analysis.tool.report.FailureDetection;
import com.analysis.tool.workflow.AnalysisWorkflow;

/**
 * One workflow run started from the dashboard, together with the state the
 * browser polls for progress and results.
 *
 * <p>The workflow itself runs on a background thread (so the request returns
 * immediately and the UI stays responsive); this object is the only shared
 * state between that thread and the request threads, and every mutable field is
 * volatile (or a synchronised list) so a poll always sees a consistent value.
 */
public final class WorkflowJob {

    /** Lifecycle of a job as seen by the browser. */
    public enum State { RUNNING, DONE, ERROR }

    private final String id;
    private final String operation;
    private final String repositoryUrl;

    private volatile State state = State.RUNNING;
    private final List<String> stages = Collections.synchronizedList(new ArrayList<>());
    private volatile String message = "";
    private volatile AnalysisWorkflow.Result result;
    private volatile String error;
    private volatile String reportText = "";
    private volatile double thresholdPercent = FailureDetection.DEFAULT_THRESHOLD_PERCENT;

    WorkflowJob(String id, String operation, String repositoryUrl) {
        this.id = id;
        this.operation = operation;
        this.repositoryUrl = repositoryUrl;
    }

    public String getId() {
        return id;
    }

    public String getOperation() {
        return operation;
    }

    /** The repository URL, already redacted of any embedded credentials. */
    public String getRepositoryUrl() {
        return repositoryUrl;
    }

    public State getState() {
        return state;
    }

    public List<String> getStages() {
        synchronized (stages) {
            return new ArrayList<>(stages);
        }
    }

    public String getMessage() {
        return message;
    }

    public AnalysisWorkflow.Result getResult() {
        return result;
    }

    public String getError() {
        return error;
    }

    public String getReportText() {
        return reportText;
    }

    public double getThresholdPercent() {
        return thresholdPercent;
    }

    /** Records a stage the workflow has actually reached (consecutive repeats collapse). */
    void stage(String stageKey) {
        synchronized (stages) {
            if (stages.isEmpty() || !stages.get(stages.size() - 1).equals(stageKey)) {
                stages.add(stageKey);
            }
        }
    }

    void setMessage(String message) {
        this.message = message == null ? "" : message;
    }

    void complete(AnalysisWorkflow.Result result, String reportText, double thresholdPercent) {
        this.result = result;
        this.reportText = reportText;
        this.thresholdPercent = thresholdPercent;
        this.state = State.DONE;
    }

    void fail(String error, String reportText) {
        this.error = error;
        this.reportText = reportText;
        this.state = State.ERROR;
    }

    void reclassifyThreshold(double thresholdPercent) {
        this.thresholdPercent = thresholdPercent;
    }
}
