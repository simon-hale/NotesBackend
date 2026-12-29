package org.projects.backend.service.impl.file;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;

/** Per-query matcher. Scratch arrays are reused across the streamed names of one request. */
final class NameMatcher {
    static final int LITERAL = 500;
    private static final int WORDS = 400;
    private static final int GAP = 100;
    private final String query;
    private final Term[] terms;
    private final String suffix;
    private final Term stem;
    private final int[][] rows = new int[3][101];

    private record Term(String text, int[] points, int edits, boolean shortHan) {
        static Term of(String text) {
            int[] points = text.codePoints().toArray();
            boolean word = points.length <= 100 && Arrays.stream(points).allMatch(Character::isLetterOrDigit)
                    && Arrays.stream(points).anyMatch(Character::isLetter);
            boolean shortHan = points.length >= 3 && points.length <= 8
                    && Arrays.stream(points).allMatch(Character::isIdeographic);
            int edits = !word || (points.length < 5 && !shortHan) ? 0 : points.length < 9 ? 1 : 2;
            return new Term(text, points, edits, shortHan);
        }
    }

    NameMatcher(String raw) {
        query = normalize(raw).strip();
        int dot = query.lastIndexOf('.');
        suffix = dot > 0 && dot < query.length() - 1 && query.length() - dot <= 21
                ? query.substring(dot) : "";
        stem = suffix.isEmpty() ? null : Term.of(query.substring(0, dot));
        terms = Arrays.stream(query.split("\\p{javaWhitespace}+")).distinct().map(Term::of).toArray(Term[]::new);
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    int score(String raw) {
        if (query.isEmpty()) return 0;
        String name = normalize(raw);
        int position = name.indexOf(query);
        if (position == 0) return name.length() == query.length() ? 800 : 700;
        if (position > 0) return LITERAL + Math.max(0, 100 - position);
        if (stem != null && stem.edits > 0 && name.endsWith(suffix)) {
            int score = approximate(name.substring(0, name.length() - suffix.length()), stem);
            if (score > 0) return score;
        }
        if (terms.length == 1 && terms[0].text.equals(query)) {
            return terms[0].points.length == 1 ? 0 : approximate(name, terms[0]);
        }
        int score = WORDS;
        for (var term : terms) {
            if (name.contains(term.text)) continue;
            int value = approximate(name, term);
            if (value == 0) return 0;
            score = Math.min(score, value);
        }
        return score;
    }

    private int approximate(String name, Term term) {
        int matched = 0, word = 0, length = 0, best = 0;
        boolean anchor = false;
        for (int i = 0; i < name.length();) {
            int c = name.codePointAt(i);
            if (matched < term.points.length && c == term.points[matched]) matched++;
            int next = i + Character.charCount(c);
            if (term.edits > 0) {
                if (Character.isLetterOrDigit(c)) {
                    length++;
                    // A one-edit Han match must retain at least one of the first two characters.
                    if (term.shortHan && (c == term.points[0] || c == term.points[1])) anchor = true;
                } else {
                    if (!term.shortHan || anchor) best = Math.max(best, wordScore(term, name, word, length));
                    length = 0;
                    anchor = false;
                    word = next;
                }
            }
            i = next;
        }
        if (term.edits > 0 && (!term.shortHan || anchor))
            best = Math.max(best, wordScore(term, name, word, length));
        if (best > 0) return best;
        return matched == term.points.length ? GAP : 0;
    }

    // Banded optimal string alignment distance. Only cells within k of the diagonal can
    // contribute to a result <= k. The third row handles adjacent transpositions.
    private int wordScore(Term term, String name, int start, int length) {
        int k = term.edits, width = term.points.length;
        // Chinese names often have no word boundaries. For short Han queries a free prefix
        // lets a match start anywhere in the run, with at most eight cells per character.
        boolean embedded = term.shortHan && length > width;
        if (!embedded && Math.abs(length - width) > k) return 0;
        int[] previous = rows[0], current = rows[1], older = rows[2];
        int initial = embedded ? width : Math.min(width, k + 1);
        for (int j = 0; j <= initial; j++) previous[j] = j;
        int last = -1;
        for (int i = 1; i <= length; i++) {
            int c = name.codePointAt(start);
            start += Character.charCount(c);
            int left = embedded ? 1 : Math.max(1, i - k);
            int right = embedded ? width : Math.min(width, i + k);
            current[left - 1] = embedded ? 0 : left == 1 ? i : k + 1;
            if (right < width) current[right + 1] = k + 1;
            int min = k + 1;
            for (int j = left; j <= right; j++) {
                int edits = Math.min(previous[j], current[j - 1]) + 1;
                edits = Math.min(edits, previous[j - 1] + (term.points[j - 1] == c ? 0 : 1));
                if (j > 1 && term.points[j - 2] == c && term.points[j - 1] == last)
                    edits = Math.min(edits, older[j - 2] + 1);
                current[j] = edits;
                min = Math.min(min, edits);
            }
            if (embedded && current[width] <= k) return WORDS - 100;
            if (!embedded && min > k) return 0;
            int[] next = older;
            older = previous;
            previous = current;
            current = next;
            last = c;
        }
        return previous[width] <= k ? WORDS - previous[width] * 100 : 0;
    }
}
