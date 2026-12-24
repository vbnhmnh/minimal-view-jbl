package local.minimalview.launcher;

import android.service.notification.NotificationListenerService;

/** Lets the launcher read the current track. The system restarts this service by itself, so it also brings the Home button back. */
public class PlayerNotificationListener extends NotificationListenerService {
    @Override public void onListenerConnected() {
        Overlay.get(this).updateNav();
    }
}
