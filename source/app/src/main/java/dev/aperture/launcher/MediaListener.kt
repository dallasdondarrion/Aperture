package dev.aperture.launcher

import android.service.notification.NotificationListenerService

/**
 * Exists only so Android allows Aperture to see active media sessions (for "now playing").
 * It does not read, store or react to notifications.
 */
class MediaListener : NotificationListenerService()
