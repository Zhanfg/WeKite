package com.github.wekite.features.items.system.servers

import com.github.wekite.BuildConfig
import com.github.wekite.utils.HostInfo
import com.github.wekite.loader.startup.StartupInfo
import android.os.Build
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/** Preview: local-only, no external connections, credentials never persisted or logged. */
internal object LocalMcpServer {
    const val PORT = 3001
    private const val MAX_BODY = 16384
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "WeKite-LocalMcp").apply { isDaemon = true }
    }

    data class Status(val label: String, val token: String? = null)
    @Volatile var status = Status("未启动")
        private set
    private var stopAction: (() -> Unit)? = null
    @Volatile private var requested = false
    @Volatile var allowAnonymousDiagnostics = false
        private set

    fun setAnonymousDiagnostics(enabled: Boolean) {
        allowAnonymousDiagnostics = enabled && requested
    }

    fun start() {
        requested = true
        worker.execute {
            if (!requested || stopAction != null) return@execute
            status = Status("正在启动")
            val token = ByteArray(32).also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            try {
                val server = embeddedServer(CIO, host = "127.0.0.1", port = PORT) {
                    routing {
                        route("/mcp") {
                            post {
                                if (!authorize(call, token)) return@post
                                val length = call.request.header("Content-Length")?.toLongOrNull()
                                if (length == null || length !in 1L..MAX_BODY.toLong()) {
                                    call.respond(HttpStatusCode.PayloadTooLarge)
                                    return@post
                                }
                                if (!call.request.contentType().match(ContentType.Application.Json)) {
                                    call.respond(HttpStatusCode.UnsupportedMediaType)
                                    return@post
                                }
                                val protocol = call.request.header("MCP-Protocol-Version")
                                if (protocol != null && !LocalMcpProtocol.supports(protocol)) {
                                    call.respond(HttpStatusCode.BadRequest)
                                    return@post
                                }
                                val business = if (hasToken(call, token)) LocalMcpBusiness::call else null
                                val response = LocalMcpProtocol.handle(call.receiveText(), BuildConfig.VERSION_NAME, business) {
                                    buildJsonObject {
                                        put("moduleVersion", BuildConfig.VERSION_NAME)
                                        put("hostVersion", HostInfo.versionName)
                                        put("androidSdk", Build.VERSION.SDK_INT)
                                        put("loader", StartupInfo.loaderService.loaderName)
                                    }.toString()
                                }
                                if (response == null) call.respond(HttpStatusCode.Accepted)
                                else call.respondText(response.toString(), ContentType.Application.Json)
                            }
                            get {
                                if (authorize(call, token)) call.respond(HttpStatusCode.MethodNotAllowed)
                            }
                            delete {
                                if (authorize(call, token)) call.respond(HttpStatusCode.MethodNotAllowed)
                            }
                        }
                        get("/health") {
                            if (authorize(call, token)) call.respondText(
                                """{"status":"ok","mode":"local-preview"}""", ContentType.Application.Json
                            )
                        }
                    }
                }
                try {
                    server.start(wait = false)
                    stopAction = { server.stop(0, 1000) }
                    if (requested) LocalMcpBusiness.activate()
                    status = if (requested) Status("运行中", token) else Status("正在停止")
                } catch (e: Exception) {
                    runCatching { server.stop(0, 1000) }
                    throw e
                }
            } catch (_: Exception) {
                status = Status("启动失败（检查端口占用或网络权限）")
            }
        }
    }

    fun stop() {
        requested = false
        allowAnonymousDiagnostics = false
        LocalMcpBusiness.deactivate()
        status = Status("正在停止")
        worker.execute {
            try {
                stopAction?.invoke()
                status = Status("未启动")
            } catch (_: Exception) {
                status = Status("停止失败；请完全退出微信")
            } finally {
                stopAction = null
            }
        }
    }

    private fun hasToken(call: ApplicationCall, token: String): Boolean =
        requested && MessageDigest.isEqual(
            call.request.header("Authorization").orEmpty().toByteArray(Charsets.UTF_8),
            ("Bearer " + token).toByteArray(Charsets.UTF_8)
        )

    private suspend fun authorize(call: ApplicationCall, token: String): Boolean {
        // Reject browser origins and unexpected Host headers (DNS rebinding defense).
        if (call.request.header("Origin") != null ||
            call.request.header("Host") != "127.0.0.1:$PORT") {
            call.respond(HttpStatusCode.Forbidden)
            return false
        }
        val presented = call.request.header("Authorization").orEmpty()
        if (requested && allowAnonymousDiagnostics && presented.isEmpty()) return true
        if (!hasToken(call, token)) {
            call.response.headers.append("WWW-Authenticate", "Bearer")
            call.respond(HttpStatusCode.Unauthorized)
            return false
        }
        return true
    }
}
