package com.cappielloantonio.tempo.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;

import com.cappielloantonio.tempo.repository.PlaylistRepository;
import com.cappielloantonio.tempo.subsonic.models.Child;
import com.cappielloantonio.tempo.subsonic.models.Playlist;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PlaylistChooserViewModel extends AndroidViewModel {
    private final PlaylistRepository playlistRepository;

    private final LiveData<List<Playlist>> playlists;
    private final Map<String, LiveData<Boolean>> membership = new HashMap<>();
    private Child toAdd;

    public PlaylistChooserViewModel(@NonNull Application application) {
        super(application);

        playlistRepository = new PlaylistRepository();
        playlists = playlistRepository.getPlaylists(false, -1);
    }

    public LiveData<List<Playlist>> getPlaylistList() {
        return playlists;
    }

    public LiveData<Boolean> containsSong(String playlistId) {
        return membership.computeIfAbsent(playlistId, id -> playlistRepository.containsSong(id, toAdd.getId()));
    }

    public LiveData<Boolean> addSongToPlaylist(String playlistId) {
        return playlistRepository.addSongToPlaylist(playlistId, new ArrayList<>(Collections.singletonList(toAdd.getId())));
    }

    public void setSongToAdd(Child song) {
        toAdd = song;
    }

    public Child getSongToAdd() {
        return toAdd;
    }
}
