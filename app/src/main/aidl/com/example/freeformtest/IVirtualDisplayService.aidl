package com.example.freeformtest;

import android.view.MotionEvent;
import android.view.Surface;

interface IVirtualDisplayService {
    // Nomor 16777114 adalah transaksi "destroy" milik Shizuku
    void destroy() = 16777114;

    int createDisplay(in Surface surface, int width, int height, int dpi) = 1;
    String startApp(String component, int displayId) = 2;
    oneway void injectTouch(in MotionEvent event, int displayId) = 3;
    oneway void sendBack(int displayId) = 4;
    void releaseDisplay(int displayId) = 5;
    String lastError() = 6;
    boolean hasVisibleApp(int displayId) = 7;
}
