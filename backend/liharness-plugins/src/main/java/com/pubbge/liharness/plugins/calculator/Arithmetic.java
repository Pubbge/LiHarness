package com.pubbge.liharness.plugins.calculator;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * 四则运算求值，用递归下降解析：表达式 = 项 {(+|-) 项}，项 = 因子 {(*|/) 因子}，因子 = [-] (数字 | ( 表达式 ))。
 * 用 BigDecimal 计算，避免 0.1 + 0.2 这类二进制浮点误差。
 */
final class Arithmetic {

    private static final MathContext PRECISION = new MathContext(20, RoundingMode.HALF_EVEN);

    private final String text;
    private int position;

    private Arithmetic(String text) {
        this.text = text;
    }

    /**
     * @throws IllegalArgumentException 表达式不合法或除以零
     */
    static BigDecimal evaluate(String expression) {
        Arithmetic parser = new Arithmetic(expression.replace('×', '*').replace('÷', '/').replace('（', '(').replace('）', ')'));
        BigDecimal value = parser.expression();
        parser.skipSpaces();
        if (parser.position != parser.text.length()) {
            throw new IllegalArgumentException("表达式在第 " + (parser.position + 1) + " 个字符处无法识别：" + expression);
        }
        return value;
    }

    static String format(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }

    private BigDecimal expression() {
        BigDecimal value = term();
        while (true) {
            if (accept('+')) {
                value = value.add(term());
            } else if (accept('-')) {
                value = value.subtract(term());
            } else {
                return value;
            }
        }
    }

    private BigDecimal term() {
        BigDecimal value = factor();
        while (true) {
            if (accept('*')) {
                value = value.multiply(factor());
            } else if (accept('/')) {
                BigDecimal divisor = factor();
                if (divisor.signum() == 0) {
                    throw new IllegalArgumentException("不能除以零");
                }
                value = value.divide(divisor, PRECISION);
            } else {
                return value;
            }
        }
    }

    private BigDecimal factor() {
        if (accept('-')) {
            return factor().negate();
        }
        if (accept('(')) {
            BigDecimal value = expression();
            if (!accept(')')) {
                throw new IllegalArgumentException("缺少右括号");
            }
            return value;
        }
        skipSpaces();
        int start = position;
        while (position < text.length() && (Character.isDigit(text.charAt(position)) || text.charAt(position) == '.')) {
            position++;
        }
        if (start == position) {
            throw new IllegalArgumentException("第 " + (position + 1) + " 个字符处应为数字");
        }
        return new BigDecimal(text.substring(start, position));
    }

    private boolean accept(char expected) {
        skipSpaces();
        if (position < text.length() && text.charAt(position) == expected) {
            position++;
            return true;
        }
        return false;
    }

    private void skipSpaces() {
        while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
            position++;
        }
    }
}
