package com.cappielloantonio.tempo.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;

import com.cappielloantonio.tempo.repository.PodcastRepository;
import com.cappielloantonio.tempo.subsonic.models.PodcastChannel;

import java.util.List;

public class PodcastChannelCatalogueViewModel extends AndroidViewModel {
    private final PodcastRepository podcastRepository;

    private LiveData<List<PodcastChannel>> podcastChannels;


    public PodcastChannelCatalogueViewModel(@NonNull Application application) {
        super(application);

        podcastRepository = new PodcastRepository();
    }

    public LiveData<List<PodcastChannel>> getPodcastChannels() {
        if (podcastChannels == null) podcastChannels = podcastRepository.getPodcastChannels(false, null);
        return podcastChannels;
    }
}
