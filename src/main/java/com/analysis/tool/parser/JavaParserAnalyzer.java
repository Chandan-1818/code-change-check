package com.analysis.tool.parser;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.analysis.tool.graph.MemberId;
import com.github.javaparser.ParseProblemException;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.type.TypeParameter;

/**
 * Parses Java source and extracts method declarations.
 *
 * Comments are removed before extraction, so comment-only edits are not
 * reported as method changes. Whitespace is already normalised because
 * body text comes from JavaParser's pretty printer, not the raw source.
 *
 * The parser is configured for the Java 17 language level so records,
 * text blocks and switch expressions are accepted (GAP-12). A source that
 * still cannot be parsed raises a typed SourceParseException instead of
 * JavaParser's raw ParseProblemException.
 */
public class JavaParserAnalyzer {

    static {
        StaticJavaParser.getConfiguration().setLanguageLevel(LanguageLevel.JAVA_17);
    }

    /** Parses source and strips every comment from the tree. */
    public static CompilationUnit parseWithoutComments(String javaSourceCode) {
        CompilationUnit cu;
        try {
            cu = StaticJavaParser.parse(javaSourceCode);
        } catch (ParseProblemException e) {
            throw new SourceParseException("Failed to parse Java source: " + e.getMessage(), e);
        }
        for (Comment comment : cu.getAllContainedComments()) {
            comment.remove();
        }
        return cu;
    }

    public List<String> extractMethodNames(String javaSourceCode) {
        List<String> methodNames = new ArrayList<>();
        for (MethodDeclaration method : parseWithoutComments(javaSourceCode).findAll(MethodDeclaration.class)) {
            methodNames.add(method.getNameAsString());
        }
        return methodNames;
    }

    public List<MethodInfo> extractMethods(String javaSourceCode) {
        List<MethodInfo> methods = new ArrayList<>();
        CompilationUnit unit = parseWithoutComments(javaSourceCode);
        String packageName = packageNameOf(unit);
        List<String> singleImports = singleTypeImports(unit);
        for (MethodDeclaration declaration : unit.findAll(MethodDeclaration.class)) {
            String bodyText = declaration.getBody().map(Object::toString).orElse("");
            String header = declaration.getAnnotations().toString()
                    + " " + declaration.getDeclarationAsString(true, true, true);
            methods.add(new MethodInfo(
                    enclosingTypeName(declaration, "UNKNOWN"),
                    packageName,
                    declaration.getNameAsString(),
                    bodyText,
                    header,
                    declaration.getParameters().size(),
                    hasVarargs(declaration.getParameters()),
                    parameterTypeNames(declaration.getParameters(), singleImports,
                            typeVariables(declaration))));
        }
        return methods;
    }

    /**
     * Extracts constructor declarations. The member name is the sentinel
     * "&lt;init&gt;" (see MemberId.CONSTRUCTOR_NAME) so a constructor can never
     * be confused with a method; className is the declaring class.
     */
    public List<MethodInfo> extractConstructors(String javaSourceCode) {
        List<MethodInfo> constructors = new ArrayList<>();
        CompilationUnit unit = parseWithoutComments(javaSourceCode);
        String packageName = packageNameOf(unit);
        List<String> singleImports = singleTypeImports(unit);
        for (ConstructorDeclaration declaration : unit.findAll(ConstructorDeclaration.class)) {
            String bodyText = declaration.getBody().toString();
            String header = declaration.getAnnotations().toString()
                    + " " + declaration.getModifiers().toString()
                    + declaration.getNameAsString() + declaration.getParameters();
            constructors.add(new MethodInfo(
                    enclosingTypeName(declaration, declaration.getNameAsString()),
                    packageName,
                    MemberId.CONSTRUCTOR_NAME,
                    bodyText,
                    header,
                    declaration.getParameters().size(),
                    hasVarargs(declaration.getParameters()),
                    parameterTypeNames(declaration.getParameters(), singleImports,
                            typeVariables(declaration))));
        }
        return constructors;
    }

    /** The declared package of a compilation unit, or null when there is none. */
    private static String packageNameOf(CompilationUnit unit) {
        return unit.getPackageDeclaration()
                .map(declaration -> declaration.getNameAsString())
                .filter(name -> !name.trim().isEmpty())
                .orElse(null);
    }

    /**
     * The single-type imports of a compilation unit (TASK 3 Phase 3 Case B).
     * Only non-static, non-asterisk imports introduce a type into the simple-name
     * namespace; a static import (Case H) imports members, and a wildcard import
     * (Case E) cannot be attributed to one type unambiguously, so neither takes
     * part in parameter-type canonicalisation.
     */
    private static List<String> singleTypeImports(CompilationUnit unit) {
        List<String> imports = new ArrayList<>();
        for (ImportDeclaration importDeclaration : unit.getImports()) {
            if (!importDeclaration.isAsterisk() && !importDeclaration.isStatic()) {
                imports.add(importDeclaration.getNameAsString());
            }
        }
        return imports;
    }

    /**
     * The declared parameter type names in order, canonicalised for IDENTITY
     * (TASK 2/3). Generics are erased and array/varargs decoration preserved
     * ({@code f(int)} and {@code f(int[])} stay distinct) while the package
     * qualifier is preserved ({@code com.alpha.Customer} and
     * {@code com.beta.Customer} stay distinct). A simple name is resolved
     * against the file's single-type imports, so {@code process(Customer)} with
     * {@code import com.alpha.Customer;} agrees with
     * {@code process(com.alpha.Customer)}. A varargs parameter is normalised to
     * its array form, so {@code f(int...)} and {@code f(int[])} - which Java
     * treats as the same signature - are the same identity.
     */
    private static List<String> parameterTypeNames(
            List<Parameter> parameters, Collection<String> singleImports,
            Collection<String> typeVariables) {
        List<String> types = new ArrayList<>();
        for (Parameter parameter : parameters) {
            types.add(MemberId.canonicalParameterType(
                    parameterTypeText(parameter), singleImports, typeVariables));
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
     * The parameter type exactly as written, with the varargs marker appended
     * when JavaParser reports a varargs parameter (its {@code getTypeAsString()}
     * returns the element type only), so {@code canonicalParameterType} can
     * fold {@code int...} and {@code int[]} onto the same identity.
     */
    private static String parameterTypeText(Parameter parameter) {
        String text = parameter.getTypeAsString();
        if (parameter.isVarArgs() && !text.endsWith("...")) {
            text = text + "...";
        }
        return text;
    }

    private static String enclosingTypeName(Node node, String fallback) {
        return node.findAncestor(TypeDeclaration.class)
                .map(TypeDeclaration::getNameAsString)
                .orElse(fallback);
    }

    private static boolean hasVarargs(List<Parameter> parameters) {
        for (Parameter parameter : parameters) {
            if (parameter.isVarArgs()) {
                return true;
            }
        }
        return false;
    }
}
