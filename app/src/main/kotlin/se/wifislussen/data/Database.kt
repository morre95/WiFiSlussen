package se.wifislussen.data

import android.content.Context
import androidx.room3.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import se.wifislussen.community.CommunityDao
import se.wifislussen.community.GuestCode

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY ssid, preferred DESC, username")
    fun observe(): Flow<List<Profile>>

    @Query("SELECT ssid FROM ignored")
    fun ignored(): Flow<List<String>>

    @Insert
    suspend fun insert(profile: Profile)

    @Upsert
    suspend fun ignore(network: Ignored)

    @Query("DELETE FROM ignored WHERE ssid = :ssid")
    suspend fun allow(ssid: String)

    @Query("DELETE FROM profiles WHERE ssid = :ssid AND username = :username")
    suspend fun delete(ssid: String, username: String)

    @Query("UPDATE profiles SET preferred = (username = :username) WHERE ssid = :ssid")
    suspend fun select(ssid: String, username: String)

    @Query("UPDATE profiles SET lastLoginAt = :time WHERE ssid = :ssid AND username = :username")
    suspend fun loggedIn(ssid: String, username: String, time: Long)

    @Query("SELECT COUNT(*) FROM profiles WHERE ssid = :ssid")
    suspend fun count(ssid: String): Int

    @Transaction
    suspend fun save(profile: Profile, previous: Profile?) {
        profile.checkValid()
        if (previous != null) remove(previous)
        insert(profile.copy(preferred = true))
        select(profile.ssid, profile.username)
        allow(profile.ssid)
    }

    @Transaction
    suspend fun importNew(items: List<Profile>) {
        // A conflict rolls back the entire import. Preserve existing account choices.
        for (profile in items.sortedByDescending { it.preferred }) {
            profile.checkValid()
            insert(profile.copy(preferred = count(profile.ssid) == 0))
            allow(profile.ssid)
        }
    }

    @Transaction
    suspend fun remove(profile: Profile) {
        delete(profile.ssid, profile.username)
        if (count(profile.ssid) == 0) ignore(Ignored(profile.ssid))
    }
}

@Database(entities = [Profile::class, Ignored::class, GuestCode::class], version = 1)
abstract class SlussenDb : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun community(): CommunityDao

    companion object {
        const val FILE = "slussen.db"

        fun open(context: Context): SlussenDb {
            System.loadLibrary("sqlcipher")
            val driver = SQLCipherDriver(DatabaseKey.load(context), null, null)
            return Room.databaseBuilder(context, SlussenDb::class.java, context.getDatabasePath(FILE).path)
                .setDriver(driver).build()
        }
    }
}

class ProfileRepository(db: Lazy<SlussenDb>) {
    private val dao by lazy { db.value.profiles() }
    val profiles = flow { emitAll(dao.observe()) }.flowOn(Dispatchers.IO)
    val ignored = flow { emitAll(dao.ignored()) }.flowOn(Dispatchers.IO)

    suspend fun save(profile: Profile, previous: Profile?) = dao.save(profile, previous)
    suspend fun delete(profile: Profile) = dao.remove(profile)
    suspend fun select(profile: Profile) = dao.select(profile.ssid, profile.username)
    suspend fun ignore(ssid: String) = dao.ignore(Ignored(ssid))
    suspend fun importNew(items: List<Profile>) = dao.importNew(items)
    suspend fun loggedIn(profile: Profile) =
        dao.loggedIn(profile.ssid, profile.username, System.currentTimeMillis())
}
