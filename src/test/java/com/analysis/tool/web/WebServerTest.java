package com.analysis.tool.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for the local dashboard's HTTP API, which is exactly what
 * the browser UI calls.
 *
 * <p>They verify the interface contract that the UI depends on: failures are
 * rejected with a useful message, operations that run repository code require
 * explicit confirmation, a second workflow cannot be started while one is
 * running, a real analysis completes and returns the engine's own result, and
 * the threshold can be reapplied to a finished run without rerunning anything.
 *
 * <p>Every repository is a throwaway local Git repository addressed through a
 * {@code file://} URL, so these tests never touch the network.
 */
class WebServerTest {

    private static final PersonIdent IDENT = new PersonIdent("Test", "test@example.com");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static final String POM =
            "<project>\n"
          + "  <modelVersion>4.0.0</modelVersion>\n"
          + "  <groupId>demo</groupId><artifactId>demo</artifactId><version>1.0</version>\n"
          + "  <dependencies>\n"
          + "    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId>"
          + "<version>5.10.2</version><scope>test</scope></dependency>\n"
          + "  </dependencies>\n"
          + "</project>\n";
    private static final String CALC_V1 =
            "package demo;\npublic class Calculator {\n    public int add(int a, int b) { return a + b; }\n}\n";
    private static final String CALC_V2 =
            "package demo;\npublic class Calculator {\n    public int add(int a, int b) { return a + b + 0; }\n}\n";
    private static final String CALC_TEST =
            "package demo;\n"
          + "import org.junit.jupiter.api.Test;\n"
          + "public class CalculatorTest {\n"
          + "    @Test public void testAdd() { new Calculator().add(1, 2); }\n"
          + "}\n";

    @TempDir
    Path repoDir;

    private WebServer server;
    private String base;

    @BeforeEach
    void startServer() throws Exception {
        server = WebServer.start(0);
        base = "http://localhost:" + server.getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    // -------------------------------------------------- validation errors

    @Test
    void invalidRepositoryUrl_isRejectedWithAUsefulError() throws Exception {
        HttpResponse<String> response = post("/api/analyze",
                "{\"url\":\"not-a-url\",\"operation\":\"analyze\"}");
        assertEquals(400, response.statusCode());
        assertTrue(body(response).contains("Invalid Git repository URL"), body(response));
    }

    @Test
    void missingRepositoryUrl_isRejected() throws Exception {
        HttpResponse<String> response = post("/api/analyze", "{\"operation\":\"analyze\"}");
        assertEquals(400, response.statusCode());
        assertTrue(body(response).contains("URL is required"), body(response));
    }

    @Test
    void baseWithoutTarget_isRejected() throws Exception {
        initRepository(true);
        HttpResponse<String> response = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"analyze\",\"base\":\"HEAD~1\"}");
        assertEquals(400, response.statusCode());
        assertTrue(body(response).contains("given together"), body(response));
    }

    @Test
    void unknownOperation_isRejected() throws Exception {
        HttpResponse<String> response = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"nope\"}");
        assertEquals(400, response.statusCode());
        assertTrue(body(response).contains("Unknown operation"), body(response));
    }

    // ------------------------------------------- security confirmation

    @Test
    void generationWithoutConfirmation_isRejected() throws Exception {
        initRepository(true);
        HttpResponse<String> response = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"generate\"}");
        assertEquals(400, response.statusCode());
        assertTrue(body(response).contains("confirmation is required"), body(response));
    }

    @Test
    void fullWorkflowWithoutConfirmation_isRejected() throws Exception {
        initRepository(true);
        HttpResponse<String> response = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"full\"}");
        assertEquals(400, response.statusCode());
        assertTrue(body(response).contains("confirmation is required"), body(response));
    }

    // --------------------------------------------- duplicate execution

    @Test
    void aSecondWorkflowIsRejectedWhileOneIsRunning() throws Exception {
        initRepository(true);
        String body = "{\"url\":\"" + repoUrl() + "\",\"operation\":\"analyze\"}";

        HttpResponse<String> first = post("/api/analyze", body);
        assertEquals(202, first.statusCode(), body(first));
        String jobId = Json.getString(Json.parseObject(first.body()), "jobId");
        assertNotNull(jobId);

        // The first job (clone + analyse) is still running, so the server must
        // refuse a concurrent run.
        HttpResponse<String> second = post("/api/analyze", body);
        assertEquals(409, second.statusCode(),
                "A duplicate workflow must be refused while one is running: " + body(second));

        awaitCompletion(jobId);
    }

    // ------------------------------------- analyse returns the engine result

    @Test
    void analyzeOperation_completesAndReturnsTheEngineResult() throws Exception {
        initRepository(true);

        HttpResponse<String> started = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"analyze\"}");
        assertEquals(202, started.statusCode(), body(started));
        String jobId = Json.getString(Json.parseObject(started.body()), "jobId");

        Map<String, Object> status = awaitCompletion(jobId);
        assertEquals("done", status.get("state"));

        Map<String, Object> result = asObject(status.get("result"));
        assertNotNull(result);

        // The workflow completed; no tests were requested, so execution did not run.
        assertEquals("COMPLETED", result.get("workflowStatus"));
        assertEquals("NOT_EXECUTED", result.get("testExecutionStatus"));

        // Repository metadata is present, as the dashboard displays it.
        Map<String, Object> repository = asObject(result.get("repository"));
        assertNotNull(repository.get("name"));
        assertEquals(repoDir.getFileName().toString(), repository.get("name"));
        assertNotNull(repository.get("baseRevision"));
        assertNotNull(repository.get("targetRevision"));

        // Regression detection is not evaluated because execution never ran.
        Map<String, Object> regression = asObject(result.get("regressionDetection"));
        assertEquals("NOT_EVALUATED", regression.get("status"));

        // The stage timeline the UI renders is populated from real progress.
        @SuppressWarnings("unchecked")
        java.util.List<Object> stages = (java.util.List<Object>) status.get("stages");
        assertNotNull(stages);
        assertTrue(stages.contains("cloning"), "stages: " + stages);
        assertTrue(stages.contains("analyzing-changes"), "stages: " + stages);
    }

    // ------------------------------------ threshold reclassification (no rerun)

    @Test
    void reclassify_updatesTheThresholdOnAFinishedJobWithoutRerunning() throws Exception {
        initRepository(true);
        HttpResponse<String> started = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"analyze\"}");
        String jobId = Json.getString(Json.parseObject(started.body()), "jobId");
        awaitCompletion(jobId);

        HttpResponse<String> response = post("/api/reclassify",
                "{\"jobId\":\"" + jobId + "\",\"threshold\":100}");
        assertEquals(200, response.statusCode(), body(response));

        Map<String, Object> payload = Json.parseObject(response.body());
        assertEquals(100.0, ((Number) payload.get("thresholdPercent")).doubleValue(), 1e-9);
        Map<String, Object> regression = asObject(payload.get("regressionDetection"));
        assertEquals(100.0, ((Number) regression.get("thresholdPercent")).doubleValue(), 1e-9);
    }

    @Test
    void reclassifyForAnUnknownJob_isRejected() throws Exception {
        HttpResponse<String> response = post("/api/reclassify",
                "{\"jobId\":\"missing\",\"threshold\":90}");
        assertEquals(404, response.statusCode());
    }

    // ------------------------------------------------------- log endpoint

    @Test
    void logsEndpoint_returnsTheReportAndStageArtifacts() throws Exception {
        initRepository(true);
        HttpResponse<String> started = post("/api/analyze",
                "{\"url\":\"" + repoUrl() + "\",\"operation\":\"analyze\"}");
        String jobId = Json.getString(Json.parseObject(started.body()), "jobId");
        awaitCompletion(jobId);

        HttpResponse<String> response = get("/api/logs?id=" + jobId);
        assertEquals(200, response.statusCode(), body(response));
        assertTrue(body(response).contains("CHANGE-SENSITIVE REGRESSION TESTING REPORT"), body(response));
    }

    // ------------------------------------------------------------- helpers

    private String repoUrl() {
        return repoDir.toUri().toString();
    }

    private static String body(HttpResponse<String> response) {
        return response.body();
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path)).GET().build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private Map<String, Object> awaitCompletion(String jobId) throws Exception {
        long deadline = System.currentTimeMillis() + 120_000;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = get("/api/status?id=" + jobId);
            assertEquals(200, response.statusCode(), response.body());
            Map<String, Object> status = Json.parseObject(response.body());
            if (!"running".equals(status.get("state"))) {
                return status;
            }
            Thread.sleep(100);
        }
        fail("The workflow did not finish within the time limit.");
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        return (Map<String, Object>) value;
    }

    /**
     * Builds a single-module Maven repository with a Java source and its test.
     * When {@code twoCommits} is true a second commit modifies the source so
     * there is a real change set to compare.
     */
    private void initRepository(boolean twoCommits) throws Exception {
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            write("pom.xml", POM);
            write("src/main/java/demo/Calculator.java", CALC_V1);
            write("src/test/java/demo/CalculatorTest.java", CALC_TEST);
            git.add().addFilepattern(".").call();
            commit(git, "V1: Calculator with a test");

            if (!twoCommits) {
                return;
            }
            write("src/main/java/demo/Calculator.java", CALC_V2);
            git.add().addFilepattern(".").call();
            commit(git, "V2: modify Calculator.add");
        }
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = repoDir.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private String commit(Git git, String message) throws Exception {
        return git.commit()
                .setMessage(message)
                .setAuthor(IDENT)
                .setCommitter(IDENT)
                .setSign(false)
                .call()
                .getName();
    }
}
