package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ProxyServerEntity::class, DomainRuleEntity::class],
    version = 1,
    exportSchema = false
)
abstract class ProxyTunnelDatabase : RoomDatabase() {
    abstract fun proxyServerDao(): ProxyServerDao
    abstract fun domainRuleDao(): DomainRuleDao

    companion object {
        @Volatile
        private var INSTANCE: ProxyTunnelDatabase? = null

        fun getInstance(context: Context): ProxyTunnelDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ProxyTunnelDatabase::class.java,
                    "proxytunnel_mobile.db"
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
