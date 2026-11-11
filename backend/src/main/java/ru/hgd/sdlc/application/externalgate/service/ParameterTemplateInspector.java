package ru.hgd.sdlc.application.externalgate.service;

import freemarker.core.TemplateElement;
import freemarker.core.TemplateObject;
import freemarker.template.Template;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.TreeSet;

/**
 * The parameter language is a read-only subset of FreeMarker. Inspect its parsed
 * AST, including interpolations inside string literals; never inspect source with regex.
 * FreeMarker 2.3.34 exposes AST nodes but not expression parameters publicly. Keep
 * the two version-dependent accessors here and fail closed on unsupported nodes.
 */
final class ParameterTemplateInspector {
    private static final Method COUNT = accessor("getParameterCount");
    private static final Method VALUE = accessor("getParameterValue", int.class);
    private static final Set<String> NODES = Set.of(
            "MixedContent", "TextBlock", "DollarVariable", "Identifier", "Dot", "DynamicKeyName",
            "StringLiteral", "NumberLiteral", "BooleanLiteral", "ListLiteral", "HashLiteral",
            "ParentheticalExpression", "DefaultToExpression", "ExistsExpression", "AddConcatExpression",
            "ArithmeticExpression", "ComparisonExpression", "AndExpression", "OrExpression",
            "NotExpression", "UnaryPlusMinusExpression", "MethodCall", "LocalLambdaExpression");
    private static final Set<String> BUILT_INS = Set.of("filter", "map", "first", "size", "join", "c");

    private ParameterTemplateInspector() { }

    static Set<String> inspect(Template template) {
        Set<String> envKeys = new TreeSet<>();
        visit(template.getRootTreeNode(), envKeys, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
        return envKeys;
    }

    static String singleExpression(Template template) {
        TemplateElement root = template.getRootTreeNode();
        return root.getClass().getSimpleName().equals("DollarVariable")
                ? ((TemplateObject) parameter(root, 0)).getCanonicalForm() : null;
    }

    private static void visit(Object value, Set<String> envKeys, Set<Object> visited, int depth) {
        if (!(value instanceof TemplateObject node) || !visited.add(node)) return;
        if (depth > 64 || visited.size() > 4096) fail();
        String kind = node.getClass().getSimpleName();
        if (isBuiltIn(node)) {
            if (!BUILT_INS.contains(String.valueOf(parameter(node, 1)))) fail();
        } else if (!NODES.contains(kind)) {
            fail();
        }
        if (kind.equals("Dot") && canonical(parameter(node, 0)).equals("env")) {
            envKeys.add(String.valueOf(parameter(node, 1)));
        } else if (kind.equals("DynamicKeyName") && canonical(parameter(node, 0)).equals("env")) {
            Object key = parameter(node, 1);
            if (key instanceof freemarker.template.TemplateScalarModel scalar
                    && count((TemplateObject) key) == 0) {
                try { envKeys.add(scalar.getAsString()); } catch (Exception ex) { fail(); }
            }
        }
        for (int i = 0; i < count(node); i++) visit(parameter(node, i), envKeys, visited, depth + 1);
        if (node instanceof TemplateElement element) {
            for (int i = 0; i < element.getChildCount(); i++) visit(element.getChildAt(i), envKeys, visited, depth + 1);
        }
    }

    private static boolean isBuiltIn(TemplateObject node) {
        for (Class<?> type = node.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals("freemarker.core.BuiltIn")) return true;
        }
        return false;
    }

    private static String canonical(Object node) {
        return node instanceof TemplateObject object ? object.getCanonicalForm() : "";
    }

    private static int count(TemplateObject node) {
        try { return (int) COUNT.invoke(node); } catch (ReflectiveOperationException ex) { throw unsupported(); }
    }

    private static Object parameter(TemplateObject node, int index) {
        try { return VALUE.invoke(node, index); } catch (ReflectiveOperationException ex) { throw unsupported(); }
    }

    private static Method accessor(String name, Class<?>... types) {
        try {
            Method method = TemplateObject.class.getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static RequestParameterException unsupported() {
        return new RequestParameterException("TEMPLATE_SYNTAX_ERROR", "unsupported parameter expression");
    }

    private static void fail() { throw unsupported(); }
}
