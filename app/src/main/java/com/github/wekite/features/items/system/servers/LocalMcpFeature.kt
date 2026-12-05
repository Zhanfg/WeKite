package com.github.wekite.features.items.system.servers

import android.app.AlertDialog
import kotlinx.serialization.json.jsonPrimitive
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.github.wekite.features.core.ClickableFeature
import com.github.wekite.features.core.Feature
import com.github.wekite.utils.TargetProcesses

@Feature(name = "本地 MCP（测试版）", categories = ["系统与隐私"],
    description = "仅本机访问；默认关闭；业务请求需令牌和手机确认")
object LocalMcpFeature : ClickableFeature() {
    override fun onEnable() {
        if (TargetProcesses.isInMain) LocalMcpServer.start()
    }

    override fun onDisable() {
        LocalMcpServer.stop()
    }

    override fun onClick(context: ComponentActivity) {
        if (!TargetProcesses.isInMain) return
        val status = LocalMcpServer.status
        val message = TextView(context).apply {
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
            text = buildString {
                appendLine(status.label)
                appendLine("http://127.0.0.1:${LocalMcpServer.PORT}/mcp")
                appendLine("诊断与需确认的业务请求；关闭服务后令牌失效。")
                appendLine(if (LocalMcpServer.allowAnonymousDiagnostics) "本次运行：免令牌诊断" else "本次运行：令牌认证")
                appendLine(if (LocalMcpBusiness.hasReadGrant()) "存在临时只读授权" else "无临时只读授权")
                status.token?.let { appendLine("本次运行令牌："); append(it) }
            }
        }
        AlertDialog.Builder(context)
            .setTitle("本地 MCP 测试")
            .setView(message)
            .setNeutralButton(if (LocalMcpBusiness.hasReadGrant()) "撤销只读授权" else if (LocalMcpServer.allowAnonymousDiagnostics) "恢复令牌认证" else "本次免令牌诊断") { _, _ ->
                if (LocalMcpBusiness.hasReadGrant()) {
                    LocalMcpBusiness.revokeReadGrant()
                } else if (LocalMcpServer.allowAnonymousDiagnostics) {
                    LocalMcpServer.setAnonymousDiagnostics(false)
                } else if (status.token != null) {
                    AlertDialog.Builder(context)
                        .setTitle("允许本机免令牌诊断？")
                        .setMessage("其他本机应用也可能访问版本和模块状态。此模式不读取账号或聊天内容，关闭服务后恢复认证。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("允许") { _, _ -> LocalMcpServer.setAnonymousDiagnostics(true) }
                        .show()
                }
            }
            .setNegativeButton("业务请求") { _, _ -> review(context) }
            .setPositiveButton("关闭", null)
            .show()
    }
    private fun review(context: ComponentActivity) {
        val request = LocalMcpBusiness.pending()
        if (request == null) {
            val dialog = AlertDialog.Builder(context).setMessage("没有待确认请求")
                .setPositiveButton("关闭", null)
            if (LocalMcpBusiness.hasReadGrant()) dialog.setNeutralButton("撤销只读授权") { _, _ -> LocalMcpBusiness.revokeReadGrant() }
            dialog.show()
            return
        }
        val attachmentRequest = request.name in setOf(
            "send_image", "send_file", "send_video", "send_sticker", "send_voice", "voice_info", "voice_library_import"
        )
        val voicePackSend = request.name == "voice_library_send"
        val builder = AlertDialog.Builder(context)
            .setTitle(if (voicePackSend) "确认发送语音包" else "确认本地 MCP 请求")
            .setMessage(request.summary() + "\n\n结果将交给已认证的本地客户端。")
            .setNegativeButton("拒绝") { _, _ -> LocalMcpBusiness.reject(request.id) }
            .setPositiveButton(
                when {
                    attachmentRequest -> "选择文件"
                    voicePackSend -> "发送语音"
                    else -> "仅允许本次"
                }
            ) { _, _ ->
                if (attachmentRequest) selectAttachment(context, request)
                else LocalMcpBusiness.approve(request.id)
            }
        if (voicePackSend) {
            builder.setNeutralButton("试听", null)
        } else if (request.name in LocalMcpReadGrant.eligible) {
            builder.setNeutralButton("临时只读授权") { _, _ ->
                AlertDialog.Builder(context)
                    .setTitle("授权同一会话和工具")
                    .setMessage(request.summary() + "\n\n本次操作及随后最多 10 次同类读取，10 分钟内有效。可在业务请求界面撤销，不含发送、搜索或其他会话。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("授权") { _, _ -> LocalMcpBusiness.grantReadAndApprove(request.id) }
                    .show()
            }
        } else if (LocalMcpBusiness.hasReadGrant()) {
            builder.setNeutralButton("撤销只读授权") { _, _ -> LocalMcpBusiness.revokeReadGrant() }
        }
        val dialog = builder.create()
        dialog.show()
        if (voicePackSend) attachVoicePackPreview(context, dialog, request)
    }
    private fun attachVoicePackPreview(
        context: ComponentActivity,
        dialog: AlertDialog,
        request: LocalMcpBusiness.Request
    ) {
        val button = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        var player: android.media.MediaPlayer? = null
        fun stop() {
            val current = player
            player = null
            current?.let { runCatching { it.release() } }
            button.text = "试听"
        }
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { stop() }
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { stop() }
        }
        context.lifecycle.addObserver(observer)
        dialog.setOnDismissListener {
            stop()
            context.lifecycle.removeObserver(observer)
        }
        button.setOnClickListener {
            if (player != null) {
                stop()
                return@setOnClickListener
            }
            if (LocalMcpBusiness.pending()?.id != request.id ||
                !context.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@setOnClickListener
            val pack = request.args["voice_id"]?.jsonPrimitive?.content?.let { LocalMcpVoiceLibrary.find(it) }
            if (pack == null || !pack.file.isFile) {
                android.widget.Toast.makeText(context, "语音包不存在", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                val candidate = android.media.MediaPlayer()
                player = candidate
                button.text = "停止试听"
                candidate.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                candidate.setDataSource(pack.file.absolutePath)
                candidate.setOnPreparedListener {
                    if (player === it && dialog.isShowing &&
                        LocalMcpBusiness.pending()?.id == request.id &&
                        context.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                        LocalMcpVoiceLibrary.find(pack.id) != null) {
                        runCatching { it.start() }.onFailure { stop() }
                    } else if (player === it) stop()
                }
                candidate.setOnCompletionListener { if (player === it) stop() }
                candidate.setOnErrorListener { mp, _, _ ->
                    if (player === mp) stop()
                    android.widget.Toast.makeText(context, "此语音包暂无法试听", android.widget.Toast.LENGTH_SHORT).show()
                    true
                }
                candidate.prepareAsync()
            } catch (_: Exception) {
                stop()
                android.widget.Toast.makeText(context, "此语音包暂无法试听", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    /** Playback is explicitly started by the phone user and released on dismissal/background. */
    private fun attachVoicePreview(
        context: ComponentActivity,
        dialog: AlertDialog,
        request: LocalMcpBusiness.Request,
        uri: android.net.Uri
    ) {
        val button = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        var player: android.media.MediaPlayer? = null
        fun stop() {
            val current = player
            player = null
            current?.let { runCatching { it.release() } }
            button.text = "试听"
        }
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { stop() }
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { stop() }
        }
        context.lifecycle.addObserver(observer)
        dialog.setOnDismissListener {
            stop()
            context.lifecycle.removeObserver(observer)
        }
        button.setOnClickListener {
            if (player != null) {
                stop()
                return@setOnClickListener
            }
            if (LocalMcpBusiness.pending()?.id != request.id ||
                !context.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                return@setOnClickListener
            }
            try {
                val candidate = android.media.MediaPlayer()
                player = candidate
                button.text = "停止试听"
                candidate.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                candidate.setDataSource(context, uri)
                candidate.setOnPreparedListener {
                    if (player === it && dialog.isShowing &&
                        LocalMcpBusiness.pending()?.id == request.id &&
                        context.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                        runCatching { it.start() }.onFailure { stop() }
                    } else if (player === it) stop()
                }
                candidate.setOnCompletionListener { if (player === it) stop() }
                candidate.setOnErrorListener { mp, _, _ ->
                    if (player === mp) stop()
                    android.widget.Toast.makeText(context, "此音频暂无法试听", android.widget.Toast.LENGTH_SHORT).show()
                    true
                }
                candidate.prepareAsync()
            } catch (_: Exception) {
                stop()
                android.widget.Toast.makeText(context, "此音频暂无法试听", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun selectAttachment(context: ComponentActivity, request: LocalMcpBusiness.Request) {
        // Register without a lifecycle owner because the settings activity is already STARTED.
        // The unique key and explicit unregister prevent stale callbacks from approving new requests.
        var launcher: ActivityResultLauncher<Array<String>>? = null
        try {
            launcher = context.activityResultRegistry.register(
                "wekite-mcp-" + request.id, ActivityResultContracts.OpenDocument()
            ) { uri ->
                launcher?.unregister()
                if (uri == null || context.isFinishing || context.isDestroyed ||
                    LocalMcpBusiness.pending()?.id != request.id) {
                    LocalMcpBusiness.reject(request.id)
                    return@register
                }
                val filename = runCatching { LocalMcpAttachment.displayName(uri) }.getOrElse {
                    LocalMcpBusiness.reject(request.id)
                    return@register
                }
                val inspecting = request.name == "voice_info"
                val importing = request.name == "voice_library_import"
                val builder = AlertDialog.Builder(context)
                    .setTitle(when { inspecting -> "确认读取音频信息"; importing -> "确认导入语音包"; else -> "确认发送所选附件" })
                    .setMessage(request.summary() + "\n文件：" + filename + "\n最大 10 MiB")
                    .setNegativeButton("拒绝") { _, _ -> LocalMcpBusiness.reject(request.id) }
                    .setPositiveButton(when { inspecting -> "读取信息"; importing -> "导入语音包"; else -> "发送" }) { _, _ ->
                        LocalMcpBusiness.approve(request.id, uri)
                    }
                val previewable = request.name == "send_voice" || inspecting || importing
                if (previewable) builder.setNeutralButton("试听", null)
                val confirmation = builder.create()
                confirmation.show()
                if (previewable) attachVoicePreview(context, confirmation, request, uri)
            }
            launcher.launch(arrayOf(when (request.name) { "send_image", "send_sticker" -> "image/*"; "send_video" -> "video/*"; "send_voice", "voice_info", "voice_library_import" -> "audio/*"; else -> "*/*" }))
        } catch (_: Exception) {
            launcher?.unregister()
            LocalMcpBusiness.reject(request.id)
        }
    }
}
