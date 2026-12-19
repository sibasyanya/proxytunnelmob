package com.example.data

import com.example.model.DomainRule
import com.example.model.ProxyServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ProxyRepository(
    private val proxyDao: ProxyServerDao,
    private val domainRuleDao: DomainRuleDao
) {
    val proxiesFlow: Flow<List<ProxyServer>> = proxyDao.observeAll().map { list ->
        list.map { it.toModel() }
    }

    val domainRulesFlow: Flow<List<DomainRule>> = domainRuleDao.observeAll().map { list ->
        list.map { it.toModel() }
    }

    suspend fun getAllProxiesOnce(): List<ProxyServer> =
        proxyDao.getAllOnce().map { it.toModel() }

    suspend fun getProxyById(id: String): ProxyServer? =
        proxyDao.getById(id)?.toModel()

    suspend fun getAllDomainRulesOnce(): List<DomainRule> =
        domainRuleDao.getAllOnce().map { it.toModel() }

    suspend fun saveProxy(proxy: ProxyServer) {
        val existing = proxyDao.getById(proxy.id)
        val sortOrder = existing?.sortOrder ?: proxyDao.getNextSortOrder()
        proxyDao.upsert(ProxyServerEntity.fromModel(proxy.copy(sortOrder = sortOrder)))
    }

    suspend fun saveProxiesBatch(proxies: List<ProxyServer>) {
        val entities = proxies.mapIndexed { index, proxy ->
            ProxyServerEntity.fromModel(proxy.copy(sortOrder = index))
        }
        proxyDao.upsertAll(entities)
    }

    suspend fun updateProxyHealth(id: String, latencyMs: Int?, error: String?) {
        proxyDao.updateHealth(id, latencyMs, error)
    }

    suspend fun deleteProxy(id: String) {
        proxyDao.deleteById(id)
    }

    suspend fun saveDomainRule(rule: DomainRule) {
        domainRuleDao.upsert(DomainRuleEntity.fromModel(rule))
    }

    suspend fun deleteDomainRule(id: String) {
        domainRuleDao.deleteById(id)
    }
}
