package com.cappielloantonio.tempo.service;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.*;

public class CoverIndexTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final CoverIndex index = new CoverIndex();

    @Test
    public void checksDiskUntilScanCompletesAndPreservesSavedNames() throws IOException {
        assertTrue(index.mayContain("unknown"));
        File cover = folder.newFile("album_1_2.jpg");
        index.scan(folder.getRoot());
        assertTrue(index.mayContain(CoverIndex.fileName("album:1/2.jpg")));
        assertFalse(index.mayContain("unknown"));
        index.scan(cover); // Cannot list this path. Fall back to the file check.
        assertTrue(index.mayContain("unknown"));
    }

    @Test
    public void updatesOnlyAfterSuccessfulRenameAndDeletion() throws IOException {
        File directory = new File(folder.getRoot(), "covers");
        index.scan(directory);
        assertFalse(index.mayContain("album"));
        assertTrue(directory.mkdir());
        File cover = new File(directory, "album");
        File partial = new File(directory, "album.part");
        assertFalse(index.publish(partial, cover));
        assertFalse(index.mayContain("album"));
        assertTrue(partial.createNewFile());
        assertTrue(index.publish(partial, cover));
        assertTrue(index.mayContain("album"));
        assertTrue(cover.isFile());
        index.delete(cover);
        assertFalse(index.mayContain("album"));
        assertFalse(cover.exists());
    }
}
