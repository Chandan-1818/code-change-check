package com.analysis.tool.web;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tiny, dependency-free JSON reader/writer.
 *
 * <p>The project deliberately has no JSON library (adding one would be a large,
 * unnecessary dependency for a local dashboard), so this class provides just
 * enough to serialize the workflow result and to read the small, flat request
 * bodies the dashboard sends. It is not a general-purpose library: it supports
 * objects, arrays, strings, numbers, booleans and null, which is everything the
 * API uses.
 *
 * <p>Numbers that are not finite (NaN, ±Infinity) are written as {@code null},
 * because JSON has no representation for them and a fabricated number would be
 * worse than an explicit absence.
 */
public final class Json {

    private Json() {
    }

    // ------------------------------------------------------------------
    // Writing
    // ------------------------------------------------------------------

    /** A fluent object builder that keeps insertion order. */
    public static final class Obj {
        private final StringBuilder sb = new StringBuilder("{");
        private boolean first = true;

        private void key(String name) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(quote(name)).append(':');
        }

        public Obj put(String name, String value) {
            key(name);
            sb.append(quote(value));
            return this;
        }

        public Obj put(String name, Number value) {
            key(name);
            sb.append(number(value));
            return this;
        }

        public Obj put(String name, boolean value) {
            key(name);
            sb.append(value);
            return this;
        }

        public Obj putNull(String name) {
            key(name);
            sb.append("null");
            return this;
        }

        /** Inserts an already-serialized JSON fragment (object, array, ...). */
        public Obj putRaw(String name, String rawJson) {
            key(name);
            sb.append(rawJson == null ? "null" : rawJson);
            return this;
        }

        /** Inserts an already-built nested object under {@code name}. */
        public Obj putRaw(String name, Obj value) {
            return putRaw(name, value == null ? null : value.toString());
        }

        public Obj putStrings(String name, Collection<String> values) {
            key(name);
            sb.append(array(values));
            return this;
        }

        public Obj putObjects(String name, List<Obj> values) {
            key(name);
            sb.append('[');
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(values.get(i));
            }
            sb.append(']');
            return this;
        }

        @Override
        public String toString() {
            return sb.toString() + "}";
        }
    }

    public static Obj obj() {
        return new Obj();
    }

    public static String array(Collection<String> values) {
        StringBuilder sb = new StringBuilder("[");
        if (values != null) {
            boolean first = true;
            for (String value : values) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(quote(value));
            }
        }
        return sb.append(']').toString();
    }

    /** Serializes a string value, or the JSON literal {@code null}. */
    public static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    private static String number(Number value) {
        if (value == null) {
            return "null";
        }
        double d = value.doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            return "null";
        }
        return value.toString();
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    /** Parses a JSON object into a {@code Map}; throws on malformed input. */
    public static Map<String, Object> parseObject(String json) {
        Object value = parse(json);
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("Expected a JSON object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        return map;
    }

    public static Object parse(String json) {
        Parser parser = new Parser(json);
        parser.skipWhitespace();
        Object value = parser.value();
        parser.skipWhitespace();
        if (!parser.atEnd()) {
            throw new IllegalArgumentException("Unexpected trailing content in JSON");
        }
        return value;
    }

    public static String getString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public static String getString(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    public static double getDouble(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble((String) value);
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
        return fallback;
    }

    public static boolean getBoolean(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.get(key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof String) {
            return Boolean.parseBoolean((String) value);
        }
        return fallback;
    }

    private static final class Parser {
        private final String src;
        private int pos;

        private Parser(String src) {
            this.src = src == null ? "" : src;
        }

        private boolean atEnd() {
            return pos >= src.length();
        }

        private void skipWhitespace() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private Object value() {
            skipWhitespace();
            if (atEnd()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = src.charAt(pos);
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return string();
                case 't':
                case 'f':
                    return literal();
                case 'n':
                    expect("null");
                    return null;
                default:
                    return numberValue();
            }
        }

        private Map<String, Object> object() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++; // consume '{'
            skipWhitespace();
            if (!atEnd() && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String name = string();
                skipWhitespace();
                if (atEnd() || src.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' in object");
                }
                pos++;
                map.put(name, value());
                skipWhitespace();
                if (atEnd()) {
                    throw new IllegalArgumentException("Unterminated object");
                }
                char next = src.charAt(pos);
                if (next == ',') {
                    pos++;
                } else if (next == '}') {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("Expected ',' or '}' in object");
                }
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            pos++; // consume '['
            skipWhitespace();
            if (!atEnd() && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(value());
                skipWhitespace();
                if (atEnd()) {
                    throw new IllegalArgumentException("Unterminated array");
                }
                char next = src.charAt(pos);
                if (next == ',') {
                    pos++;
                } else if (next == ']') {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("Expected ',' or ']' in array");
                }
            }
        }

        private String string() {
            if (atEnd() || src.charAt(pos) != '"') {
                throw new IllegalArgumentException("Expected a string");
            }
            pos++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) {
                    throw new IllegalArgumentException("Unterminated string");
                }
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (atEnd()) {
                    throw new IllegalArgumentException("Unterminated escape");
                }
                char esc = src.charAt(pos++);
                switch (esc) {
                    case '"':
                        sb.append('"');
                        break;
                    case '\\':
                        sb.append('\\');
                        break;
                    case '/':
                        sb.append('/');
                        break;
                    case 'b':
                        sb.append('\b');
                        break;
                    case 'f':
                        sb.append('\f');
                        break;
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case 'u':
                        sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                        pos += 4;
                        break;
                    default:
                        throw new IllegalArgumentException("Invalid escape: \\" + esc);
                }
            }
        }

        private Object literal() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid JSON literal at " + pos);
        }

        private void expect(String token) {
            if (!src.startsWith(token, pos)) {
                throw new IllegalArgumentException("Expected '" + token + "' at " + pos);
            }
            pos += token.length();
        }

        private Object numberValue() {
            int start = pos;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E'
                        || (c >= '0' && c <= '9')) {
                    pos++;
                } else {
                    break;
                }
            }
            if (start == pos) {
                throw new IllegalArgumentException("Invalid JSON value at " + pos);
            }
            String token = src.substring(start, pos);
            try {
                return Double.valueOf(token);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid number: " + token);
            }
        }
    }
}
