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
            "^(?:пожалуйста |please )?(?:позвони(?:ть)?|набери|вызови|звони|call|dial)(?: пожалуйста| please)? ");
    private static final Pattern REQUEST_SUFFIX = Pattern.compile(" (?:пожалуйста|please)$");
    private static final Pattern NAME_BOUNDARY = Pattern.compile(
            "(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})");
    record Number(String value, String label) {}
    private record Match(Contact contact, double score) {}

    static final class Contact {
        final String name;
        final Map<String, ContactNameMatcher.Name> names = new LinkedHashMap<>();
        final Set<String> spokenNames = new LinkedHashSet<>();
        final Map<String, Number> numbers = new LinkedHashMap<>();

        Contact(String name) {
            this.name = name;
            addName(name);
        }

        void addName(String name) {
            addVariant(name);
            String separated = NAME_BOUNDARY.matcher(name).replaceAll(" ");
            if (!separated.equals(name)) addVariant(separated);
        }

        private void addVariant(String name) {
            String normalized = normalize(name);
            if (normalized.isEmpty()) return;
            names.computeIfAbsent(normalized, ContactNameMatcher.Name::new);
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
        List<ContactNameMatcher.Name> queries = hypotheses.stream().map(ContactDirectory::normalize)
                .map(text -> REQUEST_PREFIX.matcher(text).replaceFirst(""))
                .map(text -> REQUEST_SUFFIX.matcher(text).replaceFirst(""))
                .filter(text -> !text.isEmpty()).distinct().map(ContactNameMatcher.Name::new)
                .collect(java.util.stream.Collectors.toList());
        List<Match> matches = new ArrayList<>();
        for (Contact contact : contacts) {
            double best = 0;
            for (int i = 0; i < queries.size(); i++) {
                for (ContactNameMatcher.Name name : contact.names.values()) {
                    best = Math.max(best, ContactNameMatcher.score(queries.get(i), name) - i * 0.025);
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
        Set<String> parts = new LinkedHashSet<>();
        Map<String, Boolean> vocabulary = new LinkedHashMap<>();
        for (Contact contact : contacts) {
            for (String name : contact.spokenNames) {
                List<String> words = List.of(name.split(" "));
                if (words.size() <= 5 && words.stream().allMatch(word -> known(word, knownWord, vocabulary))) {
                    phrases.add(name);
                    if (phrases.size() == MAX_GRAMMAR_PHRASES) return new ArrayList<>(phrases);
                }
                if (parts.size() < MAX_GRAMMAR_PHRASES) {
                    for (String word : words) {
                        if (word.length() >= 2 && known(word, knownWord, vocabulary)) parts.add(word);
                        if (parts.size() == MAX_GRAMMAR_PHRASES) break;
                    }
                }
            }
        }
        for (String part : parts) {
            phrases.add(part);
            if (phrases.size() == MAX_GRAMMAR_PHRASES) break;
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
}
