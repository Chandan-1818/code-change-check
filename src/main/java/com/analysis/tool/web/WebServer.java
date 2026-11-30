package com.analysis.tool.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import com.analysis.tool.execution.TestResult;
import com.analysis.tool.execution.TestRunResult;
import com.analysis.tool.progress.ProgressListener;
import com.analysis.tool.remote.RemoteRepository;
import com.analysis.tool.remote.RemoteRepositoryException;
import com.analysis.tool.report.FailureDetection;
import com.analysis.tool.workflow.AnalysisWorkflow;

/**
 * The local dashboard's web backend.
 *
 * <p>It is a thin HTTP shell over the existing engine: every operation is
 * performed by {@link RemoteRepository} (clone into an isolated workspace) and
 * {@link AnalysisWorkflow} (the single orchestrator). No impact analysis or
 * test selection is reimplemented here, and the classification (workflow
 * status, target test status, failure-detection rate) is computed by the engine
 * and merely serialized.
 *
 * <p>It uses the JDK's built-in {@code com.sun.net.httpserver.HttpServer}, so no
 * web framework or JSON library is added to the project. The socket is bound to
 * the loopback address only (PHASE 13): it is never reachable from another
 * machine.
 *
 * <p>Security (PHASE 4): an operation that would run the repository's build
 * scripts or tests (test generation captures oracles by running production
 * code; the full workflow runs Maven tests) requires an explicit confirmation
 * flag in the request, which the dashboard only sends after the user accepts
 * the on-screen warning.
 */
public final class WebServer implements AutoCloseable {

    /** Operation identifiers used by the dashboard and the API. */
    public static final String OP_ANALYZE = "analyze";
    public static final String OP_SELECT = "select";
    public static final String OP_GENERATE = "generate";
    public static final String OP_FULL = "full";

    private final HttpServer server;
    private final ExecutorService workflowExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rts-web-workflow");
                t.setDaemon(true);
                return t;
            });
    private final ExecutorService httpExecutor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "rts-web-http");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, WorkflowJob> jobs = new ConcurrentHashMap<>();
    private final AtomicBoolean busy = new AtomicBoolean(false);

    private WebServer(HttpServer server) {
        this.server = server;
        server.createContext("/", this::dispatch);
        server.setExecutor(httpExecutor);
    }

    /**
     * Starts the server on the loopback interface.
     *
     * @param port the port, or 0 to let the OS choose a free one
     */
    public static WebServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        WebServer web = new WebServer(server);
        server.start();
        return web;
    }

    /** The actual bound port (useful when {@code port} was 0). */
    public int getPort() {
        return server.getAddress().getPort();
    }

    /** The URL to open in a browser; always a loopback address. */
    public String getDashboardUrl() {
        return "http://localhost:" + getPort() + "/";
    }

    // ------------------------------------------------------------------
    // Routing
    // ------------------------------------------------------------------

    private void dispatch(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();

            if ("/api/health".equals(path)) {
                send(exchange, 200, "application/json", "{\"status\":\"ok\"}");
                return;
            }
            if ("/api/analyze".equals(path) && "POST".equals(method)) {
                handleAnalyze(exchange);
                return;
            }
            if ("/api/status".equals(path) && "GET".equals(method)) {
                handleStatus(exchange);
                return;
            }
            if ("/api/logs".equals(path) && "GET".equals(method)) {
                handleLogs(exchange);
                return;
            }
            if ("/api/reclassify".equals(path) && "POST".equals(method)) {
                handleReclassify(exchange);
                return;
            }
            if ("GET".equals(method) && serveStatic(exchange, path)) {
                return;
            }
            send(exchange, 404, "application/json", "{\"error\":\"Not found\"}");
        } catch (IllegalArgumentException e) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", e.getMessage()).toString());
        } catch (Exception e) {
            send(exchange, 500, "application/json",
                    Json.obj().put("error", String.valueOf(e.getMessage())).toString());
        } finally {
            exchange.close();
        }
    }

    private boolean serveStatic(HttpExchange exchange, String path) throws IOException {
        String resource;
        String contentType;
        if (path.equals("/") || path.equals("/index.html")) {
            resource = "/web/index.html";
            contentType = "text/html; charset=utf-8";
        } else if (path.equals("/app.js")) {
            resource = "/web/app.js";
            contentType = "application/javascript; charset=utf-8";
        } else if (path.equals("/styles.css")) {
            resource = "/web/styles.css";
            contentType = "text/css; charset=utf-8";
        } else {
            return false;
        }
        byte[] body = readResource(resource);
        if (body == null) {
            return false;
        }
        sendBytes(exchange, 200, contentType, body);
        return true;
    }

    // ------------------------------------------------------------------
    // API handlers
    // ------------------------------------------------------------------

    private void handleAnalyze(HttpExchange exchange) throws IOException {
        Map<String, Object> body;
        try {
            body = Json.parseObject(readBody(exchange));
        } catch (RuntimeException e) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "Invalid request body: " + e.getMessage()).toString());
            return;
        }

        String url = Json.getString(body, "url", "").trim();
        String operation = Json.getString(body, "operation", OP_ANALYZE).trim();
        String base = Json.getString(body, "base");
        String target = Json.getString(body, "target");
        double threshold = clampThreshold(
                Json.getDouble(body, "threshold", FailureDetection.DEFAULT_THRESHOLD_PERCENT));
        boolean confirm = Json.getBoolean(body, "confirm", false);

        if (!isKnownOperation(operation)) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "Unknown operation: " + operation).toString());
            return;
        }
        if (url.isEmpty()) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "A Git repository URL is required.").toString());
            return;
        }
        if (!RemoteRepository.isValidUrl(url)) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "Invalid Git repository URL: "
                            + RemoteRepository.redactCredentials(url)
                            + " (expected https://, ssh://, git://, file:// or user@host:path).").toString());
            return;
        }
        boolean blankBase = base == null || base.trim().isEmpty();
        boolean blankTarget = target == null || target.trim().isEmpty();
        if (blankBase != blankTarget) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "Base and target revisions must be given together.").toString());
            return;
        }
        if (requiresConfirmation(operation) && !confirm) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "This operation runs build scripts and tests from the "
                            + "repository. Explicit confirmation is required.").toString());
            return;
        }

        // Duplicate-execution prevention: only one workflow may run at a time.
        if (!busy.compareAndSet(false, true)) {
            send(exchange, 409, "application/json",
                    Json.obj().put("error", "A workflow is already running. Wait for it to finish "
                            + "before starting another.").toString());
            return;
        }

        String id = UUID.randomUUID().toString();
        WorkflowJob job = new WorkflowJob(id, operation, RemoteRepository.redactCredentials(url));
        jobs.put(id, job);
        job.setMessage("Cloning repository and starting the workflow...");

        workflowExecutor.submit(() -> runJob(job, url, blankBase ? null : base.trim(),
                blankTarget ? null : target.trim(), operation, threshold, confirm));

        send(exchange, 202, "application/json",
                Json.obj().put("jobId", id).put("operation", operation).toString());
    }

    private void runJob(WorkflowJob job, String url, String base, String target,
                        String operation, double threshold, boolean confirm) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        RemoteRepository repository = null;
        try {
            job.stage(ProgressListener.CLONING);
            repository = RemoteRepository.open(url, RemoteRepository.DEFAULT_CLONE_TIMEOUT_SECONDS);

            String resolvedBase = base;
            String resolvedTarget = target;
            if (resolvedBase == null) {
                if (!repository.hasPreviousCommit()) {
                    throw new RemoteRepositoryException("Repository " + repository.getProjectName()
                            + " contains only one commit; at least two revisions are required. "
                            + "Provide a base and target revision explicitly.");
                }
                resolvedBase = repository.getPreviousCommit();
                resolvedTarget = repository.getLatestCommit();
            }

            AnalysisWorkflow.Options options = new AnalysisWorkflow.Options();
            options.repoPath = repository.getPath();
            options.baseRevision = resolvedBase;
            options.targetRevision = resolvedTarget;
            options.repositoryLabel = repository.getProjectName();
            options.branch = repository.getDefaultBranch();
            options.generate = generates(operation);
            options.execute = executes(operation);
            options.executionConfirmed = executes(operation) && confirm;
            options.failureThresholdPercent = threshold;
            options.progressListener = job::stage;

            AnalysisWorkflow.Result result = AnalysisWorkflow.analyze(options, out);
            job.complete(result, buffer.toString(StandardCharsets.UTF_8), threshold);
        } catch (RemoteRepositoryException e) {
            AnalysisWorkflow.Result result = infrastructureResult(url, base, target,
                    "Repository cloning/network failure: " + e.getMessage());
            job.complete(result, buffer.toString(StandardCharsets.UTF_8), threshold);
        } catch (Exception e) {
            AnalysisWorkflow.Result result = infrastructureResult(url, base, target,
                    "Unexpected error: " + e.getMessage());
            job.complete(result, buffer.toString(StandardCharsets.UTF_8), threshold);
            job.setMessage("");
        } finally {
            if (repository != null) {
                repository.close();
            }
            busy.set(false);
        }
    }

    private static AnalysisWorkflow.Result infrastructureResult(String url, String base,
                                                                String target, String message) {
        AnalysisWorkflow.Result result = new AnalysisWorkflow.Result();
        result.repositoryLabel = RemoteRepository.projectNameFromUrl(url);
        result.baseRevision = base == null ? "" : base;
        result.targetRevision = target == null ? "" : target;
        result.failureMessage = message;
        result.infrastructureFailure = true;
        result.exitCode = 4;
        result.classify();
        return result;
    }

    private void handleStatus(HttpExchange exchange) throws IOException {
        String id = queryParam(exchange, "id");
        WorkflowJob job = id == null ? null : jobs.get(id);
        if (job == null) {
            send(exchange, 404, "application/json",
                    Json.obj().put("error", "Unknown job id.").toString());
            return;
        }
        send(exchange, 200, "application/json", statusJson(job).toString());
    }

    private void handleLogs(HttpExchange exchange) throws IOException {
        String id = queryParam(exchange, "id");
        WorkflowJob job = id == null ? null : jobs.get(id);
        if (job == null) {
            send(exchange, 404, "application/json",
                    Json.obj().put("error", "Unknown job id.").toString());
            return;
        }
        AnalysisWorkflow.Result result = job.getResult();
        String executionLog = null;
        String preserved = result == null ? null : result.preservedLogsPath;
        if (preserved != null) {
            Path logFile = Paths.get(preserved).resolve("maven-execution.log");
            if (Files.isRegularFile(logFile)) {
                executionLog = Files.readString(logFile, StandardCharsets.UTF_8);
            }
        }
        Json.Obj json = Json.obj()
                .put("report", job.getReportText())
                .put("preservedLogsPath", preserved)
                .put("executionLog", executionLog);
        send(exchange, 200, "application/json", json.toString());
    }

    private void handleReclassify(HttpExchange exchange) throws IOException {
        Map<String, Object> body;
        try {
            body = Json.parseObject(readBody(exchange));
        } catch (RuntimeException e) {
            send(exchange, 400, "application/json",
                    Json.obj().put("error", "Invalid request body: " + e.getMessage()).toString());
            return;
        }
        String id = Json.getString(body, "jobId");
        double threshold = clampThreshold(
                Json.getDouble(body, "threshold", FailureDetection.DEFAULT_THRESHOLD_PERCENT));
        WorkflowJob job = id == null ? null : jobs.get(id);
        if (job == null || job.getResult() == null) {
            send(exchange, 404, "application/json",
                    Json.obj().put("error", "No completed workflow for this job id.").toString());
            return;
        }
        AnalysisWorkflow.Result result = job.getResult();
        // Recompute the classification against the new threshold; the engine
        // code is reused and nothing is rerun.
        FailureDetection detection;
        synchronized (job) {
            detection = result.reclassify(threshold);
            job.reclassifyThreshold(threshold);
        }
        send(exchange, 200, "application/json",
                Json.obj()
                        .put("jobId", job.getId())
                        .put("thresholdPercent", threshold)
                        .putRaw("regressionDetection", regressionDetectionJson(result, detection))
                        .toString());
    }

    // ------------------------------------------------------------------
    // Serialization
    // ------------------------------------------------------------------

    private Json.Obj statusJson(WorkflowJob job) {
        Json.Obj json = Json.obj()
                .put("jobId", job.getId())
                .put("operation", job.getOperation())
                .put("repositoryUrl", job.getRepositoryUrl())
                .put("state", job.getState().name().toLowerCase(java.util.Locale.ROOT))
                .putStrings("stages", job.getStages())
                .put("thresholdPercent", job.getThresholdPercent())
                .put("message", job.getMessage());
        if (job.getError() != null) {
            json.put("error", job.getError());
        }
        AnalysisWorkflow.Result result = job.getResult();
        if (result == null) {
            json.putNull("result");
        } else {
            json.putRaw("result", resultJson(result).toString());
        }
        return json;
    }

    private Json.Obj resultJson(AnalysisWorkflow.Result r) {
        Json.Obj json = Json.obj();
        json.put("workflowStatus", r.workflowStatus.name());
        json.put("testExecutionStatus", r.testExecutionStatus.name());
        json.put("exitCode", r.exitCode);
        json.put("failureMessage", r.failureMessage);
        json.put("javaScopeMessage", r.javaScopeMessage);
        json.putStrings("notes", r.notes);

        json.putRaw("repository", Json.obj()
                .put("name", r.repositoryLabel)
                .put("branch", r.branch)
                .put("baseRevision", r.baseRevision)
                .put("targetRevision", r.targetRevision)
                .put("buildSystem", r.buildSystem)
                .put("projectStructure", r.projectStructure)
                .put("testFramework", r.testFramework)
                .put("compatibility", r.compatibility)
                .put("javaProjectDetected", r.javaProjectDetected)
                .toString());

        json.putRaw("changeAnalysis", Json.obj()
                .put("totalChangedFiles", r.totalChangedFiles)
                .put("addedFiles", r.addedFiles)
                .put("modifiedFiles", r.modifiedFiles)
                .put("deletedFiles", r.deletedFiles)
                .put("changedClasses", r.changedClassCount)
                .put("changedMethods", r.changedMembers.size())
                .put("impactedMethods", r.impactedMethods.size())
                .put("directlyImpactedMethods", r.directlyImpacted.size())
                .put("transitivelyImpactedMethods", r.transitivelyImpacted.size())
                .put("unresolvedDependencies", r.unresolvedDependencies)
                .putStrings("changedMemberList", r.changedMembers)
                .putStrings("directlyImpactedList", r.directlyImpacted)
                .putStrings("transitivelyImpactedList", r.transitivelyImpacted)
                .putStrings("untestedMethods", r.untestedMethods)
                .putStrings("removedMethods", r.removedMethods)
                .putStrings("potentiallyBrokenTests", r.potentiallyBrokenTests)
                .putStrings("buildOrResourceChanges", r.buildOrResourceChanges)
                .putStrings("unparsedFiles", r.unparsedFiles)
                .toString());

        Set<String> excluded = new java.util.TreeSet<>(r.existingTestIdentifiers);
        excluded.removeAll(r.selectedIdentifiers);
        json.putRaw("testSelection", Json.obj()
                .put("totalExistingTests", r.totalExistingTests)
                .put("selectedTests", r.selectedExistingCount + r.selectedGeneratedCount)
                .put("selectedExisting", r.selectedExistingCount)
                .put("selectedGenerated", r.selectedGeneratedCount)
                .put("generatedTestsSelected", r.selectedGeneratedCount)
                .put("excludedTests", r.excludedCount)
                .put("testReductionPercent", r.testReductionPercent)
                .put("confidence", r.confidence)
                .put("truncated", r.truncated)
                .putStrings("selectedList", r.selectedIdentifiers)
                .putStrings("generatedSelectedList", r.generatedSelected)
                .putStrings("excludedList", excluded)
                .toString());

        json.putRaw("testGeneration", Json.obj()
                .put("requested", r.generationRequested)
                .put("generatedClasses", r.generatedClasses)
                .put("generatedMethods", r.generatedMethods)
                .put("generationFailures", r.generationFailures)
                .put("compiledGeneratedTests", r.executionRan && r.buildSucceeded ? r.selectedGeneratedCount : 0)
                .put("executedGeneratedTests", r.generatedConfirmed)
                .put("summary", r.generationSummary)
                .toString());

        json.putRaw("testExecution", executionJson(r));

        FailureDetection detection = r.failureDetection;
        json.putRaw("regressionDetection", regressionDetectionJson(r, detection));
        return json;
    }

    private Json.Obj executionJson(AnalysisWorkflow.Result r) {
        Json.Obj json = Json.obj()
                .put("requested", r.executionRequested)
                .put("ran", r.executionRan)
                .put("status", r.executionStatus)
                .put("totalTests", r.passed + r.failed + r.errors + r.skipped)
                .put("passed", r.passed)
                .put("failed", r.failed)
                .put("errors", r.errors)
                .put("skipped", r.skipped)
                .put("compilationFailed", r.compilationFailed)
                .put("compilationStatus", r.executionRan
                        ? (r.compilationFailed ? "FAILED" : "COMPILED") : "NOT EXECUTED")
                .put("mavenBuildStatus", r.executionRan
                        ? (r.buildSucceeded ? "SUCCEEDED" : "FAILED") : "NOT EXECUTED")
                .put("timedOut", r.timedOut)
                .put("durationMillis", r.executionDurationMillis)
                .put("existingSelectedExecuted", r.existingSelectedExecuted)
                .put("generatedConfirmed", r.generatedConfirmed)
                .put("generatedNotConfirmed", r.generatedNotConfirmed)
                .put("logLocation", r.preservedLogsPath);
        json.putRaw("fullSuite", runSummary(r.fullRun));
        json.putRaw("selectedSuite", runSummary(r.selectedRun));
        json.putObjects("failures", failureDetails(r.selectedRun));
        json.putObjects("fullSuiteFailures", failureDetails(r.fullRun));
        return json;
    }

    private static Json.Obj runSummary(TestRunResult run) {
        if (run == null) {
            return Json.obj().put("available", false);
        }
        return Json.obj()
                .put("available", true)
                .put("total", run.getTotalTests())
                .put("passed", run.getPassed())
                .put("failed", run.getFailed())
                .put("errors", run.getErrors())
                .put("skipped", run.getSkipped())
                .put("durationMillis", run.getExecutionTimeMillis())
                .put("compilationFailed", run.isCompilationFailed())
                .put("timedOut", run.isTimedOut());
    }

    private static List<Json.Obj> failureDetails(TestRunResult run) {
        List<Json.Obj> failures = new ArrayList<>();
        if (run == null) {
            return failures;
        }
        for (TestResult result : run.getTestResults()) {
            if (!result.isFailure()) {
                continue;
            }
            failures.add(Json.obj()
                    .put("className", result.getClassName())
                    .put("methodName", result.getMethodName())
                    .put("type", result.getStatus().name())
                    .put("failureType", result.getFailureType())
                    .put("message", result.getFailureMessage())
                    .put("detail", result.getFailureDetail()));
        }
        return failures;
    }

    private static String regressionDetectionJson(AnalysisWorkflow.Result result, FailureDetection detection) {
        if (detection == null) {
            // Execution never ran, so effectiveness was never applicable.
            return Json.obj()
                    .put("status", "NOT_EVALUATED")
                    .putNull("fdrPercent")
                    .put("thresholdPercent", FailureDetection.DEFAULT_THRESHOLD_PERCENT)
                    .put("fullSuiteAvailable", false)
                    .put("notApplicable", false)
                    .put("fullSuiteFailures", 0)
                    .put("detectedFailures", 0)
                    .put("missedFailures", 0)
                    .putStrings("missedFailureIdentities", java.util.Collections.<String>emptySet())
                    .putStrings("extraSelectedFailures", java.util.Collections.<String>emptySet())
                    .put("message", "Regression detection requires executing both the selected tests "
                            + "and the full test suite.")
                    .toString();
        }
        Json.Obj json = Json.obj()
                .put("status", detection.getStatus().name())
                .put("fdrPercent", detection.getFailureDetectionRatePercent())
                .put("thresholdPercent", detection.getThresholdPercent())
                .put("fullSuiteAvailable", detection.isFullSuiteAvailable())
                .put("notApplicable", detection.isNotApplicable())
                .put("fullSuiteFailures", detection.getFullSuiteFailureCount())
                .put("detectedFailures", detection.getDetectedFailureCount())
                .put("missedFailures", detection.getMissedFailureCount())
                .putStrings("missedFailureIdentities", detection.getMissedFailures())
                .putStrings("extraSelectedFailures", detection.getExtraSelectedFailures())
                .put("message", detection.getMessage());
        return json.toString();
    }

    // ------------------------------------------------------------------
    // Operation semantics
    // ------------------------------------------------------------------

    private static boolean isKnownOperation(String operation) {
        return OP_ANALYZE.equals(operation) || OP_SELECT.equals(operation)
                || OP_GENERATE.equals(operation) || OP_FULL.equals(operation);
    }

    /** Test generation runs the repository's build/production code (oracle capture). */
    private static boolean generates(String operation) {
        return OP_GENERATE.equals(operation) || OP_FULL.equals(operation);
    }

    /** Only the full workflow executes the target project's test suite. */
    private static boolean executes(String operation) {
        return OP_FULL.equals(operation);
    }

    private static boolean requiresConfirmation(String operation) {
        return generates(operation) || executes(operation);
    }

    private static double clampThreshold(double threshold) {
        if (Double.isNaN(threshold)) {
            return FailureDetection.DEFAULT_THRESHOLD_PERCENT;
        }
        return Math.max(FailureDetection.MIN_THRESHOLD_PERCENT,
                Math.min(FailureDetection.MAX_THRESHOLD_PERCENT, threshold));
    }

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    private static String readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String queryParam(HttpExchange exchange, String name) {
        String query = exchange.getRequestURI().getQuery();
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                try {
                    return java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                } catch (RuntimeException e) {
                    return pair.substring(eq + 1);
                }
            }
        }
        return null;
    }

    private static byte[] readResource(String resource) throws IOException {
        try (InputStream in = WebServer.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        }
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        sendBytes(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        httpExecutor.shutdownNow();
        workflowExecutor.shutdownNow();
    }
}
