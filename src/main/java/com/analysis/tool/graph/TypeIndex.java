package com.analysis.tool.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.type.ClassOrInterfaceType;

/**
 * A revision-wide index of every type declared in the analysed sources, with its
 * package, its direct supertypes (superclass and interfaces) and the members it
 * declares (M2).
 *
 * Its single purpose is to let {@link DependencyGraphBuilder} resolve the
 * declaring class of a call: what type is {@code payment} in
 * {@code payment.process()}? Answering that needs the declarations of the whole
 * revision (a receiver's type is usually declared in another file), so the index
 * is built from every source of the revision, not only the changed files. The
 * index is read-only metadata - it is never turned into graph edges itself, so
 * including unchanged files cannot enlarge the selected test set.
 *
 * The legacy lookups are keyed by simple name and therefore collapse two types
 * that share a simple name in different packages into one entry; that can only
 * over-resolve to a superset of the real declaring classes, never hide one. On
 * top of that the index also keeps the fully-qualified identity of every type
 * ({@link #resolveQualifiedTypeName}, {@link #selfAndSupertypesQualified},
 * {@link #subtypesOfQualified}, {@link #supertypesDeclaringQualified}), so the
 * package-aware traversal can tell {@code com.example.alpha.Service} apart from
 * {@code com.example.beta.Service}.
 */
public final class TypeIndex {

    /** A declared type and the information needed to resolve references to it. */
    public static final class TypeInfo {

        private final String qualifiedName;
        private final String simpleName;
        private final String packageName;
        private final boolean interfaceType;
        private String superClassName;
        private final List<String> interfaceNames = new ArrayList<>();
        /**
         * The direct supertypes as written in source (TASK 2), kept verbatim so
         * they can be resolved to a fully qualified declared type using this
         * type's own package and imports. {@code superClassName}/{@code interfaceNames}
         * keep the simple form for the legacy simple-name APIs.
         */
        private String superClassReference;
        private final List<String> interfaceReferences = new ArrayList<>();
        private final Set<String> singleImports = new LinkedHashSet<>();
        private final Set<String> wildcardImports = new LinkedHashSet<>();
        private final Set<String> declaredMethodNames = new LinkedHashSet<>();
        private final Map<String, String> fieldTypes = new HashMap<>();

        private TypeInfo(String qualifiedName, String simpleName, String packageName,
                         boolean interfaceType) {
            this.qualifiedName = qualifiedName;
            this.simpleName = simpleName;
            this.packageName = packageName;
            this.interfaceType = interfaceType;
        }

        public String getQualifiedName() {
            return qualifiedName;
        }

        public String getSimpleName() {
            return simpleName;
        }

        public String getPackageName() {
            return packageName;
        }

        public boolean isInterface() {
            return interfaceType;
        }

        /** Simple name of the direct superclass, or null for a root type. */
        public String getSuperClassName() {
            return superClassName;
        }

        public List<String> getInterfaceNames() {
            return Collections.unmodifiableList(interfaceNames);
        }

        /** Every direct supertype simple name: the superclass first, then interfaces. */
        public List<String> directSuperTypeNames() {
            List<String> all = new ArrayList<>();
            if (superClassName != null && !superClassName.isEmpty()) {
                all.add(superClassName);
            }
            all.addAll(interfaceNames);
            return all;
        }

        /** Every direct supertype reference as written: superclass first, then interfaces. */
        private List<String> directSuperTypeReferences() {
            List<String> all = new ArrayList<>();
            if (superClassReference != null && !superClassReference.isEmpty()) {
                all.add(superClassReference);
            }
            all.addAll(interfaceReferences);
            return all;
        }

        /** Simple name of a declared method, empty when the type declares none. */
        public Set<String> getDeclaredMethodNames() {
            return Collections.unmodifiableSet(declaredMethodNames);
        }

        /** Declared field name -> its simple type name. */
        public Map<String, String> getFieldTypes() {
            return Collections.unmodifiableMap(fieldTypes);
        }
    }

    private final Map<String, TypeInfo> byQualifiedName = new HashMap<>();
    private final Map<String, Set<String>> bySimpleName = new HashMap<>();
    /** Simple supertype name -> simple names of its direct subtypes. */
    private final Map<String, Set<String>> directSubtypes = new HashMap<>();
    /**
     * Resolved fully-qualified supertype name -> fully-qualified names of its
     * direct subtypes (TASK 2). Kept separate from {@link #directSubtypes} so
     * the legacy simple-name hierarchy API keeps its behaviour while the
     * package-aware traversal uses exact qualified identities.
     */
    private final Map<String, Set<String>> directSubtypesQualified = new HashMap<>();

    private TypeIndex() {
    }

    /**
     * Builds the index from every source of the revision. A source that cannot
     * be parsed is skipped: it simply contributes no types, so references into
     * it stay UNKNOWN and keep the conservative fallback.
     */
    public static TypeIndex build(List<String> sources) {
        TypeIndex index = new TypeIndex();
        if (sources == null) {
            return index;
        }
        for (String source : sources) {
            if (source == null || source.trim().isEmpty()) {
                continue;
            }
            CompilationUnit unit;
            try {
                unit = StaticJavaParser.parse(source);
            } catch (RuntimeException e) {
                continue;
            }
            index.registerCompilationUnit(unit);
        }
        index.buildSubtypeIndex();
        return index;
    }

    private void registerCompilationUnit(CompilationUnit unit) {
        String packageName = unit.getPackageDeclaration()
                .map(declaration -> declaration.getNameAsString())
                .orElse("");
        Set<String> singleImports = new LinkedHashSet<>();
        Set<String> wildcardImports = new LinkedHashSet<>();
        for (ImportDeclaration importDeclaration : unit.getImports()) {
            if (importDeclaration.isAsterisk()) {
                wildcardImports.add(importDeclaration.getNameAsString());
            } else {
                singleImports.add(importDeclaration.getNameAsString());
            }
        }

        for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class)) {
            String simpleName = type.getNameAsString();
            String qualifiedName =
                    packageName.isEmpty() ? simpleName : packageName + "." + simpleName;

            TypeInfo info = byQualifiedName.get(qualifiedName);
            if (info == null) {
                info = new TypeInfo(qualifiedName, simpleName, packageName,
                        type instanceof ClassOrInterfaceDeclaration
                                && ((ClassOrInterfaceDeclaration) type).isInterface());
                byQualifiedName.put(qualifiedName, info);
                bySimpleName.computeIfAbsent(simpleName, key -> new LinkedHashSet<>())
                        .add(qualifiedName);
            }
            info.singleImports.addAll(singleImports);
            info.wildcardImports.addAll(wildcardImports);
            collectSupertypes(info, type);
            collectMembers(info, type);
        }
    }

    private static void collectSupertypes(TypeInfo info, TypeDeclaration<?> type) {
        if (type instanceof ClassOrInterfaceDeclaration) {
            ClassOrInterfaceDeclaration declaration = (ClassOrInterfaceDeclaration) type;
            if (!declaration.getExtendedTypes().isEmpty()) {
                ClassOrInterfaceType extended = declaration.getExtendedTypes().get(0);
                if (info.superClassName == null) {
                    info.superClassName = MemberId.simpleTypeName(extended.getNameAsString());
                }
                if (info.superClassReference == null) {
                    info.superClassReference = rawTypeReference(extended);
                }
            }
            for (ClassOrInterfaceType implemented : declaration.getImplementedTypes()) {
                addInterface(info, implemented);
            }
        } else if (type instanceof EnumDeclaration) {
            for (ClassOrInterfaceType implemented
                    : ((EnumDeclaration) type).getImplementedTypes()) {
                addInterface(info, implemented);
            }
        } else if (type instanceof RecordDeclaration) {
            for (ClassOrInterfaceType implemented
                    : ((RecordDeclaration) type).getImplementedTypes()) {
                addInterface(info, implemented);
            }
        }
    }

    /**
     * The type reference exactly as written, including any qualifier
     * ({@code com.foo.Bar} for {@code com.foo.Bar}, {@code Bar} for a bare
     * {@code Bar}). Generics are not followed, they do not affect the
     * declaring type of the reference.
     */
    private static String rawTypeReference(ClassOrInterfaceType type) {
        if (type.getScope().isPresent()) {
            return rawTypeReference(type.getScope().get()) + "." + type.getNameAsString();
        }
        return type.getNameAsString();
    }

    private static void addInterface(TypeInfo info, ClassOrInterfaceType implemented) {
        String simpleName = MemberId.simpleTypeName(implemented.getNameAsString());
        if (!simpleName.isEmpty() && !info.interfaceNames.contains(simpleName)) {
            info.interfaceNames.add(simpleName);
        }
        String reference = rawTypeReference(implemented);
        if (!reference.isEmpty() && !info.interfaceReferences.contains(reference)) {
            info.interfaceReferences.add(reference);
        }
    }

    private static void collectMembers(TypeInfo info, TypeDeclaration<?> type) {
        for (MethodDeclaration method : type.getMethods()) {
            info.declaredMethodNames.add(method.getNameAsString());
        }
        for (FieldDeclaration field : type.getFields()) {
            for (VariableDeclarator variable : field.getVariables()) {
                info.fieldTypes.put(variable.getNameAsString(),
                        MemberId.simpleTypeName(variable.getTypeAsString()));
            }
        }
    }

    private void buildSubtypeIndex() {
        for (TypeInfo info : byQualifiedName.values()) {
            for (String superType : info.directSuperTypeNames()) {
                if (superType == null || superType.isEmpty()) {
                    continue;
                }
                directSubtypes.computeIfAbsent(superType, key -> new LinkedHashSet<>())
                        .add(info.simpleName);
            }
            for (String reference : info.directSuperTypeReferences()) {
                String key = resolveSuperTypeKey(info, reference);
                if (key == null || key.isEmpty()) {
                    continue;
                }
                directSubtypesQualified.computeIfAbsent(key, k -> new LinkedHashSet<>())
                        .add(info.qualifiedName);
            }
        }
    }

    /**
     * Resolves a supertype reference written inside {@code info} to the key it
     * should be indexed under: the fully-qualified declared name when it can be
     * resolved unambiguously with {@code info}'s own package and imports, or
     * the simple name as a conservative fallback (an external/ambiguous
     * supertype keeps the legacy simple-name mapping).
     */
    private String resolveSuperTypeKey(TypeInfo info, String reference) {
        String resolved = resolveQualifiedTypeName(
                reference, info.packageName, info.singleImports, info.wildcardImports);
        if (resolved != null) {
            return resolved;
        }
        return MemberId.simpleTypeName(reference);
    }

    public boolean isEmpty() {
        return byQualifiedName.isEmpty();
    }

    public Set<String> typeSimpleNames() {
        return Collections.unmodifiableSet(bySimpleName.keySet());
    }

    /**
     * Looks up a declared type. A fully-qualified reference resolves to that
     * exact declared type (TASK 2), so two types that share a simple name in
     * different packages can each be obtained precisely. Otherwise the single
     * declared type with this simple name is returned, or null when it is
     * absent or ambiguous.
     */
    public TypeInfo findType(String simpleOrQualified) {
        if (simpleOrQualified != null) {
            TypeInfo exact = byQualifiedName.get(stripTypeDecoration(simpleOrQualified));
            if (exact != null) {
                return exact;
            }
        }
        String simpleName = MemberId.simpleTypeName(simpleOrQualified);
        Set<String> qualifiedNames = bySimpleName.get(simpleName);
        if (qualifiedNames == null || qualifiedNames.size() != 1) {
            return null;
        }
        return byQualifiedName.get(qualifiedNames.iterator().next());
    }

    /** True when a type with this simple name is declared somewhere in the revision. */
    public boolean containsType(String simpleOrQualified) {
        return !MemberId.simpleTypeName(simpleOrQualified).isEmpty()
                && bySimpleName.containsKey(MemberId.simpleTypeName(simpleOrQualified));
    }

    /** Qualified names declared for a simple name (empty when none). */
    public Set<String> qualifiedNamesOf(String simpleOrQualified) {
        return bySimpleName.getOrDefault(MemberId.simpleTypeName(simpleOrQualified),
                Collections.<String>emptySet());
    }

    /** True when more than one declared type shares this simple name. */
    public boolean isAmbiguousSimpleName(String simpleOrQualified) {
        return qualifiedNamesOf(simpleOrQualified).size() > 1;
    }

    /**
     * Resolves a type reference as written in source (simple or qualified) to the
     * simple name of a declared type. Returns null when no type of that name is
     * declared in the revision (an external or unknown type), so the caller
     * keeps its conservative fallback.
     *
     * Types are keyed by simple name, so when several packages declare the same
     * simple name the reference still resolves to that one node name; the
     * ambiguity is reported separately by {@link #isAmbiguousReference}.
     */
    public String resolveTypeReference(String reference) {
        if (reference == null) {
            return null;
        }
        String simpleName = MemberId.simpleTypeName(reference);
        if (simpleName.isEmpty()) {
            return null;
        }
        return bySimpleName.containsKey(simpleName) ? simpleName : null;
    }

    /**
     * True when several declared types share this simple name and the given file
     * context (package and imports) does not select one of them.
     */
    public boolean isAmbiguousReference(String reference, String packageName,
                                        Set<String> singleImports,
                                        Set<String> wildcardImports) {
        if (reference == null) {
            return false;
        }
        String simpleName = MemberId.simpleTypeName(reference);
        Set<String> qualifiedNames = bySimpleName.get(simpleName);
        if (qualifiedNames == null || qualifiedNames.size() < 2) {
            return false;
        }
        for (String qualifiedName : qualifiedNames) {
            if (packageOf(qualifiedName).equals(packageName)) {
                return false;
            }
        }
        for (String qualifiedName : qualifiedNames) {
            if (singleImports != null && singleImports.contains(qualifiedName)) {
                return false;
            }
        }
        if (wildcardImports != null) {
            for (String qualifiedName : qualifiedNames) {
                for (String wildcard : wildcardImports) {
                    if (qualifiedName.startsWith(wildcard + ".")) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static String packageOf(String qualifiedName) {
        int dot = qualifiedName.lastIndexOf('.');
        return dot < 0 ? "" : qualifiedName.substring(0, dot);
    }

    /** The package of a fully-qualified name, or "" when it has no package. */
    public static String packageOfQualifiedName(String qualifiedName) {
        return qualifiedName == null ? "" : packageOf(qualifiedName);
    }

    /**
     * Resolves a type reference as written in source to the fully-qualified name
     * of a declared type, using the referencing file's package and imports. This
     * is the package-exact counterpart of {@link #resolveTypeReference}: it can
     * tell {@code com.example.alpha.Service} apart from
     * {@code com.example.beta.Service}.
     *
     * <p>Resolution order (every step only accepts a type actually declared in
     * the analysed revision):
     * <ol>
     *   <li>a reference written fully qualified resolves to itself;</li>
     *   <li>a type declared in the referencing file's own package;</li>
     *   <li>a type named by a single-type import;</li>
     *   <li>the only declared type of that simple name, when unambiguous;</li>
     *   <li>a type named by a wildcard import.</li>
     * </ol>
     *
     * <p>Returns null when the reference cannot be resolved unambiguously (an
     * external type, or several declared types sharing a simple name with
     * nothing selecting one), so the caller keeps its conservative fallback.
     */
    public String resolveQualifiedTypeName(String reference, String packageName,
                                           Set<String> singleImports,
                                           Set<String> wildcardImports) {
        if (reference == null) {
            return null;
        }
        String simpleName = MemberId.simpleTypeName(reference);
        if (simpleName.isEmpty()) {
            return null;
        }
        Set<String> candidates = bySimpleName.get(simpleName);
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        String rawReference = stripTypeDecoration(reference);
        if (rawReference.indexOf('.') >= 0 && byQualifiedName.containsKey(rawReference)) {
            return rawReference;
        }
        // A single-type import SHADOWS a same-package type of the same simple
        // name (JLS 6.4.1), so it is consulted before the same-package step.
        if (singleImports != null) {
            for (String imported : singleImports) {
                if (byQualifiedName.containsKey(imported)
                        && MemberId.simpleTypeName(imported).equals(simpleName)) {
                    return imported;
                }
            }
        }
        if (packageName != null && !packageName.isEmpty()) {
            String samePackage = packageName + "." + simpleName;
            if (byQualifiedName.containsKey(samePackage)) {
                return samePackage;
            }
        }
        if (candidates.size() == 1) {
            return candidates.iterator().next();
        }
        if (wildcardImports != null) {
            for (String importedPackage : wildcardImports) {
                String candidate = importedPackage + "." + simpleName;
                if (candidates.contains(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /** Removes generics, array and varargs decoration but keeps any package qualifier. */
    private static String stripTypeDecoration(String typeName) {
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
        return t.trim();
    }

    // ------------------------------------------------------------------
    // TASK 2: package-exact hierarchy traversal.
    //
    // The legacy APIs above key the hierarchy by simple name (they may
    // conflate two same-named types in different packages, which can only
    // over-select). The methods below key it by fully-qualified name, so a
    // supertype in one package is never confused with a same-named type in
    // another.
    // ------------------------------------------------------------------

    /** This type and every transitive supertype, as fully-qualified names. */
    public Set<String> selfAndSupertypesQualified(String qualifiedName) {
        Set<String> result = new LinkedHashSet<>(reachableQualified(qualifiedName, false));
        result.add(qualifiedName);
        return result;
    }

    /** Every transitive subtype (subclasses and implementors), as qualified names. */
    public Set<String> subtypesOfQualified(String qualifiedName) {
        return reachableQualified(qualifiedName, true);
    }

    /**
     * Transitive supertypes of a type (excluding the type itself) that declare a
     * method of the given name, as fully-qualified names. A call written against
     * one of these supertypes may dispatch to the type's override.
     */
    public Set<String> supertypesDeclaringQualified(String qualifiedName, String methodName) {
        Set<String> result = new LinkedHashSet<>();
        if (methodName == null || methodName.isEmpty()) {
            return result;
        }
        for (String type : selfAndSupertypesQualified(qualifiedName)) {
            if (type.equals(qualifiedName)) {
                continue;
            }
            TypeInfo info = byQualifiedName.get(type);
            if (info != null && info.getDeclaredMethodNames().contains(methodName)) {
                result.add(type);
            }
        }
        return result;
    }

    private Set<String> reachableQualified(String start, boolean subtypes) {
        Set<String> result = new LinkedHashSet<>();
        if (start == null || start.isEmpty()) {
            return result;
        }
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            Set<String> next = subtypes
                    ? directSubtypesQualified.getOrDefault(current, Collections.<String>emptySet())
                    : directSuperTypeQualifiedNames(current);
            for (String candidate : next) {
                if (candidate == null || candidate.isEmpty()) {
                    continue;
                }
                if (result.add(candidate) && visited.add(candidate)) {
                    queue.add(candidate);
                }
            }
        }
        return result;
    }

    private Set<String> directSuperTypeQualifiedNames(String qualifiedName) {
        Set<String> result = new LinkedHashSet<>();
        TypeInfo info = byQualifiedName.get(qualifiedName);
        if (info == null) {
            return result;
        }
        for (String reference : info.directSuperTypeReferences()) {
            String resolved = resolveQualifiedTypeName(
                    reference, info.packageName, info.singleImports, info.wildcardImports);
            result.add(resolved != null ? resolved : MemberId.simpleTypeName(reference));
        }
        return result;
    }

    /** The simple name of the direct superclass of a declared type, or null. */
    public String superclassSimpleName(String simpleOrQualified) {
        TypeInfo info = findType(simpleOrQualified);
        return info == null ? null : info.getSuperClassName();
    }

    /**
     * Simple names of every declared method of a type and its supertypes (the
     * inherited methods included), so a change to a superclass method can be
     * matched against a subtype's node.
     */
    public Set<String> allDeclaredMethodNames(String simpleOrQualified) {
        Set<String> result = new LinkedHashSet<>();
        for (String type : selfAndSupertypes(simpleOrQualified)) {
            TypeInfo info = findType(type);
            if (info != null) {
                result.addAll(info.getDeclaredMethodNames());
            }
        }
        return result;
    }

    /**
     * Simple names of the transitive supertypes of a type (excluding the type
     * itself) that declare a method of the given name.
     *
     * A call site written against one of these supertypes - e.g.
     * {@code Base b = ...; b.m();} - may dispatch at runtime to the given
     * type's overriding {@code m}. Impact analysis therefore keeps such callers
     * when the override changes, so an overridden method reached through a
     * supertype (or interface) reference is not lost.
     */
    public Set<String> supertypesDeclaring(String simpleOrQualified, String methodName) {
        Set<String> result = new LinkedHashSet<>();
        if (methodName == null || methodName.isEmpty()) {
            return result;
        }
        String self = MemberId.simpleTypeName(simpleOrQualified);
        for (String type : selfAndSupertypes(simpleOrQualified)) {
            if (type.equals(self)) {
                continue;
            }
            if (declaresMethod(type, methodName)) {
                result.add(type);
            }
        }
        return result;
    }

    /**
     * The nearest declared type (the type itself first, then each supertype)
     * that declares a method of this name, or null when none of them does. A
     * call with no receiver, or a {@code this}/{@code super} call, resolves to
     * the type that actually declares the method rather than to the class that
     * happens to contain the call.
     */
    public String declaringTypeOf(String simpleOrQualified, String methodName) {
        if (methodName == null || methodName.isEmpty()) {
            return null;
        }
        if (declaresMethod(simpleOrQualified, methodName)) {
            return MemberId.simpleTypeName(simpleOrQualified);
        }
        for (String superType : selfAndSupertypes(simpleOrQualified)) {
            if (declaresMethod(superType, methodName)) {
                return MemberId.simpleTypeName(superType);
            }
        }
        return null;
    }

    private boolean declaresMethod(String simpleOrQualified, String methodName) {
        TypeInfo info = findType(simpleOrQualified);
        return info != null && info.getDeclaredMethodNames().contains(methodName);
    }

    /**
     * The declared field type (simple name) for a field of a type or one of its
     * supertypes, or null when the field is not found.
     */
    public String fieldType(String simpleOrQualified, String fieldName) {
        String found = null;
        for (String type : selfAndSupertypes(simpleOrQualified)) {
            TypeInfo info = findType(type);
            if (info == null) {
                continue;
            }
            String fieldType = info.getFieldTypes().get(fieldName);
            if (fieldType == null) {
                continue;
            }
            if (found != null && !found.equals(fieldType)) {
                // The name is declared with different types at different levels
                // of the hierarchy; do not guess (conservative).
                return null;
            }
            found = fieldType;
        }
        return found;
    }

    /**
     * TASK 4: the simple name of the type in the hierarchy that DECLARES the
     * given field, or null when the field is not found. Used to attribute a
     * field access to the type whose declaration changed, so an inherited field
     * read in a subclass is tied to the superclass that declares it (the
     * subclass's own name would then never match the changed field key).
     */
    public String declaringTypeOfField(String simpleOrQualified, String fieldName) {
        for (String type : selfAndSupertypes(simpleOrQualified)) {
            TypeInfo info = findType(type);
            if (info != null && info.getFieldTypes().containsKey(fieldName)) {
                return MemberId.simpleTypeName(type);
            }
        }
        return null;
    }

    /**
     * Every transitive subtype (subclasses and implementors), cycle-safe. The
     * type itself is not included.
     */
    public Set<String> subtypesOf(String simpleOrQualified) {
        return reachable(MemberId.simpleTypeName(simpleOrQualified), true);
    }

    /** This type and every transitive supertype, including inherited ones. */
    public Set<String> selfAndSupertypes(String simpleOrQualified) {
        Set<String> result = new LinkedHashSet<>();
        for (String name : reachable(MemberId.simpleTypeName(simpleOrQualified), false)) {
            result.add(name);
        }
        result.add(MemberId.simpleTypeName(simpleOrQualified));
        return result;
    }

    private Set<String> reachable(String start, boolean subtypes) {
        Set<String> result = new LinkedHashSet<>();
        if (start.isEmpty()) {
            return result;
        }
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            Set<String> next = subtypes
                    ? directSubtypes.getOrDefault(current, Collections.<String>emptySet())
                    : superTypeNamesOf(current);
            for (String candidate : next) {
                if (candidate == null || candidate.isEmpty()) {
                    continue;
                }
                if (result.add(candidate) && visited.add(candidate)) {
                    queue.add(candidate);
                }
            }
        }
        return result;
    }

    private Set<String> superTypeNamesOf(String simpleName) {
        Set<String> result = new LinkedHashSet<>();
        for (String qualifiedName : qualifiedNamesOf(simpleName)) {
            TypeInfo info = byQualifiedName.get(qualifiedName);
            if (info != null) {
                result.addAll(info.directSuperTypeNames());
            }
        }
        return result;
    }
}
