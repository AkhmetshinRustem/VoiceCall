// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import java.util.Arrays;
import java.util.regex.Pattern;

final class ContactNameMatcher {
    private static final Pattern REPEATED_LETTER = Pattern.compile("(\\p{L})\\1+");
    private static final Pattern LATIN_SOFT_C = Pattern.compile("c(?=[eiy])");
    private static final String RUSSIAN = "абвгдежзийклмнопрстуфхцчшщъыьэюя";
    private static final String[] TRANSLITERATION = {
            "a", "b", "v", "g", "d", "e", "zh", "z", "i", "y", "k", "l", "m", "n", "o",
            "p", "r", "s", "t", "u", "f", "kh", "ts", "ch", "sh", "shch", "", "y", "", "e", "yu", "ya"
    };

    record Name(String text, Word[] words, Word joined) {
        Name(String text) {
            this(text, Arrays.stream(text.split(" +")).map(Word::new).toArray(Word[]::new),
                    new Word(text.replace(" ", "")));
        }
    }

    private record Word(String text, String sound) {
        Word(String text) {
            this(text, soundKey(text));
        }
    }

    static double score(Name query, Name name) {
        if (query.text().equals(name.text())) return 1;
        if (query.joined().text().equals(name.joined().text())) return 0.97;

        Word[] requested = query.words();
        Word[] stored = name.words();
        double best = 0;
        if (requested.length == 1 || stored.length == 1) {
            best = Math.min(0.91, wordScore(query.joined(), name.joined()));
        }

        boolean[] used = new boolean[stored.length];
        int matches = 0;
        double sum = 0;
        for (Word word : requested) {
            int bestIndex = -1;
            double bestWord = 0;
            for (int i = 0; i < stored.length; i++) {
                if (used[i]) continue;
                double candidate = wordScore(word, stored[i]);
                if (candidate > bestWord) {
                    bestWord = candidate;
                    bestIndex = i;
                }
            }
            if (bestWord >= 0.60) {
                used[bestIndex] = true;
                matches++;
                sum += bestWord;
            }
        }
        if (matches == requested.length) {
            double coverage = requested.length == stored.length ? 1 : 0.94;
            return Math.max(best, sum / matches * coverage);
        }
        // Require two matching parts when ignoring words from a noisy transcription.
        if (matches >= 2 && matches * 2 >= requested.length && matches * 2 >= stored.length) {
            double coverage = (double) matches / Math.max(requested.length, stored.length);
            best = Math.max(best, sum / matches * (0.80 + 0.16 * coverage));
        }
        return best;
    }

    private static double wordScore(Word left, Word right) {
        String query = left.text();
        String name = right.text();
        if (query.equals(name)) return 1;
        if (query.length() == name.length() && query.length() >= 3
                && query.regionMatches(0, name, 0, query.length() - 1)
                && (query.endsWith("у") && name.endsWith("а")
                    || query.endsWith("ю") && name.endsWith("я"))) return 0.92;
        double written = similarity(query, name);
        // Keep short words and initials selective. A changed sound there can change the entire name.
        if (Math.min(query.length(), name.length()) < 4) {
            boolean differentScripts = Character.UnicodeScript.of(query.codePointAt(0))
                    != Character.UnicodeScript.of(name.codePointAt(0));
            return differentScripts && left.sound().length() >= 3 && left.sound().equals(right.sound())
                    ? 0.90 : written;
        }
        double spoken = 0.90 * similarity(left.sound(), right.sound());
        return Math.max(written, spoken);
    }

    private static String soundKey(String word) {
        StringBuilder latin = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            char letter = word.charAt(i);
            int index = RUSSIAN.indexOf(letter);
            if (index < 0) latin.append(letter);
            else latin.append(TRANSLITERATION[index]);
        }
        String sound = latin.toString().replace("ph", "f").replace("ck", "k").replace("qu", "k");
        sound = LATIN_SOFT_C.matcher(sound).replaceAll("s");
        sound = sound.replace("ch", "č").replace("sh", "š").replace("zh", "ž")
                .replace("kh", "h").replace("ts", "ț").replace('c', 'k')
                .replace('o', 'a').replace('e', 'i');
        sound = REPEATED_LETTER.matcher(sound).replaceAll("$1");
        if (sound.isEmpty()) return sound;
        int voiced = "bdgvzž".indexOf(sound.charAt(sound.length() - 1));
        return voiced < 0 ? sound : sound.substring(0, sound.length() - 1) + "ptkfsš".charAt(voiced);
    }

    private static double similarity(String left, String right) {
        if (Math.min(left.length(), right.length()) < 3) return 0;
        if (left.equals(right)) return 1;
        int length = Math.max(left.length(), right.length());
        if (Math.abs(left.length() - right.length()) * 2 > length) return 0;
        int[] previousPrevious = new int[right.length() + 1];
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) previous[j] = j;
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(previous[j - 1] + cost, 1 + Math.min(previous[j], current[j - 1]));
                if (i > 1 && j > 1 && left.charAt(i - 1) == right.charAt(j - 2)
                        && left.charAt(i - 2) == right.charAt(j - 1)) {
                    current[j] = Math.min(current[j], previousPrevious[j - 2] + 1);
                }
            }
            int[] reuse = previousPrevious;
            previousPrevious = previous;
            previous = current;
            current = reuse;
        }
        return 1.0 - (double) previous[right.length()] / length;
    }
}
