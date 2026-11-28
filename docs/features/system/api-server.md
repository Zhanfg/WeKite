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

调用业务工具返回 pending 和 request_id。用户在模块功能详情 → 业务请求中确认或拒绝，然后客户端轮询 request_result。一次仅有一项请求；待确认和结果有效期均为 120 秒，关闭服务清空。已确认且正在执行的发送无法保证撤回。免令牌模式不提供任何业务工具。数据不持久化；客户端应自行处理隐私与聊天内容。未提供批量发送、任意 SQL、后台全量监听或远程连接。

## 扩展业务工具
- list_unread：最多 50 个有未读、免打扰未读或 @ 计数的会话，返回分项计数，不修改已读状态。
- search_messages(conversation_id, keyword)：在明确指定的会话中做文本字面搜索，最多 20 条。
- poll_new_messages(conversation_id, after_msg_id)：按本地消息 ID 游标轮询新入站文本。初次传字符串 start 建立基线（之后使用返回的数字字符串游标）；返回 next_cursor、events 和 has_more（有事件批次时）。每次轮询须确认，无后台推送；仅当消息 ID 递增时可靠。
- send_image(conversation_id)、send_file(conversation_id)：手机系统文件选择器选择一个文件，再确认发送。禁止客户端提供路径或 URI，最大 10 MiB，图片仅接受可解码图片。发送 API 异步提交，临时文件在宿主私有缓存中保留，下一次发送清理超过 24 小时的文件，最多同时保留 5 个；系统也可能清除缓存。queued 不代表送达。

## WAE P1 / P2 初始增量
新增 list_conversations、get_conversation_settings、mark_read、set_pinned、set_dnd、list_labels、get_contact_labels、create_label、share_link、send_quote、run_read_workflow。全部继续使用现有令牌及逐次手机确认。置顶和免打扰返回本地观测值，不宣称服务端确认；标签创建仅在返回 ID 时确认。网页卡片仅接受 HTTPS URL，不主动访问网页。引用回复验证原消息属于指定会话且为文本。

run_read_workflow 接受 conversation_id 和 steps（逗号分隔，最多三个不重复的只读步骤：get_messages、get_conversation_settings、get_contact_labels）。一次明确确认后顺序执行，失败或取消停止并返回已完成步骤。仅内存执行，无自动重试、写操作、定时任务或后台订阅。后续阶段再设计授权范围、任务队列、持久化和调度。此阶段不是完整 WAE。

## WAE 任务控制
- schedule_read_workflow：与 run_read_workflow 相同的只读范围，额外提供 delay_seconds（字符串 1–60），手机确认后一次性执行；服务关闭、账号切换、授权过期时不再运行。
- get_request_status：按 request_id 查询状态，不取走结果。
- cancel_request：可取消等待确认、延时任务及运行中只读工作流；不可撤回已执行的宿主操作。
- get_capabilities：认证客户端可查询数据库、会话、消息、标签 API 的粗粒度就绪状态，不读聊天或账号；不是逐方法真机兼容保证。
当前只支持单任务、进程内一次性延时，无持久化、周期调度、后台自动回复或事件规则引擎。手机确认仍是业务执行入口。

## P1/P3 增量
新增 get_contact、get_group、send_video、share_contact。视频使用系统文件选择器、10 MiB 上限及 MIME 检查；旧宿主视频 API 不可用时返回未入队。名片仅允许已有好友且逐次确认。

临时只读授权：在待确认请求中选择「临时只读授权」，授权同一账号、会话及单一工具，本次读取后最多再允许 10 次，10 分钟到期。仅支持 get_messages、get_conversation_settings、get_contact_labels、get_contact、get_group；不覆盖搜索、监听、发送、修改或工作流。仅内存存储，每次服务停启清除。业务请求界面可撤销授权；已完成且已被客户端读取的数据不能撤回。当前不提供持久化授权。

## 真机验收

1. 刷入 CI 生成的 Zygisk ZIP，确认模块原有功能正常。
2. 打开「系统与隐私 → 本地 MCP（测试版）」开关，点击详情查看状态与本次运行令牌。
3. 在本机客户端配置 URL `http://127.0.0.1:3001/mcp` 及 Authorization: Bearer（本地令牌）。
4. 验证初始化、工具列表、module_status、无认证 401、异常 Origin 403、关闭后无法访问。
5. 验证微信重启、多个微信实例争用端口和功能关闭时的表现。记录不含凭据的结果。

本阶段参考 WCX API 服务的架构思路，未复制其源码；完整功能移植须先确认其对应目录许可。
