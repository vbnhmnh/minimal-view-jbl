package local.minimalview.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/** Cho phép nút Back hoạt động; phần hiển thị nằm trong Overlay. */
public class MinimalAccessibilityService extends AccessibilityService {
    @Override public void onServiceConnected() {
        super.onServiceConnected();
        Overlay.get(this).setService(this);
    }

    @Override public boolean onUnbind(Intent intent) {
        Overlay.get(this).setService(null);
        return super.onUnbind(intent);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
}
