package com.analysis.tool.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.analysis.tool.graph.DependencyGraph.Resolution;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;

/**
 * Builds a DependencyGraph by parsing Java source code and recording, for each
 * method or constructor declaration, every call found inside its body: ordinary
 * method calls, object creations (new X(...)) and explicit this(...) /
 * super(...) constructor invocations.
 *
 * Cross-class resolution (M2): a revision-wide {@link TypeIndex} is built from
 * every analysed source and used to determine the declaring class of a call
 * from its receiver expression:
 *
 * <ul>
 *   <li>an unqualified call, {@code this.m()} and an inherited call resolve to
 *       the type that actually declares the method (walking the supertypes);</li>
 *   <li>{@code super.m()} resolves to the superclass;</li>
 *   <li>a field receiver resolves through the field's declared type;</li>
 *   <li>a local-variable or parameter receiver resolves through its declared
 *       type;</li>
 *   <li>{@code ClassName.m()} (a static call) resolves to that type;</li>
 *   <li>{@code new X(...).m()} resolves to X.</li>
 * </ul>
 *
 * Resolution is deliberately conservative and never surprises recall. Only a
 * type that is genuinely declared in the analysed revision is treated as
 * RESOLVED; a receiver whose type is not in the revision keeps the historical
 * {@code UNKNOWN} callee node, an ambiguous simple name is reported AMBIGUOUS,
 * and a receiver form this analysis does not understand (a chained call, an
 * array access, a nested field, a lambda) is reported UNSUPPORTED. Because the
 * reverse traversal still matches method callees by name, every one of those
 * fallbacks can only over-select, never hide a change.
 *
 * Every edge records the call-site argument count, the inferable argument
 * types (M1) and the resolution state (M2).
 */
public class DependencyGraphBuilder {

    /** Sentinel class name used when no declaring class could be named. */
    private static final String UNKNOWN_CLASS = DependencyGraph.UNKNOWN_CLASS;

    /**
     * Builds a graph from a single source file.
     */
    public DependencyGraph buildFromSource(String javaSourceCode) {
        return buildFromSources(Collections.singletonList(javaSourceCode));
    }

    /**
     * Builds a single merged graph from multiple source files (e.g. a
     * production file and its corresponding test file), so that call
     * chains spanning both files (test -> production -> production)
     * are captured as connected edges in one graph.
     *
     * The whole revision is indexed first, so a call in one file can be
     * resolved against a type declared in another.
     */
    public DependencyGraph buildFromSources(List<String> javaSourceCodes) {
        TypeIndex typeIndex = TypeIndex.build(javaSourceCodes);

        DependencyGraph graph = new DependencyGraph();
        graph.setTypeIndex(typeIndex);

        for (String javaSourceCode : javaSourceCodes) {
            CompilationUnit compilationUnit;
            try {
                compilationUnit = StaticJavaParser.parse(javaSourceCode);
            } catch (RuntimeException e) {
                // A source that cannot be parsed contributes no edges; the
                // revision is analysed as partially resolvable rather than
                // failing outright (the orchestrator records such files and
                // falls back conservatively). This mirrors TypeIndex.build.
                continue;
            }

            ImportContext imports = ImportContext.of(compilationUnit);

            List<ClassOrInterfaceDeclaration> classes =
                    compilationUnit.findAll(ClassOrInterfaceDeclaration.class);

            for (ClassOrInterfaceDeclaration classDecl : classes) {
                String className = classDecl.getNameAsString();

                List<MethodDeclaration> methods =
                        classDecl.findAll(MethodDeclaration.class);

                for (MethodDeclaration method : methods) {
                    // TASK 2: the caller node carries its package and its declared
                    // parameter types, so an overloaded method is a distinct node.
                    MethodNode callerNode = new MethodNode(className, imports.packageName,
                            method.getNameAsString(),
                            parameterTypeNames(method.getParameters(), imports.singleTypeImports,
                                    typeVariables(method)));
                    addCallEdges(graph, callerNode, className, method, typeIndex, imports);
                }

                List<ConstructorDeclaration> constructors =
                        classDecl.findAll(ConstructorDeclaration.class);

                for (ConstructorDeclaration constructor : constructors) {
                    MethodNode callerNode = new MethodNode(className, imports.packageName,
                            MemberId.CONSTRUCTOR_NAME,
                            parameterTypeNames(constructor.getParameters(), imports.singleTypeImports,
                                    typeVariables(constructor)));
                    addCallEdges(graph, callerNode, className, constructor, typeIndex, imports);
                }
            }
        }

        return graph;
    }

    /**
     * Records every call found inside the given declaration body: method calls
     * (declaring class resolved where possible), object creations (callee class
     * resolved from "new X(...)") and explicit this(...) / super(...)
     * invocations.
     */
    private void addCallEdges(
            DependencyGraph graph,
            MethodNode callerNode,
            String enclosingClassName,
            Node declaration,
            TypeIndex typeIndex,
            ImportContext imports) {

        for (MethodCallExpr call : declaration.findAll(MethodCallExpr.class)) {
            CalleeResolution callee = resolveMethodCallee(
                    call, enclosingClassName, declaration, typeIndex, imports);
            List<String> argumentTypes = inferArgumentTypes(call.getArguments(), imports.singleTypeImports);
            // TASK 2: the callee node carries the resolved package and the inferred
            // argument types, so an overload with a distinct signature is a
            // distinct node and two call sites never overwrite one another.
            graph.addEdge(callerNode,
                    new MethodNode(callee.className, callee.packageName,
                            call.getNameAsString(), argumentTypes),
                    call.getArguments().size(), argumentTypes, callee.state);
        }

        for (ObjectCreationExpr creation : declaration.findAll(ObjectCreationExpr.class)) {
            String typeName = qualifiedTypeName(creation.getType());
            List<String> argumentTypes = inferArgumentTypes(creation.getArguments(), imports.singleTypeImports);
            CalleeResolution callee = resolutionOf(typeName, typeIndex, imports);
            graph.addEdge(callerNode,
                    new MethodNode(callee.className, callee.packageName,
                            MemberId.CONSTRUCTOR_NAME, argumentTypes),
                    creation.getArguments().size(), argumentTypes, callee.state);
        }

        for (ExplicitConstructorInvocationStmt invocation
                : declaration.findAll(ExplicitConstructorInvocationStmt.class)) {
            CalleeResolution callee = invocation.isThis()
                    ? new CalleeResolution(enclosingClassName, imports.packageName,
                            Resolution.RESOLVED)
                    : resolveSuperConstructor(enclosingClassName, typeIndex, imports);
            List<String> argumentTypes = inferArgumentTypes(invocation.getArguments(), imports.singleTypeImports);
            graph.addEdge(callerNode,
                    new MethodNode(callee.className, callee.packageName,
                            MemberId.CONSTRUCTOR_NAME, argumentTypes),
                    invocation.getArguments().size(), argumentTypes, callee.state);
        }

        addFieldAccesses(graph, callerNode, enclosingClassName, declaration, typeIndex);
    }

    // ------------------------------------------------------------------
    // TASK 4: field read/write dependencies
    // ------------------------------------------------------------------

    /**
     * Records, for one member body, every field it reads or writes, so a change
     * to that field can later reach this member even when the member calls no
     * method of the field's declaring class (the gap the call graph alone
     * cannot bridge). This is a deliberately shallow, syntactic analysis - not
     * data flow: an access is attributed to the field's declaring type, and
     * anything whose owner cannot be named is skipped (conservative).
     *
     * <ul>
     *   <li>{@code f} and {@code this.f} - a field of the enclosing type or an
     *       inherited one (attributed to the declaring type in the hierarchy);</li>
     *   <li>{@code super.f} - a superclass field;</li>
     *   <li>{@code Type.f} - a static field of a declared type;</li>
     *   <li>{@code x.f} - a field of the type of a resolvable local, parameter
     *       or field {@code x}.</li>
     * </ul>
     *
     * A nested/qualified field, an array access or a chained receiver is not
     * tracked. Because a spurious key can never match a real changed field (the
     * field would have to exist to change), the extra records can only
     * over-select, never hide a change.
     */
    private void addFieldAccesses(DependencyGraph graph, MethodNode accessorNode,
                                  String enclosingClassName, Node declaration, TypeIndex typeIndex) {

        for (FieldAccessExpr access : declaration.findAll(FieldAccessExpr.class)) {
            String owner = fieldAccessOwner(
                    access.getScope(), enclosingClassName, declaration, typeIndex);
            if (owner != null) {
                graph.addFieldAccess(MemberId.simpleTypeName(owner),
                        access.getNameAsString(), accessorNode);
            }
        }

        for (NameExpr name : declaration.findAll(NameExpr.class)) {
            String simple = name.getNameAsString();
            if (typeIndex.containsType(simple)) {
                // A type name used as a receiver (handled by the field-access
                // loop) or in a static reference, not a field read.
                continue;
            }
            String declaring = typeIndex.declaringTypeOfField(enclosingClassName, simple);
            if (declaring != null) {
                graph.addFieldAccess(declaring, simple, accessorNode);
            }
        }
    }

    /**
     * The declaring type of the field named by a {@code FieldAccessExpr}, i.e.
     * the type whose field {@code scope.f} is, or null when it cannot be named.
     * Only the owner's SIMPLE name is returned (see
     * {@link DependencyGraph#addFieldAccess}).
     */
    private static String fieldAccessOwner(Expression scope, String enclosingClassName,
                                           Node declaration, TypeIndex typeIndex) {
        Expression receiver = scope;
        while (receiver instanceof EnclosedExpr) {
            receiver = ((EnclosedExpr) receiver).getInner();
        }
        if (receiver instanceof ThisExpr) {
            return enclosingClassName;
        }
        if (receiver instanceof SuperExpr) {
            String superClass = typeIndex.superclassSimpleName(enclosingClassName);
            return superClass == null || superClass.isEmpty() ? null : superClass;
        }
        if (receiver instanceof NameExpr) {
            String name = ((NameExpr) receiver).getNameAsString();
            if (typeIndex.containsType(name)) {
                // Type.f - a static field of a declared type.
                return name;
            }
            String localType = localOrParameterType(declaration, name);
            if (localType != null && !localType.isEmpty()) {
                return MemberId.simpleTypeName(localType);
            }
            String fieldType = typeIndex.fieldType(enclosingClassName, name);
            if (fieldType != null && !fieldType.isEmpty()) {
                return MemberId.simpleTypeName(fieldType);
            }
        }
        // A chained/array/nested receiver or an unresolved name: not tracked.
        return null;
    }


    /**
     * The declared parameter types of a member, canonicalised for IDENTITY with
     * the declaring file's single-type imports (TASK 3). A varargs parameter is
     * normalised to its array form, so {@code f(int...)} and {@code f(int[])}
     * share one identity (Java treats them as the same signature).
     */
    private static List<String> parameterTypeNames(
            NodeList<Parameter> parameters, Collection<String> singleTypeImports,
            Collection<String> typeVariables) {
        List<String> types = new ArrayList<>();
        for (Parameter parameter : parameters) {
            String text = parameter.getTypeAsString();
            if (parameter.isVarArgs() && !text.endsWith("...")) {
                text = text + "...";
            }
            types.add(MemberId.canonicalParameterType(text, singleTypeImports, typeVariables));
        }
        return types;
    }

    /**
     * The type-parameter names in scope for a method/constructor: its own
     * generics and those of the enclosing class (TASK 3 Phase 2.3). Used only so
     * a type variable {@code T} is never mistaken for an imported class of the
     * same simple name.
     */
    private static Collection<String> typeVariables(Node declaration) {
        List<String> names = new ArrayList<>();
        if (declaration instanceof CallableDeclaration) {
            for (TypeParameter typeParameter
                    : ((CallableDeclaration<?>) declaration).getTypeParameters()) {
                names.add(typeParameter.getNameAsString());
            }
        }
        declaration.findAncestor(ClassOrInterfaceDeclaration.class).ifPresent(enclosing -> {
            for (TypeParameter typeParameter : enclosing.getTypeParameters()) {
                names.add(typeParameter.getNameAsString());
            }
        });
        return names;
    }

    /**
     * The type reference exactly as written, including any qualifier
     * ({@code com.example.alpha.Service} for a fully-qualified reference,
     * {@code Service} for a bare one). Used so a fully-qualified receiver type
     * can be resolved package-exactly (TASK 2).
     */
    private static String qualifiedTypeName(ClassOrInterfaceType type) {
        if (type.getScope().isPresent()) {
            return qualifiedTypeName(type.getScope().get()) + "." + type.getNameAsString();
        }
        return type.getNameAsString();
    }

    // ------------------------------------------------------------------
    // M2: declaring-class resolution
    // ------------------------------------------------------------------

    /**
     * Determines the declaring class and the resolution state of a method call
     * from its receiver expression.
     */
    private CalleeResolution resolveMethodCallee(
            MethodCallExpr call,
            String enclosingClassName,
            Node declaration,
            TypeIndex typeIndex,
            ImportContext imports) {

        Optional<Expression> scope = call.getScope();
        if (scope.isEmpty()) {
            // An unqualified call is an implicit this-call.
            return resolveInHierarchy(enclosingClassName, call.getNameAsString(), typeIndex, imports);
        }
        return resolveScope(
                scope.get(), enclosingClassName, call.getNameAsString(),
                declaration, typeIndex, imports);
    }

    private CalleeResolution resolveScope(
            Expression receiver,
            String enclosingClassName,
            String methodName,
            Node declaration,
            TypeIndex typeIndex,
            ImportContext imports) {

        Expression expression = receiver;
        while (expression instanceof EnclosedExpr) {
            expression = ((EnclosedExpr) expression).getInner();
        }

        if (expression instanceof ThisExpr) {
            return resolveInHierarchy(enclosingClassName, methodName, typeIndex, imports);
        }
        if (expression instanceof SuperExpr) {
            return resolveSuperMethod(enclosingClassName, methodName, typeIndex, imports);
        }
        if (expression instanceof ObjectCreationExpr) {
            String typeName = qualifiedTypeName(((ObjectCreationExpr) expression).getType());
            return resolutionOf(typeName, typeIndex, imports);
        }
        if (expression instanceof CastExpr) {
            String typeName = ((CastExpr) expression).getType().asString();
            return resolutionOf(typeName, typeIndex, imports);
        }
        if (expression instanceof NameExpr) {
            String name = ((NameExpr) expression).getNameAsString();

            String fieldType = typeIndex.fieldType(enclosingClassName, name);
            if (fieldType != null && !fieldType.isEmpty()) {
                return resolutionOf(fieldType, typeIndex, imports);
            }

            String localType = localOrParameterType(declaration, name);
            if (localType != null) {
                if (localType.isEmpty()) {
                    // A "var" receiver: its type is not computed here.
                    return unknown();
                }
                return resolutionOf(localType, typeIndex, imports);
            }

            // A simple name that is neither a field nor a local is either a
            // static call on that type, or an unknown identifier.
            if (typeIndex.containsType(name)) {
                return resolutionOf(name, typeIndex, imports);
            }
            return unknown();
        }
        if (expression instanceof FieldAccessExpr) {
            FieldAccessExpr access = (FieldAccessExpr) expression;
            if (access.getScope() instanceof ThisExpr && access.getScope().isThisExpr()) {
                String fieldType = typeIndex.fieldType(enclosingClassName, access.getNameAsString());
                if (fieldType != null && !fieldType.isEmpty()) {
                    return resolutionOf(fieldType, typeIndex, imports);
                }
            }
            // A nested/qualified field access is not tracked.
            return unsupported();
        }
        // A chained call, an array access, a lambda, ... are not tracked.
        return unsupported();
    }

    /**
     * Resolves an unqualified or this-call to the type that declares the
     * method, walking the supertypes (inherited methods included).
     */
    private CalleeResolution resolveInHierarchy(
            String enclosingClassName, String methodName, TypeIndex typeIndex, ImportContext imports) {
        String declaring = typeIndex.declaringTypeOf(enclosingClassName, methodName);
        if (declaring != null && !declaring.isEmpty()) {
            return resolutionOf(declaring, typeIndex, imports);
        }
        return unknown();
    }

    /** Resolves super.m(): the declaring class is the superclass hierarchy. */
    private CalleeResolution resolveSuperMethod(
            String enclosingClassName, String methodName, TypeIndex typeIndex, ImportContext imports) {
        String superClass = typeIndex.superclassSimpleName(enclosingClassName);
        if (superClass == null || superClass.isEmpty()) {
            return unknown();
        }
        // The declaring class of an inherited method may be a higher supertype.
        String declaring = typeIndex.declaringTypeOf(superClass, methodName);
        String typeName = declaring == null ? superClass : declaring;
        return resolutionOf(typeName, typeIndex, imports);
    }

    /** Resolves super(...): the callee is the direct superclass constructor. */
    private CalleeResolution resolveSuperConstructor(
            String enclosingClassName, TypeIndex typeIndex, ImportContext imports) {
        String superClass = typeIndex.superclassSimpleName(enclosingClassName);
        if (superClass == null || superClass.isEmpty()) {
            return unknown();
        }
        return resolutionOf(superClass, typeIndex, imports);
    }

    /** A callee whose declaring class could not be named. */
    private static CalleeResolution unknown() {
        return new CalleeResolution(UNKNOWN_CLASS, null, Resolution.UNKNOWN);
    }

    /** A callee whose receiver form this analysis does not support. */
    private static CalleeResolution unsupported() {
        return new CalleeResolution(UNKNOWN_CLASS, null, Resolution.UNSUPPORTED);
    }

    /**
     * The resolution of a syntactically known type reference: RESOLVED when the
     * reference resolves package-exactly to a type declared in the revision
     * (a fully-qualified reference, a same-package type, a single import or a
     * unique simple name), AMBIGUOUS when several declared types share the
     * simple name and neither the qualifier, the package nor the imports select
     * one, and UNKNOWN when no declared type of that name exists at all. In
     * every non-RESOLVED case the historical {@code UNKNOWN} callee node is
     * kept, so the name-based fallback still finds the caller.
     */
    private static CalleeResolution resolutionOf(
            String typeName, TypeIndex typeIndex, ImportContext imports) {

        String simple = MemberId.simpleTypeName(typeName);
        if (simple.isEmpty() || !typeIndex.containsType(simple)) {
            return unknown();
        }
        // TASK 2: resolve package-exactly first. A fully-qualified reference, a
        // same-package type or a single import selects one declared type; only
        // several same-simple-name types with nothing selecting one stay
        // AMBIGUOUS. In that case the declaring class cannot be confirmed, so
        // the UNKNOWN callee node is kept (the edge still reports AMBIGUOUS):
        // a caller of an ambiguous reference is never dropped, which preserves
        // the conservative fallback and recall.
        String qualified = typeIndex.resolveQualifiedTypeName(
                typeName, imports.packageName, imports.singleImports, imports.wildcardImports);
        if (qualified == null) {
            return new CalleeResolution(UNKNOWN_CLASS, null, Resolution.AMBIGUOUS);
        }
        String packageName = TypeIndex.packageOfQualifiedName(qualified);
        return new CalleeResolution(simple, packageName, Resolution.RESOLVED);
    }

    /**
     * The declared type of a local variable or a parameter of a declaration,
     * AS WRITTEN (a fully-qualified reference is kept qualified so it can be
     * resolved package-exactly), or null when no such name is declared. An
     * empty string means the type could not be determined (e.g. {@code var}).
     */
    private static String localOrParameterType(Node declaration, String name) {
        for (VariableDeclarator variable : declaration.findAll(VariableDeclarator.class)) {
            if (variable.getNameAsString().equals(name)) {
                String type = variable.getTypeAsString();
                return "var".equals(type) ? "" : type;
            }
        }
        for (Parameter parameter : declaration.findAll(Parameter.class)) {
            if (parameter.getNameAsString().equals(name)) {
                return parameter.getTypeAsString();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // M1: call-site argument type inference
    // ------------------------------------------------------------------

    /**
     * Infers a simple type name for every argument expression at a call site
     * (M1). Only expressions whose type is syntactically unambiguous are
     * inferred (literals, object creations, casts); anything else is
     * {@link MemberId#UNKNOWN_TYPE} ("?"), which
     * {@link MemberId#possiblyCompatible} always treats as compatible, so an
     * incomplete inference can only over-select, never hide a change.
     */
    private static List<String> inferArgumentTypes(
            NodeList<Expression> arguments, Collection<String> singleTypeImports) {
        List<String> types = new ArrayList<>();
        for (Expression argument : arguments) {
            types.add(inferArgumentType(argument, singleTypeImports));
        }
        return types;
    }

    private static String inferArgumentType(
            Expression expression, Collection<String> singleTypeImports) {
        Expression expr = expression;
        while (expr instanceof EnclosedExpr) {
            expr = ((EnclosedExpr) expr).getInner();
        }
        if (expr.isStringLiteralExpr()) {
            return "String";
        }
        if (expr.isIntegerLiteralExpr()) {
            return "int";
        }
        if (expr.isLongLiteralExpr()) {
            return "long";
        }
        if (expr.isDoubleLiteralExpr()) {
            return "double";
        }
        if (expr.isCharLiteralExpr()) {
            return "char";
        }
        if (expr.isBooleanLiteralExpr()) {
            return "boolean";
        }
        if (expr.isObjectCreationExpr()) {
            return MemberId.canonicalParameterType(
                    qualifiedTypeName(((ObjectCreationExpr) expr).getType()), singleTypeImports);
        }
        if (expr.isCastExpr()) {
            return MemberId.canonicalParameterType(
                    ((CastExpr) expr).getType().asString(), singleTypeImports);
        }
        if (expr.isUnaryExpr()) {
            return inferArgumentType(((UnaryExpr) expr).getExpression(), singleTypeImports);
        }
        // null (compatible with any reference type) and any expression whose
        // type cannot be read syntactically stay unknown (conservative).
        return MemberId.UNKNOWN_TYPE;
    }

    /** The declaring class, its package and the resolution state of one edge (M2, TASK 2). */
    private static final class CalleeResolution {
        private final String className;
        /** The declaring package, or null when it could not be resolved. */
        private final String packageName;
        private final Resolution state;

        private CalleeResolution(String className, String packageName, Resolution state) {
            this.className = className;
            this.packageName = packageName;
            this.state = state;
        }
    }

    /** The package and imports of one compilation unit, for disambiguation. */
    private static final class ImportContext {
        private final String packageName;
        private final Set<String> singleImports;
        private final Set<String> wildcardImports;
        /**
         * TASK 3: the single-type imports (non-static, non-asterisk) used to
         * canonicalise a parameter type. A static import introduces members, not
         * a type simple name, and a wildcard import cannot name one type
         * unambiguously, so neither takes part.
         */
        private final Set<String> singleTypeImports;

        private ImportContext(String packageName, Set<String> singleImports,
                             Set<String> wildcardImports, Set<String> singleTypeImports) {
            this.packageName = packageName;
            this.singleImports = singleImports;
            this.wildcardImports = wildcardImports;
            this.singleTypeImports = singleTypeImports;
        }

        private static ImportContext of(CompilationUnit unit) {
            String packageName = unit.getPackageDeclaration()
                    .map(declaration -> declaration.getNameAsString())
                    .orElse("");
            Set<String> singleImports = new LinkedHashSet<>();
            Set<String> wildcardImports = new LinkedHashSet<>();
            Set<String> singleTypeImports = new LinkedHashSet<>();
            for (ImportDeclaration importDeclaration : unit.getImports()) {
                if (importDeclaration.isAsterisk()) {
                    wildcardImports.add(importDeclaration.getNameAsString());
                } else {
                    singleImports.add(importDeclaration.getNameAsString());
                    if (!importDeclaration.isStatic()) {
                        singleTypeImports.add(importDeclaration.getNameAsString());
                    }
                }
            }
            return new ImportContext(packageName, singleImports, wildcardImports, singleTypeImports);
        }
    }
}
