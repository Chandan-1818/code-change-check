package com.analysis.tool.testgen;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Phase 8B / G5 orchestration for an INITIAL suite: discover supported methods,
 * plan cases, record the oracle in separate JVMs, and emit tests plus manifest
 * (with method hashes, so a later revision can be compared). Nothing is written
 * to disk here; use GeneratedTestWriter. For a later revision use
 * IncrementalGenerator.
 */
public class TestGenerator {

    public TestEmitter.Result generate(List<String> sources, String project, String revision)
            throws IOException, InterruptedException {
        return generate(sources, project, revision, "");
    }

    /**
     * Same as {@link #generate(List, String, String)}, but the target project's
     * resolved Maven classpath is handed to the oracle capture, so production
     * sources that use third-party libraries (Spring, Hibernate, ...) can be
     * compiled and executed. Pass an empty classpath for a JDK-only project.
     */
    public TestEmitter.Result generate(List<String> sources, String project, String revision,
                                       String projectClasspath) throws IOException, InterruptedException {
        return generate(sources, project, revision, projectClasspath, null);
    }

    /**
     * Same as the 4-argument form, but the emitted suite is restricted to the
     * given target classes (by simple name). A null set keeps the unrestricted
     * behaviour (every production class is characterised); a non-null set,
     * including an empty one, restricts emission to exactly those classes, so a
     * run that touched no class generates nothing rather than characterising
     * the whole codebase.
     *
     * <p>Every source is still compiled and executed for the oracle capture, so
     * a scoped class that references an unscoped project class still resolves;
     * only the emitted tests (and the counts and manifest they drive) are
     * limited. This is how the live workflow generates tests for the classes a
     * change actually touches, instead of characterising unrelated production
     * code.
     */
    public TestEmitter.Result generate(List<String> sources, String project, String revision,
                                       String projectClasspath, Set<String> includedClassNames)
            throws IOException, InterruptedException {
        List<DiscoveredMethod> discovered = new TargetDiscoverer().discover(sources);
        List<OracleCase> cases = new CasePlanner().plan(sources);
        List<OracleOutcome> outcomes = new OracleCapture().capture(sources, cases, projectClasspath);
        Map<String, String> hashes = new MethodHasher().hash(sources);

        if (includedClassNames != null) {
            discovered = restrictDiscovered(discovered, includedClassNames);
            List<OracleCase> scopedCases = new ArrayList<>();
            List<OracleOutcome> scopedOutcomes = new ArrayList<>();
            for (int i = 0; i < cases.size(); i++) {
                if (includedClassNames.contains(cases.get(i).getClassName())) {
                    scopedCases.add(cases.get(i));
                    scopedOutcomes.add(outcomes.get(i));
                }
            }
            cases = scopedCases;
            outcomes = scopedOutcomes;
        }

        return new TestEmitter().emit(project, revision, discovered, cases, outcomes,
                hashes, null, Collections.<String[]>emptyList());
    }

    private static List<DiscoveredMethod> restrictDiscovered(List<DiscoveredMethod> discovered,
                                                             Set<String> includedClassNames) {
        List<DiscoveredMethod> scoped = new ArrayList<>();
        for (DiscoveredMethod method : discovered) {
            if (includedClassNames.contains(method.getClassName())) {
                scoped.add(method);
            }
        }
        return scoped;
    }
}
