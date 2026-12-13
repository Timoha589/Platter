package com.cappielloantonio.tempo.service;

import java.io.File;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** OfflineExtras serializes all writes. Readers can skip disk access on a known miss. */
final class CoverIndex {
    private static final Pattern UNSAFE_FILENAME = Pattern.compile("[^A-Za-z0-9._-]");
    private volatile Set<String> names;

    static String fileName(String coverId) {
        return UNSAFE_FILENAME.matcher(coverId).replaceAll("_");
    }

    void scan(File directory) {
        String[] files = directory.list();
        if (files == null && directory.exists()) {
            names = null; // An unreadable directory isn't evidence that a cover is missing.
            return;
        }
        Set<String> found = ConcurrentHashMap.newKeySet();
        if (files != null) Collections.addAll(found, files);
        names = found;
    }

    boolean mayContain(String name) {
        Set<String> snapshot = names;
        return snapshot == null || snapshot.contains(name);
    }

    boolean publish(File partial, File cover) {
        if (!partial.renameTo(cover)) return false;
        if (names != null) names.add(cover.getName());
        return true;
    }

    void delete(File cover) {
        if (cover.delete() && names != null) names.remove(cover.getName());
    }
}
