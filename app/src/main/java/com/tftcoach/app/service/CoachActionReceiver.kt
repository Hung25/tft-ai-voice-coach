package com.tftcoach.app.service

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tftcoach.app.TftCoachApplication

/**
 * Internal non-exported [BroadcastReceiver] handling user-triggered quick controls from both:
 * 1. Picture-in-Picture (PiP) `RemoteAction` buttons (`MainActivity`), and
 * 2. Interactive Foreground Notification action buttons (`ScreenCaptureService`).
 *
 * Using an explicit internal BroadcastReceiver avoids Android 12+ `BackgroundServiceStartNotAllowedException`
 * when toggling state or stopping services from notifications or PiP while TFT Mobile is foregrounded.
 */
class CoachActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = context.applicationContext as? TftCoachApplication
        val coordinator = app?.captureCoordinator ?: ScreenCaptureCoordinator.Shared

        when (action) {
            ACTION_TOGGLE_COACH -> {
                val next = !coordinator.isCoachingActive.value
                coordinator.setCoachingActive(next)
            }
            ACTION_TOGGLE_SCOUT -> {
                val nextScouting = !coordinator.isManualScoutingActive.value
                if (nextScouting && !coordinator.isCoachingActive.value) {
                    coordinator.setCoachingActive(true)
                }
                coordinator.setManualScoutingActive(nextScouting)
            }
            ACTION_ASK_AI -> {
                if (app != null) {
                    app.requestLiveAdviceFromQuickAction()
                } else {
                    coordinator.requestImmediateCapture()
                }
            }
            ACTION_STOP_COACH -> {
                coordinator.setCoachingActive(false)
                app?.stopSessionOrchestratorIfInitialized()
                context.stopService(Intent(context, ScreenCaptureService::class.java))
                context.stopService(Intent(context, FloatingOverlayService::class.java))
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_COACH: String = "com.tftcoach.app.action.QUICK_TOGGLE_COACH"
        const val ACTION_TOGGLE_SCOUT: String = "com.tftcoach.app.action.QUICK_TOGGLE_SCOUT"
        const val ACTION_ASK_AI: String = "com.tftcoach.app.action.QUICK_ASK_AI"
        const val ACTION_STOP_COACH: String = "com.tftcoach.app.action.QUICK_STOP_COACH"

        private const val REQ_TOGGLE_COACH: Int = 4101
        private const val REQ_TOGGLE_SCOUT: Int = 4102
        private const val REQ_ASK_AI: Int = 4103
        private const val REQ_STOP_COACH: Int = 4104

        private fun createActionIntent(context: Context, action: String): Intent =
            Intent(context, CoachActionReceiver::class.java).apply {
                this.action = action
                setPackage(context.packageName)
            }

        fun createToggleCoachPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REQ_TOGGLE_COACH,
                createActionIntent(context, ACTION_TOGGLE_COACH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        fun createToggleScoutPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REQ_TOGGLE_SCOUT,
                createActionIntent(context, ACTION_TOGGLE_SCOUT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        fun createAskAiPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REQ_ASK_AI,
                createActionIntent(context, ACTION_ASK_AI),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        fun createStopCoachPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REQ_STOP_COACH,
                createActionIntent(context, ACTION_STOP_COACH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
