package com.piko.launcher.ui;

import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;

import com.piko.launcher.R;
import com.piko.launcher.core.SearchEngine;

/** Bolds and tints every substring of a label that matches a (possibly multi-word) search query. */
public final class TextHighlighter {

    private TextHighlighter() {
    }

    public static CharSequence highlight(android.content.Context context, String label, String rawQuery) {
        if (label == null) return "";
        if (rawQuery == null) return label;

        // Same length as the label (unlike String.toLowerCase), so match positions fit the original text.
        String folded = SearchEngine.fold(label);
        String query = SearchEngine.fold(rawQuery);
        SpannableString spannable = null;
        int color = 0;
        for (String word : SearchEngine.words(query)) {
            for (int idx = folded.indexOf(word); idx >= 0; idx = folded.indexOf(word, idx + word.length())) {
                if (spannable == null) {
                    spannable = new SpannableString(label);
                    color = context.getResources().getColor(R.color.piko_accent);
                }
                mark(spannable, idx, idx + word.length(), color);
            }
        }
        if (spannable != null) return spannable;
        return SearchEngine.looksLikeNumber(query) ? highlightDigits(context, label, SearchEngine.digits(query)) : label;
    }

    /** Phone numbers: match the typed digits across spaces, dashes and brackets in the stored number. */
    private static CharSequence highlightDigits(android.content.Context context, String label, String digits) {
        if (digits.length() < 2) return label;
        int idx = SearchEngine.digits(label).indexOf(digits);
        if (idx < 0) return label;
        int start = -1, end = -1;
        for (int i = 0, seen = 0; end < 0; i++) {
            if (Character.digit(label.charAt(i), 10) < 0) continue;
            if (seen == idx) start = i;
            if (++seen == idx + digits.length()) end = i + 1;
        }
        SpannableString spannable = new SpannableString(label);
        mark(spannable, start, end, context.getResources().getColor(R.color.piko_accent));
        return spannable;
    }

    private static void mark(Spannable s, int start, int end, int color) {
        s.setSpan(new BackgroundColorSpan((color & 0xFFFFFF) | 0x33000000), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
}
