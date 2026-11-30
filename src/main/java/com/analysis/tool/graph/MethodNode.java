package com.analysis.tool.graph;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Represents a single method or constructor as a node in the dependency graph.
 *
 * <p>Identity is signature-aware: two members are the SAME node only when they
 * agree on the declaring class (simple name AND package when both are known),
 * the member name and the declared parameter types (when both are known). This
 * separates overloads that share a name - e.g. {@code f(int)}, {@code f(String)}
 * and {@code f(int,int)} are three distinct nodes - and separates classes that
 * share a simple name across packages - e.g. {@code alpha.Service} and
 * {@code beta.Service} are distinct nodes. Return type is deliberately NOT part
 * of the identity, because it cannot distinguish Java overloads.
 *
 * <p>Constructor members use the sentinel name
 * {@link MemberId#CONSTRUCTOR_NAME} ("&lt;init&gt;"), so a constructor can never
 * collide with an ordinary method of the same simple name.
 *
 * <h2>Unknown information is a wildcard (conservative)</h2>
 * A node built with the legacy 2-argument constructor carries no package and no
 * parameter types. On either dimension a node with UNKNOWN information is
 * compatible with any node of the same name, so a name-based query
 * ({@code new MethodNode("Calculator", "compute")}) still matches the fully
 * resolved graph node, while two nodes that both carry real, different
 * information stay distinct. This "query" semantics deliberately relaxes the
 * strict {@code equals} contract (a wildcard node is equal to two distinct
 * overloads that are not equal to each other); it is safe here because
 * {@link #hashCode()} is derived from the class and member name alone, so a
 * wildcard node always lands in the same hash bucket as the concrete node it is
 * meant to match.
 */
public class MethodNode {

    private final String className;
    private final String packageName;
    private final String methodName;
    private final List<String> parameterTypes;

    /**
     * Legacy name-based node: the package and the parameter types are unknown
     * and therefore match anything.
     */
    public MethodNode(String className, String methodName) {
        this(className, null, methodName, null);
    }

    /** A node whose declared parameter types are known but whose package is not. */
    public MethodNode(String className, String methodName, List<String> parameterTypes) {
        this(className, null, methodName, parameterTypes);
    }

    /**
     * A fully signature-aware node. {@code packageName} and
     * {@code parameterTypes} may be null to mean "unknown - do not narrow".
     */
    public MethodNode(String className, String packageName, String methodName,
                      List<String> parameterTypes) {
        this.className = className;
        this.packageName = normalizePackage(packageName);
        this.methodName = methodName;
        this.parameterTypes = parameterTypes == null
                ? null
                : Collections.unmodifiableList(new ArrayList<>(parameterTypes));
    }

    private static String normalizePackage(String packageName) {
        if (packageName == null) {
            return null;
        }
        String trimmed = packageName.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public String getClassName() {
        return className;
    }

    /** The declaring package, or null when it is unknown. */
    public String getPackageName() {
        return packageName;
    }

    public String getMethodName() {
        return methodName;
    }

    /**
     * The declared parameter type names in order, or an empty list when they
     * are unknown. Use {@link #hasParameterTypes()} to tell "unknown" apart from
     * "a genuinely empty parameter list".
     */
    public List<String> getParameterTypes() {
        return parameterTypes == null ? Collections.<String>emptyList() : parameterTypes;
    }

    /** True when the declared parameter types are known and usable as identity. */
    public boolean hasParameterTypes() {
        return parameterTypes != null;
    }

    /** The package-qualified class name, or the simple name when no package is known. */
    public String getQualifiedClassName() {
        return packageName == null ? className : packageName + "." + className;
    }

    /** A display identifier of the form {@code Package.Class#method(param,param)}. */
    public String toIdentifier() {
        String params = parameterTypes == null ? "?" : String.join(",", parameterTypes);
        return getQualifiedClassName() + "#" + methodName + "(" + params + ")";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MethodNode)) {
            return false;
        }
        MethodNode that = (MethodNode) o;
        return Objects.equals(methodName, that.methodName)
                && classMatches(that)
                && parameterTypesMatch(that);
    }

    private boolean classMatches(MethodNode that) {
        if (!Objects.equals(className, that.className)) {
            return false;
        }
        // An unknown package on either side is compatible with anything.
        if (packageName == null || that.packageName == null) {
            return true;
        }
        return packageName.equals(that.packageName);
    }

    private boolean parameterTypesMatch(MethodNode that) {
        // Unknown parameter types on either side are compatible with anything.
        if (parameterTypes == null || that.parameterTypes == null) {
            return true;
        }
        return parameterTypes.equals(that.parameterTypes);
    }

    @Override
    public int hashCode() {
        // Deliberately excludes the package and the parameter types: an unknown
        // dimension must still land in the same bucket as the concrete node it
        // should match. Distinct overloads/packages then separate via equals.
        return Objects.hash(className, methodName);
    }

    @Override
    public String toString() {
        return toIdentifier();
    }
}
