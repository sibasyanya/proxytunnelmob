package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ProxyServerEntity::class, DomainRuleEntity::class],
    version = 2,
    exportSchema = false
)
abstract class ProxyTunnelDatabase : RoomDatabase() {
    abstract fun proxyServerDao(): ProxyServerDao
    abstract fun domainRuleDao(): DomainRuleDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN vlessUuid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN vlessFlow TEXT NOT NULL DEFAULT 'xtls-rprx-vision'")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN vlessSecurity TEXT NOT NULL DEFAULT 'reality'")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN realityPublicKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN realityShortId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN realityServerName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN realityFingerprint TEXT NOT NULL DEFAULT 'chrome'")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN vlessTransport TEXT NOT NULL DEFAULT 'tcp'")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN vlessPath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_servers ADD COLUMN vlessHost TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var INSTANCE: ProxyTunnelDatabase? = null

        fun getInstance(context: Context): ProxyTunnelDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ProxyTunnelDatabase::class.java,
                    "proxytunnel_mobile.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
