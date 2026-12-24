package local.minimalview.launcher;

import android.service.notification.NotificationListenerService;

/** Cho launcher quyền đọc bài đang phát. Hệ thống tự dựng lại dịch vụ này, nên cũng dùng để gọi lại nút Home. */
public class PlayerNotificationListener extends NotificationListenerService {
    @Override public void onListenerConnected() {
        Overlay.get(this).updateNav();
    }
}
