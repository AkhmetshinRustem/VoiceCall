// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import android.content.ContentResolver;
import android.content.res.Resources;
import android.database.Cursor;
import android.provider.ContactsContract.CommonDataKinds.Nickname;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Data;
import android.telephony.PhoneNumberUtils;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class ContactDirectory {
    private static final int MAX_GRAMMAR_PHRASES = 1500;
    private static final Pattern REQUEST_PREFIX = Pattern.compile(
            "^(?:пожалуйста |please )?(?:позвони(?:ть)?|набери|call|dial)(?: пожалуйста| please)? ");
    private static final Pattern REQUEST_SUFFIX = Pattern.compile(" (?:пожалуйста|please)$");
    record Number(String value, String label) {}
    private record Match(Contact contact, double score) {}

    static final class Contact {
        final String name;
        final Set<String> names = new LinkedHashSet<>();
        final Set<String> spokenNames = new LinkedHashSet<>();
        final Map<String, Number> numbers = new LinkedHashMap<>();

        Contact(String name) {
            this.name = name;
            addName(name);
        }

        void addName(String name) {
            names.add(normalize(name));
            spokenNames.add(normalize(name, true));
        }
    }

    private final List<Contact> contacts;

    private ContactDirectory(List<Contact> contacts) {
        this.contacts = contacts;
    }

    static ContactDirectory read(ContentResolver resolver, Resources resources) {
        Map<Long, Contact> contacts = new LinkedHashMap<>();
        String[] columns = {Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER,
                Phone.NORMALIZED_NUMBER, Phone.TYPE, Phone.LABEL};
        try (Cursor rows = resolver.query(Phone.CONTENT_URI, columns, null, null,
                Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC")) {
            if (rows == null) throw new IllegalStateException("Contact provider unavailable");
            while (rows.moveToNext()) {
                String name = rows.getString(1);
                String rawNumber = rows.getString(2);
                if (name == null || name.isBlank() || rawNumber == null) continue;
                if (!rawNumber.matches("[+0-9().\\s\\p{Zs}-]+")) continue;
                String number = PhoneNumberUtils.normalizeNumber(rawNumber);
                if (!number.matches("\\+?[0-9]{1,32}")) continue;
                String canonical = rows.getString(3);
                String key = canonical == null || canonical.isEmpty() ? number : canonical;
                String label = Phone.getTypeLabel(resources, rows.getInt(4), rows.getString(5)).toString();
                contacts.computeIfAbsent(rows.getLong(0), id -> new Contact(name))
                        .numbers.putIfAbsent(key, new Number(number, label));
            }
        }

        try (Cursor rows = resolver.query(Data.CONTENT_URI,
                new String[]{Data.CONTACT_ID, Nickname.NAME}, Data.MIMETYPE + "=?",
                new String[]{Nickname.CONTENT_ITEM_TYPE}, null)) {
            while (rows != null && rows.moveToNext()) {
                Contact contact = contacts.get(rows.getLong(0));
                String alias = rows.getString(1);
                if (contact != null && alias != null && !alias.isBlank()) {
                    contact.addName(alias);
                }
            }
        }
        return new ContactDirectory(new ArrayList<>(contacts.values()));
    }

    List<Contact> find(List<String> hypotheses) {
        List<String> queries = hypotheses.stream().map(ContactDirectory::normalize)
                .map(text -> REQUEST_PREFIX.matcher(text).replaceFirst(""))
                .map(text -> REQUEST_SUFFIX.matcher(text).replaceFirst(""))
                .collect(java.util.stream.Collectors.toList());
        List<Match> matches = new ArrayList<>();
        for (Contact contact : contacts) {
            double best = 0;
            for (int i = 0; i < queries.size(); i++) {
                String query = queries.get(i);
                if (query.isEmpty()) continue;
                for (String name : contact.names) {
                    best = Math.max(best, score(query, name) - i * 0.04);
                }
            }
            if (best >= 0.68) matches.add(new Match(contact, best));
        }
        matches.sort(Comparator.comparingDouble(Match::score).reversed());
        if (matches.isEmpty()) return List.of();
        double cutoff = Math.max(0.68, matches.get(0).score() - 0.20);
        return matches.stream().filter(match -> match.score() + 1e-9 >= cutoff)
                .map(Match::contact).collect(java.util.stream.Collectors.toList());
    }

    List<String> recognitionPhrases(Predicate<String> knownWord) {
        Set<String> phrases = new LinkedHashSet<>();
        Map<String, Boolean> vocabulary = new LinkedHashMap<>();
        for (Contact contact : contacts) {
            for (String name : contact.spokenNames) {
                List<String> words = List.of(name.split(" "));
                if (words.size() <= 5 && words.stream().allMatch(word -> known(word, knownWord, vocabulary))) {
                    phrases.add(name);
                }
                for (String word : words) {
                    if (word.length() >= 2 && known(word, knownWord, vocabulary)) phrases.add(word);
                }
                if (phrases.size() >= MAX_GRAMMAR_PHRASES) return List.of();
            }
        }
        return new ArrayList<>(phrases);
    }

    private static boolean known(String word, Predicate<String> knownWord, Map<String, Boolean> vocabulary) {
        return word.chars().allMatch(Character::isLetter) && !word.isEmpty()
                && vocabulary.computeIfAbsent(word, knownWord::test);
    }

    static String normalize(String text) {
        return normalize(text, false);
    }

    private static String normalize(String text, boolean preserveYo) {
        String decomposed = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        if (preserveYo) decomposed = decomposed.replace("е\u0308", "ё");
        return decomposed.replace("и\u0306", "й").replaceAll("\\p{M}+", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static double score(String query, String name) {
        if (query.equals(name)) return 1;
        String[] queryWords = query.split(" ");
        String[] nameWords = name.split(" ");
        if (queryWords.length > nameWords.length) return similarity(query, name);
        boolean[] used = new boolean[nameWords.length];
        double sum = 0;
        for (String word : queryWords) {
            int bestIndex = -1;
            double best = 0;
            for (int i = 0; i < nameWords.length; i++) {
                if (used[i]) continue;
                double candidate = similarity(word, nameWords[i]);
                if (candidate > best) {
                    best = candidate;
                    bestIndex = i;
                }
            }
            if (bestIndex < 0 || best < 0.60) return 0;
            used[bestIndex] = true;
            sum += best;
        }
        return sum / queryWords.length * (queryWords.length == nameWords.length ? 1 : 0.94);
    }

    private static double similarity(String left, String right) {
        if (left.equals(right)) return 1;
        if (left.length() == right.length() && left.length() >= 3
                && left.regionMatches(0, right, 0, left.length() - 1)
                && (left.endsWith("у") && right.endsWith("а")
                    || left.endsWith("ю") && right.endsWith("я"))) return 0.92;
        int length = Math.max(left.length(), right.length());
        if (Math.min(left.length(), right.length()) < 3) return 0;
        int[][] distance = new int[left.length() + 1][right.length() + 1];
        for (int i = 0; i <= left.length(); i++) distance[i][0] = i;
        for (int j = 0; j <= right.length(); j++) distance[0][j] = j;
        for (int i = 1; i <= left.length(); i++) {
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                distance[i][j] = Math.min(distance[i - 1][j - 1] + cost,
                        1 + Math.min(distance[i - 1][j], distance[i][j - 1]));
                if (i > 1 && j > 1 && left.charAt(i - 1) == right.charAt(j - 2)
                        && left.charAt(i - 2) == right.charAt(j - 1)) {
                    distance[i][j] = Math.min(distance[i][j], distance[i - 2][j - 2] + 1);
                }
            }
        }
        return 1.0 - (double) distance[left.length()][right.length()] / length;
    }
}
