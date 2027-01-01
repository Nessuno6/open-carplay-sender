package dev.carplaysender.shizuku;

/** Receives the privileged service's log lines, which would otherwise only reach logcat. */
oneway interface ICarLogSink {
    void line(long timeMs, String text) = 1;
}
