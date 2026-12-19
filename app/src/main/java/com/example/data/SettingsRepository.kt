package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AppLanguage
import com.example.model.DnsProvider
import com.example.model.SplitTunnelMode
import com.example.model.ThemeMode
import com.example.model.TunnelSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.tunnelDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "proxytunnel_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val ACTIVE_PROXY_ID = stringPreferencesKey("active_proxy_id")
        val DNS_PROVIDER = stringPreferencesKey("dns_provider")
        val CUSTOM_DNS = stringPreferencesKey("custom_dns")
        val MTU = intPreferencesKey("mtu")
        val IPV6_BLOCK = booleanPreferencesKey("ipv6_block")
        val QUIC_BLOCK = booleanPreferencesKey("quic_block")
        val TLS_FRAGMENT = booleanPreferencesKey("tls_fragment")
        val BYPASS_LAN = booleanPreferencesKey("bypass_lan")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        val DESKTOP_SPLIT_APPS = stringPreferencesKey("desktop_split_apps_csv")
        val ANDROID_SPLIT_APPS = stringSetPreferencesKey("android_split_apps")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val LANGUAGE = stringPreferencesKey("language")
    }

    val settingsFlow: Flow<TunnelSettings> = context.tunnelDataStore.data.map { prefs ->
        val desktopRaw = prefs[Keys.DESKTOP_SPLIT_APPS].orEmpty()
        val desktopApps = if (desktopRaw.isBlank()) {
            emptyList()
        } else {
            desktopRaw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        }
        TunnelSettings(
            activeProxyId = prefs[Keys.ACTIVE_PROXY_ID].orEmpty(),
            dnsProvider = DnsProvider.fromWire(prefs[Keys.DNS_PROVIDER]),
            customDns = prefs[Keys.CUSTOM_DNS].orEmpty(),
            mtu = (prefs[Keys.MTU] ?: 1400).coerceIn(1280, 1500),
            ipv6Block = prefs[Keys.IPV6_BLOCK] ?: true,
            quicBlock = prefs[Keys.QUIC_BLOCK] ?: true,
            tlsFragment = prefs[Keys.TLS_FRAGMENT] ?: false,
            bypassLan = prefs[Keys.BYPASS_LAN] ?: true,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: false,
            splitTunnelMode = SplitTunnelMode.fromWire(prefs[Keys.SPLIT_TUNNEL_MODE]),
            desktopSplitTunnelApps = desktopApps,
            androidSplitTunnelApps = prefs[Keys.ANDROID_SPLIT_APPS] ?: emptySet(),
            themeMode = ThemeMode.fromWire(prefs[Keys.THEME_MODE]),
            language = AppLanguage.fromWire(prefs[Keys.LANGUAGE])
        )
    }

    suspend fun getSettingsOnce(): TunnelSettings = settingsFlow.first()

    suspend fun setActiveProxyId(id: String) {
        context.tunnelDataStore.edit { it[Keys.ACTIVE_PROXY_ID] = id }
    }

    suspend fun setDnsProvider(provider: DnsProvider) {
        context.tunnelDataStore.edit { it[Keys.DNS_PROVIDER] = provider.wireValue }
    }

    suspend fun setCustomDns(ip: String) {
        context.tunnelDataStore.edit { it[Keys.CUSTOM_DNS] = ip.trim() }
    }

    suspend fun setMtu(mtu: Int) {
        context.tunnelDataStore.edit { it[Keys.MTU] = mtu.coerceIn(1280, 1500) }
    }

    suspend fun setIpv6Block(enabled: Boolean) {
        context.tunnelDataStore.edit { it[Keys.IPV6_BLOCK] = enabled }
    }

    suspend fun setQuicBlock(enabled: Boolean) {
        context.tunnelDataStore.edit { it[Keys.QUIC_BLOCK] = enabled }
    }

    suspend fun setTlsFragment(enabled: Boolean) {
        context.tunnelDataStore.edit { it[Keys.TLS_FRAGMENT] = enabled }
    }

    suspend fun setBypassLan(enabled: Boolean) {
        context.tunnelDataStore.edit { it[Keys.BYPASS_LAN] = enabled }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.tunnelDataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun setSplitTunnelMode(mode: SplitTunnelMode) {
        context.tunnelDataStore.edit { it[Keys.SPLIT_TUNNEL_MODE] = mode.wireValue }
    }

    suspend fun setAndroidSplitTunnelApps(packages: Set<String>) {
        context.tunnelDataStore.edit { it[Keys.ANDROID_SPLIT_APPS] = packages }
    }

    suspend fun toggleAndroidSplitApp(packageName: String) {
        context.tunnelDataStore.edit { prefs ->
            val current = prefs[Keys.ANDROID_SPLIT_APPS]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(packageName)) {
                current.remove(packageName)
            }
            prefs[Keys.ANDROID_SPLIT_APPS] = current
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.tunnelDataStore.edit { it[Keys.THEME_MODE] = mode.wireValue }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.tunnelDataStore.edit { it[Keys.LANGUAGE] = language.wireValue }
    }

    suspend fun applyImportedSettings(imported: TunnelSettings) {
        context.tunnelDataStore.edit { prefs ->
            prefs[Keys.DNS_PROVIDER] = imported.dnsProvider.wireValue
            prefs[Keys.CUSTOM_DNS] = imported.customDns
            prefs[Keys.MTU] = imported.mtu.coerceIn(1280, 1500)
            prefs[Keys.IPV6_BLOCK] = imported.ipv6Block
            prefs[Keys.QUIC_BLOCK] = imported.quicBlock
            prefs[Keys.TLS_FRAGMENT] = imported.tlsFragment
            prefs[Keys.BYPASS_LAN] = imported.bypassLan
            prefs[Keys.AUTO_START_ON_BOOT] = imported.autoStartOnBoot
            prefs[Keys.SPLIT_TUNNEL_MODE] = imported.splitTunnelMode.wireValue
            prefs[Keys.DESKTOP_SPLIT_APPS] = imported.desktopSplitTunnelApps.joinToString("\n")
            prefs[Keys.ANDROID_SPLIT_APPS] = imported.androidSplitTunnelApps
            if (imported.activeProxyId.isNotBlank()) {
                prefs[Keys.ACTIVE_PROXY_ID] = imported.activeProxyId
            }
        }
    }
}
