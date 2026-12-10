package dev.pixelprobe.mobile;

import java.text.Normalizer;

/** Canonical Japanese evidence and readback text used for comparison. */
final class JapaneseSpeech {
    private JapaneseSpeech() {}

    static String normalize(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("[\\p{P}\\p{Z}\\s]", "");
        return normalizeNumbers(normalized);
    }

    static String normalizeNumbers(String normalized) {
        java.util.regex.Matcher numbers = java.util.regex.Pattern
                .compile("[一二三四五六七八九]?十[一二三四五六七八九]?|[一二三四五六七八九](?=階|分|時|番|ターミナル)")
                .matcher(normalized);
        StringBuffer canonical = new StringBuffer();
        String digits = "〇一二三四五六七八九";
        while (numbers.find()) {
            String value = numbers.group();
            int ten = value.indexOf('十');
            int amount = digits.indexOf(value.charAt(0));
            if (ten >= 0) {
                int tens = ten == 0 ? 1 : amount;
                int ones = ten == value.length() - 1 ? 0 : digits.indexOf(value.charAt(ten + 1));
                amount = tens * 10 + ones;
            }
            numbers.appendReplacement(canonical, Integer.toString(amount));
        }
        return numbers.appendTail(canonical).toString();
    }

}
