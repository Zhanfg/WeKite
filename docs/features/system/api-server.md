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


## MCP Core 2.0 第一阶段（兼容增量）

- 新增 list_official_accounts、hide_conversation、revoke_message、send_pat；全部需要手机确认。撤回只接受指定会话中本人发送的消息，返回宿主 API 接受状态，不保证服务端成功。拍一拍校验单聊对象或群成员。
- 新增静态 Resources / Prompts：wekite://help/connection、reviewed_wechat_operation。没有通过资源接口暴露聊天内容或文件系统。
- 桌面 Stdio 适配器：tools/wekite_mcp_stdio.py（Python 3 标准库，无第三方依赖）。
- USB 连接：在已授权的 ADB 设备上执行 `adb forward tcp:3001 tcp:3001`。桌面客户端配置命令 `python3`、参数为桥接脚本绝对路径；通过其本地环境设置 WEKITE_MCP_TOKEN（当前手机显示的令牌，不要提交到仓库）。手机服务保持 loopback-only。结束后执行 `adb forward --remove tcp:3001`。
- 桥接器不会自动重试写操作，不输出令牌，不连接外部地址；微信重启后须更新令牌。

### 真人级操作路线（尚未实现）

采用原生业务 API 优先、独立且由用户启用的 Android AccessibilityService 作为 UI 补充。仅在用户主动开启的操作会话内允许微信前台交互；离开微信、锁屏、撤销授权时停止。通过 UI 节点定位、滚动、点击、输入、返回与操作结果核验组合完成朋友圈、公众号、小程序、收藏、群管理、搜索等长尾流程。避免收集密码、验证码、支付信息及其他应用界面；付款、账号安全及其他高风险操作交还用户亲自确认。不能保证第三方小程序、定制渲染和版本变更后所有功能均可自动完成。

仍待实现：客户端独立凭据与隔离、持续连接/事件推送、多任务队列、现代 2026-07-28 协议（必须实现 discovery 与路由头校验后再宣称支持）、远程私有 Gateway、完整管理界面以及真机兼容性测试。


### Core 2.0 第二批增量

- get_group_member(conversation_id, contact_id)：仅在指定群聊中校验成员身份并读取其群内显示名。
- add_contact_label(conversation_id, label_name)、remove_contact_label(conversation_id, label_name)：指定已有好友与已有标签，读取原标签列表，仅增删指定标签，并返回本地观察结果；不声称服务端确认。所有操作继续要求逐次确认。
- 业务工具添加 MCP annotations，区分读取、任务控制和可能产生副作用的操作。注解仅用于客户端提示，不能代替服务端校验或用户授权。
- Stdio 桥接独立 CI：`python3 -m unittest discover -s tools -p 'test_wekite_mcp_stdio.py' -v`，覆盖普通请求、无响应通知、错误响应 ID、重定向拒绝、无令牌和请求长度限制。使用本地模拟服务器与测试凭据，不读取真机账号。
- 当前共 40 个工具（2 个诊断与 38 个业务及任务控制工具）。界面自动化尚未接入。


### Core 2.0 第三批：微信业务扩展

- send_sticker(conversation_id)：手机文件选择器选择图片并确认发送，复用 WeMessageApi.sendSticker；部分格式可能由宿主实现转为普通图片。保留既有 10 MiB、图片尺寸限制及临时文件清理策略。禁止客户端提供文件路径。
- share_music(conversation_id, title, url, music_data_url)：逐次确认后分享音乐卡片，两条 URL 均为 HTTPS 且不得包含用户凭据；模块不主动下载媒体，queued 仅表示宿主接口接受。
- search_contacts(keyword)、search_groups(keyword)：在本地好友或群聊列表按显示名称或 ID 匹配，最多返回 50 条；不进行外部搜索。
- list_contacts_by_label(label_name)：指定已有标签，返回最多 50 位现有好友 ID。
- 工具总数 45（2 个诊断、43 个业务及任务控制）；保持原 Zygisk-only 加载方式。没有引入通用 Android 控制器或新的外部项目源码。朋友圈、收藏、视频号、小程序和通话仍需核实宿主 API，不注册无实际实现的占位工具。


### Core 2.0 第四批：语音与消息操作

- send_voice(conversation_id)：通过手机系统文件选择器选择 AMR-NB 音频，再逐次确认。验证 AMR 文件头与 Android 读取的时长（1–60000 ms）；不接受调用方文件路径、指定时长或任意音频格式。复用 WeMessageApi.sendVoice。宿主返回值并非送达证明，delivery_confirmed 固定为 false；失败后不由 MCP 自动重试。
- forward_text_copy(conversation_id, source_conversation_id, message_id, text)：用户确认源、目标、消息 ID 和完整文本后，在源会话中核对指定原消息的完整文本，只在完全一致时发送一条新文本消息。不是微信原生转发，不支持合并转发或媒体转发。
- share_video_link(conversation_id, title, url)：逐次确认后分享 HTTPS 视频链接卡片，不主动下载视频。
- get_message_info(conversation_id, message_id)：按指定会话和消息 ID 查询类型、时间及收发方向，不返回媒体文件。
- 共 49 个工具。语音文件解析、原生宿主发送和真机适配尚未验证；收藏、朋友圈及完整群管理仍需可靠宿主实现。


### Core 2.0 第五批：微信语音子系统

- voice_info()：手机主动选择音频并确认，返回 MIME、时长、字节大小及 AMR-NB 帧校验结果，不返回内容或路径。临时副本在处理结束后删除。
- send_voice：改为解析 AMR-NB 存储帧计算时长（每帧 20 ms，最多 3000 帧），拒绝错误头、保留帧类型、截断及超限。帧结构有效不代表内容或播放质量已验证。
- 语音确认界面增加手机端试听按钮：使用 Android MediaPlayer，用户主动启动，退出确认弹窗或应用进入后台时释放；试听 URI 与发送时的读取来自同一个用户选定 URI，但内容提供者理论上可以改变内容，因此不声称字节级一致。
- 新增 AMR 边界及 voice_info 参数回归测试。当前 50 个工具。暂未接入 FunBox 源码、SILK 编解码、音频转码、TTS 或持久化语音库。仍需 Android 真机验证。


### Core 2.0 第六批：本地音频转码

- send_voice 现在接受用户在手机上选择的本地音频：如果文件通过严格 AMR-NB 帧校验则直接发送；否则使用 Android MediaExtractor / MediaCodec 解码、单声道混音、线性重采样至 8 kHz PCM16，再通过设备 AMR-NB 编码器输出 12.2 kbps AMR-NB，最后调用 WeMessageApi.sendVoice。
- 转码受设备已安装编解码器限制；不支持的输入格式或设备缺少 AMR-NB encoder 时明确失败，不静默降级为其他编码。最长 60 秒、输入文件 10 MiB、输出约 1.1 MiB 上限，转码最长 120 秒；转换文件仅暂存于本次附件目录，调用结束后清理。
- voice_info 额外报告本机 AMR-NB 编码器、源格式解码器和转码可用性。
- voice_codec_capabilities 返回设备可用音频解码 MIME、AMR-NB 编码器状态和输出参数；不读取聊天内容。
- 新增 PCM 重采样单元测试（8/16/44.1/48 kHz）、输出字节序、时长上限和工具只读注解测试。工具总数 51。
- Android MediaCodec 在设备间的实际支持仍需真机验证；本实现没有集成 FunBox/Wtonec 私有 APK、二进制或资源。FunBox 的 Xposed-Modules-Repo 仓库目前仅含 README，未发现可直接复用的语音源码。


### Core 2.0 第七批：微信语音包库

- voice_library_import：手机选择音频，预览后确认导入；已是有效 AMR-NB 则直接保存，其他格式按设备能力转码。语音包 ID 使用 UUID，MCP 不接收文件路径。
- voice_library_list：列出最多 100 条语音包的 ID、名称、时长和大小。
- voice_library_send：按语音包 ID 向指定微信会话发送，继续调用 WeMessageApi.sendVoice；queued 不代表对方已收到。
- voice_library_delete：按 UUID 删除一条本地语音包。导入、发送和删除均需要手机逐次确认。
- 文件保存在微信应用私有目录 files/wekite/voice-packs，不对外暴露绝对路径；总容量限制 100 MiB、最多 100 条、单次导入源文件 10 MiB。没有云同步或自动上传。
- 工具总数 55。此语音库参考 FunBox 的本地语音包使用场景，但没有移植 FunBox 的二进制或闭源资源；公开的 have.fun GitHub 仓库目前只有项目 README，未发现可复用的语音源码。

- 语音包发送确认界面可在发送前试听已保存的语音；试听只在用户点击后启动，确认框关闭或应用进入后台时释放播放器。语音包名称会显示在确认摘要中，避免只凭 UUID 操作。


### Core 2.0 第八批：语音包管理与修复

- voice_library_rename(voice_id, voice_name)：经手机确认后重命名，保留 UUID，名称最多 48 字符，允许字母、数字、空格、下划线和连字符。
- voice_library_import：对转码后的 AMR-NB 文件计算 SHA-256，重复内容返回已有语音包及 duplicate=true，不增加副本。不同编码结果即使听感相似也不视为重复。
- 导入提交前复查授权是否仍有效，配额统计包含异常文件与遗留临时文件；转码使用独立临时文件名，避免覆盖同名输入。
- 修复语音包试听的 JSON 扩展函数导入缺失。当前共 56 个 MCP 工具。新增名称约束、指纹及工具风险注解测试。
