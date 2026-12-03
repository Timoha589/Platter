package com.cappielloantonio.tempo.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.tasks.Task;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public class Flavors {
    private static final Executor CAST_LOADER = Executors.newSingleThreadExecutor();
    private static Task<CastContext> castContext;

    public static void initializeCastContext(Context context) {
        getCastContext(context);
    }

    @Nullable
    public static Task<CastContext> getCastContext(Context context) {
        if (castContext == null) {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return null;
            castContext = CastContext.getSharedInstance(context.getApplicationContext(), CAST_LOADER)
                    .addOnFailureListener(error -> Log.w("PlatterCast", "Could not initialize Google Cast", error));
        }
        return castContext;
    }
}
