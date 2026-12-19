// SPDX-License-Identifier: GPL-3.0-only
package io.github.voicecall;

import org.vosk.Model;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

final class VoiceDialog {
    private static final int CONTACT_PAGE_SIZE = 3;
    private static final int NUMBER_PAGE_SIZE = 4;
    private final VoiceAudio audio;
    private final SpokenPhoneNumber phoneSpeech;
    private final boolean russian;
    private final String stop;
    private final String yes;
    private final String no;
    private final String next;
    private final List<String> choices;
    private final List<String> ordinals;

    VoiceDialog(VoiceAudio audio, boolean russian) {
        this.audio = audio;
        this.russian = russian;
        phoneSpeech = new SpokenPhoneNumber(russian);
        stop = say("стоп", "stop");
        yes = say("да позвони", "yes call");
        no = say("нет", "no");
        next = say("дальше", "next");
        choices = russian ? List.of("один", "два", "три", "четыре")
                : List.of("one", "two", "three", "four");
        ordinals = russian ? List.of("первый", "второй", "третий", "четвёртый")
                : List.of("first", "second", "third", "fourth");
    }

    String run(Model model, Supplier<ContactDirectory> directory) throws Exception {
        ContactDirectory phoneBook = directory.get();
        List<String> phrases = audio.contactPhrases(model, phoneBook);
        List<String> names = audio.listenForName(model, phrases, stop,
                say("Кому вы хотите позвонить?", "Who would you like to call?"));
        if (names.stream().map(ContactDirectory::normalize).anyMatch(this::stopped)) return null;
        List<ContactDirectory.Contact> contacts = phoneBook.find(names);
        if (contacts.isEmpty()) {
            names = audio.listenForName(model, phrases, stop,
                    say("Повторите имя или назовите часть имени контакта.",
                            "Repeat the name or say part of the contact's name."));
            if (names.stream().map(ContactDirectory::normalize).anyMatch(this::stopped)) return null;
            contacts = phoneBook.find(names);
        }
        if (contacts.isEmpty()) {
            audio.speak(say("Контакт не найден.", "No matching contact."));
            return null;
        }
        List<ContactDirectory.Contact> candidates = contacts;
        ContactDirectory.Contact contact = choose(model, candidates, CONTACT_PAGE_SIZE,
                say("Выберите контакт.", "Choose a contact."), candidate -> {
                    boolean duplicate = candidates.stream().anyMatch(other -> other != candidate
                            && ContactDirectory.normalize(candidate.name)
                            .equals(ContactDirectory.normalize(other.name)));
                    String firstNumber = candidate.numbers.values().iterator().next().value();
                    return duplicate ? bounded(candidate.name) + ". " + phoneSpeech.full(firstNumber)
                            : bounded(candidate.name);
                });
        if (contact == null) return null;
        List<ContactDirectory.Number> numbers = new ArrayList<>(contact.numbers.values());
        ContactDirectory.Number number = choose(model, numbers, NUMBER_PAGE_SIZE,
                say("Выберите номер.", "Choose a number."),
                candidate -> bounded(candidate.label()) + ". " + phoneSpeech.full(candidate.value()));
        if (number == null) return null;

        String shortYes = say("да", "yes");
        List<String> confirmation = List.of(shortYes, yes, no, stop, "[unk]");
        audio.speak(say("Позвонить?", "Call this contact?"));
        String spokenNumber = phoneSpeech.forConfirmation(number.value(), numbers.size() > 1);
        audio.speak(bounded(contact.name) + ". " + spokenNumber + ".");
        for (int attempt = 0; attempt < 2; attempt++) {
            String prompt = attempt == 0 ? say("Скажите да или нет.", "Say yes or no.")
                    : say("Повторите: да или нет.", "Please repeat: yes or no.");
            String answer = first(audio.listen(model, confirmation, prompt));
            if (shortYes.equals(answer) || yes.equals(answer)) return number.value();
            if (stopped(answer)) return null;
            if (no.equals(answer)) break;
        }
        audio.speak(say("Вызов отменён.", "Call cancelled."));
        return null;
    }

    private <T> T choose(Model model, List<T> options, int pageSize, String question,
                         Function<T, String> description) throws Exception {
        if (options.size() == 1) return options.get(0);
        for (int start = 0; start < options.size(); start += pageSize) {
            int count = Math.min(pageSize, options.size() - start);
            boolean more = start + count < options.size();
            List<String> grammar = new ArrayList<>(choices.subList(0, count));
            grammar.addAll(ordinals.subList(0, count));
            grammar.addAll(List.of(stop, no, "[unk]"));
            if (more) grammar.add(next);

            StringBuilder prompt = new StringBuilder(question);
            for (int i = 0; i < count; i++) {
                prompt.append(' ').append(choices.get(i)).append(". ")
                        .append(description.apply(options.get(start + i))).append('.');
            }
            prompt.append(count == 1 ? say(" Скажите: первый.", " Say: first.")
                    : say(" Скажите, например: первый или второй.", " Say, for example: first or second."));
            if (more) prompt.append(say(" Для других вариантов скажите: дальше.",
                                       " For more options, say: next."));
            for (int attempt = 0; attempt < 2; attempt++) {
                String questionForAttempt = attempt == 0 ? prompt.toString()
                        : say("Повторите номер варианта.", "Repeat the option number.");
                String answer = first(audio.listen(model, grammar, questionForAttempt));
                if (stopped(answer) || no.equals(answer)) return null;
                int selection = selection(answer);
                if (selection >= 0 && selection < count) return options.get(start + selection);
                if (more && next.equals(answer)) break;
                if (attempt == 1) {
                    audio.speak(say("Вариант не выбран.", "No option selected."));
                    return null;
                }
            }
        }
        return null;
    }

    int selection(String answer) {
        String normalized = ContactDirectory.normalize(answer);
        int cardinal = choices.indexOf(normalized);
        if (cardinal >= 0) return cardinal;
        for (int i = 0; i < ordinals.size(); i++) {
            if (ContactDirectory.normalize(ordinals.get(i)).equals(normalized)) return i;
        }
        return -1;
    }

    private boolean stopped(String phrase) {
        return stop.equals(phrase) || (stop + " " + stop).equals(phrase)
                || ("unk " + stop).equals(phrase);
    }

    private static String first(List<String> result) {
        return result.isEmpty() ? "" : ContactDirectory.normalize(result.get(0));
    }

    private static String bounded(String text) {
        return text.substring(0, text.offsetByCodePoints(0, Math.min(80, text.codePointCount(0, text.length()))))
                .replaceAll("[\\p{Cntrl}\\p{Cf}]", " ");
    }

    private String say(String ru, String en) {
        return russian ? ru : en;
    }
}
