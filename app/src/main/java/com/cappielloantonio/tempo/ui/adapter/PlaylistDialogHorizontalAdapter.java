package com.cappielloantonio.tempo.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.recyclerview.widget.RecyclerView;

import com.cappielloantonio.tempo.R;
import com.cappielloantonio.tempo.databinding.ItemHorizontalPlaylistDialogBinding;
import com.cappielloantonio.tempo.glide.CustomGlideRequest;
import com.cappielloantonio.tempo.interfaces.ClickCallback;
import com.cappielloantonio.tempo.subsonic.models.Playlist;
import com.cappielloantonio.tempo.util.Constants;
import com.cappielloantonio.tempo.util.MusicUtil;

import java.util.Collections;
import java.util.List;
import java.util.function.Function;

public class PlaylistDialogHorizontalAdapter extends RecyclerView.Adapter<PlaylistDialogHorizontalAdapter.ViewHolder> {
    private final ClickCallback click;
    private final LifecycleOwner owner;
    private final Function<String, LiveData<Boolean>> membership;

    private List<Playlist> playlists;

    public PlaylistDialogHorizontalAdapter(ClickCallback click, LifecycleOwner owner,
                                           Function<String, LiveData<Boolean>> membership) {
        this.click = click;
        this.owner = owner;
        this.membership = membership;
        this.playlists = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHorizontalPlaylistDialogBinding view = ItemHorizontalPlaylistDialogBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        Playlist playlist = playlists.get(position);

        holder.item.playlistDialogTitleTextView.setText(playlist.getName());
        Integer songCount = playlist.getSongCount();
        int count = songCount != null ? songCount : 0;
        holder.showMembership(count > 0 ? membership.apply(playlist.getId()) : null);
        holder.item.playlistDialogCountTextView.setText(holder.itemView.getContext().getResources().getQuantityString(R.plurals.playlist_counted_tracks, count, count, MusicUtil.getReadableDurationString(playlist.getDuration(), false)));

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), playlist.getCoverArtId(), CustomGlideRequest.ResourceType.Playlist)
                .build()
                .into(holder.item.playlistDialogCoverImageView);
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder holder) {
        holder.showMembership(null);
    }

    @Override
    public int getItemCount() {
        return playlists.size();
    }

    public void setItems(List<Playlist> playlists) {
        this.playlists = playlists;
        notifyDataSetChanged();
    }

    public Playlist getItem(int id) {
        return playlists.get(id);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHorizontalPlaylistDialogBinding item;
        private LiveData<Boolean> observed;
        private final Observer<Boolean> updateCheck;

        ViewHolder(ItemHorizontalPlaylistDialogBinding item) {
            super(item.getRoot());

            this.item = item;
            updateCheck = present -> item.playlistDialogCheck.setVisibility(
                    Boolean.TRUE.equals(present) ? View.VISIBLE : View.INVISIBLE);

            item.playlistDialogTitleTextView.setSelected(true);

            itemView.setOnClickListener(v -> onClick());
        }

        void showMembership(LiveData<Boolean> source) {
            if (observed != null) observed.removeObserver(updateCheck);
            item.playlistDialogCheck.setVisibility(View.INVISIBLE);
            observed = source;
            if (source != null) source.observe(owner, updateCheck);
        }

        public void onClick() {
            int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION) return;
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.PLAYLIST_OBJECT, playlists.get(position));

            click.onPlaylistClick(bundle);
        }
    }
}
