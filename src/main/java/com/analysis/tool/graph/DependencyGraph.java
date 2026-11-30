package com.analysis.tool.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Represents a method-level call graph: an edge from caller to callee
 * means the caller method contains a call to the callee method.
 *
 * Supports both forward lookup (what does this method call?) and
 * reverse lookup (what calls this method?) - the latter is required
 * for reverse-BFS transitive impact analysis.
 */
public class DependencyGraph {

    /**
     * Sentinel class name used when a callee's declaring class could not be
     * named (an unresolved/unsupported receiver). A caller whose edge points at
     * this class is still a legitimate caller of any method of that name, so
     * class-scoped lookups always keep it (conservative; never hides a change).
     */
    public static final String UNKNOWN_CLASS = "UNKNOWN";

    private final Map<MethodNode, Set<MethodNode>> callees = new HashMap<>();
    private final Map<MethodNode, Set<MethodNode>> callers = new HashMap<>();

    /**
     * Call-site arities per edge: caller -> callee -> the set of argument
     * counts seen at every call site between the two nodes. A caller that
     * invokes the same method name more than once accumulates every arity, so
     * no earlier call site is lost. {@link MemberId#UNKNOWN_ARITY} (-1) means
     * an arity that was never recorded and matches every query.
     */
    private final Map<MethodNode, Map<MethodNode, Set<Integer>>> edgeArities = new HashMap<>();

    /**
     * Call-site argument type names per edge: caller -> callee -> the set of
     * per-call-site argument type lists (M1). Each list holds the inferred
     * (simple) type of every argument, {@link MemberId#UNKNOWN_TYPE} ("?")
     * when it could not be inferred. Accumulating one list per call site means
     * a caller that invokes the same name with different argument types still
     * matches, so an incomplete or partial inference can only over-select,
     * never hide a change.
     */
    private final Map<MethodNode, Map<MethodNode, Set<List<String>>>> edgeArgTypes = new HashMap<>();

    /**
     * How the callee class of an edge was determined (M2).
     */
    public enum Resolution {
        /**
         * The declaring class was determined from source and type information
         * AND that class is declared in the analysed revision.
         */
        RESOLVED,
        /**
         * Several declared classes share the referenced simple name and the
         * package/imports do not select one of them, so the declaring class
         * cannot be confirmed. The call is kept conservatively.
         */
        AMBIGUOUS,
        /**
         * A type name was determined but it is not declared in the analysed
         * revision (an external/third-party type), or no receiver type could
         * be determined at all. The call keeps the name-based fallback.
         */
        UNKNOWN,
        /**
         * The receiver expression is a construct this analysis does not
         * support (a chained call, an array access, a nested field, a lambda),
         * so no declaring class could even be named. The call keeps the
         * name-based fallback.
         */
        UNSUPPORTED
    }

    /**
     * Revision-wide type and hierarchy information (M2), attached by
     * {@link DependencyGraphBuilder}. It is read-only metadata and is never
     * turned into edges, so it cannot enlarge the selected test set.
     */
    private TypeIndex typeIndex;

    /** Attaches the revision-wide type index used to resolve the edges (M2). */
    public void setTypeIndex(TypeIndex typeIndex) {
        this.typeIndex = typeIndex;
    }

    /**
     * TASK 4: methods that read or write a field, keyed by
     * "{@code SimpleClassName#fieldName}". The key deliberately uses the SIMPLE
     * class name (both the change detector and the builder know it), matching
     * the rest of the tool's conservative stance: two classes that share a
     * simple name in different packages collapse into one key, which can only
     * over-select, never hide a change.
     *
     * <p>Purely additive metadata: when a field changes, the methods that touch
     * it are added as extra conservative impact seeds, so a field change reaches
     * code that USES the field without calling any method of the declaring
     * class. It never removes an edge or a selection.
     */
    private final Map<String, Set<MethodNode>> fieldAccessors = new HashMap<>();

    /**
     * TASK 4: records that {@code accessor} reads or writes the field
     * {@code className#fieldName}.
     */
    public void addFieldAccess(String className, String fieldName, MethodNode accessor) {
        if (className == null || className.isEmpty()
                || fieldName == null || fieldName.isEmpty() || accessor == null) {
            return;
        }
        fieldAccessors.computeIfAbsent(className + "#" + fieldName, k -> new HashSet<>())
                .add(accessor);
    }

    /**
     * TASK 4: every recorded reader/writer of any of the given
     * "{@code ClassName#fieldName}" keys.
     */
    public Set<MethodNode> getFieldAccessors(Collection<String> fieldKeys) {
        Set<MethodNode> result = new HashSet<>();
        if (fieldKeys == null) {
            return result;
        }
        for (String key : fieldKeys) {
            result.addAll(fieldAccessors.getOrDefault(key, Collections.<MethodNode>emptySet()));
        }
        return result;
    }

    /**
     * The revision-wide type index attached when this graph was built (M2), or
     * null for a graph assembled manually. Exposes the inheritance and
     * interface relationships the edges were resolved against.
     */
    public TypeIndex getTypeIndex() {
        return typeIndex;
    }

    /**
     * Resolution state per edge: caller -> callee -> the set of states seen at
     * every call site between the two nodes (M2). Aggregated to the least
     * resolved state by {@link #getEdgeResolution}.
     */
    private final Map<MethodNode, Map<MethodNode, Set<Resolution>>> edgeResolutions =
            new HashMap<>();

    /**
     * Records that the caller method contains a call to the callee method.
     */
    public void addEdge(MethodNode caller, MethodNode callee) {
        addEdge(caller, callee, -1);
    }

    /**
     * Records that the caller method contains a call to the callee method,
     * with the number of arguments seen at that call site.
     */
    public void addEdge(MethodNode caller, MethodNode callee, int callSiteArity) {
        addEdge(caller, callee, callSiteArity, Collections.<String>emptyList());
    }

    /**
     * Records a call edge together with the inferred type of every argument at
     * the call site (M1) and an unknown resolution state (M2).
     */
    public void addEdge(MethodNode caller, MethodNode callee, int callSiteArity,
                        List<String> callSiteArgTypes) {
        addEdge(caller, callee, callSiteArity, callSiteArgTypes, Resolution.UNKNOWN);
    }

    /**
     * Records a call edge together with the inferred type of every argument at
     * the call site (M1) and how the callee class was resolved (M2). Arity,
     * argument types and resolution state are all accumulated per edge, so
     * several call sites between the same two nodes cannot erase one another.
     */
    public void addEdge(MethodNode caller, MethodNode callee, int callSiteArity,
                        List<String> callSiteArgTypes, Resolution resolution) {
        callees.computeIfAbsent(caller, k -> new HashSet<>()).add(callee);
        callers.computeIfAbsent(callee, k -> new HashSet<>()).add(caller);
        edgeArities.computeIfAbsent(caller, k -> new HashMap<>())
                .computeIfAbsent(callee, k -> new HashSet<>())
                .add(callSiteArity);
        edgeArgTypes.computeIfAbsent(caller, k -> new HashMap<>())
                .computeIfAbsent(callee, k -> new HashSet<>())
                .add(new ArrayList<>(callSiteArgTypes));
        edgeResolutions.computeIfAbsent(caller, k -> new HashMap<>())
                .computeIfAbsent(callee, k -> new HashSet<>())
                .add(resolution == null ? Resolution.UNKNOWN : resolution);
    }

    /**
     * The aggregated resolution state of one edge: RESOLVED only when every call
     * site that produced the edge was resolved, otherwise the least resolved
     * state seen (a single unresolved call site is enough to keep the edge
     * conservative).
     */
    public Resolution getEdgeResolution(MethodNode caller, MethodNode callee) {
        Set<Resolution> recorded = edgeResolutions
                .getOrDefault(caller, Collections.<MethodNode, Set<Resolution>>emptyMap())
                .getOrDefault(callee, Collections.<Resolution>emptySet());
        if (recorded.isEmpty()) {
            return Resolution.UNKNOWN;
        }
        if (recorded.size() == 1 && recorded.contains(Resolution.RESOLVED)) {
            return Resolution.RESOLVED;
        }
        if (recorded.contains(Resolution.UNKNOWN)) {
            return Resolution.UNKNOWN;
        }
        if (recorded.contains(Resolution.UNSUPPORTED)) {
            return Resolution.UNSUPPORTED;
        }
        return Resolution.AMBIGUOUS;
    }

    /**
     * Every edge whose aggregated resolution state equals {@code state}, each
     * keyed by its caller. Used to report the dependencies that could not be
     * resolved exactly (M2-D.3).
     */
    public Map<MethodNode, Set<MethodNode>> edgesWithResolution(Resolution state) {
        Map<MethodNode, Set<MethodNode>> result = new HashMap<>();
        for (MethodNode caller : edgeResolutions.keySet()) {
            for (MethodNode callee : edgeResolutions.get(caller).keySet()) {
                if (getEdgeResolution(caller, callee) == state) {
                    result.computeIfAbsent(caller, key -> new HashSet<>()).add(callee);
                }
            }
        }
        return result;
    }

    /** Recorded call-site arities for one edge (empty when none was recorded). */
    private Set<Integer> aritiesOf(MethodNode caller, MethodNode callee) {
        return edgeArities.getOrDefault(caller, Collections.<MethodNode, Set<Integer>>emptyMap())
                .getOrDefault(callee, Collections.<Integer>emptySet());
    }

    /**
     * True when an edge whose recorded arities are {@code recorded} can carry a
     * call to a member of the given arity. Unknown arities (no record, or a
     * recorded -1) match every query, so a caller is only excluded when every
     * call site it makes provably has a different arity.
     */
    private boolean arityMatches(Set<Integer> recorded, int arity) {
        if (recorded.isEmpty() || arity < 0) {
            return true;
        }
        return recorded.contains(arity) || recorded.contains(MemberId.UNKNOWN_ARITY);
    }

    /**
     * Returns the set of methods directly called by the given method.
     * Returns an empty set if the method calls nothing recorded in this graph.
     */
    public Set<MethodNode> getCallees(MethodNode method) {
        return callees.getOrDefault(method, new HashSet<>());
    }

    /**
     * Returns the set of methods that directly call the given method,
     * matched by exact MethodNode (class + method name).
     * Returns an empty set if no recorded method calls it.
     */
    public Set<MethodNode> getCallers(MethodNode method) {
        return callers.getOrDefault(method, new HashSet<>());
    }

    /**
     * Returns the set of methods that directly call ANY node whose method
     * name matches the given name, regardless of class.
     *
     * This exists because callee class names are frequently recorded as
     * "UNKNOWN" (no Symbol Solver configured), so a real method's node
     * (e.g. Calculator.compute) and its unresolved callee reference
     * (e.g. UNKNOWN.compute, recorded by a caller elsewhere) are
     * different MethodNode instances even though they refer to the same
     * method. This method bridges that gap for multi-hop traversal.
     */
    public Set<MethodNode> getCallersByMethodName(String methodName) {
        return getCallersScoped(methodName, MemberId.UNKNOWN_ARITY,
                Collections.<String>emptyList(), null);
    }

    /**
     * Returns the set of methods that directly call ANY node whose method
     * name matches the given name AND whose recorded call-site arity equals
     * the given arity.
     *
     * Used to separate overloads with different arities at the first impact
     * hop, so changing one overload does not select tests for an unrelated
     * overload with a different arity. A caller whose call-site arity is
     * unknown (-1, e.g. an edge added without an argument count) is still
     * returned, because excluding it could hide a genuinely affected test.
     */
    public Set<MethodNode> getCallersByMethodNameAndArity(String methodName, int arity) {
        return getCallersScoped(methodName, arity,
                Collections.<String>emptyList(), null);
    }

    /**
     * Returns the methods that directly call the CONSTRUCTOR of the given
     * class, optionally narrowed by call-site arity.
     *
     * Constructors must not be matched by the shared "&lt;init&gt;" name
     * across every class: unlike ordinary method callees (whose class is
     * unresolved and therefore matched, correctly, by name), a constructor
     * node's class is resolved syntactically from "new X(...)". Matching the
     * name alone would make a change to any one-argument constructor select
     * every test that constructs any OTHER class with one argument.
     *
     * Callers of the exact class are returned. Callers of the unresolved
     * "UNKNOWN.&lt;init&gt;" node (produced by super(...) invocations) are also
     * returned: this is conservative - it may over-select, but it never
     * hides a subclass constructor reached through super(...).
     *
     * @param arity the changed constructor's arity, or
     *              {@link MemberId#UNKNOWN_ARITY} (-1) to include every arity.
     */
    public Set<MethodNode> getConstructorCallers(String className, int arity) {
        return getConstructorCallers(className, null, arity);
    }

    /**
     * Package-aware form of {@link #getConstructorCallers(String, int)}: when the
     * declaring package is known, callers of a same-named constructor in another
     * package are excluded, so a change to {@code alpha.Service}'s constructor
     * does not select a caller of {@code beta.Service}'s constructor.
     */
    public Set<MethodNode> getConstructorCallers(String className, String packageName, int arity) {
        return getCallersScoped(MemberId.CONSTRUCTOR_NAME, arity,
                Collections.<String>emptyList(), constructorClasses(className, packageName));
    }

    /**
     * Returns the methods that directly call the CONSTRUCTOR of the given
     * class, narrowed by call-site arity AND (M2) by the changed constructor's
     * declared parameter types, so two constructors that share an arity but
     * differ in parameter type - e.g. {@code A(int)} and {@code A(String)} -
     * are not confused.
     *
     * The same conservative rule as {@link #getCallersByMethodNameAndTypes}
     * applies: a caller is kept unless its argument types can be proven
     * disjoint from the declared ones, and callers of the unresolved
     * "UNKNOWN.&lt;init&gt;" node are always kept.
     */
    public Set<MethodNode> getConstructorCallersByTypes(
            String className, int arity, List<String> declaredParameterTypes) {

        return getConstructorCallersByTypes(className, null, arity, declaredParameterTypes);
    }

    /**
     * Package-aware form of
     * {@link #getConstructorCallersByTypes(String, int, List)} (TASK 4): narrows
     * by call-site arity AND declared parameter types AND, when the declaring
     * package is known, keeps only callers of that exact qualified type. This
     * separates both overloaded constructors ({@code A(int)} vs
     * {@code A(String)}) and same-named constructors in different packages
     * ({@code alpha.A} vs {@code beta.A}) in a single lookup.
     */
    public Set<MethodNode> getConstructorCallersByTypes(
            String className, String packageName, int arity,
            List<String> declaredParameterTypes) {

        return getCallersScoped(MemberId.CONSTRUCTOR_NAME, arity,
                declaredParameterTypes, constructorClasses(className, packageName));
    }

    /**
     * The declaring classes a constructor caller of {@code className} may belong
     * to. When the package is known the qualified name is used, so a same-named
     * type in another package is not matched; otherwise the simple name keeps the
     * historical (conservative) behaviour. The unresolved {@link #UNKNOWN_CLASS}
     * is always included.
     */
    private static Set<String> constructorClasses(String className, String packageName) {
        Set<String> classes = new HashSet<>();
        if (packageName != null && !packageName.isEmpty()) {
            classes.add(packageName + "." + className);
        } else {
            classes.add(className);
        }
        classes.add(UNKNOWN_CLASS);
        return classes;
    }

    /**
     * Returns all methods that appear in this graph, either as a caller
     * or as a callee.
     */
    public Set<MethodNode> getAllNodes() {
        Set<MethodNode> allNodes = new HashSet<>();
        allNodes.addAll(callees.keySet());
        allNodes.addAll(callers.keySet());
        return allNodes;
    }

    /**
     * Returns the callers of any node named {@code methodName} whose call-site
     * arity matches AND whose inferred call-site argument types are possibly
     * compatible (M1) with the changed member's declared parameter types.
     *
     * A caller is kept whenever its argument types cannot be proven disjoint
     * from the declared ones (an unknown argument is always compatible), so
     * this can only remove a caller that provably cannot invoke the changed
     * overload - recall is never reduced by type narrowing.
     */
    public Set<MethodNode> getCallersByMethodNameAndTypes(
            String methodName, int arity, List<String> declaredParameterTypes) {

        return getCallersScoped(methodName, arity, declaredParameterTypes, null);
    }

    /**
     * Returns the methods that directly call ANY node whose method name and
     * call-site arity/argument types are compatible with the query, optionally
     * restricted to a set of acceptable declaring classes (M2, hierarchy-aware).
     *
     * Class scoping is the mechanism that stops several classes that declare a
     * method of the same name from colliding: when the changed member's class is
     * known, the caller lookup keeps only edges whose callee class is one of
     * {@code acceptableClasses} - the changed class itself, its supertypes that
     * declare the method (a call through a supertype reference may dispatch to an
     * override), and the unresolved {@link #UNKNOWN_CLASS} (a receiver whose type
     * is not in the revision). Passing {@code null} keeps every class (the
     * historical name-based behaviour), which is what an UNKNOWN changed class
     * uses.
     *
     * @param arity                  the changed member's arity, or
     *                               {@link MemberId#UNKNOWN_ARITY} to not narrow.
     * @param declaredParameterTypes the changed member's declared parameter
     *                               types, or an empty list to not narrow.
     * @param acceptableClasses      the declared classes a matching callee node
     *                               may belong to, or {@code null} for any class.
     */
    public Set<MethodNode> getCallersScoped(
            String methodName, int arity, List<String> declaredParameterTypes,
            Set<String> acceptableClasses) {

        Set<MethodNode> result = new HashSet<>();
        if (methodName == null) {
            return result;
        }
        for (MethodNode node : getAllNodes()) {
            if (!node.getMethodName().equals(methodName)) {
                continue;
            }
            // TASK 2: a class filter entry is a qualified name when the changed
            // type's package is known, so a same-named type in another package is
            // matched only through its own (simple) name, which the caller adds
            // only when the package is unknown. This keeps the narrowing
            // conservative while genuinely separating packages.
            if (acceptableClasses != null
                    && !acceptableClasses.contains(node.getClassName())
                    && !acceptableClasses.contains(node.getQualifiedClassName())) {
                continue;
            }
            for (MethodNode caller : getCallers(node)) {
                if (edgeMatches(caller, node, arity, declaredParameterTypes)) {
                    result.add(caller);
                }
            }
        }
        return result;
    }

    private boolean edgeMatches(MethodNode caller, MethodNode callee, int arity,
                                List<String> declaredParameterTypes) {
        if (!arityMatches(aritiesOf(caller, callee), arity)) {
            return false;
        }
        if (declaredParameterTypes == null || declaredParameterTypes.isEmpty()) {
            return true;
        }
        Set<List<String>> recorded = edgeArgTypes
                .getOrDefault(caller, Collections.<MethodNode, Set<List<String>>>emptyMap())
                .getOrDefault(callee, Collections.<List<String>>emptySet());
        return typesMatch(recorded, declaredParameterTypes);
    }

    /**
     * True when at least one recorded call-site argument-type list is possibly
     * compatible with the changed member's declared parameter types.
     *
     * Only call sites with the same arity as the declaration carry evidence;
     * if none of them does, the edge is kept (an unknown overload cannot be
     * excluded). This guarantees type narrowing can only remove a caller that
     * provably passes incompatible arguments to a same-arity overload.
     */
    private boolean typesMatch(Set<List<String>> recorded, List<String> declared) {
        if (recorded.isEmpty()) {
            return true;
        }
        boolean sawComparable = false;
        for (List<String> argTypes : recorded) {
            if (argTypes == null || argTypes.size() != declared.size()) {
                continue;
            }
            sawComparable = true;
            boolean allCompatible = true;
            for (int i = 0; i < declared.size(); i++) {
                // Both operands are canonical spellings, so the package-aware
                // check is used: an argument whose type resolves to the same
                // simple name in a DIFFERENT package does not match (TASK 3).
                if (!MemberId.sameOrCompatibleType(declared.get(i), argTypes.get(i))) {
                    allCompatible = false;
                    break;
                }
            }
            if (allCompatible) {
                return true;
            }
        }
        return !sawComparable;
    }
}
