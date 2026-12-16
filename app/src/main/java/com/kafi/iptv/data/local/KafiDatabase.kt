package com.kafi.iptv.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.kafi.iptv.data.local.dao.ChannelDao
import com.kafi.iptv.data.local.dao.EpgDao
import com.kafi.iptv.data.local.dao.FavoriteDao
import com.kafi.iptv.data.local.dao.HistoryDao
import com.kafi.iptv.data.local.dao.PlaylistDao
import com.kafi.iptv.data.local.entity.ChannelEntity
import com.kafi.iptv.data.local.entity.EpgProgramEntity
import com.kafi.iptv.data.local.entity.FavoriteEntity
import com.kafi.iptv.data.local.entity.PlaylistEntity
import com.kafi.iptv.data.local.entity.WatchHistoryEntity

@Database(
    entities = [
        PlaylistEntity::class,
        ChannelEntity::class,
        FavoriteEntity::class,
        WatchHistoryEntity::class,
        EpgProgramEntity::class
    ],
    version = 2,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class KafiDatabase : RoomDatabase() {
    abstract fun playlistDao(): PlaylistDao
    abstract fun channelDao(): ChannelDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun historyDao(): HistoryDao
    abstract fun epgDao(): EpgDao

    companion object {
        @Volatile
        private var INSTANCE: KafiDatabase? = null

        /** v1 → v2: per-playlist auto-update mode + active flag; channel content type. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN autoUpdateMode TEXT NOT NULL DEFAULT 'MANUAL'")
                db.execSQL("ALTER TABLE playlists ADD COLUMN isActive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE channels ADD COLUMN contentType TEXT NOT NULL DEFAULT 'LIVE'")
            }
        }

        fun get(context: Context): KafiDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KafiDatabase::class.java,
                    "kafi_iptv.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
