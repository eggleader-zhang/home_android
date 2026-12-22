package com.eggleader.home

import android.Manifest
import android.app.*
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.*
import com.eggleader.home.data.*
import com.eggleader.home.model.*
import com.eggleader.home.network.Transport
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.unifiedpush.android.connector.*
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

private const val INBOX_CHANNEL = "personal"
private const val ALERT_ID = 6
private const val PERIODIC = "home-summary"
private const val IMMEDIATE = "home-wake"
private const val WIDGET_UPDATE = "home-widget"
private const val INBOX_ACTION = "com.eggleader.home.OPEN_INBOX"
// 小组件轻量主题镜像，避免在 RemoteViews 构建时访问 DataStore 或 :data 内部实现。
private const val WIDGET_PREFS = "home_widget_prefs"
private const val WIDGET_DESIGN = "design"
private const val WIDGET_LIQUID = "liquid"
private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

private fun Context.work() = WorkManager.getInstance(this)

private fun Context.notifyService() = getSystemService(NotificationManager::class.java)

fun Context.canNotify() =
    (Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && notifyService().areNotificationsEnabled()

private fun Context.openApp(inbox: Boolean) =
    PendingIntent.getActivity(
        this,
        if (inbox) 1 else 0,
        Intent(this, MainActivity::class.java).apply {
            if (inbox) action = INBOX_ACTION
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

fun Intent.opensInbox() = action == INBOX_ACTION

open class HomeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.install(this)
    }

    val io = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefs by lazy { getSharedPreferences("background", MODE_PRIVATE) }
    val optedIn by lazy { MutableStateFlow(prefs.getBoolean("notify", false)) }
    val pushStatus by lazy { MutableStateFlow(prefs.getString("delivery", "").orEmpty()) }

    internal open val musicNetworkType: NetworkType
        get() = NetworkType.CONNECTED

    internal open fun screenProtected() =
        getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    internal val localMusic by lazy { OfflineMusic(this) }
    val player by lazy { Playback(this) }

    protected open fun transport(url: String) = Transport(url)

    val sessions by lazy {
        Sessions(this, ::transport) {
            val registration = prefs.getString("registration", null)
            com.eggleader.home.designsystem.ArtCache.clear(this)
            prefs.edit().clear().apply()
            optedIn.value = false
            pushStatus.value = ""
            if (!registration.isNullOrEmpty())
                runCatching { UnifiedPush.unregister(this, registration) }
            work().cancelUniqueWork(PERIODIC)
            work().cancelUniqueWork(IMMEDIATE)
            notifyService().cancel(ALERT_ID)
            io.launch(Dispatchers.Main.immediate) { player.clear() }
            localMusic.destroy()
            HomeWidget.draw(this, null)
        }
    }

    fun schedule(repo: Repository) {
        if (sessions.current !== repo) return
        val periodic =
            PeriodicWorkRequestBuilder<HomeSync>(15, TimeUnit.MINUTES)
                .setConstraints(network)
                .build()
        work().enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
        if (optedIn.value && repo.mobile) wake()
    }

    fun wake() {
        val job = OneTimeWorkRequestBuilder<HomeSync>().setConstraints(network).build()
        work().enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP, job)
    }

    fun enable(repo: Repository, enabled: Boolean, distributor: String? = null) {
        if (sessions.current !== repo || !repo.mobile) return
        optedIn.value = enabled
        prefs.edit().putBoolean("notify", enabled).apply()
        if (enabled) {
            // Foreground opt-in can reach a LAN-only server even when Android reports no Internet.
            io.launch {
                try {
                    fetchMessages(repo)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (sessions.current === repo && optedIn.value) wake()
                }
            }
            if (repo.push && !distributor.isNullOrBlank()) {
                pushStatus.value = "正在注册推送"
                prefs.edit().putString("registration", repo.generation).apply()
                runCatching {
                    UnifiedPush.saveDistributor(this, distributor)
                    UnifiedPush.register(this, repo.generation)
                }
                    .onFailure { delivery(repo.generation, "注册失败，使用定期同步") }
            }
        } else {
            notifyService().cancel(ALERT_ID)
            if (registered(repo.generation)) {
                prefs.edit().remove("registration").remove("delivery").apply()
                runCatching { UnifiedPush.unregister(this, repo.generation) }
                io.launch { runCatching { repo.install(null) } }
            }
            pushStatus.value = ""
        }
    }

    fun registered(instance: String) =
        optedIn.value && prefs.getString("registration", null) == instance

    fun delivery(instance: String, text: String) {
        if (!registered(instance)) return
        prefs.edit().putString("delivery", text).apply()
        pushStatus.value = text
    }

    fun clearAlert() = notifyService().cancel(ALERT_ID)

    private val inboxSync = InboxSync()

    suspend fun fetchMessages(repo: Repository) {
        fun enabled() = sessions.current === repo && repo.mobile && optedIn.value && canNotify()
        inboxSync.fetch(::enabled, { prefs.getLong("cursor", 0L) }, repo::inbox) { cursor, unread ->
            sessions.ifCurrent(repo) {
                if (enabled()) {
                    if (unread) notifyInbox()
                    prefs.edit().putLong("cursor", cursor).apply()
                }
            }
        }
    }

    private fun notifyInbox() {
        val manager = notifyService()
        manager.createNotificationChannel(
            NotificationChannel(
                INBOX_CHANNEL,
                "家庭收件箱",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        val note =
            NotificationCompat.Builder(this, INBOX_CHANNEL)
                .setSmallIcon(R.drawable.mark)
                .setContentTitle("家庭收件箱")
                .setContentText("有新的家庭提醒，点按查看")
                .setContentIntent(openApp(true))
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .build()
        if (canNotify() && optedIn.value) manager.notify(ALERT_ID, note)
    }
}

class HomeSync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as HomeApp
        val repo = app.sessions.restore()
        if (repo == null) {
            HomeWidget.draw(app, null)
            return if (app.sessions.gate.value is Gate.Locked) Result.retry() else Result.success()
        }
        var failed = false
        if (HomeWidget.exists(app)) {
            val snapshot =
                try {
                    repo.attention()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                    if (e is Fault && e.status in setOf(401, 403)) null else repo.summary()
                }
            if (app.sessions.current === repo) HomeWidget.draw(app, snapshot)
        }
        try {
            app.fetchMessages(repo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
        }
        return if (failed && runAttemptCount < 3) Result.retry() else Result.success()
    }
}

class HomeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        draw(context, null)
        context.enqueueWidgetUpdate()
    }

    companion object {
        /** 写入当前外观镜像；风格发生变化且存在小组件时立即重绘并触发摘要同步。 */
        fun mirrorTheme(context: Context, design: String) {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
            val liquid = design == "liquid"
            val changed =
                prefs.getString(WIDGET_DESIGN, null) != design ||
                    prefs.getBoolean(WIDGET_LIQUID, false) != liquid
            if (!changed) return
            prefs.edit {
                putString(WIDGET_DESIGN, design)
                putBoolean(WIDGET_LIQUID, liquid)
            }
            if (exists(app)) {
                draw(app, null)
                app.enqueueWidgetUpdate()
            }
        }

        fun exists(context: Context) =
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, HomeWidget::class.java))
                .isNotEmpty()

        fun draw(context: Context, snapshot: Snapshot<Attention>?) {
            AppWidgetManager.getInstance(context)
                .updateAppWidget(
                    ComponentName(context, HomeWidget::class.java),
                    views(context, snapshot),
                )
        }

        internal fun views(context: Context, snapshot: Snapshot<Attention>?): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget)
            val prefs = context.getSharedPreferences(WIDGET_PREFS, Context.MODE_PRIVATE)
            val liquid =
                prefs.getBoolean(WIDGET_LIQUID, false) ||
                    prefs.getString(WIDGET_DESIGN, null) == "liquid"
            // 根据当前外观切换背景与文字配色：Cyberpunk 青色强调，Liquid 蓝白玻璃。
            views.setInt(
                R.id.widget,
                "setBackgroundResource",
                if (liquid) R.drawable.widget_bg_liquid else R.drawable.widget_bg_cyber,
            )
            val titleColor = (if (liquid) 0xFF91B9FF else 0xFF42E8E0).toInt()
            val summaryColor = (if (liquid) 0xFFEEF3FC else 0xFFE5F3F5).toInt()
            val timeColor = (if (liquid) 0xFFBFCBDF else 0xFFADBBC9).toInt()
            views.setTextColor(R.id.title, titleColor)
            views.setTextColor(R.id.summary, summaryColor)
            views.setTextColor(R.id.time, timeColor)
            views.setOnClickPendingIntent(R.id.widget, context.openApp(false))
            if (snapshot != null) {
                val data = snapshot.data
                views.setTextViewText(
                    R.id.summary,
                    when {
                        data.count > 0 -> "${data.count} 项待处理"
                        data.clear(!snapshot.stale) -> "上次检查无待办"
                        else -> "待办信息不完整"
                    },
                )
                views.setTextViewText(
                    R.id.time,
                    (if (snapshot.stale) "旧摘要 · " else "更新于 ") + stamp(snapshot.fetched),
                )
            }
            return views
        }
    }
}

/** 触发一次小组件摘要同步任务。 */
private fun Context.enqueueWidgetUpdate() {
    work()
        .enqueueUniqueWork(
            WIDGET_UPDATE,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<HomeSync>().setConstraints(network).build(),
        )
}

class HomePush : PushService() {
    private val home
        get() = application as HomeApp

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val app = home
        if (!app.registered(instance)) return
        app.io.launch {
            val repo =
                app.sessions.restore()?.takeIf { it.generation == instance && it.push }
                    ?: return@launch
            if (!app.registered(instance)) return@launch
            runCatching { repo.install(endpoint.url) }
                .onSuccess { app.delivery(instance, "实时推送已注册") }
                .onFailure { app.delivery(instance, "推送绑定失败，使用定期同步") }
        }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        // Payloads never select a URL or action. Only the authenticated inbox is authoritative.
        if (home.registered(instance)) home.wake()
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) =
        home.delivery(instance, "注册失败，使用定期同步")

    override fun onUnregistered(instance: String) = home.delivery(instance, "推送已取消，使用定期同步")
}
