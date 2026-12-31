package se.wifislussen.community

import androidx.room3.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import se.wifislussen.data.SlussenDb
import se.wifislussen.data.secureUrl

/** Only public portal guest codes published by the portal operator. No Wi-Fi keys. */
@Serializable
@Entity(tableName = "community")
data class GuestCode(
    @PrimaryKey val ssid: String,
    val bssid: String,
    val encryption: String,
    val password: String,
    val lastSeen: Long,
    val origin: String = "",
) {
    override fun toString() = "GuestCode([skyddad])"
}

fun HttpUrl.origin(): String = newBuilder().encodedPath("/").query(null).fragment(null).build().toString()

@Serializable
private data class CatalogFile(val region: String, val publicGuestCodes: List<GuestCode>)

fun parseCatalog(bytes: ByteArray, source: String, region: String): List<GuestCode> {
    val url = requireNotNull(secureUrl(source))
    val catalog = Json.decodeFromString<CatalogFile>(bytes.decodeToString(throwOnInvalidSequence = true))
    require(region.isNotBlank() && catalog.region == region)
    val entries = catalog.publicGuestCodes
    require(entries.size <= 10_000 && entries.distinctBy { it.ssid }.size == entries.size)
    return entries.map {
        require(it.ssid.isNotBlank() && it.ssid.toByteArray().size <= 32)
        require(it.password.isNotBlank() && it.password.length <= 2048)
        require(it.bssid.length <= 32 && it.encryption.length <= 100 && it.lastSeen >= 0)
        // The downloaded file cannot choose an unrelated login server.
        it.copy(origin = url.origin())
    }
}

@Dao
interface CommunityDao {
    @Query("SELECT * FROM community WHERE ssid = :ssid LIMIT 1")
    fun suggestion(ssid: String): Flow<GuestCode?>

    @Query("DELETE FROM community")
    suspend fun clear()

    @Insert
    suspend fun insert(rows: List<GuestCode>)

    @Transaction
    suspend fun replace(rows: List<GuestCode>) {
        clear()
        insert(rows)
    }
}

class GuestRepository(private val db: Lazy<SlussenDb>) {
    fun suggestion(ssid: String) = flow {
        emitAll(db.value.community().suggestion(ssid))
    }.flowOn(Dispatchers.IO)
    suspend fun replace(rows: List<GuestCode>) = db.value.community().replace(rows)
}
