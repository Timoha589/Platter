package com.cappielloantonio.tempo.subsonic.api.open;

import android.util.Log;

import com.cappielloantonio.tempo.subsonic.RetrofitClient;
import com.cappielloantonio.tempo.subsonic.Subsonic;
import com.cappielloantonio.tempo.subsonic.base.ApiResponse;
import com.cappielloantonio.tempo.util.OpenSubsonicExtensionsUtil;

import retrofit2.Call;

public class OpenClient {
    private static final String TAG = "OpenClient";

    private final Subsonic subsonic;
    private final OpenService openService;

    public OpenClient(Subsonic subsonic) {
        this.subsonic = subsonic;
        this.openService = new RetrofitClient(subsonic).getRetrofit().create(OpenService.class);
    }

    public Call<ApiResponse> getLyricsBySongId(String id) {
        Log.d(TAG, "getLyricsBySongId()");
        Boolean enhanced = OpenSubsonicExtensionsUtil.isSongLyricsV2ExtensionAvailable() ? true : null;
        return openService.getLyricsBySongId(subsonic.getParams(), id, enhanced);
    }
}
