package com.example.vpn

import android.content.Context
import android.net.VpnService
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Runtime bridge to official sing-box v1.12+ Android library (`io.nekohasekai.libbox`, app/libs/libbox.aar).
 *
 * When `libbox.aar` is packaged (e.g., via `.github/workflows/release.yml` or local `app/libs/libbox.aar`),
 * this bridge instantiates `Libbox.newService(configJson, platformInterface)` with a full
 * `PlatformInterface` proxy whose `autoDetectInterfaceControl(fd)` protects every outbound socket
 * via `vpnService.protect(fd)` and whose `openTun(options)` opens the Android TUN interface.
 */
class SingBoxCoreBridge(
    private val context: Context,
    private val vpnService: VpnService,
    private val onOpenTun: () -> Int,
    private val onLog: (String, String) -> Unit
) {
    private var boxServiceInstance: Any? = null

    fun isAvailable(): Boolean {
        return runCatching {
            Class.forName("io.nekohasekai.libbox.Libbox")
            Class.forName("io.nekohasekai.libbox.PlatformInterface")
            true
        }.getOrDefault(false)
    }

    fun start(configJson: String): Boolean {
        return try {
            val libboxClass = Class.forName("io.nekohasekai.libbox.Libbox")
            val platformInterfaceClass = Class.forName("io.nekohasekai.libbox.PlatformInterface")

            // Enable mobile memory limit for lower Go GC CPU and RAM overhead
            runCatching {
                libboxClass.getMethod("setMemoryLimit", Boolean::class.javaPrimitiveType)
                    .invoke(null, true)
            }

            // Configure working directories if SetupOptions is available (sing-box v1.10+)
            runCatching {
                val setupOptionsClass = Class.forName("io.nekohasekai.libbox.SetupOptions")
                val setupOptions = setupOptionsClass.getDeclaredConstructor().newInstance()
                val baseDir = File(context.filesDir, "singbox").apply { mkdirs() }
                val tempDir = File(context.cacheDir, "singbox_tmp").apply { mkdirs() }
                setupOptionsClass.getMethod("setBasePath", String::class.java).invoke(setupOptions, baseDir.absolutePath)
                setupOptionsClass.getMethod("setWorkingPath", String::class.java).invoke(setupOptions, baseDir.absolutePath)
                setupOptionsClass.getMethod("setTempPath", String::class.java).invoke(setupOptions, tempDir.absolutePath)
                libboxClass.getMethod("setup", setupOptionsClass).invoke(null, setupOptions)
            }

            val platformProxy = Proxy.newProxyInstance(
                platformInterfaceClass.classLoader,
                arrayOf(platformInterfaceClass)
            ) { _, method, args ->
                handlePlatformCall(method, args)
            }

            val newServiceMethod = libboxClass.getMethod(
                "newService",
                String::class.java,
                platformInterfaceClass
            )
            val service = newServiceMethod.invoke(null, configJson, platformProxy)
                ?: throw IllegalStateException("Libbox.newService returned null")

            service.javaClass.getMethod("start").invoke(service)
            boxServiceInstance = service
            onLog("INFO", "sing-box libbox core started")
            true
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            onLog("ERROR", "libbox start failed: ${rootCause.message ?: rootCause.javaClass.simpleName}")
            stop()
            false
        }
    }

    fun stop() {
        val service = boxServiceInstance
        boxServiceInstance = null
        if (service != null) {
            runCatching {
                service.javaClass.getMethod("close").invoke(service)
            }
        }
    }

    private fun handlePlatformCall(method: Method, args: Array<Any?>?): Any? {
        return when (method.name) {
            "usePlatformAutoDetectInterfaceControl" -> true
            "autoDetectInterfaceControl" -> {
                val fd = (args?.firstOrNull() as? Number)?.toInt() ?: return null
                val ok = vpnService.protect(fd)
                if (!ok) {
                    onLog("WARN", "vpnService.protect($fd) returned false")
                }
                null
            }
            "openTun" -> {
                val fd = onOpenTun()
                if (fd < 0) {
                    throw IllegalStateException("Failed to open Android TUN interface")
                }
                fd
            }
            "useProcFS" -> false
            "underNetworkExtension" -> false
            "includeAllNetworks" -> false
            "findConnectionOwner" -> -1
            "packageNameByUid" -> ""
            "uidByPackageName" -> -1
            "writeLog" -> {
                val message = args?.firstOrNull()?.toString().orEmpty()
                if (message.isNotBlank()) {
                    onLog("CORE", message)
                }
                null
            }
            "localDNSTransport" -> null
            "clearDNSCache", "startDefaultInterfaceMonitor", "closeDefaultInterfaceMonitor" -> null
            "toString" -> "ProxyTunnelPlatformInterface"
            "hashCode" -> System.identityHashCode(this)
            "equals" -> false
            else -> defaultReturnValue(method.returnType)
        }
    }

    private fun defaultReturnValue(returnType: Class<*>): Any? {
        return when (returnType) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Short::class.javaPrimitiveType -> 0.toShort()
            Byte::class.javaPrimitiveType -> 0.toByte()
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            String::class.java -> ""
            else -> null
        }
    }
}
