package dev.carplaysender.shizuku;

import android.graphics.Rect;

/** An open window (task) on the car display. */
parcelable CarWindow {
    int taskId;
    /** Flattened name of the activity the task started with; sign-in pages and the like open above it. */
    String component;
    Rect bounds;
}
