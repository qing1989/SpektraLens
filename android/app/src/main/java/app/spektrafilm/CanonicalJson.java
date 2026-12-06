// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
package app.spektrafilm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic key-sorted JSON serializer/parser shared across recipe diffing, cache keys, and
 * fault-tolerant library storage without depending on insertion-ordered maps.
 */
final class CanonicalJson {
  private CanonicalJson() {}

  static String canonicalize(String jsonText) {
    if (jsonText == null) return "";
    String trimmed = jsonText.trim();
    if (trimmed.isEmpty()) return "";
    try {
      Parser p = new Parser(trimmed);
      Object parsed = p.value();
      p.skipWs();
      if (p.pos != trimmed.length()) return trimmed;
      StringBuilder out = new StringBuilder(trimmed.length());
      writeValue(parsed, out);
      return out.toString();
    } catch (RuntimeException ignored) {
      return jsonText;
    }
  }

  /**
   * Splits a raw JSON array string into trimmed top-level element substrings without failing the
   * whole array if one element is structurally damaged inside a truncated object.
   */
  static List<String> splitArrayElements(String rawArray) {
    if (rawArray == null) throw new IllegalArgumentException("null JSON array");
    Parser p = new Parser(rawArray);
    p.skipWs();
    if (p.peek() != '[') throw new IllegalArgumentException("Expected JSON array");
    p.pos++;
    ArrayList<String> items = new ArrayList<>();
    p.skipWs();
    if (p.pos < p.len && p.peek() == ']') return items;
    while (p.pos < p.len) {
      p.skipWs();
      int start = p.pos;
      p.skipElement();
      int end = p.pos;
      if (end > start) items.add(rawArray.substring(start, end).trim());
      p.skipWs();
      if (p.pos >= p.len) break;
      char c = p.text.charAt(p.pos++);
      if (c == ']') break;
      if (c != ',') throw new IllegalArgumentException("Malformed JSON array separator");
    }
    return items;
  }

  private static void writeValue(Object val, StringBuilder out) {
    if (val == null) {
      out.append("null");
    } else if (val instanceof Boolean || val instanceof NumberToken) {
      out.append(val.toString());
    } else if (val instanceof String s) {
      writeString(s, out);
    } else if (val instanceof Map<?, ?> map) {
      out.append('{');
      boolean first = true;
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (!first) out.append(',');
        first = false;
        writeString(String.valueOf(entry.getKey()), out);
        out.append(':');
        writeValue(entry.getValue(), out);
      }
      out.append('}');
    } else if (val instanceof List<?> list) {
      out.append('[');
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) out.append(',');
        writeValue(list.get(i), out);
      }
      out.append(']');
    }
  }

  private static void writeString(String s, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }

  static String quote(String s) {
    StringBuilder out = new StringBuilder((s == null ? 0 : s.length()) + 4);
    writeString(s == null ? "" : s, out);
    return out.toString();
  }

  private static final class NumberToken {
    final String lexeme;

    NumberToken(String lexeme) {
      this.lexeme = lexeme;
    }

    @Override
    public String toString() {
      return lexeme;
    }
  }

  private static final class Parser {
    final String text;
    final int len;
    int pos;

    Parser(String text) {
      this.text = text;
      this.len = text.length();
    }

    void skipWs() {
      while (pos < len) {
        char c = text.charAt(pos);
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
        else break;
      }
    }

    char peek() {
      if (pos >= len) throw new IllegalArgumentException("Unexpected EOF");
      return text.charAt(pos);
    }

    Object value() {
      skipWs();
      char c = peek();
      if (c == '{') return object();
      if (c == '[') return array();
      if (c == '"') return string();
      if (c == 't' && text.startsWith("true", pos)) {
        pos += 4;
        return Boolean.TRUE;
      }
      if (c == 'f' && text.startsWith("false", pos)) {
        pos += 5;
        return Boolean.FALSE;
      }
      if (c == 'n' && text.startsWith("null", pos)) {
        pos += 4;
        return null;
      }
      int start = pos;
      if (c == '-') pos++;
      while (pos < len) {
        char d = text.charAt(pos);
        if ((d >= '0' && d <= '9') || d == '.' || d == 'e' || d == 'E' || d == '+' || d == '-') {
          pos++;
        } else break;
      }
      if (pos == start) throw new IllegalArgumentException("Unexpected token at " + pos);
      return new NumberToken(text.substring(start, pos));
    }

    Map<String, Object> object() {
      pos++; // '{'
      TreeMap<String, Object> map = new TreeMap<>();
      skipWs();
      if (pos < len && text.charAt(pos) == '}') {
        pos++;
        return map;
      }
      while (true) {
        skipWs();
        String key = string();
        skipWs();
        if (pos >= len || text.charAt(pos++) != ':') throw new IllegalArgumentException("Expected ':'");
        map.put(key, value());
        skipWs();
        if (pos >= len) throw new IllegalArgumentException("Unterminated object");
        char sep = text.charAt(pos++);
        if (sep == '}') break;
        if (sep != ',') throw new IllegalArgumentException("Expected ','");
      }
      return map;
    }

    List<Object> array() {
      pos++; // '['
      ArrayList<Object> list = new ArrayList<>();
      skipWs();
      if (pos < len && text.charAt(pos) == ']') {
        pos++;
        return list;
      }
      while (true) {
        list.add(value());
        skipWs();
        if (pos >= len) throw new IllegalArgumentException("Unterminated array");
        char sep = text.charAt(pos++);
        if (sep == ']') break;
        if (sep != ',') throw new IllegalArgumentException("Expected ','");
      }
      return list;
    }

    String string() {
      if (pos >= len || text.charAt(pos++) != '"') throw new IllegalArgumentException("Expected string");
      StringBuilder sb = new StringBuilder();
      while (pos < len) {
        char c = text.charAt(pos++);
        if (c == '"') return sb.toString();
        if (c == '\\') {
          if (pos >= len) throw new IllegalArgumentException("Unterminated escape");
          char esc = text.charAt(pos++);
          switch (esc) {
            case '"', '\\', '/' -> sb.append(esc);
            case 'b' -> sb.append('\b');
            case 'f' -> sb.append('\f');
            case 'n' -> sb.append('\n');
            case 'r' -> sb.append('\r');
            case 't' -> sb.append('\t');
            case 'u' -> {
              if (pos + 4 > len) throw new IllegalArgumentException("Truncated unicode escape");
              for (int k = 0; k < 4; k++) {
                char hx = text.charAt(pos + k);
                boolean hex = (hx >= '0' && hx <= '9')
                    || (hx >= 'a' && hx <= 'f')
                    || (hx >= 'A' && hx <= 'F');
                if (!hex) throw new IllegalArgumentException("Invalid unicode hex");
              }
              sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
              pos += 4;
            }
            default -> throw new IllegalArgumentException("Invalid escape");
          }
        } else {
          sb.append(c);
        }
      }
      throw new IllegalArgumentException("Unterminated string");
    }

    void skipElement() {
      int depth = 0;
      boolean inStr = false;
      boolean escaped = false;
      while (pos < len) {
        char c = text.charAt(pos);
        if (inStr) {
          pos++;
          if (escaped) {
            escaped = false;
          } else if (c == '\\') {
            escaped = true;
          } else if (c == '"') {
            inStr = false;
          }
          continue;
        }
        if (c == '"') {
          inStr = true;
          pos++;
        } else if (c == '{' || c == '[') {
          depth++;
          pos++;
        } else if (c == '}') {
          if (depth == 0) break;
          depth--;
          pos++;
          if (depth == 0) break;
        } else if (c == ']') {
          if (depth == 0) break;
          depth--;
          pos++;
          if (depth == 0) break;
        } else if (c == ',' && depth == 0) {
          break;
        } else {
          pos++;
        }
      }
    }
  }
}
