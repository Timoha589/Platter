package com.platter.desktop.discord

import com.platter.desktop.api.SubsonicClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.HEAD
import retrofit2.http.Path
import java.util.UUID

private interface CoverArtArchiveService {
    @HEAD("release/{id}/front-500")
    suspend fun front(@Path("id") releaseId: String): Response<Void>
}

internal class DiscordArtwork(
    archiveUrl: String = "https://coverartarchive.org/",
    http: OkHttpClient = SubsonicClient.defaultHttp,
) {
    private val baseUrl = archiveUrl.toHttpUrl()
    private val service = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(http)
        .build()
        .create(CoverArtArchiveService::class.java)

    /** Checks the archive without downloading the image or passing a music-server URL to Discord. */
    suspend fun cover(musicBrainzId: String?): String? {
        val id = musicBrainzId?.trim() ?: return null
        val releaseId = runCatching { UUID.fromString(id).toString() }.getOrNull()
            ?.takeIf { it.equals(id, ignoreCase = true) } ?: return null
        val response = service.front(releaseId)
        response.errorBody()?.close()
        if (!response.isSuccessful || response.headers()["Content-Type"]?.startsWith("image/", ignoreCase = true) != true) {
            return null
        }
        return baseUrl.resolve("release/$releaseId/front-500")?.toString()
    }
}
