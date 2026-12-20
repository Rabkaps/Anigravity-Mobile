package com.hambalapps.agymobile.data.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.hambalapps.agymobile.MainActivity
import com.hambalapps.agymobile.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Lightweight foreground service active while an agent turn or background CLI task is running,
 * keeping network access alive and surfacing accurate live status notifications.
 */
class AgentForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        when (intent?.action) {
            ACTION_STOP -> {
                isActive = false
                resetLiveCache()
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching {
                    getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
                }
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            ACTION_CANCEL_TURN -> {
                _actions.tryEmit(NotificationAction.CancelActiveTurn)
                if (!isActive) stopSelfResult(startId)
                return START_NOT_STICKY
            }
            ACTION_PERMISSION_ALLOW -> {
                clearAttention(this)
                _actions.tryEmit(NotificationAction.RespondPermission(allow = true))
                if (!isActive) stopSelfResult(startId)
                return START_NOT_STICKY
            }
            ACTION_PERMISSION_DENY -> {
                clearAttention(this)
                _actions.tryEmit(NotificationAction.RespondPermission(allow = false))
                if (!isActive) stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Antigravity"
        val detail = intent?.getStringExtra(EXTRA_DETAIL)?.takeIf { it.isNotBlank() } ?: "Working in background…"
        val shortText = intent?.getStringExtra(EXTRA_SHORT_TEXT)
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID)
        val showStopAction = intent?.getBooleanExtra(EXTRA_SHOW_STOP_ACTION, true) ?: true

        val notification = buildLiveNotification(
            context = this,
            title = title,
            detail = detail,
            shortText = shortText,
            sessionId = sessionId,
            showStopAction = showStopAction
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
        isActive = true
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        isActive = false
        resetLiveCache()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelfResult(startId)
    }

    override fun onDestroy() {
        isActive = false
        resetLiveCache()
        super.onDestroy()
    }

    sealed interface NotificationAction {
        data object CancelActiveTurn : NotificationAction
        data class RespondPermission(val allow: Boolean) : NotificationAction
    }

    companion object {
        private val _actions = MutableSharedFlow<NotificationAction>(extraBufferCapacity = 8)
        val actions: SharedFlow<NotificationAction> = _actions.asSharedFlow()

        private const val CHANNEL_LIVE_STATUS = "antigravity_live_updates"
        private const val CHANNEL_ATTENTION = "antigravity_attention"
        private const val CHANNEL_COMPLETION = "antigravity_completion"

        private const val NOTIFICATION_ID = 4789
        private const val NOTIFICATION_ID_ATTENTION = 4790
        private const val NOTIFICATION_ID_DONE = 4791

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DETAIL = "detail"
        private const val EXTRA_SHORT_TEXT = "short_text"
        const val EXTRA_SESSION_ID = "session_id"
        private const val EXTRA_SHOW_STOP_ACTION = "show_stop_action"
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
        private const val ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS =
            "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"
        private const val ACTION_STOP = "com.hambalapps.agymobile.ACTION_STOP"
        private const val ACTION_CANCEL_TURN = "com.hambalapps.agymobile.ACTION_CANCEL_TURN"
        private const val ACTION_PERMISSION_ALLOW = "com.hambalapps.agymobile.ACTION_PERMISSION_ALLOW"
        private const val ACTION_PERMISSION_DENY = "com.hambalapps.agymobile.ACTION_PERMISSION_DENY"

        @Volatile
        private var isActive = false

        @Volatile
        private var lastTitle: String? = null

        @Volatile
        private var lastDetail: String? = null

        @Volatile
        private var lastShortText: String? = null

        @Volatile
        private var lastShowStopAction: Boolean = true

        @Volatile
        private var lastNotifyMs: Long = 0L

        private fun resetLiveCache() {
            lastTitle = null
            lastDetail = null
            lastShortText = null
            lastShowStopAction = true
            lastNotifyMs = 0L
        }

        fun canPostPromotedNotifications(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 36) return true
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return false
            return runCatching {
                val method = mgr.javaClass.getMethod("canPostPromotedNotifications")
                (method.invoke(mgr) as? Boolean) ?: false
            }.getOrDefault(false)
        }

        fun openLiveUpdatesSettings(context: Context) {
            val openedPromotion = runCatching {
                val intent = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (!openedPromotion) {
                runCatching {
                    val fallback = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fallback)
                }
            }
        }

        private fun deriveChipText(title: String, shortText: String?): String {
            val raw = shortText?.trim()?.takeIf { it.isNotEmpty() }
                ?: title.substringAfter("·", title).trim()
            return raw.ifBlank { "Working" }.take(16)
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(NotificationManager::class.java) ?: return
                if (mgr.getNotificationChannel(CHANNEL_LIVE_STATUS) == null) {
                    val liveChannel = NotificationChannel(
                        CHANNEL_LIVE_STATUS,
                        "Live Agent Updates",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Shows Android 16 Live Updates while Antigravity is working"
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    }
                    mgr.createNotificationChannel(liveChannel)
                }
                if (mgr.getNotificationChannel(CHANNEL_ATTENTION) == null) {
                    val attentionChannel = NotificationChannel(
                        CHANNEL_ATTENTION,
                        "Permissions & Input",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "Alerts when Antigravity needs your permission or input"
                        setShowBadge(true)
                    }
                    mgr.createNotificationChannel(attentionChannel)
                }
                if (mgr.getNotificationChannel(CHANNEL_COMPLETION) == null) {
                    val doneChannel = NotificationChannel(
                        CHANNEL_COMPLETION,
                        "Task Completed",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Notifies when an Antigravity turn finishes or fails"
                        setShowBadge(true)
                    }
                    mgr.createNotificationChannel(doneChannel)
                }
            }
        }

        private fun createLaunchPendingIntent(
            context: Context,
            requestCode: Int,
            sessionId: String?
        ): PendingIntent {
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (!sessionId.isNullOrBlank()) {
                    putExtra(EXTRA_SESSION_ID, sessionId)
                }
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createServiceActionPendingIntent(
            context: Context,
            requestCode: Int,
            action: String
        ): PendingIntent {
            val actionIntent = Intent(context, AgentForegroundService::class.java).setAction(action)
            return PendingIntent.getService(
                context,
                requestCode,
                actionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun buildLiveNotification(
            context: Context,
            title: String,
            detail: String,
            shortText: String?,
            sessionId: String?,
            showStopAction: Boolean = true
        ): Notification {
            val chipText = deriveChipText(title, shortText)
            val liveExtras = Bundle().apply {
                putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                if (chipText.isNotBlank()) {
                    putCharSequence(EXTRA_SHORT_CRITICAL_TEXT, chipText)
                }
            }
            val contentIntent = createLaunchPendingIntent(context, NOTIFICATION_ID, sessionId)
            val stopIntent = if (showStopAction) {
                createServiceActionPendingIntent(context, 4801, ACTION_CANCEL_TURN)
            } else {
                null
            }

            if (Build.VERSION.SDK_INT >= 36) {
                val nativeBuilder = Notification.Builder(context, CHANNEL_LIVE_STATUS)
                    .setContentTitle(title)
                    .setContentText(detail)
                    .setStyle(Notification.BigTextStyle().bigText(detail))
                    .setSmallIcon(R.drawable.ic_notification_antigravity)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(contentIntent)
                    .addExtras(liveExtras)

                runCatching {
                    nativeBuilder.javaClass
                        .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                        .invoke(nativeBuilder, true)
                }
                if (chipText.isNotBlank()) {
                    runCatching {
                        nativeBuilder.javaClass
                            .getMethod("setShortCriticalText", String::class.java)
                            .invoke(nativeBuilder, chipText)
                    }
                }
                if (stopIntent != null) {
                    nativeBuilder.addAction(
                        Notification.Action.Builder(null, "Stop", stopIntent).build()
                    )
                }
                return nativeBuilder.build()
            }

            val builder = NotificationCompat.Builder(context, CHANNEL_LIVE_STATUS)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setSmallIcon(R.drawable.ic_notification_antigravity)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(contentIntent)
                .addExtras(liveExtras)

            if (stopIntent != null) {
                builder.addAction(0, "Stop", stopIntent)
            }
            return builder.build()
        }

        fun start(context: Context, detail: String = "Working in background…") {
            startOrUpdateLive(
                context = context,
                title = "Antigravity",
                detail = detail,
                shortText = "Working",
                force = true
            )
        }

        @Suppress("UNUSED_PARAMETER")
        fun startOrUpdateLive(
            context: Context,
            title: String,
            detail: String,
            sessionId: String? = null,
            shortText: String? = null,
            progress: Int = 0,
            maxProgress: Int = 0,
            indeterminate: Boolean = true,
            showStopAction: Boolean = true,
            force: Boolean = false
        ) {
            val resolvedShortText = deriveChipText(title, shortText)
            val now = System.currentTimeMillis()
            if (isActive) {
                val isSame = title == lastTitle &&
                    detail == lastDetail &&
                    resolvedShortText == lastShortText &&
                    showStopAction == lastShowStopAction
                if (isSame) return
                if (!force && title == lastTitle && (now - lastNotifyMs) < 400L) return

                lastTitle = title
                lastDetail = detail
                lastShortText = resolvedShortText
                lastShowStopAction = showStopAction
                lastNotifyMs = now

                runCatching {
                    ensureChannels(context)
                    val mgr = context.getSystemService(NotificationManager::class.java) ?: return
                    mgr.notify(
                        NOTIFICATION_ID,
                        buildLiveNotification(
                            context = context,
                            title = title,
                            detail = detail,
                            shortText = resolvedShortText,
                            sessionId = sessionId,
                            showStopAction = showStopAction
                        )
                    )
                }
                return
            }

            isActive = true
            lastTitle = title
            lastDetail = detail
            lastShortText = resolvedShortText
            lastShowStopAction = showStopAction
            lastNotifyMs = now

            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_DETAIL, detail)
                    .putExtra(EXTRA_SHORT_TEXT, resolvedShortText)
                    .putExtra(EXTRA_SHOW_STOP_ACTION, showStopAction)
                    .apply {
                        if (!sessionId.isNullOrBlank()) {
                            putExtra(EXTRA_SESSION_ID, sessionId)
                        }
                    }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun notifyAttention(
            context: Context,
            title: String,
            detail: String,
            sessionId: String? = null,
            silent: Boolean = false,
            isPermission: Boolean = false
        ) {
            runCatching {
                ensureChannels(context)
                val mgr = context.getSystemService(NotificationManager::class.java) ?: return
                val builder = NotificationCompat.Builder(context, CHANNEL_ATTENTION)
                    .setContentTitle(title)
                    .setContentText(detail)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                    .setSmallIcon(R.drawable.ic_notification_antigravity)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setSilent(silent)
                    .setContentIntent(createLaunchPendingIntent(context, NOTIFICATION_ID_ATTENTION, sessionId))
                if (isPermission) {
                    builder.addAction(
                        0,
                        "Allow",
                        createServiceActionPendingIntent(context, 4802, ACTION_PERMISSION_ALLOW)
                    )
                    builder.addAction(
                        0,
                        "Deny",
                        createServiceActionPendingIntent(context, 4803, ACTION_PERMISSION_DENY)
                    )
                }
                mgr.notify(NOTIFICATION_ID_ATTENTION, builder.build())
            }
        }

        fun clearAttention(context: Context) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID_ATTENTION)
            }
        }

        fun notifyDone(
            context: Context,
            title: String,
            detail: String,
            isError: Boolean = false,
            silent: Boolean = false,
            sessionId: String? = null
        ) {
            runCatching {
                ensureChannels(context)
                val mgr = context.getSystemService(NotificationManager::class.java) ?: return
                val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETION)
                    .setContentTitle(title)
                    .setContentText(detail)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                    .setSmallIcon(R.drawable.ic_notification_antigravity)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(if (isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
                    .setSilent(silent)
                    .setContentIntent(createLaunchPendingIntent(context, NOTIFICATION_ID_DONE, sessionId))
                    .build()
                mgr.notify(NOTIFICATION_ID_DONE, notification)
            }
        }

        fun clearDone(context: Context) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID_DONE)
            }
        }

        fun stop(context: Context) {
            resetLiveCache()
            runCatching {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
            if (!isActive) return
            isActive = false
            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java)
                    .setAction(ACTION_STOP)
                context.startService(intent)
            }
        }
    }
}
