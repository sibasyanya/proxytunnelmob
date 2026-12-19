package com.example.core

import com.example.model.ExternalIpInfo
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

@JsonClass(generateAdapter = true)
data class IpWhoResponse(
    val ip: String? = null,
    val success: Boolean? = null,
    val country: String? = null,
    val city: String? = null,
    val connection: IpWhoConnection? = null
)

@JsonClass(generateAdapter = true)
data class IpWhoConnection(
    val isp: String? = null,
    val org: String? = null
)

@JsonClass(generateAdapter = true)
data class IpifyResponse(
    val ip: String? = null
)

object ExternalIpChecker {

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val ipWhoAdapter = moshi.adapter(IpWhoResponse::class.java)
    private val ipifyAdapter = moshi.adapter(IpifyResponse::class.java)

    /**
     * Fetches external IP and geolocation from ipwho.is with fallback to api.ipify.org.
     * When [viaProxy] is non-null, all TCP connections are tunneled explicitly through the
     * proxy socket via [ProxySocketConnector], guaranteeing accurate proxy exit IP detection.
     */
    suspend fun fetchExternalIp(
        viaProxy: ProxyServer?,
        isRussian: Boolean
    ): ExternalIpInfo = withContext(Dispatchers.IO) {
        val client = buildClient(viaProxy)
        val primary = queryIpWho(client, viaProxy != null)
        if (primary != null) return@withContext primary

        val fallback = queryIpify(client, viaProxy != null)
        if (fallback != null) return@withContext fallback

        ExternalIpInfo(
            viaProxy = viaProxy != null,
            isLoading = false,
            errorMessage = if (isRussian) {
                "Не удалось определить внешний IP"
            } else {
                "Could not determine external IP"
            }
        )
    }

    private fun buildClient(viaProxy: ProxyServer?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)

        if (viaProxy != null) {
            val effectiveProxy = if (viaProxy.protocol == ProxyProtocol.VLESS) {
                ProxyServer(
                    id = "local-vless-loopback",
                    name = "local-socks",
                    protocol = ProxyProtocol.SOCKS5,
                    host = "127.0.0.1",
                    port = SingBoxConfigGenerator.LOCAL_SOCKS_PORT
                )
            } else {
                viaProxy
            }
            builder.socketFactory(ProxyBackedSocketFactory(effectiveProxy))
        }
        return builder.build()
    }

    private fun queryIpWho(client: OkHttpClient, viaProxy: Boolean): ExternalIpInfo? {
        return runCatching {
            val req = Request.Builder()
                .url("https://ipwho.is/")
                .header("Accept", "application/json")
                .header("User-Agent", "ProxyTunnel-Android/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val parsed = ipWhoAdapter.fromJson(body) ?: return null
                val ip = parsed.ip?.trim().orEmpty()
                if (ip.isEmpty() || parsed.success == false) return null
                ExternalIpInfo(
                    ip = ip,
                    country = parsed.country.orEmpty(),
                    city = parsed.city.orEmpty(),
                    isp = parsed.connection?.isp?.ifBlank { parsed.connection.org.orEmpty() }.orEmpty(),
                    viaProxy = viaProxy,
                    isLoading = false,
                    errorMessage = null
                )
            }
        }.getOrNull()
    }

    private fun queryIpify(client: OkHttpClient, viaProxy: Boolean): ExternalIpInfo? {
        return runCatching {
            val req = Request.Builder()
                .url("https://api.ipify.org?format=json")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val parsed = ipifyAdapter.fromJson(body) ?: return null
                val ip = parsed.ip?.trim().orEmpty()
                if (ip.isEmpty()) return null
                ExternalIpInfo(
                    ip = ip,
                    viaProxy = viaProxy,
                    isLoading = false,
                    errorMessage = null
                )
            }
        }.getOrNull()
    }

    private class ProxyBackedSocketFactory(
        private val proxy: ProxyServer
    ) : SocketFactory() {
        override fun createSocket(): Socket = ProxyTunnelSocket(proxy)

        override fun createSocket(host: String, port: Int): Socket =
            ProxySocketConnector.openTunnel(proxy, host, port)

        override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            ProxySocketConnector.openTunnel(proxy, host, port)

        override fun createSocket(host: InetAddress, port: Int): Socket =
            ProxySocketConnector.openTunnel(proxy, host.hostAddress ?: host.hostName, port)

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress?,
            localPort: Int
        ): Socket = ProxySocketConnector.openTunnel(proxy, address.hostAddress ?: address.hostName, port)
    }

    /**
     * Unconnected socket wrapper used by OkHttp when it calls SocketFactory.createSocket()
     * followed by socket.connect(InetSocketAddress, timeout).
     */
    private class ProxyTunnelSocket(private val proxy: ProxyServer) : Socket() {
        private var delegate: Socket? = null

        override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
            val inet = endpoint as? java.net.InetSocketAddress
                ?: throw IllegalArgumentException("Expected InetSocketAddress")
            val host = inet.hostString ?: inet.address?.hostAddress
                ?: throw IllegalArgumentException("Missing target host")
            val opened = ProxySocketConnector.openTunnel(
                proxy = proxy,
                targetHost = host,
                targetPort = inet.port,
                connectTimeoutMs = timeout.coerceAtLeast(3000),
                readTimeoutMs = 10000
            )
            delegate = opened
        }

        override fun getInputStream() = requireNotNull(delegate).getInputStream()
        override fun getOutputStream() = requireNotNull(delegate).getOutputStream()
        override fun isConnected() = delegate?.isConnected == true
        override fun isClosed() = delegate?.isClosed ?: super.isClosed()
        override fun setSoTimeout(timeout: Int) {
            delegate?.soTimeout = timeout
        }
        override fun getSoTimeout(): Int = delegate?.soTimeout ?: 0
        override fun setTcpNoDelay(on: Boolean) {
            delegate?.tcpNoDelay = on
        }
        override fun close() {
            delegate?.close()
            super.close()
        }
    }
}
