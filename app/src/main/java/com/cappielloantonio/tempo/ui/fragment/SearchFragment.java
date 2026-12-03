package com.cappielloantonio.tempo.ui.fragment;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.cappielloantonio.tempo.R;
import com.cappielloantonio.tempo.databinding.FragmentSearchBinding;
import com.cappielloantonio.tempo.databinding.ItemSearchDeezerBinding;
import com.cappielloantonio.tempo.databinding.ItemSearchRailBinding;
import com.cappielloantonio.tempo.databinding.ItemSearchSuggestionsBinding;
import com.cappielloantonio.tempo.databinding.ItemSearchTopResultBinding;
import com.cappielloantonio.tempo.deemix.DeemixQuota;
import com.cappielloantonio.tempo.deemix.DeezerPreviewPlayer;
import com.cappielloantonio.tempo.glide.CustomGlideRequest;
import com.cappielloantonio.tempo.helper.recyclerview.CustomLinearSnapHelper;
import com.cappielloantonio.tempo.helper.search.RankedResults;
import com.cappielloantonio.tempo.lyricsearch.LyricMatch;
import com.cappielloantonio.tempo.interfaces.ClickCallback;
import com.cappielloantonio.tempo.service.MediaManager;
import com.cappielloantonio.tempo.service.MediaService;
import com.cappielloantonio.tempo.subsonic.models.Child;
import com.cappielloantonio.tempo.ui.activity.MainActivity;
import com.cappielloantonio.tempo.ui.adapter.AlbumAdapter;
import com.cappielloantonio.tempo.ui.adapter.ArtistAdapter;
import com.cappielloantonio.tempo.ui.adapter.DeezerArtistAdapter;
import com.cappielloantonio.tempo.ui.adapter.DeezerResultAdapter;
import com.cappielloantonio.tempo.ui.adapter.LyricMatchAdapter;
import com.cappielloantonio.tempo.ui.adapter.SkeletonAdapter;
import com.cappielloantonio.tempo.ui.adapter.SongHorizontalAdapter;
import com.cappielloantonio.tempo.util.Constants;
import com.cappielloantonio.tempo.util.MusicUtil;
import com.cappielloantonio.tempo.viewmodel.DeezerHit;
import com.cappielloantonio.tempo.viewmodel.DeezerSearchViewModel;
import com.cappielloantonio.tempo.viewmodel.LyricSearchViewModel;
import com.cappielloantonio.tempo.viewmodel.SearchViewModel;
import com.cappielloantonio.tempo.ui.dialog.DeezerDownloadDialog;
import com.google.android.material.shape.RelativeCornerSize;
import com.google.android.material.shape.ShapeAppearanceModel;
import com.google.common.util.concurrent.ListenableFuture;
import com.platter.search.TrackSearch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@UnstableApi
public class SearchFragment extends Fragment implements ClickCallback {
    private static final String TAG = "SearchFragment";

    /**
     * How long the typing has to stop before the query is worth sending. Short
     * enough to feel like the screen is keeping up, long enough that typing a
     * word at speed costs one search and not six.
     */
    private static final long TYPING_PAUSE_MS = 250;

    private FragmentSearchBinding bind;
    private ItemSearchSuggestionsBinding suggestions;
    private ItemSearchTopResultBinding topResult;
    private ItemSearchDeezerBinding deezer;
    private SectionAdapter suggestionsSection;
    private SectionAdapter topSection;
    private SectionAdapter artistSection;
    private SectionAdapter albumSection;
    private SectionAdapter songHeading;
    private SectionAdapter lyricHeading;
    private SectionAdapter emptySection;
    private SectionAdapter deezerSection;
    private SkeletonAdapter resultsSkeleton;
    private SkeletonAdapter lyricsSkeleton;
    private MainActivity activity;
    private SearchViewModel searchViewModel;
    private DeezerSearchViewModel deezerViewModel;
    private LyricSearchViewModel lyricViewModel;

    private ArtistAdapter artistAdapter;
    private AlbumAdapter albumAdapter;
    private SongHorizontalAdapter songHorizontalAdapter;
    private DeezerArtistAdapter deezerArtistAdapter;
    private DeezerResultAdapter deezerAdapter;
    private DeezerPreviewPlayer previewPlayer;
    private LyricMatchAdapter lyricAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private final Handler typingHandler = new Handler(Looper.getMainLooper());
    private Runnable scheduledSearch;

    /** What is currently on screen, so the top card can play into the same queue. */
    private RankedResults currentResults = RankedResults.empty();
    private String displayedQuery;

    /** Everything the lyrics search found, before what the songs section already shows is taken out. */
    private List<LyricMatch> lyricMatches = new ArrayList<>();

    /** Deezer's tracks and albums, before the songs the songs section already shows are taken out. */
    private List<DeezerHit> deezerRows = new ArrayList<>();
    private Set<String> listedSongIds = Collections.emptySet();

    /* Whether the library has answered the current query - with results or with nothing. */
    private boolean answered = false;

    /*
     * Set while the fragment writes into the field itself - restoring the last
     * query, or filling it in from a tapped suggestion. Both are answers, not
     * questions, so the watcher must not treat them as typing and schedule a
     * search for what it just put there.
     */
    private boolean fillingQuery = false;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentSearchBinding.inflate(inflater, container, false);
        searchViewModel = new ViewModelProvider(requireActivity()).get(SearchViewModel.class);
        deezerViewModel = new ViewModelProvider(requireActivity()).get(DeezerSearchViewModel.class);
        lyricViewModel = new ViewModelProvider(requireActivity()).get(LyricSearchViewModel.class);

        return bind.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        /*
         * Everything the search leans on - the starred, downloaded and played
         * sets, and the local list of library names used to correct a
         * misspelling - changes while this screen is not on top. Both are
         * refreshed on the way in rather than cached for the life of the
         * process.
         */
        searchViewModel.refreshSearchInputs();

        // The quota moves with every download, from here or from the site.
        deezerViewModel.refreshUsage();

        initSearchResultView();
        observeResults();
        initSearchInput();
        restoreLastSearch();

        searchViewModel.getKeyboardRequested().observe(getViewLifecycleOwner(), requested -> {
            if (!Boolean.TRUE.equals(requested)) return;

            focusInput();
            searchViewModel.keyboardAnswered();
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        initializeMediaBrowser();

        previewPlayer = new DeezerPreviewPlayer(requireContext(), (key, state) -> {
            if (bind != null) {
                deezerAdapter.setPreview(key, state);
                lyricAdapter.setPreview(key, state);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /*
     * A preview belongs to this screen: leaving search - for an artist, for the
     * player, out of the app - ends it, rather than leaving a stray half-minute
     * playing that nothing on screen can stop.
     */
    @Override
    public void onStop() {
        previewPlayer.release();
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();

        cancelScheduledSearch();
        bind.searchScrollView.setAdapter(null);
        bind = null;
    }

    private void initSearchResultView() {
        RecyclerView list = bind.searchScrollView;
        // Inflating the section views against the list already needs its layout manager.
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        list.setItemAnimator(null);

        LayoutInflater inflater = getLayoutInflater();
        suggestions = ItemSearchSuggestionsBinding.inflate(inflater, list, false);
        topResult = ItemSearchTopResultBinding.inflate(inflater, list, false);
        deezer = ItemSearchDeezerBinding.inflate(inflater, list, false);
        suggestionsSection = new SectionAdapter(suggestions.getRoot());
        topSection = new SectionAdapter(topResult.getRoot());
        deezerSection = new SectionAdapter(deezer.getRoot());
        emptySection = new SectionAdapter(inflater.inflate(R.layout.item_search_empty, list, false));
        songHeading = heading(R.string.search_title_song);
        lyricHeading = heading(R.string.search_title_lyrics);
        resultsSkeleton = new SkeletonAdapter(R.layout.skeleton_search_results, 1);
        lyricsSkeleton = new SkeletonAdapter(R.layout.skeleton_item_lyric_row, 2);
        resultsSkeleton.hide();
        lyricsSkeleton.hide();

        artistAdapter = new ArtistAdapter(this);
        albumAdapter = new AlbumAdapter(this);
        artistSection = rail(R.string.search_title_artist, artistAdapter);
        albumSection = rail(R.string.search_title_album, albumAdapter);

        songHorizontalAdapter = new SongHorizontalAdapter(this, true, false, null);
        lyricAdapter = new LyricMatchAdapter(match -> {
            playLyricMatch(match);
            return kotlin.Unit.INSTANCE;
        }, match -> {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, match.getSong());
            onMediaLongClick(bundle);
            return kotlin.Unit.INSTANCE;
        }, hit -> {
            // Not in the library, but on Deezer: the same preview and download as the Deezer section.
            previewPlayer.toggle(hit.getKey(), hit.getId());
            return kotlin.Unit.INSTANCE;
        }, hit -> {
            confirmDownload(hit);
            return kotlin.Unit.INSTANCE;
        });
        deezerArtistAdapter = new DeezerArtistAdapter(hit -> {
            openDeezer(hit);
            return kotlin.Unit.INSTANCE;
        }, hit -> {
            confirmDownload(hit);
            return kotlin.Unit.INSTANCE;
        });
        configureRail(deezer.searchDeezerArtistRecyclerView, deezerArtistAdapter);
        deezerAdapter = new DeezerResultAdapter(hit -> {
            playDeezerTrack(hit);
            return kotlin.Unit.INSTANCE;
        }, hit -> {
            confirmDownload(hit);
            return kotlin.Unit.INSTANCE;
        }, hit -> {
            openDeezer(hit);
            return kotlin.Unit.INSTANCE;
        });
        // Keep the vertical rows in the viewport's RecyclerView so that results below it are recycled.
        list.setAdapter(new ConcatAdapter(suggestionsSection, resultsSkeleton, topSection,
                artistSection, albumSection, songHeading, songHorizontalAdapter, lyricHeading,
                lyricsSkeleton, lyricAdapter, emptySection, deezerSection, deezerAdapter));
    }

    private SectionAdapter heading(@StringRes int title) {
        TextView view = (TextView) getLayoutInflater().inflate(R.layout.item_search_heading, bind.searchScrollView, false);
        view.setText(title);
        return new SectionAdapter(view);
    }

    private SectionAdapter rail(@StringRes int title, RecyclerView.Adapter<?> adapter) {
        ItemSearchRailBinding rail = ItemSearchRailBinding.inflate(getLayoutInflater(), bind.searchScrollView, false);
        rail.searchRailTitle.setText(title);
        configureRail(rail.searchRailList, adapter);
        return new SectionAdapter(rail.getRoot());
    }

    private void configureRail(RecyclerView list, RecyclerView.Adapter<?> adapter) {
        list.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        list.setHasFixedSize(true);
        list.setAdapter(adapter);
        new CustomLinearSnapHelper().attachToRecyclerView(list);
    }

    /**
     * One subscription for the life of the view. Searches replace each other
     * inside the view model, so the screen never has to unpick observers from
     * queries the user has already typed past.
     */
    private void observeResults() {
        searchViewModel.getResults().observe(getViewLifecycleOwner(), ranked -> {
            if (bind == null || ranked == null || !isQueryValid(searchViewModel.getQuery())) return;

            showResults(ranked);
        });

        lyricViewModel.getMatches().observe(getViewLifecycleOwner(), matches -> {
            if (bind == null) return;

            lyricMatches = matches;
            showLyrics();
        });

        lyricViewModel.getPending().observe(getViewLifecycleOwner(), pending -> {
            if (bind == null) return;

            showLyrics();
        });

        deezerViewModel.getArtists().observe(getViewLifecycleOwner(), artists -> {
            if (bind == null) return;

            deezerArtistAdapter.setArtists(artists);
            deezer.searchDeezerArtistRecyclerView.scrollToPosition(0);
            deezer.searchDeezerArtistRecyclerView.setVisibility(artists.isEmpty() ? View.GONE : View.VISIBLE);
            showDeezer();
        });

        deezerViewModel.getRows().observe(getViewLifecycleOwner(), rows -> {
            if (bind == null) return;

            deezerRows = rows;
            showDeezer();
        });

        deezerViewModel.getPending().observe(getViewLifecycleOwner(), pending -> {
            if (bind != null) showDeezer();
        });

        deezerViewModel.getStates().observe(getViewLifecycleOwner(), states -> {
            if (bind == null) return;

            deezerArtistAdapter.setStates(states);
            deezerAdapter.setStates(states);
            lyricAdapter.setStates(states);
        });

        deezerViewModel.getUsage().observe(getViewLifecycleOwner(), usage -> {
            if (bind == null) return;

            String quota = DeemixQuota.describe(requireContext(), usage);
            deezer.searchDeezerQuota.setText(quota);
            deezer.searchDeezerQuota.setVisibility(quota.isEmpty() ? View.GONE : View.VISIBLE);
        });

        searchViewModel.getRecentSearches().observe(getViewLifecycleOwner(), this::setRecentSuggestions);
    }

    private void initSearchInput() {
        bind.searchClearButton.setOnClickListener(view -> {
            bind.searchInput.setText("");
            focusInput();
        });

        /*
         * The keyboard's search key no longer starts anything - the results for
         * what is in the field are already on their way. It commits the query to
         * the history and gets the keyboard out of the way, which is what the
         * gesture means once the search itself is continuous.
         */
        bind.searchInput.setOnEditorActionListener((textView, actionId, keyEvent) -> {
            if (!isSubmit(actionId, keyEvent)) return false;

            String query = bind.searchInput.getText().toString().trim();

            if (isQueryValid(query)) {
                cancelScheduledSearch();
                runSearch(query);
                searchViewModel.commitQuery();
            }

            hideKeyboard();

            return true;
        });

        bind.searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence charSequence, int start, int count, int after) {

            }

            @Override
            public void onTextChanged(CharSequence charSequence, int start, int before, int count) {
                bind.searchClearButton.setVisibility(charSequence.length() > 0 ? View.VISIBLE : View.GONE);

                if (fillingQuery) return;

                String query = charSequence.toString().trim();
                if (query.equals(searchViewModel.getQuery())) return;
                searchViewModel.setQuery(query);
                searchViewModel.clearResults();

                if (isQueryValid(query)) {
                    scheduleSearch(query);
                } else {
                    cancelScheduledSearch();
                    showSuggestions();
                    deezerViewModel.clear();
                    lyricViewModel.clear();
                }
            }

            @Override
            public void afterTextChanged(Editable editable) {

            }
        });
    }

    /**
     * Whether the user just said "that is my query".
     * <p>
     * Not one action but four. A soft keyboard reports whichever action the
     * field asked for, and not every IME honours the request - some send DONE or
     * GO where SEARCH was configured. A hardware Enter reports none of them:
     * TextView delivers it as {@code IME_NULL} carrying the key event, so a
     * listener that only recognises {@code IME_ACTION_SEARCH} silently does
     * nothing on every keyboard with a real Enter key.
     */
    private boolean isSubmit(int actionId, @Nullable KeyEvent keyEvent) {
        if (actionId == EditorInfo.IME_ACTION_SEARCH) return true;
        if (actionId == EditorInfo.IME_ACTION_DONE) return true;
        if (actionId == EditorInfo.IME_ACTION_GO) return true;

        return actionId == EditorInfo.IME_NULL
                && (keyEvent == null || keyEvent.getAction() == KeyEvent.ACTION_UP);
    }

    /**
     * Backing out of an artist or an album has to land on the results the user
     * left rather than on an empty field. The query outlives the fragment in the
     * activity-scoped view model, so it is re-run instead of re-typed, and the
     * keyboard stays down - only a genuinely new search opens with it up, or a
     * tap on the Search tab, which asks for it whatever the field holds.
     */
    private void restoreLastSearch() {
        String query = searchViewModel.getQuery();

        if (isQueryValid(query)) {
            fillQuery(query);
            runSearch(query);
        } else {
            showSuggestions();
            focusInput();
        }
    }

    private void scheduleSearch(String query) {
        cancelScheduledSearch();
        searchViewModel.previewLocalResults();

        scheduledSearch = () -> {
            scheduledSearch = null;
            runSearch(query);
        };
        typingHandler.postDelayed(scheduledSearch, TYPING_PAUSE_MS);
    }

    private void cancelScheduledSearch() {
        if (scheduledSearch == null) return;

        typingHandler.removeCallbacks(scheduledSearch);
        scheduledSearch = null;
    }

    private void runSearch(String query) {
        /*
         * The skeleton is for a screen with nothing on it. Once results are up,
         * refining the query leaves them standing until the next set lands:
         * blanking the screen on every pause in typing reads as the search
         * breaking and recovering, over and over.
         */
        if (currentResults.isEmpty()) showLoading();

        searchViewModel.search(query);
        if (new TrackSearch(query).isSingleCharacter()) {
            deezerViewModel.clear();
            lyricViewModel.clear();
        } else {
            deezerViewModel.search(query);
            lyricViewModel.search(query);
        }
    }

    private void setRecentSuggestions(List<String> recentSearches) {
        suggestions.searchSuggestionContainer.removeAllViews();
        for (String suggestion : recentSearches) {
            View view = inflateSuggestion(suggestion);
            view.findViewById(R.id.search_suggestion_delete_icon)
                    .setOnClickListener(v -> searchViewModel.deleteRecentSearch(suggestion));
            suggestions.searchSuggestionContainer.addView(view);
        }

        suggestionsSection.show(!isQueryValid(searchViewModel.getQuery()) && !recentSearches.isEmpty());
    }

    private View inflateSuggestion(String suggestion) {
        View view = getLayoutInflater().inflate(R.layout.item_search_suggestion, suggestions.searchSuggestionContainer, false);

        ImageView leadingImageView = view.findViewById(R.id.search_suggestion_icon);
        TextView titleView = view.findViewById(R.id.search_suggestion_title);

        leadingImageView.setImageResource(R.drawable.ic_history);
        titleView.setText(suggestion);

        view.setOnClickListener(v -> search(suggestion));

        return view;
    }

    /** Runs a query the user picked rather than typed. */
    public void search(String query) {
        cancelScheduledSearch();

        fillQuery(query);
        searchViewModel.setQuery(query);

        /*
         * Only the keyboard goes away. clearFocus() would hand focus to the next
         * focusable view, which then draws itself focused - a control lit up
         * for no reason the moment a search ran.
         */
        hideKeyboard();

        runSearch(query);
        searchViewModel.commitQuery();
    }

    private void showResults(RankedResults ranked) {
        currentResults = ranked;
        listedSongIds = new HashSet<>();
        for (Child song : ranked.getSongs()) listedSongIds.add(song.getId());

        artistAdapter.setItems(ranked.getArtists());
        albumAdapter.setItems(ranked.getAlbums());
        songHorizontalAdapter.setUnfilteredItems(ranked.getSongs());

        artistSection.show(!ranked.getArtists().isEmpty());
        albumSection.show(!ranked.getAlbums().isEmpty());
        songHeading.show(!ranked.getSongs().isEmpty());

        bindTopResult(ranked.getTop());

        answered = true;
        suggestionsSection.show(false);
        resultsSkeleton.hide();
        showLyrics();
        showDeezer();

        String query = searchViewModel.getQuery();
        if (!query.equals(displayedQuery)) {
            displayedQuery = query;
            bind.searchScrollView.scrollToPosition(0);
        }
    }

    /**
     * The songs the query is a line of, less the ones the songs section above
     * already lists - "love in a bottle" is a title and a lyric at once, and one
     * row for the song is enough.
     * <p>
     * While the lyrics are still being searched the section stands with its
     * header over a skeleton, from the moment the library has answered - under
     * its results, or in place of "nothing found", which is not established
     * until the lyrics have answered too.
     */
    private void showLyrics() {
        List<LyricMatch> fresh = new ArrayList<>();
        boolean pending = answered && lyricViewModel.isPending();
        if (answered && !pending) {
            for (LyricMatch match : lyricMatches) {
                if (match.getSong() == null || !listedSongIds.contains(match.getSong().getId())) fresh.add(match);
            }
        }

        lyricAdapter.setMatches(fresh);

        boolean found = !fresh.isEmpty();
        lyricHeading.show(found || pending);
        if (pending) lyricsSkeleton.show();
        else lyricsSkeleton.hide();
        emptySection.show(answered && currentResults.isEmpty() && !found && !pending);
    }

    /** A library track found by its lyrics, played in the queue of the ones found with it. */
    private void playLyricMatch(LyricMatch match) {
        List<Child> songs = new ArrayList<>();
        int position = 0;

        for (LyricMatch candidate : lyricAdapter.getMatches()) {
            if (candidate.getSong() == null) continue;

            if (candidate == match) position = songs.size();
            songs.add(candidate.getSong());
        }

        Bundle bundle = new Bundle();
        bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(MusicUtil.limitPlayableMedia(songs, position)));
        bundle.putInt(Constants.ITEM_POSITION, MusicUtil.getPlayableMediaPosition(songs, position));

        onMediaClick(bundle);
    }

    /**
     * The Deezer rows go wherever the library's answer is - under its results,
     * or under "nothing found" - and never over the suggestions or the skeleton.
     * They usually land a moment after the library's, so this runs on both.
     * <p>
     * A song the songs section already lists is left out here, as the lyrics
     * section leaves it out: "antivi" found ANTIVILLAIN in the library and then
     * offered it again under Deezer. A track the library has but its search
     * did not turn up still stays, with its tick.
     */
    private void showDeezer() {
        List<DeezerHit> fresh = new ArrayList<>();
        if (answered) {
            for (DeezerHit hit : deezerRows) {
                String localId = hit.getLocalTrackId();
                if (localId == null || !listedSongIds.contains(localId)) fresh.add(hit);
            }
        }
        deezerAdapter.setHits(fresh);

        boolean found = deezerArtistAdapter.getItemCount() > 0 || deezerAdapter.getItemCount() > 0;
        boolean loading = answered && !found && Boolean.TRUE.equals(deezerViewModel.getPending().getValue());
        deezer.searchDeezerArtistSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        deezer.searchDeezerRowsSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        deezerSection.show(answered && (found || loading));
    }

    private void playDeezerTrack(DeezerHit hit) {
        Child song = hit.getLocalTrack();
        if (song == null) {
            previewPlayer.toggle(hit.getKey(), hit.getId());
            return;
        }

        previewPlayer.stop();
        Bundle bundle = new Bundle();
        bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(Collections.singletonList(song)));
        bundle.putInt(Constants.ITEM_POSITION, 0);
        onMediaClick(bundle);
    }

    private void confirmDownload(DeezerHit hit) {
        DeezerDownloadDialog.confirm(requireContext(), deezerViewModel, hit);
    }

    /** A Deezer artist or album, on its own page. */
    private void openDeezer(DeezerHit hit) {
        searchViewModel.commitQuery();

        Navigation.findNavController(requireView()).navigate(R.id.deezerPageFragment, DeezerPageFragment.args(hit));
    }

    private void bindTopResult(@Nullable RankedResults.TopResult top) {
        topSection.show(top != null);
        if (top == null) return;

        topResult.searchTopTitle.setText(top.getTitle());

        String role = getString(roleLabel(top.getKind()));
        String credit = top.getSubtitle();
        topResult.searchTopSubtitle.setText(TextUtils.isEmpty(credit) ? role : getString(R.string.search_top_result_subtitle, role, credit));

        /*
         * DESIGN.md "Geometry Rhythm": an artist is a circle, everything else is
         * a square at the image radius. The card shows whichever the top hit
         * turned out to be, so the shape is set per result rather than in XML.
         */
        boolean isArtist = top.getKind() == RankedResults.TopResult.Kind.ARTIST;

        topResult.searchTopCover.setShapeAppearanceModel(isArtist
                ? ShapeAppearanceModel.builder().setAllCornerSizes(new RelativeCornerSize(0.5f)).build()
                : ShapeAppearanceModel.builder().setAllCornerSizes(getResources().getDimension(R.dimen.radius_image)).build());

        CustomGlideRequest.Builder
                .from(requireContext(), top.getCoverArtId(), isArtist ? CustomGlideRequest.ResourceType.Artist : CustomGlideRequest.ResourceType.Album)
                .build()
                .into(topResult.searchTopCover);

        topResult.searchTopResult.setOnClickListener(view -> openTopResult(top));
    }

    private int roleLabel(RankedResults.TopResult.Kind kind) {
        switch (kind) {
            case ARTIST:
                return R.string.label_role_artist;
            case ALBUM:
                return R.string.label_role_album;
            default:
                return R.string.label_role_song;
        }
    }

    private void openTopResult(RankedResults.TopResult top) {
        Bundle bundle = new Bundle();

        switch (top.getKind()) {
            case ARTIST:
                bundle.putParcelable(Constants.ARTIST_OBJECT, top.getArtist());
                onArtistClick(bundle);
                break;
            case ALBUM:
                bundle.putParcelable(Constants.ALBUM_OBJECT, top.getAlbum());
                onAlbumClick(bundle);
                break;
            default:
                playFromResults(top.getSong());
                break;
        }
    }

    /**
     * Starts the top hit inside the queue the songs section would have built, so
     * playing from the card and playing from the list below it leave the player
     * in the same state.
     */
    private void playFromResults(Child song) {
        List<Child> songs = currentResults.getSongs();

        int position = 0;
        for (int index = 0; index < songs.size(); index++) {
            if (songs.get(index).getId().equals(song.getId())) {
                position = index;
                break;
            }
        }

        Bundle bundle = new Bundle();
        bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(MusicUtil.limitPlayableMedia(songs, position)));
        bundle.putInt(Constants.ITEM_POSITION, MusicUtil.getPlayableMediaPosition(songs, position));

        onMediaClick(bundle);
    }

    private void showSuggestions() {
        currentResults = RankedResults.empty();
        displayedQuery = null;
        listedSongIds = Collections.emptySet();
        answered = false;

        resultsSkeleton.hide();
        suggestionsSection.show(suggestions.searchSuggestionContainer.getChildCount() > 0);
        topSection.show(false);
        artistSection.show(false);
        albumSection.show(false);
        songHeading.show(false);
        songHorizontalAdapter.setUnfilteredItems(Collections.emptyList());
        showLyrics();
        showDeezer();
    }

    private void showLoading() {
        answered = false;

        suggestionsSection.show(false);
        resultsSkeleton.show();
        showLyrics();
        showDeezer();
    }

    private void fillQuery(String query) {
        fillingQuery = true;
        bind.searchInput.setText(query);
        bind.searchInput.setSelection(query.length());
        fillingQuery = false;
    }

    private boolean isQueryValid(String query) {
        return query != null && !query.trim().isEmpty();
    }

    /**
     * Focuses the field and brings the keyboard up for it.
     * <p>
     * This runs as the screen is built, before the field is attached to the
     * window, and a keyboard asked for then is dropped: the field took focus but
     * the keyboard stayed down. Both are posted so they happen once the field is
     * on screen - focus included, since tapping Search while it is showing
     * builds a new screen over the old one, and the old field hands focus away
     * as it goes. The keyboard is asked for through the window's insets
     * controller: an implicit request, as it used to be, is one the system may
     * turn down.
     */
    private void focusInput() {
        bind.searchInput.post(() -> {
            if (bind == null || !isAdded()) return;

            bind.searchInput.requestFocus();
            WindowCompat.getInsetsController(requireActivity().getWindow(), bind.searchInput)
                    .show(WindowInsetsCompat.Type.ime());
        });
    }

    private void hideKeyboard() {
        InputMethodManager inputMethodManager = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (inputMethodManager != null) inputMethodManager.hideSoftInputFromWindow(bind.searchInput.getWindowToken(), 0);
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }


    /** A fixed piece of the scrolling surface, such as a heading or horizontal rail. */
    private static final class SectionAdapter extends RecyclerView.Adapter<SectionAdapter.Holder> {
        private final View section;
        private boolean visible;

        SectionAdapter(View section) {
            this.section = section;
        }

        void show(boolean visible) {
            if (this.visible == visible) return;
            this.visible = visible;
            if (visible) notifyItemInserted(0);
            else notifyItemRemoved(0);
        }

        @Override
        public int getItemCount() {
            return visible ? 1 : 0;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout container = new FrameLayout(parent.getContext());
            container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new Holder(container);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            FrameLayout container = (FrameLayout) holder.itemView;
            if (section.getParent() == container) return;
            if (section.getParent() instanceof ViewGroup) {
                ((ViewGroup) section.getParent()).removeView(section);
            }
            container.addView(section, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        private static final class Holder extends RecyclerView.ViewHolder {
            Holder(View itemView) {
                super(itemView);
            }
        }
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        searchViewModel.commitQuery();

        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        searchViewModel.commitQuery();

        Navigation.findNavController(requireView()).navigate(R.id.albumPageFragment, bundle);
    }

    @Override
    public void onAlbumLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumBottomSheetDialog, bundle);
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        searchViewModel.commitQuery();

        Navigation.findNavController(requireView()).navigate(R.id.artistPageFragment, bundle);
    }

    @Override
    public void onArtistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistBottomSheetDialog, bundle);
    }
}
