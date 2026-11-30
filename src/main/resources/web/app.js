/*
 * Change-Sensitive Regression Testing - local dashboard controller.
 *
 * The browser never re-implements any analysis: every operation is executed by
 * the Java engine through the local API, and this script only renders what the
 * engine reports. Progress stages are shown exactly as the engine emits them;
 * no percentage is ever computed.
 */
(function () {
  "use strict";

  // ---- Stage keys -> human labels (the engine's ProgressListener constants) ----
  var STAGE_LABELS = {
    "cloning": "Cloning repository",
    "discovering": "Discovering project structure",
    "build-system": "Detecting build system",
    "analyzing-changes": "Analyzing changes",
    "building-graph": "Building dependency graph",
    "identifying-impacted": "Identifying impacted methods",
    "selecting-tests": "Selecting regression tests",
    "generating": "Generating JUnit tests",
    "compiling": "Compiling",
    "executing": "Executing tests",
    "calculating-results": "Calculating results",
    "preparing-report": "Preparing report",
    "done": "Done"
  };

  var OPERATION_LABELS = {
    "analyze": "Analyze Changes",
    "select": "Analyze & Select Regression Tests",
    "generate": "Generate JUnit Tests",
    "full": "Full Regression Workflow"
  };

  // Operations that run repository build scripts / tests and therefore need
  // explicit confirmation (mirrors the server's requiresConfirmation()).
  var NEEDS_CONFIRM = { "generate": true, "full": true };

  var state = {
    jobId: null,
    pollTimer: null,
    running: false,
    pendingOperation: null,
    lastStageCount: 0,
    result: null,
    report: "",
    executionLog: null,
    threshold: 90,
    viewerTab: "report"
  };

  // ------------------------------ tiny helpers ------------------------------
  function $(id) { return document.getElementById(id); }

  function esc(value) {
    if (value === null || value === undefined) { return ""; }
    return String(value)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  function num(value, fallback) {
    return (typeof value === "number" && isFinite(value)) ? value : (fallback === undefined ? 0 : fallback);
  }

  function pct(value) {
    if (typeof value !== "number" || !isFinite(value)) { return "N/A"; }
    return (Math.round(value * 10) / 10) + "%";
  }

  function seconds(ms) {
    var n = num(ms, -1);
    if (n < 0) { return "N/A"; }
    return (Math.round(n / 100) / 10) + "s";
  }

  function show(el) { if (el) { el.classList.remove("hidden"); } }
  function hide(el) { if (el) { el.classList.add("hidden"); } }
  function setHtml(el, html) { if (el) { el.innerHTML = html; } }
  function setText(el, text) { if (el) { el.textContent = text; } }

  // ------------------------------ API calls ---------------------------------
  function postJson(path, body) {
    return fetch(path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body)
    }).then(function (response) {
      return response.json().catch(function () { return {}; }).then(function (data) {
        return { ok: response.ok, status: response.status, data: data };
      });
    });
  }

  function getJson(path) {
    return fetch(path).then(function (response) {
      return response.json().catch(function () { return {}; }).then(function (data) {
        return { ok: response.ok, status: response.status, data: data };
      });
    });
  }

  // ------------------------------ setup UI ----------------------------------
  function showSetupError(message) {
    var box = $("setup-error");
    if (!message) { hide(box); setText(box, ""); return; }
    setText(box, message);
    show(box);
  }

  function setOperationsEnabled(enabled) {
    var buttons = document.querySelectorAll(".op-btn");
    for (var i = 0; i < buttons.length; i++) { buttons[i].disabled = !enabled; }
  }

  function readThresholdInputs() {
    var run = parseInt($("threshold-run").value, 10);
    if (isNaN(run)) { run = 90; }
    return clampThreshold(run);
  }

  function clampThreshold(value) {
    if (isNaN(value)) { return 90; }
    return Math.max(50, Math.min(100, value));
  }

  // ----------------------------- run operation ------------------------------
  function requestOperation(operation) {
    if (state.running) { return; }
    var url = $("repo-url").value.trim();
    if (!url) { showSetupError("Enter a Git repository URL."); return; }
    var base = $("base-rev").value.trim();
    var target = $("target-rev").value.trim();
    if ((base && !target) || (!base && target)) {
      showSetupError("Base and target revisions must be given together (or both left blank).");
      return;
    }
    showSetupError("");
    if (NEEDS_CONFIRM[operation]) {
      state.pendingOperation = operation;
      openConfirm(operation);
      return;
    }
    startOperation(operation, false);
  }

  function startOperation(operation, confirm) {
    var payload = {
      url: $("repo-url").value.trim(),
      operation: operation,
      base: $("base-rev").value.trim(),
      target: $("target-rev").value.trim(),
      threshold: readThresholdInputs(),
      confirm: !!confirm
    };

    state.running = true;
    setOperationsEnabled(false);
    resetProgress();
    hide($("results-region"));
    show($("progress-card"));
    setText($("progress-subtitle"), OPERATION_LABELS[operation] || operation);
    setText($("progress-message"), "Starting workflow...");
    document.getElementById("progress-card").scrollIntoView({ behavior: "smooth", block: "start" });

    postJson("/api/analyze", payload).then(function (response) {
      if (!response.ok) {
        state.running = false;
        setOperationsEnabled(true);
        hide($("progress-card"));
        showSetupError(response.data.error || ("Request failed (" + response.status + ")."));
        return;
      }
      state.jobId = response.data.jobId;
      state.lastStageCount = 0;
      state.threshold = payload.threshold;
      syncThresholdInputs(payload.threshold);
      poll();
      state.pollTimer = window.setInterval(poll, 1000);
    }).catch(function (error) {
      state.running = false;
      setOperationsEnabled(true);
      hide($("progress-card"));
      showSetupError("Could not reach the local server: " + error.message);
    });
  }

  function resetProgress() {
    setHtml($("stage-timeline"), "");
    state.lastStageCount = 0;
  }

  function poll() {
    if (!state.jobId) { return; }
    getJson("/api/status?id=" + encodeURIComponent(state.jobId)).then(function (response) {
      if (!response.ok) { return; }
      var status = response.data;
      renderStages(status.stages || [], status.state);
      if (status.message) { setText($("progress-message"), status.message); }

      if (status.state === "done" || status.state === "error") {
        stopPolling();
        state.running = false;
        setOperationsEnabled(true);
        if (status.result) {
          state.result = status.result;
          renderResults(status);
          loadLogs();
        } else {
          hide($("progress-card"));
          showSetupError(status.error || "The workflow ended without a result.");
        }
      }
    }).catch(function () { /* transient: keep polling */ });
  }

  function stopPolling() {
    if (state.pollTimer) { window.clearInterval(state.pollTimer); state.pollTimer = null; }
  }

  function renderStages(stages, jobState) {
    var list = $("stage-timeline");
    for (var i = state.lastStageCount; i < stages.length; i++) {
      var key = stages[i];
      var label = STAGE_LABELS[key] || key;
      var li = document.createElement("li");
      var isLast = (i === stages.length - 1) && jobState === "running";
      li.className = isLast ? "current" : "";
      li.innerHTML = '<span class="stage-icon">' + (isLast ? "&#9679;" : "&#10003;") + "</span><span>" + esc(label) + "</span>";
      list.appendChild(li);
    }
    // Update the last marker if it is no longer the running stage.
    state.lastStageCount = stages.length;
    var items = list.children;
    for (var j = 0; j < items.length; j++) {
      var current = (j === items.length - 1) && jobState === "running";
      items[j].className = current ? "current" : "";
      var icon = items[j].querySelector(".stage-icon");
      if (icon) { icon.innerHTML = current ? "&#9679;" : "&#10003;"; }
    }
  }

  // ------------------------------ results -----------------------------------
  function renderResults(status) {
    var r = status.result;
    state.result = r;
    syncThresholdInputs(num(r.thresholdPercent, state.threshold));
    setText($("summary-operation"), OPERATION_LABELS[status.operation] || status.operation || "");
    renderSummary(r);
    renderMetrics(r);
    renderRepository(r);
    renderChanges(r);
    renderSelection(r);
    renderGeneration(r);
    renderExecution(r);
    renderThresholdSection(r);
    show($("results-region"));
    $("summary-card").scrollIntoView({ behavior: "smooth", block: "start" });
  }

  function badgeFor(text, className) {
    return '<span class="badge ' + className + '">' + esc(text) + "</span>";
  }

  function workflowBadge(status) {
    var cls = status === "COMPLETED" ? "ok" : (status === "ABORTED" ? "warn" : "danger");
    return badgeFor(status, cls);
  }

  function testStatusBadge(status) {
    var cls = "neutral";
    if (status === "PASSED") { cls = "ok"; }
    else if (status === "FAILURES_DETECTED" || status === "TEST_ERRORS") { cls = "warn"; }
    else if (status === "BUILD_OR_COMPILATION_ERROR") { cls = "danger"; }
    return badgeFor(status, cls);
  }

  function regressionBadge(status) {
    var cls = status === "SUCCESS" ? "ok" : (status === "BELOW_THRESHOLD" ? "danger" : "neutral");
    var label = "REGRESSION DETECTION: " + (status === "BELOW_THRESHOLD" ? "BELOW THRESHOLD"
      : (status === "NOT_EVALUATED" ? "NOT EVALUATED" : status));
    return badgeFor(label, cls);
  }

  function fdrText(rd) {
    if (!rd) { return "N/A"; }
    if (rd.notApplicable) { return "N/A"; }
    if (rd.fdrPercent === null || rd.fdrPercent === undefined) { return "N/A"; }
    return pct(rd.fdrPercent);
  }

  function summaryItem(key, value) {
    return '<div class="summary-item"><span class="k">' + esc(key) + '</span><span class="v">' + value + "</span></div>";
  }

  function renderSummary(r) {
    var rd = r.regressionDetection || {};
    var sel = r.testSelection || {};
    var exec = r.testExecution || {};
    var full = exec.fullSuite || {};
    var selected = exec.selectedSuite || {};
    var selectedTests = num(sel.selectedTests);
    var totalExisting = num(sel.totalExistingTests);

    var html = "";
    html += summaryItem("Workflow status", workflowBadge(r.workflowStatus));
    html += summaryItem("Regression detection", regressionBadge(rd.status));
    html += summaryItem("Failure Detection Rate", esc(fdrText(rd)));
    html += summaryItem("Required threshold", esc(pct(rd.thresholdPercent)));
    html += summaryItem("Repository", esc((r.repository || {}).name || "\u2014"));
    html += summaryItem("Base commit", '<span class="mono">' + esc(shortRev((r.repository || {}).baseRevision)) + "</span>");
    html += summaryItem("Target commit", '<span class="mono">' + esc(shortRev((r.repository || {}).targetRevision)) + "</span>");
    html += summaryItem("Changed methods", esc(num((r.changeAnalysis || {}).changedMethods)));
    html += summaryItem("Selected tests", esc(selectedTests + " / " + totalExisting) + " <span class=\"muted\">(selected / existing)</span>");
    html += summaryItem("Test reduction", esc(pct(sel.testReductionPercent)));
    html += summaryItem("Full-suite result", suiteSummary(full));
    html += summaryItem("Selected-suite result", suiteSummary(selected));
    html += summaryItem("Missed failures", esc(num(rd.missedFailures)));
    html += summaryItem("Target test result", testStatusBadge(r.testExecutionStatus));
    html += summaryItem("Maven build status", esc(exec.mavenBuildStatus || "NOT EXECUTED"));
    setHtml($("summary-grid"), html);
  }

  function shortRev(rev) {
    if (!rev) { return "\u2014"; }
    return rev.length > 12 ? rev.substring(0, 12) : rev;
  }

  function suiteSummary(run) {
    if (!run || !run.available) { return '<span class="muted">not available</span>'; }
    var parts = [];
    parts.push("passed " + num(run.passed));
    if (num(run.failed) > 0) { parts.push("failed " + num(run.failed)); }
    if (num(run.errors) > 0) { parts.push("errors " + num(run.errors)); }
    if (num(run.skipped) > 0) { parts.push("skipped " + num(run.skipped)); }
    return esc(run.total + " tests (" + parts.join(", ") + ")");
  }

  function renderMetrics(r) {
    var rd = r.regressionDetection || {};
    var sel = r.testSelection || {};
    var html = "";
    html += '<div class="metric"><div class="m-label">A. Workflow</div><div class="m-value">' +
      workflowBadge(r.workflowStatus) + '</div><div class="m-sub">Did the pipeline run to the end?</div></div>';
    html += '<div class="metric"><div class="m-label">B. Target tests</div><div class="m-value">' +
      testStatusBadge(r.testExecutionStatus) + '</div><div class="m-sub">Outcome of the executed tests.</div></div>';
    html += '<div class="metric"><div class="m-label">C. Detection effectiveness</div><div class="m-value">' +
      esc(fdrText(rd)) + '</div><div class="m-sub">' + regressionBadge(rd.status) + '</div></div>';
    html += '<div class="metric"><div class="m-label">D. Test reduction</div><div class="m-value">' +
      esc(pct(sel.testReductionPercent)) + '</div><div class="m-sub">' +
      esc(num(sel.selectedTests) + " of " + num(sel.totalExistingTests) + " tests selected") + '</div></div>';
    setHtml($("metric-row"), html);
  }

  function renderRepository(r) {
    var repo = r.repository || {};
    var html = "";
    html += "<dt>Name</dt><dd>" + esc(repo.name || "\u2014") + "</dd>";
    html += "<dt>Branch</dt><dd>" + esc(repo.branch || "\u2014") + "</dd>";
    html += "<dt>Base revision</dt><dd class=\"mono\">" + esc(repo.baseRevision || "\u2014") + "</dd>";
    html += "<dt>Target revision</dt><dd class=\"mono\">" + esc(repo.targetRevision || "\u2014") + "</dd>";
    html += "<dt>Build system</dt><dd>" + esc(repo.buildSystem || "\u2014") + "</dd>";
    html += "<dt>Test framework</dt><dd>" + esc(repo.testFramework || "\u2014") + "</dd>";
    html += "<dt>Project structure</dt><dd>" + esc(repo.projectStructure || "\u2014") + "</dd>";
    html += "<dt>Java project</dt><dd>" + esc(repo.javaProjectDetected ? "yes" : "no") + "</dd>";
    setHtml($("repository-body"), html);
  }

  function stat(label, value) {
    return '<div class="stat"><div class="s-label">' + esc(label) + '</div><div class="s-value">' + esc(value) + "</div></div>";
  }

  function renderChanges(r) {
    var c = r.changeAnalysis || {};
    var stats = "";
    stats += stat("Changed files", c.totalChangedFiles);
    stats += stat("Added", c.addedFiles);
    stats += stat("Modified", c.modifiedFiles);
    stats += stat("Deleted", c.deletedFiles);
    stats += stat("Changed classes", c.changedClasses);
    stats += stat("Changed methods", c.changedMethods);
    stats += stat("Directly impacted", c.directlyImpactedMethods);
    stats += stat("Transitively impacted", c.transitivelyImpactedMethods);
    stats += stat("Unresolved deps", c.unresolvedDependencies);
    setHtml($("change-stats"), stats);

    var details = "";
    details += listBlock("Changed members (" + num(c.changedMethods) + ")", c.changedMemberList, false);
    details += listBlock("Directly impacted methods (" + num(c.directlyImpactedMethods) + ")", c.directlyImpactedList, false);
    details += listBlock("Transitively impacted methods (" + num(c.transitivelyImpactedMethods) + ")", c.transitivelyImpactedList, false);
    details += listBlock("Untested methods (" + listLen(c.untestedMethods) + ")", c.untestedMethods, false);
    details += listBlock("Removed methods (" + listLen(c.removedMethods) + ")", c.removedMethods, false);
    details += listBlock("Potentially broken tests (" + listLen(c.potentiallyBrokenTests) + ")", c.potentiallyBrokenTests, false);
    details += listBlock("Build/resource changes (" + listLen(c.buildOrResourceChanges) + ")", c.buildOrResourceChanges, false);
    details += listBlock("Unparsed files (" + listLen(c.unparsedFiles) + ")", c.unparsedFiles, false);
    setHtml($("change-details"), details);
  }

  function listLen(list) { return list ? list.length : 0; }

  function listBlock(title, items, open) {
    var count = listLen(items);
    var inner;
    if (!count) {
      inner = '<p class="empty">None reported.</p>';
    } else {
      inner = "<ul>";
      for (var i = 0; i < items.length; i++) { inner += "<li>" + esc(items[i]) + "</li>"; }
      inner += "</ul>";
    }
    return '<details class="list-block"' + (open ? " open" : "") + '><summary>' + esc(title) + "</summary>" +
      '<div class="list-body">' + inner + "</div></details>";
  }

  function renderSelection(r) {
    var s = r.testSelection || {};
    var stats = "";
    stats += stat("Existing tests", s.totalExistingTests);
    stats += stat("Selected tests", s.selectedTests);
    stats += stat("Excluded tests", s.excludedTests);
    stats += stat("Generated selected", s.generatedTestsSelected);
    stats += stat("Test reduction", pct(s.testReductionPercent));
    stats += stat("Confidence", s.confidence === null || s.confidence === undefined ? "N/A" : s.confidence);
    setHtml($("selection-stats"), stats);

    var lists = "";
    lists += listBlock("Selected tests (" + listLen(s.selectedList) + ")", s.selectedList, true);
    lists += listBlock("Generated tests selected (" + listLen(s.generatedSelectedList) + ")", s.generatedSelectedList, false);
    lists += listBlock("Excluded tests (" + listLen(s.excludedList) + ")", s.excludedList, false);
    if (s.truncated) {
      lists += '<p class="muted">Selection output was truncated by the engine.</p>';
    }
    setHtml($("selection-lists"), lists);
  }

  function renderGeneration(r) {
    var g = r.testGeneration || {};
    if (!g.requested) {
      setHtml($("generation-stats"), '<div class="stat"><div class="s-label">Status</div><div class="s-value">Not requested</div></div>');
      setText($("generation-summary"), "");
      return;
    }
    var stats = "";
    stats += stat("Generated classes", g.generatedClasses);
    stats += stat("Generated methods", g.generatedMethods);
    stats += stat("Compiled generated", g.compiledGeneratedTests);
    stats += stat("Executed generated", g.executedGeneratedTests);
    stats += stat("Generation failures", g.generationFailures);
    setHtml($("generation-stats"), stats);
    setText($("generation-summary"), g.summary || "");
  }

  function renderExecution(r) {
    var e = r.testExecution || {};
    var stats = "";
    stats += stat("Tests executed", e.totalTests);
    stats += stat("Passed", e.passed);
    stats += stat("Failed", e.failed);
    stats += stat("Errors", e.errors);
    stats += stat("Skipped", e.skipped);
    setHtml($("execution-stats"), stats);

    var meta = "";
    meta += "<span>Compilation: <b>" + esc(e.compilationStatus || "NOT EXECUTED") + "</b></span>";
    meta += "<span>Maven build: <b>" + esc(e.mavenBuildStatus || "NOT EXECUTED") + "</b></span>";
    meta += "<span>Duration: <b>" + esc(seconds(e.durationMillis)) + "</b></span>";
    meta += "<span>Requested: <b>" + esc(e.requested ? "yes" : "no") + "</b></span>";
    meta += "<span>Executed: <b>" + esc(e.ran ? "yes" : "no") + "</b></span>";
    if (e.timedOut) { meta += "<span><b>Timed out</b></span>"; }
    if (e.logLocation) { meta += "<span>Logs: <b class=\"mono\">" + esc(e.logLocation) + "</b></span>"; }
    setHtml($("execution-meta"), meta);

    var container = "";
    container += renderFailures("Selected-suite failures", e.failures, false);
    container += renderFailures("Full-suite failures", e.fullSuiteFailures, false);
    setHtml($("failure-container"), container);
  }

  function renderFailures(title, failures, open) {
    var list = failures || [];
    if (!list.length) {
      return listBlock(title + " (0)", [], false);
    }
    var html = '<details class="list-block"' + (open ? " open" : "") + '><summary>' + esc(title + " (" + list.length + ")") + "</summary>" +
      '<div class="list-body">';
    for (var i = 0; i < list.length; i++) {
      var f = list[i];
      var typeLabel = f.failureType ? f.failureType : f.type;
      html += '<div class="failure"><div class="failure-head">' +
        '<span class="failure-name">' + esc((f.className || "") + "#" + (f.methodName || "")) + "</span>" +
        badgeFor(f.type || "", f.type === "ERROR" ? "danger" : "warn");
      if (typeLabel && typeLabel !== f.type) {
        html += '<span class="muted">' + esc(typeLabel) + "</span>";
      }
      html += "</div>";
      if (f.message) { html += '<p class="failure-msg">' + esc(f.message) + "</p>"; }
      if (f.detail) {
        html += '<details><summary>Stack trace</summary><pre>' + esc(f.detail) + "</pre></details>";
      }
      html += "</div>";
    }
    html += "</div></details>";
    return html;
  }

  function renderThresholdSection(r) {
    var rd = r.regressionDetection || {};
    var stats = "";
    stats += stat("Current threshold", pct(rd.thresholdPercent));
    stats += stat("Failure Detection Rate", fdrText(rd));
    stats += stat("Full-suite failures", rd.fullSuiteFailures);
    stats += stat("Detected by selection", rd.detectedFailures);
    stats += stat("Missed failures", rd.missedFailures);
    setHtml($("threshold-stats"), stats);
    setText($("regression-message"), rd.message || "");
    setText($("threshold-status"), rd.status === "NOT_EVALUATED"
      ? "Not evaluated for this run." : "Recalculated without rerunning tests.");
  }

  // ------------------------------ threshold ---------------------------------
  function syncThresholdInputs(value) {
    var v = clampThreshold(Math.round(num(value, 90)));
    state.threshold = v;
    $("threshold-range").value = v;
    $("threshold-number").value = v;
  }

  function onThresholdChanged(rawValue) {
    var value = clampThreshold(parseInt(rawValue, 10));
    syncThresholdInputs(value);
    applyThreshold(value);
  }

  function applyThreshold(value) {
    if (!state.jobId || !state.result) { return; }
    postJson("/api/reclassify", { jobId: state.jobId, threshold: value }).then(function (response) {
      if (!response.ok) { return; }
      state.result.regressionDetection = response.data.regressionDetection;
      renderMetrics(state.result);
      renderSummary(state.result);
      renderThresholdSection(state.result);
    }).catch(function () { /* leave the previous classification in place */ });
  }

  // ---------------------------- logs / report -------------------------------
  function loadLogs() {
    if (!state.jobId) { return; }
    getJson("/api/logs?id=" + encodeURIComponent(state.jobId)).then(function (response) {
      if (!response.ok) { return; }
      state.report = response.data.report || "";
      state.executionLog = response.data.executionLog;
    }).catch(function () { /* viewer will show what it has */ });
  }

  function openViewer(tab) {
    state.viewerTab = tab;
    renderViewer();
    show($("viewer-modal"));
  }

  function renderViewer() {
    var tabs = document.querySelectorAll("#viewer-modal .tab");
    for (var i = 0; i < tabs.length; i++) {
      tabs[i].classList.toggle("active", tabs[i].getAttribute("data-tab") === state.viewerTab);
    }
    var body = $("viewer-body");
    if (state.viewerTab === "log") {
      setText($("viewer-title"), "Maven execution log");
      body.textContent = (state.executionLog === null || state.executionLog === undefined)
        ? "No execution log is available for this run (no tests were executed, or logs were not preserved)."
        : state.executionLog;
    } else {
      setText($("viewer-title"), "Terminal report");
      body.textContent = state.report || "No report available.";
    }
  }

  // ------------------------------- modals -----------------------------------
  function openConfirm(operation) {
    setText($("confirm-op"), "Operation: " + (OPERATION_LABELS[operation] || operation));
    $("confirm-checkbox").checked = false;
    $("confirm-accept").disabled = true;
    show($("confirm-modal"));
  }

  function closeConfirm() {
    hide($("confirm-modal"));
    state.pendingOperation = null;
  }

  // -------------------------------- init ------------------------------------
  function init() {
    var buttons = document.querySelectorAll(".op-btn");
    for (var i = 0; i < buttons.length; i++) {
      (function (button) {
        button.addEventListener("click", function () { requestOperation(button.getAttribute("data-op")); });
      })(buttons[i]);
    }

    $("threshold-range").addEventListener("input", function () { onThresholdChanged(this.value); });
    $("threshold-number").addEventListener("change", function () { onThresholdChanged(this.value); });

    $("confirm-checkbox").addEventListener("change", function () {
      $("confirm-accept").disabled = !this.checked;
    });
    $("confirm-cancel").addEventListener("click", closeConfirm);
    $("confirm-accept").addEventListener("click", function () {
      var operation = state.pendingOperation;
      var confirmed = $("confirm-checkbox").checked;
      hide($("confirm-modal"));
      state.pendingOperation = null;
      if (operation && confirmed) { startOperation(operation, true); }
    });

    $("btn-view-report").addEventListener("click", function () { openViewer("report"); });
    $("btn-view-log").addEventListener("click", function () { openViewer("log"); });
    $("viewer-close").addEventListener("click", function () { hide($("viewer-modal")); });
    var tabs = document.querySelectorAll("#viewer-modal .tab");
    for (var t = 0; t < tabs.length; t++) {
      (function (tab) {
        tab.addEventListener("click", function () {
          state.viewerTab = tab.getAttribute("data-tab");
          renderViewer();
        });
      })(tabs[t]);
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", init);
  } else {
    init();
  }
})();
