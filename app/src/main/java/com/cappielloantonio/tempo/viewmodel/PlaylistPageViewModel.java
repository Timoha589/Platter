package com.cappielloantonio.tempo.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import com.cappielloantonio.tempo.repository.PlaylistRepository;
import com.cappielloantonio.tempo.subsonic.models.Child;
import com.cappielloantonio.tempo.subsonic.models.Playlist;
import com.cappielloantonio.tempo.subsonic.models.PlaylistWithSongs;
import com.cappielloantonio.tempo.util.Preferences;

import java.util.List;

public class PlaylistPageViewModel extends AndroidViewModel {
    public enum VisibilityChange { IDLE, SAVING, SAVED, FAILED }

    private final PlaylistRepository playlistRepository;
    private final MediatorLiveData<VisibilityChange> visibilityChange =
            new MediatorLiveData<>(VisibilityChange.IDLE);

    private Playlist playlist;

    public PlaylistPageViewModel(@NonNull Application application) {
        super(application);

        playlistRepository = new PlaylistRepository();
    }

    public LiveData<List<Child>> getPlaylistSongLiveList() {
        return playlistRepository.getPlaylistSongs(playlist.getId());
    }

    public LiveData<PlaylistWithSongs> getPlaylistDetails() {
        return playlistRepository.getPlaylist(playlist.getId());
    }

    public boolean ownsPlaylist(@Nullable Playlist details) {
        String user = Preferences.getUser();
        return details != null && user != null && !user.isEmpty() && user.equalsIgnoreCase(details.getOwner());
    }

    public LiveData<VisibilityChange> getVisibilityChange() {
        return visibilityChange;
    }

    public void changeVisibility(@NonNull Playlist details, boolean isPublic) {
        if (!ownsPlaylist(details) || details.getReadOnly() || visibilityChange.getValue() != VisibilityChange.IDLE) return;

        visibilityChange.setValue(VisibilityChange.SAVING);
        LiveData<Boolean> request = playlistRepository.setPlaylistVisibility(playlist.getId(), isPublic);
        visibilityChange.addSource(request, updated -> {
            visibilityChange.removeSource(request);
            visibilityChange.setValue(updated ? VisibilityChange.SAVED : VisibilityChange.FAILED);
        });
    }

    public void acknowledgeVisibilityChange() {
        visibilityChange.setValue(VisibilityChange.IDLE);
    }

    public Playlist getPlaylist() {
        return playlist;
    }

    public void setPlaylist(Playlist playlist) {
        this.playlist = playlist;
    }

    public LiveData<Boolean> isPinned(LifecycleOwner owner) {
        MutableLiveData<Boolean> isPinnedLive = new MutableLiveData<>();

        playlistRepository.getPinnedPlaylists().observe(owner, playlists -> {
            isPinnedLive.postValue(playlists.stream().anyMatch(obj -> obj.getId().equals(playlist.getId())));
        });

        return isPinnedLive;
    }

    public void setPinned(boolean isNowPinned) {
        if (isNowPinned) {
            playlistRepository.insert(playlist);
        } else {
            playlistRepository.delete(playlist);
        }
    }
}
