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
 * Types are keyed by their simple name, matching {@link MethodNode}'s
 * simple-name identity. Two types with the same simple name in different
 * packages therefore collapse to one index entry; that can only over-resolve to
 * a superset of the real declaring classes, never hide one.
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
                String extended = MemberId.simpleTypeName(
                        declaration.getExtendedTypes().get(0).getNameAsString());
                if (info.superClassName == null) {
                    info.superClassName = extended;
                }
            }
            for (ClassOrInterfaceType implemented : declaration.getImplementedTypes()) {
                addInterface(info, implemented.getNameAsString());
            }
        } else if (type instanceof EnumDeclaration) {
            for (ClassOrInterfaceType implemented
                    : ((EnumDeclaration) type).getImplementedTypes()) {
                addInterface(info, implemented.getNameAsString());
            }
        } else if (type instanceof RecordDeclaration) {
            for (ClassOrInterfaceType implemented
                    : ((RecordDeclaration) type).getImplementedTypes()) {
                addInterface(info, implemented.getNameAsString());
            }
        }
    }

    private static void addInterface(TypeInfo info, String interfaceName) {
        String simpleName = MemberId.simpleTypeName(interfaceName);
        if (!simpleName.isEmpty() && !info.interfaceNames.contains(simpleName)) {
            info.interfaceNames.add(simpleName);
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
        }
    }

    public boolean isEmpty() {
        return byQualifiedName.isEmpty();
    }

    public Set<String> typeSimpleNames() {
        return Collections.unmodifiableSet(bySimpleName.keySet());
    }

    /** The single declared type with this simple name, or null when absent/ambiguous. */
    public TypeInfo findType(String simpleOrQualified) {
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
