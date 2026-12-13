package com.cappielloantonio.tempo.ui.fragment;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LyricsTimelineTest {
    @Test
    public void preservesDisplayOrderForTiesAndHandlesSeeks() {
        Integer[] starts = {3000, null, 1000, 1000, 2000, -50};
        LyricsTimeline timeline = new LyricsTimeline(starts.length, i -> starts[i]);
        assertEquals(-50, timeline.nextStart());
        assertEquals(-1, timeline.activeAt(-51));
        assertEquals(5, timeline.activeAt(-50));
        assertEquals(5, timeline.activeAt(999));
        assertEquals(1000, timeline.nextStart());
        assertEquals(3, timeline.activeAt(1000));
        assertEquals(2000, timeline.nextStart());
        assertEquals(0, timeline.activeAt(5000));
        assertEquals(Long.MAX_VALUE, timeline.nextStart());
        assertEquals(4, timeline.activeAt(2000));
        assertEquals(3000, timeline.nextStart());
        assertEquals(-1, timeline.activeAt(-100));
        assertEquals(-50, timeline.nextStart());
    }

    @Test
    public void noTimedLinesHaveNoNextWakeup() {
        LyricsTimeline timeline = new LyricsTimeline(3, i -> null);
        assertEquals(-1, timeline.activeAt(1000));
        assertEquals(Long.MAX_VALUE, timeline.nextStart());
    }
}
