package com.cappielloantonio.tempo.ui.fragment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.IntFunction;

/** Time order can differ from display order. Equal starts select the last displayed line. */
final class LyricsTimeline {
    private static final class Entry {
        final int start;
        final int line;

        Entry(int start, int line) {
            this.start = start;
            this.line = line;
        }
    }

    private final ArrayList<Entry> entries = new ArrayList<>();
    private int next;

    LyricsTimeline(int count, IntFunction<Integer> startOf) {
        for (int line = 0; line < count; line++) {
            Integer start = startOf.apply(line);
            if (start != null) entries.add(new Entry(start, line));
        }
        entries.sort(Comparator.comparingInt(entry -> entry.start));
    }

    int activeAt(long time) {
        // Most karaoke frames stay inside the same interval. Search only on a boundary or seek.
        if ((next > 0 && entries.get(next - 1).start > time)
                || (next < entries.size() && entries.get(next).start <= time)) {
            int low = 0, high = entries.size();
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (entries.get(mid).start <= time) low = mid + 1;
                else high = mid;
            }
            next = low;
        }
        return next == 0 ? -1 : entries.get(next - 1).line;
    }

    long nextStart() {
        return next < entries.size() ? entries.get(next).start : Long.MAX_VALUE;
    }
}
