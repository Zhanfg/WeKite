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
                appendLine("仅测试模块状态；关闭功能后令牌失效。")
                status.token?.let { appendLine("本次运行令牌："); append(it) }
            }
        }
        AlertDialog.Builder(context)
            .setTitle("本地 MCP 测试")
            .setView(message)
            .setPositiveButton("关闭", null)
            .show()
    }
}
