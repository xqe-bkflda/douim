package com.douyin.im;

/** JSON 文本处理：转义还原、美化、取文本、猜类型。 */
public final class Json {

    private Json() { }

    /**
     * 剥掉多余的一层转义。
     *
     * 关键：**只看文档开头**，不再全篇找 "{\" 这种痕迹。
     * 以前的写法是 `s.contains("{\\\"")`，而正常的卡片 JSON 里 raw_data 就是一个
     * 被转义过的 JSON 字符串（`"raw_data":"{\"bottom\":...}"`），一命中就把整篇
     * 的 \" 全解开，raw_data 那层引号当场被破坏，JSON 直接坏掉 ——
     * 用户看到的就是「还原转义之后反而发不出去了」。
     *
     * 现在：
     *   {"...          已经是正常 JSON → 一个字符都不动
     *   {\"...         多套了一层 → 解开一层
     *   "...（整段是字符串字面量）→ 去掉外层引号后再判一次
     */
    public static String unescapeOneLevel(String t) {
        if (t == null) return "";
        String s = t.trim();
        // 整段是一个字符串字面量（最外层被引号包着）
        if (s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"') {
            s = unescapeBody(s.substring(1, s.length() - 1));
            s = s.trim();
        }
        if (!isDoubled(s)) return s;
        return unescapeBody(s);
    }

    /**
     * 反过来：把一段正常 JSON 转成「多套一层转义」的字符串字面量。
     *
     * 输入框里贴 JSON 的时候，抖音那边要的是「content 这个字符串的值为一段 JSON」，
     * 也就是所有 " 都写成 \"、换行写成 \n。手写这个太容易错，这里一键转。
     */
    public static String escapeOneLevel(String t) {
        if (t == null) return "";
        StringBuilder sb = new StringBuilder(t.length() + 32);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.toString();
    }

    /** 这个文档是不是「多套了一层转义」：{ 之后紧跟的是 \" 而不是 " */
    public static boolean isDoubled(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() < 3) return false;
        char c0 = t.charAt(0);
        if (c0 != '{' && c0 != '[') return false;
        return t.charAt(1) == '\\';
    }

    /* 把一段里的一层转义解开：反斜杠+n、反斜杠+t、反斜杠+引号、反斜杠+反斜杠、反斜杠+斜杠、unicode */
    private static String unescapeBody(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { out.append(c); continue; }
            char n = s.charAt(++i);
            if (n == 'n') out.append('\n');
            else if (n == 't') out.append('\t');
            else if (n == 'r') out.append('\r');
            else if (n == 'b') out.append('\b');
            else if (n == 'f') out.append('\f');
            else if (n == '"') out.append('"');
            else if (n == '\\') out.append('\\');
            else if (n == '/') out.append('/');
            else if (n == 'u' && i + 4 < s.length()) {
                try {
                    out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    i += 4;
                } catch (Exception e) {
                    out.append('\\').append(n);
                }
            } else {
                // 不认识的转义原样保留，别吞字符
                out.append('\\').append(n);
            }
        }
        return out.toString();
    }

    /** 缩进美化，字符串内的括号逗号不动。 */
    public static String pretty(String t) {
        if (t == null || t.isEmpty()) return "";
        StringBuilder out = new StringBuilder(t.length() + 64);
        int depth = 0;
        boolean inStr = false, esc = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (inStr) {
                out.append(c);
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; out.append(c); continue; }
            if (c == '{' || c == '[') {
                out.append(c);
                depth++;
                out.append('\n');
                pad(out, depth);
            } else if (c == '}' || c == ']') {
                depth = Math.max(0, depth - 1);
                out.append('\n');
                pad(out, depth);
                out.append(c);
            } else if (c == ',') {
                out.append(c).append('\n');
                pad(out, depth);
            } else if (c == ':' ) {
                out.append(": ");
            } else if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                // 丢弃原有空白
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static void pad(StringBuilder sb, int depth) {
        for (int i = 0; i < depth; i++) sb.append("  ");
    }

    /** 把 content 里所有 text 节点拼成人能读的一行。 */
    /** 判断 sb 里是否已经有同一段文字（按行比，用于滤掉重复的 text 节点） */
    private static boolean alreadyHas(StringBuilder sb, String one) {
        String all = sb.toString();
        if (all.equals(one)) return true;
        int from = 0;
        while (true) {
            int k = all.indexOf(one, from);
            if (k < 0) return false;
            boolean leftOk = (k == 0) || all.charAt(k - 1) == '\n';
            int end = k + one.length();
            boolean rightOk = (end >= all.length()) || all.charAt(end) == '\n';
            if (leftOk && rightOk) return true;
            from = k + 1;
        }
    }

    public static String plainText(String content) {
        if (content == null) return "";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (true) {
            int k = content.indexOf("\"text\"", i);
            if (k < 0) break;
            int c = content.indexOf(':', k + 6);
            if (c < 0) break;
            int q = content.indexOf('"', c + 1);
            if (q < 0) break;
            StringBuilder val = new StringBuilder();
            boolean esc = false;
            for (int p = q + 1; p < content.length(); p++) {
                char ch = content.charAt(p);
                if (esc) {
                    esc = false;
                    if (ch == 'n') val.append('\n');
                    else if (ch == 't') val.append('\t');
                    else if (ch == 'r') val.append('\r');
                    else if (ch == 'u' && p + 4 < content.length()) {
                        try {
                            val.append((char) Integer.parseInt(content.substring(p + 1, p + 5), 16));
                            p += 4;
                        } catch (Exception e) { val.append(ch); }
                    } else val.append(ch);
                    continue;
                }
                if (ch == '\\') { esc = true; continue; }
                if (ch == '"') { i = p + 1; break; }
                val.append(ch);
            }
            String one = val.toString();
            // 同一条 content 里往往有两个 "text" 节点：外层 text 与 richTextInfos[].text
            // 内容一模一样，直接拼会显示两遍（用户看到的「自己说的话显示两条」）。
            if (one.length() > 0 && !alreadyHas(sb, one)) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(one);
            }
            if (i == 0) break;
        }
        return sb.toString();
    }
}
