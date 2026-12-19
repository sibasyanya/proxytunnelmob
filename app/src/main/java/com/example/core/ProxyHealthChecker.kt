package com.example.core

import com.example.data.ProxyValidator
import com.example.model.ProxyProtocol
import com.example.model.ProxyServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException

data class ProxyPingResult(
    val success: Boolean,
    val latencyMs: Int? = null,
    val errorMessage: String? = null
)

object ProxyHealthChecker {

    suspend fun testProxy(
        proxy: ProxyServer,
        isRussian: Boolean
    ): ProxyPingResult = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            if (proxy.protocol == ProxyProtocol.VLESS) {
                if (!ProxyValidator.isValidUuid(proxy.vlessUuid)) {
                    return@withContext ProxyPingResult(
                        success = false,
                        errorMessage = if (isRussian) "Некорректный UUID VLESS" else "Invalid VLESS UUID"
                    )
                }
                if (proxy.vlessSecurity.equals("reality", ignoreCase = true) &&
                    (proxy.realityPublicKey.isBlank() || proxy.realityServerName.isBlank())
                ) {
                    return@withContext ProxyPingResult(
                        success = false,
                        errorMessage = if (isRussian) "Заполните SNI и Public Key для Reality" else "Missing Reality SNI or Public Key"
                    )
                }
                Socket().use { s ->
                    s.connect(InetSocketAddress(proxy.host.trim(), proxy.port), 5000)
                }
                val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).toInt().coerceAtLeast(1)
                return@withContext ProxyPingResult(success = true, latencyMs = elapsedMs)
            }

            val socket = ProxySocketConnector.openTunnel(
                proxy = proxy,
                targetHost = "1.1.1.1",
                targetPort = 443,
                connectTimeoutMs = 5000,
                readTimeoutMs = 5000
            )
            socket.close()
            val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).toInt().coerceAtLeast(1)
            ProxyPingResult(success = true, latencyMs = elapsedMs)
        } catch (e: ProxyAuthException) {
            ProxyPingResult(
                success = false,
                errorMessage = if (isRussian) "Ошибка авторизации (логин/пароль)" else "Authentication failed"
            )
        } catch (e: SocketTimeoutException) {
            ProxyPingResult(
                success = false,
                errorMessage = if (isRussian) "Таймаут подключения" else "Connection timed out"
            )
        } catch (e: UnknownHostException) {
            ProxyPingResult(
                success = false,
                errorMessage = if (isRussian) "Хост не найден" else "Host not found"
            )
        } catch (e: Exception) {
            val raw = e.message?.take(64).orEmpty()
            ProxyPingResult(
                success = false,
                errorMessage = raw.ifBlank {
                    if (isRussian) "Не удалось подключиться" else "Connection failed"
                }
            )
        }
    }
}
