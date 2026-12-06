package com.github.wekite.features.items.system.servers

import android.app.AlertDialog
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.github.wekite.features.core.ClickableFeature
import com.github.wekite.features.core.Feature
import com.github.wekite.utils.HostInfo
import com.github.wekite.utils.HostSpecies
import com.github.wekite.utils.TargetProcesses

@Feature(
    name = "本地网络隐私审计",
    categories = ["系统与隐私"],
    description = "手动比较微信 UID 上传和下载字节数；不采集报文、不修改权限、不拦截网络"
)
object LocalPrivacyAuditFeature : ClickableFeature() {
    private var baseline: LocalPrivacyTraffic.Sample? = null
    private var scenario = "未分类"

    override fun onDisable() {
        baseline = null
        scenario = "未分类"
    }

    private fun sample(): LocalPrivacyTraffic.Sample {
        val uid = Process.myUid()
        return LocalPrivacyTraffic.Sample(
            SystemClock.elapsedRealtime(),
            TrafficStats.getUidTxBytes(uid),
            TrafficStats.getUidRxBytes(uid)
        )
    }

    override fun onClick(context: ComponentActivity) {
        if (!isActive || !TargetProcesses.isInMain ||
            HostInfo.info.hostSpecies != HostSpecies.WeChat ||
            context.applicationInfo.uid != Process.myUid()) {
            AlertDialog.Builder(context)
                .setMessage("请在微信主进程内打开已启用的本地网络隐私审计。")
                .setPositiveButton("关闭", null)
                .show()
            return
        }
        val current = runCatching { sample() }.getOrNull()
        val start = baseline
        val delta = if (start != null && current != null) LocalPrivacyTraffic.compare(start, current) else null
        val report = TextView(context).apply {
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            setTextIsSelectable(true)
            text = buildString {
                appendLine("统计范围：当前微信 UID（含同 UID 进程）")
                appendLine("场景：$scenario")
                if (current?.supported != true) {
                    appendLine("系统不支持 UID 字节计数或暂时无法读取。")
                } else {
                    appendLine("系统累计上传：${current.txBytes} B")
                    appendLine("系统累计下载：${current.rxBytes} B")
                    if (delta != null) {
                        appendLine("测量时长：${delta.elapsedMs / 1000} s")
                        appendLine("期间上传：${delta.txBytes} B")
                        appendLine("期间下载：${delta.rxBytes} B")
                    } else if (start != null) {
                        appendLine("计数器不连续，请重新建立基线。")
                    } else {
                        appendLine("尚未建立基线。")
                    }
                }
                appendLine()
                appendLine("计数包含必要通信、协议开销及其他同 UID 网络活动，不能区分遥测与业务。")
                append("仅内存记录；关闭功能或重启进程即清除。没有上传、抓包或网络阻断。")
            }
        }
        AlertDialog.Builder(context)
            .setTitle("本地网络隐私审计")
            .setView(report)
            .setPositiveButton("刷新") { _, _ -> onClick(context) }
            .setNeutralButton("开始测量") { _, _ -> chooseScenario(context) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun chooseScenario(context: ComponentActivity) {
        val names = arrayOf("空闲", "聊天", "图片与文件", "通话", "朋友圈", "其他")
        AlertDialog.Builder(context)
            .setTitle("选择本次观测场景")
            .setItems(names) { _, index ->
                if (!isActive) return@setItems
                val current = runCatching { sample() }.getOrNull()
                if (current?.supported == true) {
                    baseline = current
                    scenario = names[index]
                }
                onClick(context)
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
