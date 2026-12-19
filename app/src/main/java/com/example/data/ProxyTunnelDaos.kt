package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProxyServerDao {
    @Query("SELECT * FROM proxy_servers ORDER BY sortOrder ASC, name ASC")
    fun observeAll(): Flow<List<ProxyServerEntity>>

    @Query("SELECT * FROM proxy_servers ORDER BY sortOrder ASC, name ASC")
    suspend fun getAllOnce(): List<ProxyServerEntity>

    @Query("SELECT * FROM proxy_servers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProxyServerEntity?

    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM proxy_servers")
    suspend fun getNextSortOrder(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProxyServerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ProxyServerEntity>)

    @Query("UPDATE proxy_servers SET lastLatencyMs = :latencyMs, lastError = :error WHERE id = :id")
    suspend fun updateHealth(id: String, latencyMs: Int?, error: String?)

    @Query("DELETE FROM proxy_servers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM proxy_servers")
    suspend fun deleteAll()
}

@Dao
interface DomainRuleDao {
    @Query("SELECT * FROM domain_rules ORDER BY pattern ASC")
    fun observeAll(): Flow<List<DomainRuleEntity>>

    @Query("SELECT * FROM domain_rules ORDER BY pattern ASC")
    suspend fun getAllOnce(): List<DomainRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DomainRuleEntity)

    @Query("DELETE FROM domain_rules WHERE id = :id")
    suspend fun deleteById(id: String)
}
