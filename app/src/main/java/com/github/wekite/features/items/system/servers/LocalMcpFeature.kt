package com.github.wekite.features.items.system.servers

import android.app.AlertDialog
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.github.wekite.features.core.ClickableFeature
import com.github.wekite.features.core.Feature
import com.github.wekite.utils.TargetProcesses

@Feature(name = "本地 MCP（测试版）", categories = ["系统与隐私"],
    description = "仅本机访问；默认关闭；仅模块状态查询，不读取聊天或账号")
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
                appendLine("仅测试模块状态和版本；关闭功能后令牌失效。")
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
            .setPositiveButton("关闭", null)
            .show()
    }
}
