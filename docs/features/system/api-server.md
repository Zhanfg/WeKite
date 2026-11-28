# 本地 MCP（测试版）

本地轻量 MCP，支持诊断与逐次确认的微信业务工具；没有远程服务或任意 SQL 接口。

- 默认关闭，打开后仅监听 `127.0.0.1:3001`。
- 只在微信主进程启动；不更改 Zygisk 或 ART 实现。
- 每次启动生成随机 256 位 Bearer Token，打开功能详情可查看；不写入配置或日志。
- 关闭开关后立即拒绝请求并异步停止服务器；重启微信时若已开启，会重新启动并生成新令牌。
- 无浏览器 Origin/CORS 支持；仅允许 Host 为 `127.0.0.1:3001`。
- 支持有 Content-Length 的 JSON POST，最大 16 KiB。无 SSE/会话管理，GET /mcp 返回 405。
- MCP 方法：initialize、ping、tools/list、tools/call（module_status、host_info）。
- GET /health 默认同样需要认证。没有外网请求。功能详情可明确开启本次运行的免令牌诊断模式；仅限无账号/聊天数据的诊断工具，停止服务后恢复认证。不得将此模式扩展到敏感接口。

## 业务工具（仅 Bearer Token 请求可见）
- get_account：当前账号 ID；list_contacts：最多 50 位好友；list_groups：最多 50 个群聊。
- list_group_members(conversation_id)：最多 50 个成员 ID。
- get_messages(conversation_id)：最近最多 20 条文本消息，每条最多 2000 字符。
- send_text(conversation_id, text)：一条最多 1000 字符的消息；queued 表示提交发送队列，不保证送达。
- request_result(request_id)：查询请求状态，完成结果只取一次。

调用业务工具返回 pending 和 request_id。用户在模块功能详情 → 业务请求中确认或拒绝，然后客户端轮询 request_result。一次仅有一项请求；待确认和结果有效期均为 120 秒，关闭服务清空。已确认且正在执行的发送无法保证撤回。免令牌模式不提供任何业务工具。数据不持久化；客户端应自行处理隐私与聊天内容。未提供批量发送、附件、全文搜索或主动监听。

## 真机验收

1. 刷入 CI 生成的 Zygisk ZIP，确认模块原有功能正常。
2. 打开「系统与隐私 → 本地 MCP（测试版）」开关，点击详情查看状态与本次运行令牌。
3. 在本机客户端配置 URL `http://127.0.0.1:3001/mcp` 及 Authorization: Bearer（本地令牌）。
4. 验证初始化、工具列表、module_status、无认证 401、异常 Origin 403、关闭后无法访问。
5. 验证微信重启、多个微信实例争用端口和功能关闭时的表现。记录不含凭据的结果。

本阶段参考 WCX API 服务的架构思路，未复制其源码；完整功能移植须先确认其对应目录许可。
