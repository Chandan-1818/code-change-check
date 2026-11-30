package com.analysis.tool.impact;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import com.analysis.tool.graph.DependencyGraph;
import com.analysis.tool.graph.MemberId;
import com.analysis.tool.graph.MethodNode;
import com.analysis.tool.graph.TypeIndex;

/**
 * Performs reverse BFS over a DependencyGraph to find every method
 * impacted, directly or transitively, by a set of changed methods.
 *
 * Two entry points:
 * - analyzeImpact(graph, changedMethodNames[, maxDepth]) matches by method
 *   name and, at each hop, by the resolved declaring class of the changed
 *   node (see below). The name match is kept for a node whose class is
 *   UNKNOWN, because callee class names are frequently unresolved (no Symbol
 *   Solver configured): a node like UNKNOWN.compute (an unresolved callee
 *   reference) and the real Calculator.compute node would otherwise be
 *   treated as unrelated, silently truncating multi-hop chains.
 *
 * - analyzeImpact(graph, changedMembers, maxDepth) takes MemberIds, so the
 *   changed member's class AND arity are known, which additionally narrows
 *   the FIRST hop by call-site arity/argument types. This stops a change to
 *   one overload from selecting tests that only call a different-arity or
 *   different-typed overload.
 *
 * Class scoping (T1, every hop). When the current node's declaring class is
 * known, the reverse hop keeps only callers whose edge callee class is that
 * class, one of its supertypes that declares the method (a call through a
 * supertype/interface reference may dispatch to an override), or the
 * unresolved UNKNOWN class. A caller that provably targets a DIFFERENT
 * declared class is therefore dropped, so several classes that declare a
 * method of the same name no longer collide. Unresolved edges are always
 * kept, so recall is never reduced by this narrowing.
 *
 * Cycle-safe: a visited-set prevents infinite loops and re-processing of
 * already-impacted nodes, so traversal always terminates. The changed seeds
 * are pre-marked visited, so a method can never be counted as impacted by its
 * own change, even through a self-call or a cycle.
 *
 * Direction: edges are caller -> callee ("the caller depends on the callee"),
 * so impact runs along the REVERSE edges (callers) from the changed method.
 *
 * Depth is unlimited by default (D-04): the whole reverse-reachable set is
 * returned. A caller may instead request a maximum depth; when such a limit
 * is reached before the reachable set is exhausted, the result is flagged as
 * truncated so it is never mistaken for a complete answer.
 */
public class ImpactAnalyzer {

    /** Sentinel depth meaning "no limit"; the default for all callers. */
    public static final int UNLIMITED_DEPTH = -1;

    public ImpactSet analyzeImpact(DependencyGraph graph, Set<String> changedMethodNames) {
        return analyzeImpact(graph, changedMethodNames, UNLIMITED_DEPTH);
    }

    /**
     * Reverse BFS with an explicit depth limit, matching by method name at
     * every hop.
     *
     * @param maxDepth {@link #UNLIMITED_DEPTH} (-1) for unlimited traversal, or a
     *                 positive integer for the maximum number of hops. Zero and
     *                 any other negative value are invalid configurations.
     */
    public ImpactSet analyzeImpact(
            DependencyGraph graph,
            Set<String> changedMethodNames,
            int maxDepth) {

        validateDepth(maxDepth);

        Set<MethodNode> seeds = new HashSet<>();
        for (MethodNode node : graph.getAllNodes()) {
            if (changedMethodNames.contains(node.getMethodName())) {
                seeds.add(node);
            }
        }
        return analyze(graph, seeds, Collections.<MethodNode, Integer>emptyMap(),
                Collections.<MethodNode, List<String>>emptyMap(), maxDepth);
    }

    /**
     * Reverse BFS seeded from MemberIds. The changed member's arity is used
     * to narrow the FIRST hop only (see the class comment); members with
     * arity {@link MemberId#UNKNOWN_ARITY} are matched by name, exactly like
     * the name-based entry point.
     *
     * Named distinctly (not an overload of the Set&lt;String&gt; form) because
     * both would erase to the same signature.
     */
    public ImpactSet analyzeMemberImpact(
            DependencyGraph graph,
            Set<MemberId> changedMembers,
            int maxDepth) {

        validateDepth(maxDepth);

        Set<MethodNode> seeds = new HashSet<>();
        Map<MethodNode, Integer> seedArities = new HashMap<>();
        Map<MethodNode, List<String>> seedParameterTypes = new HashMap<>();

        for (MemberId member : changedMembers) {
            Set<MethodNode> matches = matchNodes(graph, member);
            for (MethodNode node : matches) {
                seeds.add(node);
                int arity = member.getArity();
                Integer existing = seedArities.get(node);
                if (existing == null) {
                    seedArities.put(node, arity);
                } else if (existing != arity) {
                    // The same node stands for several members with different
                    // arities, so arity cannot narrow the first hop.
                    seedArities.put(node, MemberId.UNKNOWN_ARITY);
                }

                List<String> types = member.getParameterTypes();
                List<String> existingTypes = seedParameterTypes.get(node);
                if (existingTypes == null) {
                    seedParameterTypes.put(node, types);
                } else if (!existingTypes.equals(types)) {
                    // The node stands for members with different parameter
                    // types, so type information cannot narrow the first hop.
                    seedParameterTypes.put(node, Collections.<String>emptyList());
                }
            }
        }

        return analyze(graph, seeds, seedArities, seedParameterTypes, maxDepth);
    }

    private void validateDepth(int maxDepth) {
        if (maxDepth == 0 || maxDepth < UNLIMITED_DEPTH) {
            throw new IllegalArgumentException(
                    "maxDepth must be -1 (unlimited) or a positive integer, but was " + maxDepth);
        }
    }

    /**
     * Finds the graph nodes a member refers to. Matching is staged, most specific
     * first, and each stage falls back to the next (conservative) one when it is
     * empty:
     *
     * <ol>
     *   <li>signature match - same class, same package (when both are known) and
     *       parameter types that are possibly compatible. This is what keeps a
     *       change to {@code calculate(int)} from also marking
     *       {@code calculate(String)} as changed;</li>
     *   <li>class match - same declaring class, ignoring signature;</li>
     *   <li>name-only match - the historical behaviour.</li>
     * </ol>
     *
     * The package check is applied only when both sides carry one: an unknown
     * package never excludes a node, so recall is not reduced.
     */
    private Set<MethodNode> matchNodes(DependencyGraph graph, MemberId member) {
        Set<MethodNode> byName = new LinkedHashSet<>();
        Set<MethodNode> byClass = new LinkedHashSet<>();
        Set<MethodNode> bySignature = new LinkedHashSet<>();

        for (MethodNode node : graph.getAllNodes()) {
            if (!node.getMethodName().equals(member.getMemberName())) {
                continue;
            }
            byName.add(node);
            if (!node.getClassName().equals(member.getClassName())) {
                continue;
            }
            byClass.add(node);
            if (signatureMatches(node, member)) {
                bySignature.add(node);
            }
        }
        if (!bySignature.isEmpty()) {
            return bySignature;
        }
        if (!byClass.isEmpty()) {
            return byClass;
        }
        return byName;
    }

    /**
     * True when a graph node's known package and parameter types are compatible
     * with the member's. Every unknown dimension is compatible with anything, so
     * this can only exclude a node that provably has a different package or a
     * disjoint parameter-type category.
     */
    private static boolean signatureMatches(MethodNode node, MemberId member) {
        if (member.getPackageName() != null && node.getPackageName() != null
                && !member.getPackageName().equals(node.getPackageName())) {
            return false;
        }
        if (!node.hasParameterTypes() || !member.hasParameterTypes()) {
            return true;
        }
        List<String> nodeTypes = node.getParameterTypes();
        List<String> memberTypes = member.getParameterTypes();
        if (nodeTypes.size() != memberTypes.size()) {
            return false;
        }
        for (int i = 0; i < nodeTypes.size(); i++) {
            // Both sides are DECLARED canonical types here, so the package-aware
            // check is used: two same-simple-name reference types from different
            // packages are NOT compatible (TASK 3).
            if (!MemberId.sameOrCompatibleType(memberTypes.get(i), nodeTypes.get(i))) {
                return false;
            }
        }
        return true;
    }

    private ImpactSet analyze(
            DependencyGraph graph,
            Set<MethodNode> seeds,
            Map<MethodNode, Integer> seedArities,
            Map<MethodNode, List<String>> seedParameterTypes,
            int maxDepth) {

        Set<MethodNode> changedNodes = new HashSet<>(seeds);
        Set<MethodNode> directlyImpacted = new HashSet<>();
        Map<MethodNode, Integer> transitivelyImpacted = new HashMap<>();

        Set<MethodNode> visited = new HashSet<>(seeds);
        Queue<MethodNode> queue = new LinkedList<>(seeds);
        // Records, for each reached caller, the node it calls towards the
        // change (H7 explanation chain). The first parent found wins, which is
        // the shortest path because the traversal is breadth-first.
        Map<MethodNode, MethodNode> parents = new HashMap<>();

        int depth = 0;
        while (!queue.isEmpty() && (maxDepth < 0 || depth < maxDepth)) {
            depth++;
            int levelSize = queue.size();
            for (int i = 0; i < levelSize; i++) {
                MethodNode current = queue.poll();
                for (MethodNode caller : callersOf(graph, current, depth, seedArities, seedParameterTypes)) {
                    if (!visited.contains(caller)) {
                        visited.add(caller);
                        parents.put(caller, current);
                        if (depth == 1) {
                            directlyImpacted.add(caller);
                        } else {
                            transitivelyImpacted.put(caller, depth);
                        }
                        queue.add(caller);
                    }
                }
            }
        }

        // If the loop stopped because the depth limit was reached while the
        // frontier still holds nodes, those nodes are impacted but their own
        // callers were never explored. Truncation is reported only when such
        // an unexplored caller actually exists, so the flag never fires when
        // the reachable set was in fact complete.
        // (Unlimited traversal drains the queue, so it never truncates.)
        boolean truncated = maxDepth > 0 && depth >= maxDepth && hasUnexploredCaller(graph, queue, visited);

        return new ImpactSet(changedNodes, directlyImpacted, transitivelyImpacted, truncated, parents);
    }

    private Set<MethodNode> callersOf(
            DependencyGraph graph,
            MethodNode current,
            int depth,
            Map<MethodNode, Integer> seedArities,
            Map<MethodNode, List<String>> seedParameterTypes) {

        String className = current.getClassName();
        String methodName = current.getMethodName();

        Integer arity;
        List<String> declaredTypes;
        if (depth == 1) {
            // The seed's signature comes from the changed MemberId: its own node
            // may be a call-site node whose "types" are inferred arguments.
            declaredTypes = seedParameterTypes.get(current);
            arity = seedArities.get(current);
            // TASK 4: the changed member is itself the declaration, so if its
            // last parameter is an array/varargs the call-site arity is NOT a
            // sound filter - a varargs call site may pass any number of
            // arguments (e.g. f(int...) called as f(1,2,3)). Arity narrowing is
            // therefore dropped for such a seed, mirroring the beyond-first-hop
            // rule, so those call sites are not wrongly excluded.
            if (declaredTypes != null && lastParameterIsArrayLike(declaredTypes)) {
                arity = null;
            }
        } else if (current.hasParameterTypes()) {
            // TASK 4: beyond the first hop every node is a known declaration, so
            // its own signature is available and is used to preserve overload
            // identity through the chain - a change reached via A.a() must not
            // also implicate the callers of an unrelated overload A.a(int).
            // Arity is a safe filter only when the member cannot be varargs: a
            // trailing "T[]" is indistinguishable from "T..." and a varargs
            // call site passes a variable number of arguments, so arity
            // narrowing is dropped then (the type filter still applies, and
            // stays conservative).
            declaredTypes = current.getParameterTypes();
            arity = lastParameterIsArrayLike(declaredTypes) ? null : declaredTypes.size();
        } else {
            arity = null;
            declaredTypes = null;
        }

        // A constructor's class is resolved ("new X(...)"), so it must be
        // matched by class, not by the "<init>" name shared by every class.
        // TASK 4: when the changed constructor's declared parameter types are
        // known, narrowing also uses them, so A(int) and A(String) callers are
        // kept apart (previously only arity was used, over-selecting the other
        // same-arity overload). Package-awareness is preserved in both forms.
        if (MemberId.CONSTRUCTOR_NAME.equals(methodName)
                && !DependencyGraph.UNKNOWN_CLASS.equals(className)) {
            int ctorArity = arity == null ? MemberId.UNKNOWN_ARITY : arity;
            if (declaredTypes != null && !declaredTypes.isEmpty()) {
                return graph.getConstructorCallersByTypes(
                        className, current.getPackageName(), ctorArity, declaredTypes);
            }
            return graph.getConstructorCallers(
                    className, current.getPackageName(), ctorArity);
        }

        // A known declaring class enables class- and hierarchy-scoped matching
        // at EVERY hop (not only the first): a change to C.m reaches callers of
        // C.m, of C's supertypes that declare m (a call through a supertype or
        // interface reference may dispatch to C.m), and of the unresolved
        // UNKNOWN.m. An unknown class keeps the historical name-based matching,
        // because no narrower information is available.
        Set<String> acceptableClasses = acceptableClasses(graph, current);

        if (acceptableClasses == null) {
            if (arity != null && arity >= 0) {
                if (declaredTypes != null && !declaredTypes.isEmpty()) {
                    // Same-arity overloads: narrow by the changed member's
                    // declared parameter types (M1).
                    return graph.getCallersByMethodNameAndTypes(methodName, arity, declaredTypes);
                }
                return graph.getCallersByMethodNameAndArity(methodName, arity);
            }
            return graph.getCallersByMethodName(methodName);
        }

        int narrowArity = arity != null && arity >= 0 ? arity : MemberId.UNKNOWN_ARITY;
        List<String> narrowTypes = declaredTypes == null
                ? Collections.<String>emptyList() : declaredTypes;
        return graph.getCallersScoped(methodName, narrowArity, narrowTypes, acceptableClasses);
    }

    /**
     * The declaring classes a caller of {@code current} may legitimately belong
     * to, or null when {@code current}'s class is unresolved (UNKNOWN) and
     * matching must stay name-based. The set is the class itself, its transitive
     * supertypes that declare the method, and the unresolved UNKNOWN class.
     *
     * Keeping UNKNOWN is deliberate and conservative: a receiver whose type is
     * not in the analysed revision may still be this class, so dropping it could
     * hide a genuinely affected caller. Only a caller that provably targets a
     * DIFFERENT declared class is removed, which is exactly the cross-class
     * collision this set exists to prevent.
     */
    private static Set<String> acceptableClasses(DependencyGraph graph, MethodNode current) {
        String className = current.getClassName();
        if (DependencyGraph.UNKNOWN_CLASS.equals(className)) {
            return null;
        }
        Set<String> classes = new LinkedHashSet<>();
        String packageName = current.getPackageName();
        String qualifiedName = current.getQualifiedClassName();
        // TASK 2: when the package is known, only the qualified name is added, so
        // a same-named type in another package is genuinely NOT acceptable. When
        // it is unknown the historical simple name is kept (conservative).
        boolean packaged = packageName != null;
        classes.add(packaged ? qualifiedName : className);
        classes.add(DependencyGraph.UNKNOWN_CLASS);
        TypeIndex typeIndex = graph.getTypeIndex();
        if (typeIndex != null) {
            if (packaged) {
                classes.addAll(typeIndex.supertypesDeclaringQualified(
                        qualifiedName, current.getMethodName()));
            } else {
                classes.addAll(typeIndex.supertypesDeclaring(
                        className, current.getMethodName()));
            }
        }
        return classes;
    }

    /**
     * True when the last declared parameter type carries an array/varargs
     * decoration, so its arity cannot be used as a narrowing filter: a varargs
     * call site may pass any number of arguments, and a varargs parameter is
     * canonically indistinguishable from an array one (TASK 4).
     */
    private static boolean lastParameterIsArrayLike(List<String> declaredTypes) {
        if (declaredTypes.isEmpty()) {
            return false;
        }
        String last = declaredTypes.get(declaredTypes.size() - 1);
        return last.endsWith("[]") || last.endsWith("...");
    }

    private boolean hasUnexploredCaller(
            DependencyGraph graph,
            Queue<MethodNode> frontier,
            Set<MethodNode> visited) {

        for (MethodNode pending : frontier) {
            for (MethodNode caller : graph.getCallersByMethodName(pending.getMethodName())) {
                if (!visited.contains(caller)) {
                    return true;
                }
            }
        }
        return false;
    }
}
