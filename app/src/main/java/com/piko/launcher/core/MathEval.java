package com.piko.launcher.core;

/**
 * Recursive-descent evaluator for the inline calculator: + - * / ^ % mod,
 * parentheses, implicit multiplication ("2(3+4)", "2pi"), postfix ! and %,
 * constants (pi, e) and functions (sqrt, cbrt, sin, cos, tan, asin, acos,
 * atan, ln, log, log2, exp, abs, floor, ceil, round). Trig uses radians
 * unless the argument carries a "deg" suffix. Returns null for anything
 * that isn't a plain arithmetic expression (including empty/non-numeric
 * input) or has no finite result, so callers can cheaply probe arbitrary
 * search queries. A trailing operator or unclosed bracket is ignored, so
 * the result stays put while the user is still typing.
 */
public final class MathEval {

    private static final java.util.regex.Pattern CONSTANT_EXPRESSION =
            java.util.regex.Pattern.compile("(?i).*\\b(pi|e)\\b.*[-+*/^].*");
    private static final int MAX_DEPTH = 100;

    private MathEval() {
    }

    /** Only bother evaluating queries that look like arithmetic — avoids false positives on plain text. */
    public static boolean looksLikeExpression(String query) {
        if (query == null) return false;
        String q = query.trim();
        boolean digit = false;
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (c >= '0' && c <= '9') digit = true;
            else if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || Character.isWhitespace(c)
                    || "+-*/^().,%!|×÷√".indexOf(c) >= 0)) return false;
        }
        // A bare number counts too, so typing digits always shows the calculator row.
        return digit || CONSTANT_EXPRESSION.matcher(q).matches();
    }

    public static Double evaluate(String expression) {
        try {
            Parser p = new Parser(withoutUnfinishedTail(expression));
            double result = p.parseExpression();
            p.skipSpaces();
            if (!p.atEnd()) return null;
            return Double.isNaN(result) || Double.isInfinite(result) ? null : result;
        } catch (RuntimeException e) {
            return null;
        } catch (StackOverflowError e) {   // tiny stacks on very old devices
            return null;
        }
    }

    private static String withoutUnfinishedTail(String s) {
        int end = s.length();
        while (end > 0 && (Character.isWhitespace(s.charAt(end - 1)) || "+-*/^(×÷".indexOf(s.charAt(end - 1)) >= 0)) end--;
        return s.substring(0, end);
    }

    /**
     * Turns a typed number into Java syntax. With both separators present the last one is the decimal;
     * a lone comma groups thousands only when it looks like it ("1,500") and the device doesn't use
     * decimal commas. Throws NumberFormatException for things like "1.2.3".
     */
    static String normalizeNumber(String t) {
        int comma = t.lastIndexOf(','), dot = t.lastIndexOf('.');
        if (comma < 0 && t.indexOf('.') == dot) return t;
        if (comma == t.length() - 1) return normalizeNumber(t.substring(0, comma));   // separator just typed
        boolean commaDecimal;
        if (comma >= 0 && dot >= 0) {
            commaDecimal = comma > dot;
        } else if (comma >= 0) {
            boolean single = t.indexOf(',') == comma;
            boolean thousands = comma >= 1 && comma <= 3 && t.charAt(0) != '0' && t.length() - comma == 4;
            commaDecimal = single && (!thousands || localeUsesDecimalComma());
        } else {
            for (int i = t.indexOf('.'); i >= 0; i = t.indexOf('.', i + 1)) {
                int next = t.indexOf('.', i + 1);
                if ((next < 0 ? t.length() : next) - i != 4) throw new NumberFormatException(t);
            }
            if (!localeUsesDecimalComma()) throw new NumberFormatException(t);
            commaDecimal = true;
        }
        return commaDecimal ? t.replace(".", "").replace(',', '.') : t.replace(",", "");
    }

    private static boolean localeUsesDecimalComma() {
        return new java.text.DecimalFormatSymbols().getDecimalSeparator() == ',';
    }

    public static String format(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return String.valueOf(value);
        if (value == Math.rint(value) && Math.abs(value) < 1e15) return String.valueOf((long) value);
        // 12 digits hide binary rounding noise; big numbers need more or the integer part itself gets rounded.
        int digits = 12;
        for (double m = 1e10; digits < 15 && Math.abs(value) >= m; m *= 10) digits++;
        java.math.BigDecimal bd = new java.math.BigDecimal(value, new java.math.MathContext(digits));
        String out = Math.abs(value) >= 1e15 || Math.abs(value) < 1e-6
                ? bd.stripTrailingZeros().toString() : bd.stripTrailingZeros().toPlainString();
        return out;
    }

    private static final class Parser {
        private final String s;
        private int pos, depth;

        Parser(String s) {
            this.s = s.replace('×', '*').replace('÷', '/').replace("√", "sqrt").toLowerCase(java.util.Locale.ENGLISH);
        }

        boolean atEnd() {
            return pos >= s.length();
        }

        void skipSpaces() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        private boolean eat(char c) {
            skipSpaces();
            if (!atEnd() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private boolean eatWord(String w) {
            skipSpaces();
            if (s.startsWith(w, pos) && (pos + w.length() >= s.length() || !Character.isLetter(s.charAt(pos + w.length())))) {
                pos += w.length();
                return true;
            }
            return false;
        }

        double parseExpression() {
            double value = parseTerm();
            while (true) {
                if (eat('+')) value += parseTerm();
                else if (eat('-')) value -= parseTerm();
                else break;
            }
            return value;
        }

        double parseTerm() {
            double value = parseUnary();
            while (true) {
                if (eat('*')) value *= parseUnary();
                else if (eat('/')) {
                    double d = parseUnary();
                    if (d == 0) throw new ArithmeticException("div0");
                    value /= d;
                } else if (eat('%') || eatWord("mod")) {   // parsePostfix leaves only a binary % behind
                    double d = parseUnary();
                    if (d == 0) throw new ArithmeticException("div0");
                    value %= d;
                } else if (eatWord("of")) {
                    value *= parseUnary();
                } else if (startsOperand()) {
                    value *= parseUnary();   // implicit multiplication
                } else break;
            }
            return value;
        }

        private boolean startsOperand() {
            skipSpaces();
            if (atEnd()) return false;
            char c = s.charAt(pos);
            // "2 3" is not a product: phone numbers and dates are typed with spaces too.
            if ((Character.isDigit(c) || c == '.') && Character.isDigit(previous())) return false;
            return c == '(' || Character.isDigit(c) || c == '.' || Character.isLetter(c);
        }

        private char previous() {
            int i = pos - 1;
            while (i > 0 && Character.isWhitespace(s.charAt(i))) i--;
            return i < 0 ? ' ' : s.charAt(i);
        }

        double parseUnary() {
            if (++depth > MAX_DEPTH) throw new IllegalStateException("too deep");
            double v;
            if (eat('-')) v = -parseUnary();
            else if (eat('+')) v = parseUnary();
            else v = parsePower();
            depth--;
            return v;
        }

        double parsePower() {
            double base = parsePostfix();
            if (eat('^')) return Math.pow(base, parseUnary());   // right associative
            return base;
        }

        double parsePostfix() {
            double v = parsePrimary();
            while (true) {
                skipSpaces();
                if (!atEnd() && s.charAt(pos) == '!') {
                    pos++;
                    v = factorial(v);
                } else if (!atEnd() && s.charAt(pos) == '%' && !isBinaryPercent()) {
                    pos++;
                    v /= 100.0;
                } else break;
            }
            return v;
        }

        /** "10%3" and "10 % 3" are remainders; "50%", "50% of 8" and "50% 8" are percentages. */
        private boolean isBinaryPercent() {
            int i = pos + 1;
            boolean spaceAfter = i < s.length() && Character.isWhitespace(s.charAt(i));
            if (spaceAfter && pos > 0 && !Character.isWhitespace(s.charAt(pos - 1))) return false;
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
            return i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.' || s.charAt(i) == '(');
        }

        private double factorial(double v) {
            if (v < 0 || v != Math.rint(v) || v > 170) throw new ArithmeticException("fact");
            double r = 1;
            for (int i = 2; i <= (int) v; i++) r *= i;
            return r;
        }

        double parsePrimary() {
            skipSpaces();
            if (atEnd()) throw new IllegalStateException("unexpected end");
            char c = s.charAt(pos);
            if (c == '(') {
                pos++;
                double value = parseExpression();
                if (!eat(')') && !atEnd()) throw new IllegalStateException("missing )");
                return value;
            }
            if (c == '|') {
                pos++;
                double value = Math.abs(parseExpression());
                if (!eat('|')) throw new IllegalStateException("missing |");
                return value;
            }
            if (Character.isLetter(c)) return parseName();
            int start = pos;
            while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.' || s.charAt(pos) == ',')) pos++;
            if (start == pos) throw new IllegalStateException("expected number");
            String number = normalizeNumber(s.substring(start, pos));
            if (pos < s.length() && s.charAt(pos) == 'e' && pos + 1 < s.length()
                    && (Character.isDigit(s.charAt(pos + 1)) || ((s.charAt(pos + 1) == '-' || s.charAt(pos + 1) == '+')
                    && pos + 2 < s.length() && Character.isDigit(s.charAt(pos + 2))))) {
                pos++;
                int es = pos;
                if (s.charAt(pos) == '-' || s.charAt(pos) == '+') pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
                number += "e" + s.substring(es, pos);
            }
            return Double.parseDouble(number);
        }

        private double parseName() {
            int start = pos;
            while (pos < s.length() && Character.isLetter(s.charAt(pos))) pos++;
            if (s.startsWith("log", start) && pos - start == 3 && pos < s.length() && s.charAt(pos) == '2') pos++;
            String name = s.substring(start, pos);
            if (name.equals("pi")) return Math.PI;
            if (name.equals("e")) return Math.E;
            if (name.equals("tau")) return 2 * Math.PI;
            if (name.equals("deg")) return Math.PI / 180;   // "30 deg" → radians via implicit multiplication
            double arg;
            skipSpaces();
            if (!atEnd() && s.charAt(pos) == '(') {
                pos++;
                arg = parseExpression();
                if (!eat(')') && !atEnd()) throw new IllegalStateException("missing )");
            } else {
                arg = parseUnary();
                if (name.equals("sin") || name.equals("cos") || name.equals("tan")) {
                    // The unit belongs to the angle: "sin 30 deg", "cos 2pi".
                    if (eatWord("deg")) arg *= Math.PI / 180;
                    else if (eatWord("pi")) arg *= Math.PI;
                }
            }
            switch (name) {
                case "sqrt": if (arg < 0) throw new ArithmeticException("sqrt"); return Math.sqrt(arg);
                case "cbrt": return Math.cbrt(arg);
                case "sin": return snap(Math.sin(arg));
                case "cos": return snap(Math.cos(arg));
                case "tan": return snap(Math.tan(arg));
                case "asin": return Math.asin(arg);
                case "acos": return Math.acos(arg);
                case "atan": return Math.atan(arg);
                case "ln": return Math.log(arg);
                case "log": return Math.log10(arg);
                case "log2": return Math.log(arg) / Math.log(2);
                case "exp": return Math.exp(arg);
                case "abs": return Math.abs(arg);
                case "floor": return Math.floor(arg);
                case "ceil": return Math.ceil(arg);
                case "round": return round(arg);
                default: throw new IllegalStateException("unknown " + name);
            }
        }

        /** Pi isn't exact in binary, so sin(pi) comes out as 1.2e-16 rather than 0. */
        private static double snap(double v) {
            return Math.abs(v) < 1e-15 ? 0 : v;
        }

        /** Halves go away from zero, as people expect; Math.rint would turn 2.5 into 2. */
        private static double round(double v) {
            double a = Math.abs(v), whole = Math.floor(a);
            if (a - whole >= 0.5) whole++;
            return v < 0 ? -whole : whole;
        }
    }
}
