package com.gathin.tvhome;

import android.service.notification.NotificationListenerService;

/**
 * Exists only so Android shares the active media sessions with Home (NowPlaying): MediaSessionManager hands them to
 * an enabled notification listener. It overrides nothing, so every notification is ignored.
 */
public class MediaListener extends NotificationListenerService {
}
