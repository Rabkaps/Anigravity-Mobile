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
import android.os.IBinder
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
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID)
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
        val maxProgress = intent?.getIntExtra(EXTRA_MAX_PROGRESS, 0) ?: 0
        val indeterminate = intent?.getBooleanExtra(EXTRA_INDETERMINATE, true) ?: true
        val showStopAction = intent?.getBooleanExtra(EXTRA_SHOW_STOP_ACTION, true) ?: true

        val notification = buildLiveNotification(
            context = this,
            title = title,
            detail = detail,
            sessionId = sessionId,
            progress = progress,
            maxProgress = maxProgress,
            indeterminate = indeterminate,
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

        private const val CHANNEL_LIVE_STATUS = "antigravity_active_task"
        private const val CHANNEL_ATTENTION = "antigravity_attention"
        private const val CHANNEL_COMPLETION = "antigravity_completion"

        private const val NOTIFICATION_ID = 4789
        private const val NOTIFICATION_ID_ATTENTION = 4790
        private const val NOTIFICATION_ID_DONE = 4791

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_DETAIL = "detail"
        const val EXTRA_SESSION_ID = "session_id"
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_MAX_PROGRESS = "max_progress"
        private const val EXTRA_INDETERMINATE = "indeterminate"
        private const val EXTRA_SHOW_STOP_ACTION = "show_stop_action"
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
        private var lastProgress: Int = -1

        @Volatile
        private var lastMaxProgress: Int = -1

        @Volatile
        private var lastIndeterminate: Boolean = true

        @Volatile
        private var lastShowStopAction: Boolean = true

        @Volatile
        private var lastNotifyMs: Long = 0L

        private fun resetLiveCache() {
            lastTitle = null
            lastDetail = null
            lastProgress = -1
            lastMaxProgress = -1
            lastIndeterminate = true
            lastShowStopAction = true
            lastNotifyMs = 0L
        }

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(NotificationManager::class.java) ?: return
                if (mgr.getNotificationChannel(CHANNEL_LIVE_STATUS) == null) {
                    val liveChannel = NotificationChannel(
                        CHANNEL_LIVE_STATUS,
                        "Live Agent Status",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Shows live status while Antigravity is thinking or running tasks"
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
            sessionId: String?,
            progress: Int,
            maxProgress: Int,
            indeterminate: Boolean,
            showStopAction: Boolean = true
        ): Notification {
            val builder = NotificationCompat.Builder(context, CHANNEL_LIVE_STATUS)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setSmallIcon(R.drawable.ic_notification_antigravity)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(createLaunchPendingIntent(context, NOTIFICATION_ID, sessionId))

            if (indeterminate) {
                builder.setProgress(0, 0, true)
            } else if (maxProgress > 0) {
                builder.setProgress(maxProgress, progress.coerceIn(0, maxProgress), false)
            } else {
                builder.setProgress(0, 0, false)
            }
            if (showStopAction) {
                builder.addAction(
                    0,
                    "Stop",
                    createServiceActionPendingIntent(context, 4801, ACTION_CANCEL_TURN)
                )
            }
            return builder.build()
        }

        fun start(context: Context, detail: String = "Working in background…") {
            startOrUpdateLive(
                context = context,
                title = "Antigravity",
                detail = detail,
                indeterminate = true,
                force = true
            )
        }

        fun startOrUpdateLive(
            context: Context,
            title: String,
            detail: String,
            sessionId: String? = null,
            progress: Int = 0,
            maxProgress: Int = 0,
            indeterminate: Boolean = true,
            showStopAction: Boolean = true,
            force: Boolean = false
        ) {
            val now = System.currentTimeMillis()
            if (isActive) {
                val isSame = title == lastTitle &&
                    detail == lastDetail &&
                    progress == lastProgress &&
                    maxProgress == lastMaxProgress &&
                    indeterminate == lastIndeterminate &&
                    showStopAction == lastShowStopAction
                if (isSame) return
                if (!force && title == lastTitle && (now - lastNotifyMs) < 400L) return

                lastTitle = title
                lastDetail = detail
                lastProgress = progress
                lastMaxProgress = maxProgress
                lastIndeterminate = indeterminate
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
                            sessionId = sessionId,
                            progress = progress,
                            maxProgress = maxProgress,
                            indeterminate = indeterminate,
                            showStopAction = showStopAction
                        )
                    )
                }
                return
            }

            isActive = true
            lastTitle = title
            lastDetail = detail
            lastProgress = progress
            lastMaxProgress = maxProgress
            lastIndeterminate = indeterminate
            lastShowStopAction = showStopAction
            lastNotifyMs = now

            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_DETAIL, detail)
                    .putExtra(EXTRA_PROGRESS, progress)
                    .putExtra(EXTRA_MAX_PROGRESS, maxProgress)
                    .putExtra(EXTRA_INDETERMINATE, indeterminate)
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
