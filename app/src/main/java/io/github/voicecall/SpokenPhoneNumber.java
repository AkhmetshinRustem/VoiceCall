// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import java.util.List;
import java.util.StringJoiner;
import java.util.regex.Pattern;

final class SpokenPhoneNumber {
    private static final Pattern GROUPED = Pattern.compile("(\\+7|8)([0-9]{3})([0-9]{3})([0-9]{2})([0-9]{2})");
    private static final List<String> RUSSIAN_SMALL = List.of(
            "ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
            "десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать",
            "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать", "девятнадцать");
    private static final List<String> ENGLISH_SMALL = List.of(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen");
    private static final List<String> RUSSIAN_TENS = List.of(
            "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят", "восемьдесят", "девяносто");
    private static final List<String> ENGLISH_TENS = List.of(
            "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety");
    private static final List<String> RUSSIAN_HUNDREDS = List.of(
            "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот", "семьсот", "восемьсот", "девятьсот");

    private final List<String> small;
    private final List<String> tens;
    private final boolean russian;

    SpokenPhoneNumber(boolean russian) {
        this.russian = russian;
        small = russian ? RUSSIAN_SMALL : ENGLISH_SMALL;
        tens = russian ? RUSSIAN_TENS : ENGLISH_TENS;
    }

    String full(String number) {
        return format(number, true);
    }

    String forConfirmation(String number, boolean multipleNumbers) {
        return format(number, multipleNumbers);
    }

    private String format(String number, boolean fullForOtherFormats) {
        var match = GROUPED.matcher(number);
        if (match.matches()) {
            StringJoiner groups = new StringJoiner(", ");
            groups.add(match.group(1).equals("+7") ? plus() + " " + small.get(7) : small.get(8));
            for (int group = 2; group <= match.groupCount(); group++) {
                groups.add(cardinalGroup(match.group(group)));
            }
            return groups.toString();
        }
        if (fullForOtherFormats) return digitByDigit(number);

        String digits = number.startsWith("+") ? number.substring(1) : number;
        return (russian ? "последние цифры: " : "ending in: ")
                + digitByDigit(digits.substring(Math.max(0, digits.length() - 4)));
    }

    private String cardinalGroup(String digits) {
        StringJoiner words = new StringJoiner(" ");
        int start = 0;
        while (start < digits.length() - 1 && digits.charAt(start) == '0') {
            words.add(small.get(0));
            start++;
        }

        int value = Integer.parseInt(digits.substring(start));
        if (value >= 100) {
            int hundreds = value / 100;
            words.add(russian ? RUSSIAN_HUNDREDS.get(hundreds - 1) : small.get(hundreds) + " hundred");
            value %= 100;
            if (value == 0) return words.toString();
        }
        if (value < 20) {
            words.add(small.get(value));
        } else {
            String decade = tens.get(value / 10 - 2);
            int units = value % 10;
            words.add(units == 0 ? decade : decade + (russian ? " " : "-") + small.get(units));
        }
        return words.toString();
    }

    private String digitByDigit(String number) {
        StringJoiner words = new StringJoiner(", ");
        for (int i = 0; i < number.length(); i++) {
            char digit = number.charAt(i);
            words.add(digit == '+' ? plus() : small.get(digit - '0'));
        }
        return words.toString();
    }

    private String plus() {
        return russian ? "плюс" : "plus";
    }
}
