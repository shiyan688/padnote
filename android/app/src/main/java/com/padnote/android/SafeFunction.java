package com.padnote.android;

import java.util.Arrays;
import java.util.Locale;

/** Bounded offline expression parser that builds one reusable expression tree. */
final class SafeFunction {
    interface Node {
        double evaluate(double x);
    }

    private static final String[] SUPPORTED_FUNCTIONS = {
            "sin", "cos", "tan", "sqrt", "abs", "log", "ln", "exp"
    };
    private final Node root;

    private SafeFunction(Node root) {
        this.root = root;
    }

    static SafeFunction parse(String source) {
        if (source == null || source.length() > 120) {
            throw new IllegalArgumentException("formula_too_long");
        }

        String normalized = normalize(source);
        Parser parser = new Parser(normalized);
        Node root = parser.parseExpression();
        parser.skipWhitespace();
        if (parser.position != normalized.length()) throw parser.invalidExpression();
        return new SafeFunction(root);
    }

    private static String normalize(String source) {
        String normalized = source.trim()
                .replace('−', '-')
                .replace('–', '-')
                .replace("²", "^2")
                .replace("³", "^3");
        if (normalized.matches("(?i)^y\\s*=.*")) {
            normalized = normalized.substring(normalized.indexOf('=') + 1).trim();
        }
        return normalized;
    }

    double at(double x) {
        try {
            double value = root.evaluate(x);
            return Double.isFinite(value) && Math.abs(value) <= 1e9 ? value : Double.NaN;
        } catch (ArithmeticException invalidAtPoint) {
            return Double.NaN;
        }
    }

    private static final class Parser {
        private final String source;
        private int position;

        Parser(String source) {
            this.source = source;
        }

        Node parseExpression() {
            Node left = parseTerm();
            while (true) {
                if (consume('+')) {
                    Node first = left;
                    Node second = parseTerm();
                    left = x -> first.evaluate(x) + second.evaluate(x);
                } else if (consume('-')) {
                    Node first = left;
                    Node second = parseTerm();
                    left = x -> first.evaluate(x) - second.evaluate(x);
                } else {
                    return left;
                }
            }
        }

        Node parseTerm() {
            Node left = parseUnary();
            while (true) {
                if (consume('*')) {
                    Node first = left;
                    Node second = parseUnary();
                    left = x -> first.evaluate(x) * second.evaluate(x);
                } else if (consume('/')) {
                    Node numerator = left;
                    Node denominator = parseUnary();
                    left = x -> {
                        double divisor = denominator.evaluate(x);
                        return divisor == 0 ? Double.NaN : numerator.evaluate(x) / divisor;
                    };
                } else {
                    return left;
                }
            }
        }

        // Signs wrap powers: -x^2 means -(x^2). A power's right side is unary,
        // so negative exponents and right associativity work: 2^-2, 2^3^2.
        Node parseUnary() {
            if (consume('+')) return parseUnary();
            if (consume('-')) {
                Node operand = parseUnary();
                return x -> -operand.evaluate(x);
            }
            return parsePower();
        }

        Node parsePower() {
            Node base = parseAtom();
            if (!consume('^')) return base;
            Node exponent = parseUnary();
            return x -> Math.pow(base.evaluate(x), exponent.evaluate(x));
        }

        Node parseAtom() {
            skipWhitespace();
            if (consume('(')) {
                Node nested = parseExpression();
                if (!consume(')')) throw invalidExpression();
                return nested;
            }

            if (position < source.length() && isNumberStart(source.charAt(position))) {
                return parseNumber();
            }
            return parseNameOrVariable();
        }

        private Node parseNumber() {
            int start = position;
            boolean decimalPointSeen = false;
            while (position < source.length()) {
                char current = source.charAt(position);
                if (Character.isDigit(current)) {
                    position++;
                } else if (current == '.' && !decimalPointSeen) {
                    decimalPointSeen = true;
                    position++;
                } else {
                    break;
                }
            }

            try {
                double value = Double.parseDouble(source.substring(start, position));
                return x -> value;
            } catch (NumberFormatException invalidNumber) {
                throw invalidExpression();
            }
        }

        private Node parseNameOrVariable() {
            int start = position;
            while (position < source.length() && Character.isLetter(source.charAt(position))) {
                position++;
            }
            if (start == position) throw invalidExpression();

            String name = source.substring(start, position).toLowerCase(Locale.ROOT);
            if ("x".equals(name)) return x -> x;
            if ("pi".equals(name)) return x -> Math.PI;
            if ("e".equals(name)) return x -> Math.E;
            if (!isSupportedFunction(name)) {
                throw new IllegalArgumentException("formula_unknown_function");
            }
            if (!consume('(')) throw invalidExpression();

            Node argument = parseExpression();
            if (!consume(')')) throw invalidExpression();
            return functionNode(name, argument);
        }

        private boolean isSupportedFunction(String name) {
            return Arrays.asList(SUPPORTED_FUNCTIONS).contains(name);
        }

        private Node functionNode(String name, Node argument) {
            switch (name) {
                case "sin": return x -> Math.sin(argument.evaluate(x));
                case "cos": return x -> Math.cos(argument.evaluate(x));
                case "tan": return x -> Math.tan(argument.evaluate(x));
                case "sqrt": return x -> Math.sqrt(argument.evaluate(x));
                case "abs": return x -> Math.abs(argument.evaluate(x));
                case "log":
                case "ln": return x -> Math.log(argument.evaluate(x));
                case "exp": return x -> Math.exp(argument.evaluate(x));
                default: throw invalidExpression();
            }
        }

        private boolean consume(char expected) {
            skipWhitespace();
            if (position >= source.length() || source.charAt(position) != expected) return false;
            position++;
            return true;
        }

        private void skipWhitespace() {
            while (position < source.length() && Character.isWhitespace(source.charAt(position))) {
                position++;
            }
        }

        private static boolean isNumberStart(char value) {
            return Character.isDigit(value) || value == '.';
        }

        private IllegalArgumentException invalidExpression() {
            return new IllegalArgumentException("formula_invalid_at_" + position);
        }
    }
}
