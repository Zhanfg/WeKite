package com.github.wekite.features.items.system.servers

import android.app.AlertDialog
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
                status.token?.let { appendLine("本次运行令牌："); append(it) }
            }
        }
        AlertDialog.Builder(context)
            .setTitle("本地 MCP 测试")
            .setView(message)
            .setNeutralButton(if (LocalMcpServer.allowAnonymousDiagnostics) "恢复令牌认证" else "本次免令牌诊断") { _, _ ->
                if (LocalMcpServer.allowAnonymousDiagnostics) {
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
            AlertDialog.Builder(context).setMessage("没有待确认请求")
                .setPositiveButton("关闭", null).show()
            return
        }
        AlertDialog.Builder(context)
            .setTitle("确认本地 MCP 请求")
            .setMessage(request.summary() + "\n\n结果将交给已认证的本地客户端。")
            .setNegativeButton("拒绝") { _, _ -> LocalMcpBusiness.reject(request.id) }
            .setPositiveButton(if (request.name == "send_image" || request.name == "send_file") "选择文件" else "仅允许本次") { _, _ ->
                if (request.name == "send_image" || request.name == "send_file") selectAttachment(context, request)
                else LocalMcpBusiness.approve(request.id)
            }
            .show()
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
                AlertDialog.Builder(context)
                    .setTitle("确认发送所选附件")
                    .setMessage(request.summary() + "\n文件：" + filename + "\n最大 10 MiB")
                    .setNegativeButton("拒绝") { _, _ -> LocalMcpBusiness.reject(request.id) }
                    .setPositiveButton("发送") { _, _ -> LocalMcpBusiness.approve(request.id, uri) }
                    .show()
            }
            launcher.launch(arrayOf(if (request.name == "send_image") "image/*" else "*/*"))
        } catch (_: Exception) {
            launcher?.unregister()
            LocalMcpBusiness.reject(request.id)
        }
    }
}
