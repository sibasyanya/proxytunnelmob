package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.model.DomainMatchType
import com.example.model.DomainRule
import com.example.model.DomainRuleAction
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer

@Entity(
    tableName = "proxy_servers",
    indices = [Index(value = ["sortOrder"])]
)
data class ProxyServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val lastLatencyMs: Int?,
    val lastError: String?,
    val sortOrder: Int
) {
    fun toModel(): ProxyServer = ProxyServer(
        id = id,
        name = name,
        protocol = ProxyProtocol.fromWire(protocol),
        host = host,
        port = port,
        username = username,
        password = password,
        lastLatencyMs = lastLatencyMs,
        lastError = lastError,
        sortOrder = sortOrder
    )

    companion object {
        fun fromModel(model: ProxyServer): ProxyServerEntity = ProxyServerEntity(
            id = model.id,
            name = model.name,
            protocol = model.protocol.wireValue,
            host = model.host,
            port = model.port,
            username = model.username,
            password = model.password,
            lastLatencyMs = model.lastLatencyMs,
            lastError = model.lastError,
            sortOrder = model.sortOrder
        )
    }
}

@Entity(
    tableName = "domain_rules",
    indices = [Index(value = ["pattern"], unique = true)]
)
data class DomainRuleEntity(
    @PrimaryKey val id: String,
    val pattern: String,
    val matchType: String,
    val action: String
) {
    fun toModel(): DomainRule = DomainRule(
        id = id,
        pattern = pattern,
        matchType = DomainMatchType.fromWire(matchType),
        action = DomainRuleAction.fromWire(action)
    )

    companion object {
        fun fromModel(model: DomainRule): DomainRuleEntity = DomainRuleEntity(
            id = model.id,
            pattern = model.pattern,
            matchType = model.matchType.wireValue,
            action = model.action.wireValue
        )
    }
}
