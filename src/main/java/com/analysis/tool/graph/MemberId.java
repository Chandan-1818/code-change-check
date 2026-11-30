package com.analysis.tool.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Identity of a declared member (method or constructor) precise enough to
 * separate overloads that have different arities OR different parameter types,
 * and members of classes that share a simple name across packages.
 *
 * className      - the simple name of the class that declares the member
 *                  (may be "UNKNOWN").
 * packageName    - the declaring package, or null when it is unknown. When
 *                  known, two classes that share a simple name in different
 *                  packages are DISTINCT members.
 * memberName     - simple method name, or {@link #CONSTRUCTOR_NAME} for a
 *                  constructor.
 * arity          - number of declared parameters, or {@link #UNKNOWN_ARITY}
 *                  (-1) when the arity must not be used to narrow matching.
 * kind           - METHOD or CONSTRUCTOR.
 * parameterTypes - declared parameter type names in order, canonicalised (see
 *                  {@link #canonicalParameterType}). Empty means "unknown - do
 *                  not narrow by type".
 *
 * Parameter-type information (M1): when the declared parameter types are known,
 * two overloads that share a name AND an arity but differ in parameter type
 * (e.g. f(int) and f(String)) are DISTINCT MemberIds. When the types are
 * unknown (an older caller that used the 4-argument constructor), the identity
 * degrades exactly to the previous (class, name, arity, kind) behaviour, which
 * can only over-select, never hide a change.
 *
 * Package information (TASK 2): when the package is known, a null package is
 * treated as unknown (matches anything), so an older caller that never supplied
 * a package still matches - conservatively, never hiding a change.
 */
public class MemberId {

    /** Arity value meaning "unknown - do not use arity to narrow matching". */
    public static final int UNKNOWN_ARITY = -1;

    /** Sentinel member name used for constructors (no Java method can have it). */
    public static final String CONSTRUCTOR_NAME = "<init>";

    private final String className;
    private final String packageName;
    private final String memberName;
    private final int arity;
    private final MemberKind kind;
    private final List<String> parameterTypes;

    public MemberId(String className, String memberName, int arity, MemberKind kind) {
        this(className, null, memberName, arity, kind, Collections.emptyList());
    }

    public MemberId(String className, String memberName, int arity, MemberKind kind,
                    List<String> parameterTypes) {
        this(className, null, memberName, arity, kind, parameterTypes);
    }

    public MemberId(String className, String packageName, String memberName, int arity,
                    MemberKind kind, List<String> parameterTypes) {
        this.className = className;
        this.packageName = (packageName == null || packageName.trim().isEmpty())
                ? null
                : packageName.trim();
        this.memberName = memberName;
        this.arity = arity;
        this.kind = kind;
        this.parameterTypes = parameterTypes == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(parameterTypes));
    }

    public static MemberId forMethod(String className, String methodName, int arity) {
        return new MemberId(className, methodName, arity, MemberKind.METHOD);
    }

    public static MemberId forMethod(String className, String methodName, int arity,
                                     List<String> parameterTypes) {
        return new MemberId(className, methodName, arity, MemberKind.METHOD, parameterTypes);
    }

    public static MemberId forMethod(String className, String packageName, String methodName,
                                     int arity, List<String> parameterTypes) {
        return new MemberId(className, packageName, methodName, arity, MemberKind.METHOD,
                parameterTypes);
    }

    public static MemberId forConstructor(String className, int arity) {
        return new MemberId(className, CONSTRUCTOR_NAME, arity, MemberKind.CONSTRUCTOR);
    }

    public static MemberId forConstructor(String className, int arity, List<String> parameterTypes) {
        return new MemberId(className, CONSTRUCTOR_NAME, arity, MemberKind.CONSTRUCTOR, parameterTypes);
    }

    public static MemberId forConstructor(String className, String packageName, int arity,
                                          List<String> parameterTypes) {
        return new MemberId(className, packageName, CONSTRUCTOR_NAME, arity,
                MemberKind.CONSTRUCTOR, parameterTypes);
    }

    public String getClassName() {
        return className;
    }

    /** The declaring package, or null when it is unknown. */
    public String getPackageName() {
        return packageName;
    }

    /** The package-qualified class name, or the simple name when no package is known. */
    public String getQualifiedClassName() {
        return packageName == null ? className : packageName + "." + className;
    }

    public String getMemberName() {
        return memberName;
    }

    public int getArity() {
        return arity;
    }

    public MemberKind getKind() {
        return kind;
    }

    /**
     * Declared parameter type names (simple form) in order, or an empty list
     * when the types are unknown and must not narrow matching.
     */
    public List<String> getParameterTypes() {
        return parameterTypes;
    }

    /** True when the declared parameter types are known and usable. */
    public boolean hasParameterTypes() {
        return !parameterTypes.isEmpty();
    }

    /** Returns a copy of this id with a different arity (used to disable filtering). */
    public MemberId withArity(int newArity) {
        return new MemberId(className, packageName, memberName, newArity, kind, parameterTypes);
    }

    /** Returns a copy of this id with no parameter-type information. */
    public MemberId withoutParameterTypes() {
        return new MemberId(className, packageName, memberName, arity, kind,
                Collections.emptyList());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MemberId)) return false;
        MemberId that = (MemberId) o;
        return arity == that.arity
                && Objects.equals(className, that.className)
                && Objects.equals(packageName, that.packageName)
                && Objects.equals(memberName, that.memberName)
                && kind == that.kind
                && Objects.equals(parameterTypes, that.parameterTypes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(className, packageName, memberName, arity, kind, parameterTypes);
    }

    @Override
    public String toString() {
        return getQualifiedClassName() + "." + memberName
                + (arity < 0 ? "" : "/" + arity)
                + (parameterTypes.isEmpty() ? "" : parameterTypes);
    }

    // ------------------------------------------------------------------
    // M1: conservative parameter-type matching.
    //
    // The declared type of a parameter and the type inferred for a call-site
    // argument are both reduced to a coarse category. Two types are treated as
    // POSSIBLY compatible (so the caller is kept) except when they belong to
    // two clearly disjoint categories, which in Java cannot be satisfied by any
    // argument expression of that form. This is deliberately conservative: an
    // unknown type is compatible with everything, so recall is never reduced
    // by type narrowing - it can only remove a caller that provably cannot
    // invoke the changed overload.
    // ------------------------------------------------------------------

    /** Normalises a type name to its simple form (strips package, generics, arrays). */
    public static String simpleTypeName(String typeName) {
        if (typeName == null) {
            return "";
        }
        String t = typeName.trim();
        int angle = t.indexOf('<');
        if (angle >= 0) {
            t = t.substring(0, angle);
        }
        while (t.endsWith("[]")) {
            t = t.substring(0, t.length() - 2).trim();
        }
        while (t.endsWith("...")) {
            t = t.substring(0, t.length() - 3).trim();
        }
        int dot = t.lastIndexOf('.');
        if (dot >= 0) {
            t = t.substring(dot + 1);
        }
        return t.trim();
    }

    /**
     * Normalises a declared parameter type for IDENTITY purposes (TASK 2/3),
     * with no import context available.
     *
     * <p>Generics are erased (Java erases them in the binary signature) and
     * array/varargs decoration is PRESERVED (a varargs parameter is normalised
     * to its array/binary form, so {@code f(int)} and {@code f(int[])} - two
     * legal overloads - stay distinct).
     *
     * <p>Unlike the pre-TASK-3 behaviour, the package qualifier is PRESERVED,
     * because {@code com.alpha.Customer} and {@code com.beta.Customer} are two
     * different Java types that must not share an identity (TASK 3 Phase 2.1).
     * The only qualifier that is removed is a leading {@code java.lang.}, so a
     * fully-qualified reference to a {@code java.lang} type agrees with its
     * simple spelling ({@code java.lang.String} and {@code String} both give
     * {@code String}, TASK 3 Phase 2.3).
     *
     * <p>Used only where the parameter types form part of a member's identity
     * (graph nodes and change detection). The coarser {@link #simpleTypeName}
     * is kept for the conservative compatibility check
     * ({@link #possiblyCompatible}), which deliberately ignores package and
     * array-ness so it can only ever over-select.
     *
     * @see #canonicalParameterType(String, Collection) for the import-aware form.
     */
    public static String normalizeParameterType(String typeName) {
        return canonicalParameterType(typeName, Collections.<String>emptyList(),
                Collections.<String>emptyList());
    }

    /**
     * Import-aware form of {@link #canonicalParameterType(String, Collection)}
     * with no type-variable context; a name is resolved against the file's
     * single-type imports only. See the three-argument form for the full rules.
     */
    public static String canonicalParameterType(String typeName, Collection<String> singleImports) {
        return canonicalParameterType(typeName, singleImports, Collections.<String>emptyList());
    }

    /**
     * Canonicalises a declared parameter type for IDENTITY, resolving a simple
     * type reference against the referencing file's single-type imports.
     *
     * <p>Rules (TASK 3 Phases 2 and 3):
     * <ol>
     *   <li>generics are erased and every array/varargs layer is appended as
     *       {@code []} (in order), so {@code Customer[]} and {@code Customer
     *       [][]} keep their dimensions and {@code Customer...} equals
     *       {@code Customer[]};</li>
     *   <li>a fully-qualified reference keeps its package qualifier
     *       ({@code com.alpha.Customer} stays {@code com.alpha.Customer}), so
     *       two types that share a simple name in different packages stay
     *       distinct;</li>
     *   <li>a leading {@code java.lang.} is removed, so
     *       {@code java.lang.String} and {@code String} agree;</li>
     *   <li>a simple name that matches a single-type import is replaced by the
     *       imported fully-qualified name, so
     *       {@code import com.alpha.Customer;} makes {@code process(Customer)}
     *       and {@code process(com.alpha.Customer)} the same canonical type;</li>
     *   <li>a nested/qualified reference whose OUTERMOST segment resolves to an
     *       import resolves through it ({@code import com.alpha.Outer;} makes
     *       {@code Outer.Inner} become {@code com.alpha.Outer.Inner});</li>
     *   <li>anything else is kept as written and is treated as an unresolved
     *       reference (see the class-level limitation notes); a wildcard import
     *       is NOT resolved, because without the revision-wide type index a
     *       simple name cannot be attributed to one wildcard package
     *       unambiguously (TASK 3 Phase 3 Case E - "do not pick arbitrarily");</li>
     *   <li>a declared type variable ({@code <T> void process(T value)}) is kept
     *       as written: a type variable shadows any import of the same simple
     *       name, so it is never resolved to a class ({@code T} is not
     *       {@code com.alpha.T}). This is the documented conservative approach
     *       (TASK 3 Phase 2.3) - full type-variable substitution is not
     *       attempted, but no incorrect confident match is produced either.</li>
     * </ol>
     *
     * @param typeVariables the enclosing method's and class's type-parameter
     *                      names (may be null/empty); used only to avoid
     *                      resolving a type variable as a class.
     */
    public static String canonicalParameterType(String typeName, Collection<String> singleImports,
                                                Collection<String> typeVariables) {
        if (typeName == null) {
            return "";
        }
        String t = typeName.trim();
        StringBuilder arraySuffix = new StringBuilder();
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            if (t.endsWith("[]")) {
                t = t.substring(0, t.length() - 2).trim();
                arraySuffix.append("[]");
                stripped = true;
            } else if (t.endsWith("...")) {
                t = t.substring(0, t.length() - 3).trim();
                arraySuffix.append("[]");
                stripped = true;
            }
        }
        int angle = t.indexOf('<');
        if (angle >= 0) {
            t = t.substring(0, angle).trim();
        }
        return resolveParameterTypeReference(t, singleImports, typeVariables) + arraySuffix;
    }

    /**
     * Resolves the (decoration-less, generics-erased) base of a parameter type
     * to its canonical spelling, using the referencing file's single-type
     * imports. Never returns an empty string for a non-empty input: an
     * unresolved reference is preserved as written.
     */
    private static String resolveParameterTypeReference(
            String reference, Collection<String> singleImports, Collection<String> typeVariables) {
        if (reference.isEmpty()) {
            return reference;
        }
        // A declared type variable shadows any class/import of the same simple
        // name, so it is kept as written and never resolved to a package type.
        if (typeVariables != null && typeVariables.contains(reference)) {
            return reference;
        }
        int dot = reference.indexOf('.');
        if (dot < 0) {
            // A bare simple name: a single-type import wins (explicit import, or
            // an imported nested type), otherwise the name stays unresolved. The
            // leading "java.lang." is stripped so an (unusual) explicit
            // "import java.lang.String;" agrees with the implicit spelling.
            return stripJavaLangPrefix(resolveSimpleTypeName(reference, singleImports));
        }
        // A dotted reference is either fully qualified or nested. Resolve the
        // outermost segment: when it names an import, the whole reference
        // resolves through it (nested type); otherwise the reference is kept
        // as written, minus a leading "java.lang.".
        String first = reference.substring(0, dot);
        String rest = reference.substring(dot);
        String resolvedFirst = resolveSimpleTypeName(first, singleImports);
        if (!resolvedFirst.equals(first)) {
            return stripJavaLangPrefix(resolvedFirst + rest);
        }
        return stripJavaLangPrefix(reference);
    }

    /** The fully-qualified import whose simple name equals {@code simpleName}, or the name itself. */
    private static String resolveSimpleTypeName(String simpleName, Collection<String> singleImports) {
        if (singleImports != null) {
            for (String imported : singleImports) {
                if (simpleTypeName(imported).equals(simpleName)) {
                    return imported;
                }
            }
        }
        return simpleName;
    }

    /** Removes a leading {@code java.lang.}, so a java.lang type agrees with its simple spelling. */
    private static String stripJavaLangPrefix(String qualified) {
        String prefix = "java.lang.";
        return qualified.startsWith(prefix) ? qualified.substring(prefix.length()) : qualified;
    }

    /** Sentinel used for a call-site argument whose type could not be inferred. */
    public static final String UNKNOWN_TYPE = "?";

    private static String categoryOf(String simpleType) {
        switch (simpleType) {
            case "byte": case "short": case "int": case "long":
            case "float": case "double": case "char":
            case "Byte": case "Short": case "Integer": case "Long":
            case "Float": case "Double": case "Character":
                return "NUM";
            case "boolean": case "Boolean":
                return "BOOL";
            case "String": case "CharSequence":
                return "STR";
            default:
                return "REF";
        }
    }

    /**
     * True when an argument whose (simple) type is {@code actual} could be used
     * for a parameter declared as {@code declared}. Unknown/empty values are
     * compatible with anything (conservative).
     *
     * <p>This is the coarse check: it deliberately ignores the package qualifier
     * and array-ness, so it can only ever over-select. It is the right check for
     * narrowing a call site whose argument type was inferred approximately. For
     * comparing two DECLARED (canonical) type spellings, use
     * {@link #sameOrCompatibleType}, which additionally separates two reference
     * types that share a simple name but live in different packages.
     */
    public static boolean possiblyCompatible(String declared, String actual) {
        if (declared == null || actual == null
                || declared.isEmpty() || actual.isEmpty()
                || UNKNOWN_TYPE.equals(declared) || UNKNOWN_TYPE.equals(actual)) {
            return true;
        }
        String d = categoryOf(simpleTypeName(declared));
        String a = categoryOf(simpleTypeName(actual));
        if ("REF".equals(d) || "REF".equals(a)) {
            return true;
        }
        return d.equals(a);
    }

    /**
     * Package-aware refinement of {@link #possiblyCompatible} for two operands
     * that are canonical type spellings (a declared parameter type, or an
     * inferred call-site argument type).
     *
     * <p>The coarse result is kept EXCEPT when the two spellings provably denote
     * different Java types:
     * <ul>
     *   <li>the same erased base simple name but a different number of array
     *       dimensions ({@code Customer} and {@code Customer[]} are different
     *       signatures - TASK 3 Phase 2.3);</li>
     *   <li>the same base simple name and array shape but two conflicting
     *       fully-qualified package/outer qualifiers
     *       ({@code com.alpha.Customer} and {@code com.beta.Customer} are
     *       different types - TASK 3 Phase 2.1). This is what separates two
     *       reference types that share a simple name, which the coarse category
     *       check intentionally cannot.</li>
     * </ul>
     *
     * <p>A bare (unqualified) spelling is never treated as conflicting, so an
     * unresolved reference stays compatible and recall is never reduced
     * (TASK 3 Phase 3 Case I). The qualifier comparison is segment-suffix aware,
     * so a partially-qualified spelling ({@code alpha.Customer}) that could
     * expand to the other ({@code com.alpha.Customer}) is still compatible.
     */
    public static boolean sameOrCompatibleType(String declared, String actual) {
        if (!possiblyCompatible(declared, actual)) {
            return false;
        }
        if (declared == null || actual == null
                || declared.isEmpty() || actual.isEmpty()
                || UNKNOWN_TYPE.equals(declared) || UNKNOWN_TYPE.equals(actual)) {
            return true;
        }
        String simpleDeclared = simpleTypeName(declared);
        String simpleActual = simpleTypeName(actual);
        if (!simpleDeclared.equals(simpleActual)) {
            // Different type names: the coarse category check already decided.
            return true;
        }
        if (arrayDimensions(declared) != arrayDimensions(actual)) {
            // Same type name but a different array dimension: a different signature.
            return false;
        }
        String qualifierDeclared = qualifierOf(baseType(declared));
        String qualifierActual = qualifierOf(baseType(actual));
        if (qualifierDeclared.isEmpty() || qualifierActual.isEmpty()) {
            // At least one spelling is unqualified/unresolved: stay conservative.
            return true;
        }
        return isQualifierSuffix(qualifierDeclared, qualifierActual)
                || isQualifierSuffix(qualifierActual, qualifierDeclared);
    }

    /** The spelling with every trailing array/varargs decoration removed. */
    private static String baseType(String typeName) {
        String t = typeName.trim();
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            if (t.endsWith("[]")) {
                t = t.substring(0, t.length() - 2).trim();
                stripped = true;
            } else if (t.endsWith("...")) {
                t = t.substring(0, t.length() - 3).trim();
                stripped = true;
            }
        }
        return t;
    }

    /** The number of array dimensions in a canonical type spelling. */
    private static int arrayDimensions(String typeName) {
        int dimensions = 0;
        String t = typeName.trim();
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            if (t.endsWith("[]")) {
                t = t.substring(0, t.length() - 2).trim();
                dimensions++;
                stripped = true;
            } else if (t.endsWith("...")) {
                t = t.substring(0, t.length() - 3).trim();
                dimensions++;
                stripped = true;
            }
        }
        return dimensions;
    }

    /** Everything before the last segment of a type spelling, or "" when it is bare. */
    private static String qualifierOf(String base) {
        int dot = base.lastIndexOf('.');
        return dot < 0 ? "" : base.substring(0, dot);
    }

    /** True when {@code candidate} is a whole-segment suffix of {@code qualifier}. */
    private static boolean isQualifierSuffix(String qualifier, String candidate) {
        return qualifier.equals(candidate) || qualifier.endsWith("." + candidate);
    }
}
