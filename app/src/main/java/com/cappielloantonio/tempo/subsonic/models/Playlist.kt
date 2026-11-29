package com.cappielloantonio.tempo.subsonic.models

import android.os.Parcelable
import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.PrimaryKey
import com.google.gson.annotations.SerializedName
import kotlinx.parcelize.Parcelize
import java.util.*

@Keep
@Parcelize
@Entity(tableName = "playlist")
open class Playlist(
    @PrimaryKey
    @ColumnInfo(name = "id")
    open var id: String
) : Parcelable {
    @ColumnInfo(name = "name")
    var name: String? = null
    @Ignore
    var comment: String? = null
    @Ignore
    var owner: String? = null
    @Ignore
    // Navidrome omits this field for private playlists.
    @SerializedName("public")
    var isUniversal: Boolean = false
    @Ignore
    @SerializedName("readonly")
    var readOnly: Boolean = false
    @Ignore
    var songCount: Int = 0
    @ColumnInfo(name = "duration")
    var duration: Long = 0
    @Ignore
    var created: Date? = null
    @Ignore
    var changed: Date? = null
    @SerializedName("coverArt")
    @ColumnInfo(name = "coverArt")
    var coverArtId: String? = null
    @Ignore
    var allowedUsers: List<String>? = null
}
