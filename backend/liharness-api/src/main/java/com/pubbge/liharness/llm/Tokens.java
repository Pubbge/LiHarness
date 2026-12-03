package com.pubbge.liharness.llm;

/**
 * token 数估算：中日韩字符按一字一个 token，其余按四个字符一个 token。
 * 与真实分词有出入，只用于展示上下文构成和决定何时压缩，不用于计费。
 */
public final class Tokens {

    private Tokens() {
    }

    public static long estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        long wide = 0;
        long other = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isWide(cp)) {
                wide++;
            } else {
                other++;
            }
            i += Character.charCount(cp);
        }
        return wide + (other + 3) / 4;
    }

    private static boolean isWide(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3000 && cp <= 0x303F) || (cp >= 0xFF00 && cp <= 0xFFEF);
    }
}
