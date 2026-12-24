package com.piko.launcher.core;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ranks {@link AppInfo}/{@link ContactInfo} entries against a query. Prefix
 * and word-boundary matches dominate, a subsequence fallback catches fuzzy
 * typing, multi-word queries require every word to match somewhere, usage
 * count breaks ties, and {@link SearchLearningStore} gives a dominant boost
 * to whatever the user has actually picked for this exact query before —
 * so the ranking keeps improving with use instead of staying static.
 */
public final class SearchEngine {

    private static final int SCORE_EXACT = 1000;
    private static final int SCORE_PREFIX = 800;
    private static final int SCORE_WORD_PREFIX = 650;
    private static final int SCORE_INITIALS = 500;
    private static final int SCORE_CONTAINS = 350;
    private static final int SCORE_FUZZY_BASE = 150;
    private static final int SCORE_CONTACT_BIAS = 20;
    private static final int LEARNING_BOOST_WEIGHT = 3000;
    private static final int NO_MATCH = Integer.MIN_VALUE;

    private final UsageStore usageStore;
    private final SearchLearningStore learningStore;

    public SearchEngine(UsageStore usageStore, SearchLearningStore learningStore) {
        this.usageStore = usageStore;
        this.learningStore = learningStore;
    }

    /** App-only listing (app picker dialogs). Empty query returns all apps, frecency-sorted. */
    public List<AppInfo> search(List<AppInfo> source, String rawQuery) {
        String query = rawQuery == null ? "" : fold(rawQuery.trim());
        List<AppInfo> result = new ArrayList<>(source.size());
        List<Scored<AppInfo>> scored = new ArrayList<>(source.size());

        if (com.piko.launcher.util.Compat.isEmpty(query)) {
            for (AppInfo app : source) scored.add(new Scored<>(app, usageStore.count(app.key())));
            Collections.sort(scored, (a, b) -> a.score != b.score ? b.score - a.score
                    : a.item.labelLower.compareTo(b.item.labelLower));
        } else {
            String[] words = words(query);
            JSONObject learned = learningStore.countsFor(rawQuery);
            for (AppInfo app : source) {
                int s = scoreApp(app, words, learned);
                if (s != NO_MATCH) scored.add(new Scored<>(app, s));
            }
            Collections.sort(scored, (a, b) -> b.score - a.score);
        }
        for (Scored<AppInfo> s : scored) result.add(s.item);
        return result;
    }

    /**
     * Ranks apps and contacts together into one relevance-sorted list.
     * Empty query returns nothing — Piko's home page starts blank and only
     * fills in once the user actually starts typing.
     */
    public List<SearchResult> searchAll(List<AppInfo> apps, List<ContactInfo> contactsSource, String rawQuery) {
        String query = rawQuery == null ? "" : fold(rawQuery.trim());
        List<SearchResult> result = new ArrayList<>();
        if (com.piko.launcher.util.Compat.isEmpty(query)) return result;

        String[] words = words(query);
        JSONObject learned = learningStore.countsFor(rawQuery);
        List<Scored<SearchResult>> scored = new ArrayList<>();
        for (AppInfo app : apps) {
            int s = scoreApp(app, words, learned);
            if (s != NO_MATCH) scored.add(new Scored<>(SearchResult.forApp(app), s));
        }
        // Only a typed number may match phone numbers: the "3" in "mp3" must not list every contact with a 3.
        String queryDigits = looksLikeNumber(query) ? digits(query) : "";
        boolean byNumber = !com.piko.launcher.util.Compat.isEmpty(queryDigits);
        for (ContactInfo contact : contactsSource) {
            int s = score(contact.nameLower, contact.wordStarts, words);
            if (s == NO_MATCH && byNumber && contact.phoneDigits.indexOf(queryDigits) >= 0) s = SCORE_CONTAINS;
            if (s != NO_MATCH) {
                if (learned != null) s += learned.optInt(contactKey(contact), 0) * LEARNING_BOOST_WEIGHT;
                scored.add(new Scored<>(SearchResult.forContact(contact), s - SCORE_CONTACT_BIAS));
            }
        }
        Collections.sort(scored, (a, b) -> b.score - a.score);
        for (Scored<SearchResult> s : scored) result.add(s.item);
        return result;
    }

    private int scoreApp(AppInfo app, String[] words, JSONObject learned) {
        int s = score(app.labelLower, app.wordStarts, words);
        if (s == NO_MATCH) return s;
        s += Math.min(usageStore.count(app.key()), 20) * 2;
        if (learned != null) s += learned.optInt(app.key(), 0) * LEARNING_BOOST_WEIGHT;
        return s;
    }

    /** Call once the user actually acts on a result, so this exact query favours it next time. */
    public void recordChoice(String rawQuery, String itemKey) {
        learningStore.recordSelection(rawQuery, itemKey);
    }

    public static String contactKey(ContactInfo contact) {
        return "contact:" + contact.contactId;
    }

    // ------------------------------------------------------ text helpers

    /**
     * Lower-cases one char at a time, whatever the device language: labels and queries always
     * agree (Turkish dotted/dotless i included) and the result has the same length as the input,
     * so match positions are valid in the original text.
     */
    public static String fold(String text) {
        char[] out = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            char l = c == '\u0131' ? 'i' : Character.toLowerCase(c);
            if (l == c) continue;
            if (out == null) out = text.toCharArray();
            out[i] = l;
        }
        return out == null ? text : new String(out);
    }

    /** The ASCII digits of a phone number or query (other scripts' digits are converted). */
    public static String digits(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            int d = Character.digit(text.charAt(i), 10);
            if (d >= 0) sb.append((char) ('0' + d));
        }
        return sb.toString();
    }

    /** True for text made only of digits and phone punctuation. */
    public static boolean looksLikeNumber(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.digit(c, 10) < 0 && !isSpace(c) && "+-().".indexOf(c) < 0) return false;
        }
        return true;
    }

    /** Splits on whitespace, without empty entries. */
    public static String[] words(String text) {
        List<String> out = new ArrayList<>(4);
        int start = -1;
        for (int i = 0; i <= text.length(); i++) {
            boolean gap = i == text.length() || isSpace(text.charAt(i));
            if (!gap && start < 0) start = i;
            if (gap && start >= 0) {
                out.add(text.substring(start, i));
                start = -1;
            }
        }
        return out.toArray(new String[0]);
    }

    static int[] wordStarts(String label) {
        int n = 0;
        for (int i = 0; i < label.length(); i++) if (startsWord(label, i)) n++;
        int[] starts = new int[n];
        for (int i = 0, k = 0; k < n; i++) if (startsWord(label, i)) starts[k++] = i;
        return starts;
    }

    private static boolean startsWord(String s, int i) {
        return !isSeparator(s.charAt(i)) && (i == 0 || isSeparator(s.charAt(i - 1)));
    }

    private static boolean isSeparator(char c) {
        return c == '-' || c == '_' || c == '.' || isSpace(c);
    }

    private static boolean isSpace(char c) {
        return c == ' ' || Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    // ----------------------------------------------------------- scoring

    private static int score(String label, int[] starts, String[] queryWords) {
        if (queryWords.length == 0) return NO_MATCH;
        // Multi-word query: every word must match somewhere in the label.
        int total = 0;
        for (String word : queryWords) {
            int s = scoreSingle(label, starts, word);
            if (s == NO_MATCH) return NO_MATCH;
            total += s;
        }
        return total / queryWords.length;
    }

    private static int scoreSingle(String label, int[] starts, String query) {
        if (label.startsWith(query)) {
            return label.length() == query.length() ? SCORE_EXACT : SCORE_PREFIX - lengthPenalty(label, query);
        }
        // One scan decides both "at a word start" and "anywhere"; most labels contain neither.
        int at = label.indexOf(query);
        if (at >= 0) {
            for (int start : starts) {
                if (start >= at && label.startsWith(query, start)) return SCORE_WORD_PREFIX - lengthPenalty(label, query);
            }
        }
        if (matchesInitials(label, starts, query)) return SCORE_INITIALS;
        if (at >= 0) return SCORE_CONTAINS - lengthPenalty(label, query);

        int fuzzy = fuzzySubsequenceScore(label, query);
        if (fuzzy > 0) return SCORE_FUZZY_BASE + fuzzy - lengthPenalty(label, query);

        return NO_MATCH;
    }

    private static boolean matchesInitials(String label, int[] starts, String query) {
        if (query.length() < 2 || query.length() > starts.length) return false;
        for (int i = 0; i < query.length(); i++) {
            if (label.charAt(starts[i]) != query.charAt(i)) return false;
        }
        return true;
    }

    /** All query chars appear in label, in order, but not necessarily contiguous. */
    private static int fuzzySubsequenceScore(String label, String query) {
        int li = 0, qi = 0, streak = 0, bestStreak = 0;
        while (li < label.length() && qi < query.length()) {
            if (label.charAt(li) == query.charAt(qi)) {
                qi++;
                streak++;
                bestStreak = Math.max(bestStreak, streak);
            } else {
                streak = 0;
            }
            li++;
        }
        if (qi < query.length()) return 0;
        return bestStreak * 10;
    }

    private static int lengthPenalty(String label, String query) {
        return Math.min(label.length() - query.length(), 50);
    }

    private static final class Scored<T> {
        final T item;
        final int score;

        Scored(T item, int score) {
            this.item = item;
            this.score = score;
        }
    }
}
