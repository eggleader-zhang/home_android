package com.eggleader.home

import com.eggleader.home.model.Account
import com.eggleader.home.model.Fault
import com.eggleader.home.model.Page
import com.eggleader.home.model.destination
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Phase 5 设备巡检、通知中心与定时任务的纯函数单元测试。 */
class Phase5Test {
    @Test
    fun dockerJobsKeepActiveAndHistorySeparate() {
        val page = dockerJobPage(JSONObject("""{"items":[{"id":4,"status":"running"},{"id":3,"status":"succeeded"}],
            "active":[{"id":4,"status":"running"},{"id":1,"status":"queued"}],"more":true,"next_before_id":3}"""))
        assertEquals(listOf(3L), page.history.map { it.id })
        assertEquals(listOf(4L, 1L), page.active.map { it.id })
        assertEquals(3L, page.next)
    }

    @Test
    fun dockerPublishesPerHostAndRetainsOfflineState() = kotlinx.coroutines.runBlocking {
        val hosts = parseDockerEndpoints(JSONObject("""{"items":[{"id":1},{"id":2},{"id":3}]}"""))
        val updates = mutableListOf<DockerContainersSnapshot>()
        loadDockerHosts(hosts, { path ->
            val id = path.substringAfter("endpoint_id=").toLong()
            if (id == 2L) throw Fault(503, "offline")
            JSONObject("""{"items":[{"id":"abcdef123456","endpoint_id":$id,"name":"host"}]}""")
        }) { updates.add(it) }
        assertEquals(listOf(1, 2, 3), updates.map { it.loadedHosts })
        assertTrue(updates.last().partial)
        assertEquals(listOf(1L, 3L), updates.last().items.map { it.endpointId })
        assertEquals(2L, updates.last().endpointStatuses.single().endpointId)
    }

    @Test
    fun routesAndPermissionsMatchPhaseFiveRules() {
        assertEquals(Page.Devices, destination("docker"))
        assertEquals(Page.Devices, destination("docker_updates"))
        assertEquals(Page.Devices, destination("docker_containers"))
        assertEquals(Page.Devices, destination("container_unhealthy"))
        assertEquals(Page.Automation, destination("tasks"))
        assertEquals(Page.Automation, destination("jobs"))
        assertEquals(Page.Automation, destination("automation"))
        // 既有映射保持不变。
        assertEquals(Page.Runs, destination("media_workflows"))
        assertNull(destination("members"))

        val docker = Account(1, "docker", setOf("DOCKER_READ"))
        assertTrue(docker.maySee(Page.Devices))
        assertFalse(docker.maySee(Page.Automation))
        assertTrue(Account(2, "server", setOf("MANAGED_SERVER_READ")).maySee(Page.Devices))
        assertFalse(Account(3, "none", emptySet()).maySee(Page.Devices))
        assertTrue(Account(4, "job", setOf("JOB_READ")).maySee(Page.Automation))
        assertTrue(Account(5, "config", setOf("JOB_CONFIG")).maySee(Page.Automation))
        assertFalse(Account(6, "none", emptySet()).maySee(Page.Automation))
        assertTrue(Account(7, "root", setOf("*")).maySee(Page.Devices))
        // 既有页面顺序与权限不受追加枚举影响。
        assertEquals("设备巡检", Page.Devices.label)
        assertEquals("定时任务", Page.Automation.label)
        assertFalse(Account(8, "media", setOf("MEDIA_DISCOVERY_READ")).maySee(Page.Sites))
    }

    @Test
    fun normalizesUpdateJobStatusAndStageProgress() {
        assertEquals(
            "cancelled",
            normalizeUpdateJobStatus("failed", "已手动中止该升级任务"),
        )
        assertEquals("failed", normalizeUpdateJobStatus("failed", "拉取镜像失败"))
        assertEquals("running", normalizeUpdateJobStatus(" Running ", ""))
        assertEquals("succeeded", normalizeUpdateJobStatus("SUCCEEDED", ""))
        assertEquals("unknown", normalizeUpdateJobStatus("", ""))
        assertEquals("已中止", dockerJobStatusLabel("cancelled"))
        assertEquals("muted", dockerJobStatusKind("cancelled"))
        assertEquals("danger", dockerJobStatusKind("failed"))

        assertEquals(0.1f, dockerStageProgress("queued"))
        assertEquals(0.25f, dockerStageProgress("validating"))
        assertEquals(0.5f, dockerStageProgress("pulling"))
        assertEquals(0.75f, dockerStageProgress("recreating"))
        assertEquals(0.9f, dockerStageProgress("verifying"))
        assertEquals(1f, dockerStageProgress("done"))
        assertEquals(0.1f, dockerStageProgress("unknown"))
        assertEquals("拉取镜像", dockerStageLabel("pulling"))
        assertEquals("已中止", dockerJobStatusLabel("cancelled"))

        assertEquals("最新" to "ok", dockerUpdateBadge("up_to_date", false))
        assertEquals("可升级" to "warning", dockerUpdateBadge("update_available", false))
        assertEquals("检测异常" to "danger", dockerUpdateBadge("error", false))
        assertEquals("可升级" to "warning", dockerUpdateBadge("unknown", true))
    }

    @Test
    fun parsesDockerEndpointsContainersAndGroups() {
        val endpoints =
            parseDockerEndpoints(
                JSONObject(
                    """{"items":[
                      {"id":1,"name":"本机","connection_type":"local","host":"unix:///var/run/docker.sock","port":0,
                       "last_status":"ok","last_error":"","last_checked_at":1700000000,"engine_version":"27.0","is_active":true},
                      {"id":2,"name":"远程","connection_type":"tcp","host":"10.0.0.2","port":2375,
                       "last_status":"offline","last_error":"连接超时","last_checked_at":"2024-01-02T03:04:05Z","is_active":true},
                      {"id":3,"name":"停用","connection_type":"tcp","host":"10.0.0.3","port":2375,"is_active":false}
                    ]}"""
                )
            )
        assertEquals(3, endpoints.size)
        assertEquals("本机", endpoints[0].name)
        assertTrue(endpoints[0].online)
        assertEquals(1700000000000L, endpoints[0].lastCheckedAt)
        assertFalse(endpoints[1].online)
        assertEquals("连接超时", endpoints[1].lastError)
        assertFalse(endpoints[2].online)

        val snapshot =
            parseDockerContainers(
                JSONObject(
                    """{
                      "partial":false,"refreshed_at":1700000100,"last_update_check_at":1700000000,
                      "endpoints":[{"endpoint_id":1,"endpoint_name":"本机","success":true,"message":"",
                        "compose_executor_configured":true,"last_update_check_at":1700000000,
                        "items":[
                          {"endpoint_id":1,"endpoint_name":"本机","id":"abc123def456","short_id":"abc123def456",
                           "name":"web","image":"nginx:1.25","state":"running","status":"Up 2 hours","health":"healthy",
                           "compose_project":"stack","compose_service":"web","compose_update_available":false,
                           "compose_update_reason":"","ports":[{"host_port":"8080","container_port":"80","type":"tcp"}],
                           "protected":false,"status_text":"running","restart_count":1,"image_version":"1.25",
                           "update_state":{"status":"update_available","local_digest":"sha256:a","remote_digest":"sha256:b",
                             "local_version":"1.25","ignored":false,"checked_at":1700000000,"error_message":""}},
                          {"endpoint_id":1,"id":"def789","name":"orphan","image":"busybox","state":"exited","status":"Exited (0)",
                           "health":"","compose_project":"","protected":true,"restart_count":0,
                           "update_state":{"status":"up_to_date"}}
                        ]}],
                      "items":[
                        {"endpoint_id":1,"endpoint_name":"本机","id":"abc123def456","short_id":"abc123def456",
                         "name":"web","image":"nginx:1.25","state":"running","status":"Up 2 hours","health":"healthy",
                         "compose_project":"stack","compose_service":"web","compose_update_available":false,
                         "ports":"8080->80/tcp","protected":false,"restart_count":1,"image_version":"1.25",
                         "update_state":{"status":"update_available","checked_at":1700000000}},
                        {"endpoint_id":1,"id":"def789","name":"orphan","image":"busybox","state":"exited",
                         "compose_project":"","protected":true,"restart_count":0,
                         "update_state":{"status":"up_to_date"}}
                      ]}"""
                )
            )
        assertEquals(2, snapshot.items.size)
        assertEquals(1700000100000L, snapshot.refreshedAt)
        assertTrue(snapshot.endpointStatuses.single().composeExecutorConfigured)
        val web = snapshot.items.first()
        assertEquals("stack", web.composeProject)
        assertTrue(web.running)
        assertTrue(web.hasUpdate)
        assertEquals("update_available", web.updateStatus)
        assertEquals("8080->80/tcp", web.ports)
        assertEquals("ok", dockerContainerStateKind(web))
        val orphan = snapshot.items.last()
        assertFalse(orphan.running)
        assertTrue(orphan.protected)
        assertEquals("warning", dockerContainerStateKind(orphan))

        // 顶层 items 缺失时回退嵌套在 endpoints[].items 的数据。
        val nested =
            parseDockerContainers(
                JSONObject(
                    """{"endpoints":[{"endpoint_id":2,"endpoint_name":"远程","success":false,"message":"离线",
                      "items":[{"id":"c1","name":"api","image":"api:latest","state":"running",
                        "update_state":{"status":"up_to_date"}}]}]}"""
                )
            )
        assertEquals(1, nested.items.size)
        assertEquals(2L, nested.items.single().endpointId)
        assertEquals("远程", nested.items.single().endpointName)
        assertFalse(nested.endpointStatuses.single().success)

        val groups = groupDockerContainers(snapshot.items)
        assertEquals(2, groups.size)
        assertEquals("stack", groups.first().label)
        assertEquals("独立容器 / Standalone", groups.last().label)
        val expanded = defaultExpandedDockerGroups(groups)
        assertEquals(setOf("stack", DockerStandaloneKey), expanded)
    }

    @Test
    fun parsesDockerUpdateJobsAndCancelledMapping() {
        val jobs =
            parseDockerUpdateJobs(
                JSONObject(
                    """{"items":[
                      {"id":10,"batch_id":"b1","endpoint_id":1,"container_id":"abc","container_name":"web",
                       "compose_project":"stack","compose_service":"web","image_ref":"nginx:1.25","mode":"upgrade",
                       "status":"running","stage":"pulling","log_tail":"Pulling layer...","error_message":"",
                       "endpoint_name":"本机","started_at":1700000000,"finished_at":0,"created_at":1700000000},
                      {"id":11,"batch_id":"b2","status":"failed","stage":"done","container_name":"api",
                       "error_message":"已手动中止该升级任务","created_at":1700000200}
                    ]}"""
                )
            )
        assertEquals(2, jobs.size)
        val running = jobs.first()
        assertTrue(running.active)
        assertEquals("running", running.normalizedStatus)
        assertEquals("pulling", running.stage)
        assertEquals("Pulling layer...", running.logTail)
        val cancelled = jobs.last()
        assertFalse(cancelled.active)
        assertEquals("failed", cancelled.status)
        assertEquals("cancelled", cancelled.normalizedStatus)
        assertEquals("已中止", dockerJobStatusLabel(cancelled.normalizedStatus))

        // 顶层数组由 FeatureApi 包装为 items，同样可解析。
        val arrayJobs = parseDockerUpdateJobs(JSONObject("""{"items":[{"id":1,"status":"queued"}]}"""))
        assertTrue(arrayJobs.single().active)
    }

    @Test
    fun parsesManagedServersAndRefreshResult() {
        val servers =
            parseManagedServers(
                JSONObject(
                    """{"items":[
                      {"id":1,"name":"开发机","host":"192.168.1.10","port":22,"username":"dev",
                       "connection_type":"ssh","description":"主力开发机","is_active":true,
                       "last_status":"ok","last_error":"","last_checked_at":1700000000},
                      {"id":2,"name":"备份机","host":"192.168.1.11","port":2222,"username":"backup",
                       "connection_type":"sftp","is_active":true,"last_status":"failed",
                       "last_error":"认证失败","last_checked_at":"2024-01-02T03:04:05Z"}
                    ]}"""
                )
            )
        assertEquals(2, servers.size)
        assertTrue(servers.first().online)
        assertEquals("开发机", servers.first().name)
        assertEquals(22, servers.first().port)
        assertEquals(1700000000000L, servers.first().lastCheckedAt)
        assertFalse(servers.last().online)
        assertEquals("认证失败", servers.last().lastError)
        assertEquals(2222, servers.last().port)

        val refresh =
            parseServerRefreshResult(
                JSONObject("""{"checked_count":2,"online_count":1,"offline_count":1}""")
            )
        assertEquals(2, refresh.checked)
        assertEquals(1, refresh.online)
        assertEquals(1, refresh.offline)
        assertNull(parseServerRefreshResult(JSONObject()).checked)
    }

    @Test
    fun parsesNotificationHistoryChannelsAndMasksSecrets() {
        val history =
            parseNotificationHistory(
                JSONObject(
                    """{"total":3,"items":[
                      {"id":1,"event_type":"media_subscription","title":"订阅更新","summary":"新剧集已入库",
                       "status":"sent","created_at":1700000000,"sent_at":1700000010,"channel_name":"Telegram"},
                      {"id":2,"event_type":"daily_push","content":"每日推送","status":"success",
                       "created_at":"2024-01-02T03:04:05Z"},
                      {"id":3,"event_type":"device_ai","message":"设备离线","status":"failed",
                       "error_message":"bot token invalid","created_at":1700000200}
                    ]}"""
                )
            )
        assertEquals(3, history.size)
        assertTrue(notificationHistorySucceeded(history[0].status))
        assertTrue(notificationHistorySucceeded(history[1].status))
        assertFalse(notificationHistorySucceeded(history[2].status))
        assertTrue(notificationHistoryFailed(history[2].status))
        assertEquals("成功", notificationHistoryStatusLabel("sent"))
        assertEquals("成功", notificationHistoryStatusLabel("success"))
        assertEquals("失败", notificationHistoryStatusLabel("failed"))
        assertEquals("bot token invalid", history[2].errorMessage)
        assertEquals(1700000000000L, history[0].createdAt)
        assertEquals(1700000010000L, history[0].sentAt)
        assertEquals(1704164645000L, history[1].createdAt)
        assertEquals("影视订阅与入库", notificationEventLabel(history[0].eventType))

        val rawSecret = "123456:ABC-SECRET-TOKEN"
        val channels =
            parseNotificationChannels(
                JSONObject(
                    """{"items":[
                      {"id":7,"name":"家庭群","channel_type":"telegram","is_enabled":true,
                       "config_json":"{\"bot_token\":\"$rawSecret\",\"chat_id\":\"-100123456\"}",
                       "proxy_url":"http://user:pass@proxy:8080"},
                      {"id":8,"name":"备用 Webhook","channel_type":"webhook","is_enabled":false,
                       "config_json":"https://example.org/hook/secret"}
                    ]}"""
                )
            )
        assertEquals(2, channels.size)
        assertEquals("Telegram", notificationChannelTypeLabel(channels[0].channelType))
        assertEquals("Webhook", notificationChannelTypeLabel(channels[1].channelType))
        val summary = maskConfigSummary(channels[0].configJson)
        assertTrue(summary.contains("bot_token"))
        assertTrue(summary.contains("chat_id"))
        assertFalse(summary.contains("ABC-SECRET-TOKEN"))
        assertFalse(summary.contains("100123456"))
        assertEquals("••••（5 位）", maskSecretValue("abcde"))
        assertEquals("—", maskSecretValue("  "))
        assertEquals("已配置（内容已脱敏）", maskConfigSummary("https://example.org/hook/secret"))
        assertFalse(maskConfigSummary(channels[1].configJson).contains("secret"))
    }

    @Test
    fun parsesNotificationCenterAndDefaultRouting() {
        val center =
            parseNotificationCenter(
                JSONObject(
                    """{
                      "revision":7,
                      "channels":[{"id":1,"name":"主力机器人","is_enabled":true},
                                  {"id":2,"name":"备用机器人","is_enabled":false}],
                      "routing":{"configured":true,"needs_selection":false,
                        "default_channel_ids":[1,2],"effective_channels":[1],
                        "section_overrides":{"media_subscription":[1]}},
                      "media_subscription":{"mode":"errors_only","enabled_count":4,"total_count":12,"exception_count":1},
                      "library_playback":{"items":[
                        {"event_type":"playback_started","label":"开始播放","enabled":true,"rule_ids":[3,4]},
                        {"event_type":"playback_stopped","label":"停止播放","enabled":false,"rule_ids":[]}
                      ]},
                      "daily_push":{"items":[
                        {"event_type":"morning","label":"早间推送","rule_id":9,"enabled":true,
                         "cron_expression":"0 8 * * *","configured":true},
                        {"event_type":"weekly","label":"周报","rule_id":"","enabled":false,
                         "cron_expression":"0 9 * * 1","configured":false}
                      ]},
                      "site_brush":{"items":[
                        {"task_id":5,"task_key":"brush_daily","name":"每日刷流","cron_expression":"0 2 * * *",
                         "task_enabled":true,"notification_enabled":true,"notification_channel_ids":[1]}
                      ]},
                      "device_ai":{"items":[
                        {"event_type":"device_offline","label":"设备离线","enabled":true,
                         "config":{"threshold":3}}
                      ]}
                    }"""
                )
            )
        assertEquals(7L, center.revision)
        assertEquals(2, center.channels.size)
        assertEquals(listOf("1", "2"), center.routing.defaultChannelIds)
        assertEquals(1, center.routing.sectionOverrides["media_subscription"]?.size)
        assertEquals(
            listOf("主力机器人", "备用机器人（已停用）"),
            notificationDefaultChannelNames(center),
        )
        assertEquals("errors_only", mediaModeValue(center.mediaSubscription.mode))
        assertEquals("仅异常", mediaModeLabel(center.mediaSubscription.mode))
        assertEquals(4, center.mediaSubscription.enabledCount)
        assertEquals(1, center.mediaSubscription.exceptionCount)
        assertEquals(2, center.libraryPlayback.size)
        assertEquals("开始播放", center.libraryPlayback.first().label)
        assertEquals(listOf("3", "4"), center.libraryPlayback.first().ruleIds)
        assertTrue(center.libraryPlayback.first().enabled)
        assertEquals(2, center.dailyPush.size)
        assertEquals("9", center.dailyPush.first().ruleId)
        assertTrue(center.dailyPush.first().configured)
        assertFalse(center.dailyPush.last().configured)
        assertEquals("0 8 * * *", center.dailyPush.first().cronExpression)
        val site = center.siteBrush.single()
        assertEquals("brush_daily", site.taskKey)
        assertEquals("5", site.taskId)
        assertTrue(site.notificationEnabled)
        assertEquals(listOf("1"), site.notificationChannelIds)
        val device = center.deviceAi.single()
        assertEquals("device_offline", device.eventType)
        assertTrue(device.enabled)
        assertTrue(device.configSummary.contains("配置"))

        // 空对象安全降级。
        val empty = parseNotificationCenter(JSONObject())
        assertEquals(0L, empty.revision)
        assertEquals("off", empty.mediaSubscription.mode)
        assertTrue(notificationDefaultChannelNames(empty).isEmpty())
        assertTrue(isValidNotificationRuleKey("device_offline"))
        assertFalse(isValidNotificationRuleKey("a.b"))
        assertFalse(isValidNotificationRuleKey(""))
        assertTrue(isNumericChannelId("42"))
        assertFalse(isNumericChannelId("ch-1"))
        val idArray = notificationChannelIdArray(listOf("42", "ch-1"))
        assertEquals(42L, idArray.get(0))
        assertEquals("ch-1", idArray.getString(1))
        assertEquals("all", mediaModeValue("all"))
        assertEquals("关闭", mediaModeLabel("unknown"))
    }

    @Test
    fun parsesAutomationTasksStatusesHistoryAndLogs() {
        val tasks =
            parseAutomationTasks(
                JSONObject(
                    """{"items":[
                      {"id":1,"task_key":"site_checkin","name":"每日签到","description":"自动签到",
                       "cron_expression":"0 8 * * *","is_enabled":true,"timezone":"Asia/Shanghai",
                       "category":"站点","notification_enabled":true},
                      {"id":2,"task_key":"brush_scan","name":"刷流扫描","cron_expression":"*/30 * * * *",
                       "is_enabled":false,"timezone":"","category":"刷流","notification_enabled":false}
                    ]}"""
                )
            )
        assertEquals(2, tasks.size)
        assertEquals("site_checkin", tasks.first().taskKey)
        assertEquals("每日签到", tasks.first().name)
        assertTrue(tasks.first().isEnabled)
        assertEquals("Asia/Shanghai", tasks.first().timezone)
        assertTrue(tasks.first().notificationEnabled)
        assertFalse(tasks.last().isEnabled)

        val statuses =
            parseJobStatuses(
                JSONObject(
                    """{"items":[
                      {"task_key":"site_checkin","job_type":"site_checkin","status":"running","started_at":1700000000},
                      {"job_type":"brush_scan","status":"idle"}
                    ]}"""
                )
            )
        assertEquals(2, statuses.size)
        assertTrue(statuses.first().running)
        assertFalse(statuses.last().running)
        val status = jobStatusForTask(statuses, tasks.first())
        assertNotNull(status)
        assertTrue(status!!.running)
        assertEquals(1700000000000L, status.startedAt)

        // 兼容对象映射形式的状态接口。
        val mapped =
            parseJobStatuses(
                JSONObject(
                    """{"site_checkin":{"status":"running","running":true},
                        "brush_scan":{"status":"idle","running":false}}"""
                )
            )
        assertEquals(2, mapped.size)
        assertTrue(mapped.first { it.key == "site_checkin" }.running)
        assertNotNull(jobStatusForTask(mapped, tasks.first()))

        val history =
            parseJobHistory(
                JSONObject(
                    """{"items":[
                      {"id":11,"job_type":"site_checkin","status":"success","started_at":1700000000,
                       "finished_at":1700000002,"duration_ms":1500,"items_scanned":5,"items_added":1,"items_updated":2},
                      {"id":12,"job_type":"brush_scan","status":"failed","started_at":1700000100,
                       "finished_at":1700000110,"error_message":"网络连接失败","items_scanned":0}
                    ]}"""
                )
            )
        assertEquals(2, history.size)
        val ok = history.first()
        assertEquals("success", ok.status)
        assertTrue(isJobSuccess(ok.status))
        assertEquals(1500L, ok.durationMs)
        assertEquals(5, ok.itemsScanned)
        assertEquals(1, ok.itemsAdded)
        assertEquals(2, ok.itemsUpdated)
        assertEquals("1.5 s", formatDurationMs(ok.durationMs))
        val failed = history.last()
        assertTrue(isJobFailure(failed.status))
        assertEquals(10000L, failed.durationMs)
        assertEquals("网络连接失败", failed.errorMessage)

        val logs =
            parseJobLogs(
                JSONObject(
                    """{"items":[
                      {"id":1,"job_type":"site_checkin","level":"INFO","message":"开始签到","created_at":1700000000},
                      {"id":2,"job_type":"site_checkin","level":"warning","message":"站点 A 响应缓慢","created_at":1700000001},
                      {"id":3,"job_type":"brush_scan","level":"error","message":"拉取失败","created_at":1700000002}
                    ]}"""
                )
            )
        assertEquals(3, logs.size)
        assertEquals("INFO", normalizeJobLogLevel(logs[0].level))
        assertEquals("WARNING", normalizeJobLogLevel(logs[1].level))
        assertEquals("ERROR", normalizeJobLogLevel(logs[2].level))
        assertEquals("站点签到", automationJobLabel(logs[0].jobType))
        assertEquals(1, filterJobLogs(logs, "签到").size)
        assertEquals(1, filterJobLogs(logs, "ERROR").size)
        assertEquals(1, filterJobLogs(logs, "brush_scan").size)
        assertEquals(3, filterJobLogs(logs, "").size)
    }

    @Test
    fun filtersContainerLogsByKeyword() {
        val logs = "line one\nError: boom\nline three"
        assertEquals("Error: boom", filterLogLines(logs, "error"))
        assertEquals(logs, filterLogLines(logs, "  "))
        assertEquals("", filterLogLines(logs, "missing"))
        assertEquals("", filterLogLines("", "x"))
    }

    @Test
    fun mapsWriteErrorsToFriendlyMessages() {
        assertEquals("当前账号没有升级镜像权限", phaseWriteError(Fault(403, "x"), "升级镜像"))
        assertEquals("当前后端不支持升级镜像", phaseWriteError(Fault(404, "x"), "升级镜像"))
        assertEquals("状态已变化，请刷新后重试", phaseWriteError(Fault(409, "x"), "升级镜像"))
        assertTrue(phaseWriteError(Fault(500, "服务异常"), "升级镜像").contains("未确认"))
    }
}
