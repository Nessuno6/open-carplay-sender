package dev.carplaysender.shizuku;

import dev.carplaysender.shizuku.CarWindow;
import dev.carplaysender.shizuku.ICarLogSink;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.session.MediaSession;
import android.os.ParcelFileDescriptor;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

/**
 * Runs as the shell user (uid 2000), started by Shizuku for this app only. It has at most one
 * display. Calls name the display they mean, so a caller whose display was replaced cannot
 * disturb its successor.
 */
interface ICarDisplayService {
    // Transaction code Shizuku uses to stop the service process.
    void destroy() = 16777114;

    /** Creates the car display, replacing any earlier one, and returns its display id. */
    int createDisplay(String name, int width, int height, int densityDpi, in Surface surface) = 1;

    /** Moves the display's picture to another surface. Null turns the display off and pauses its apps. */
    void setSurface(int displayId, in Surface surface) = 2;

    void releaseDisplay(int displayId) = 3;

    /**
     * Starts an activity on the car display: full screen, or in a freeform window at the given
     * bounds, moving it there if it is already open. With dataUri the package is asked to view
     * that address and className is ignored. Returns the activity manager's result code;
     * negative means refused.
     */
    int launch(int displayId, String packageName, @nullable String className, @nullable String dataUri, in @nullable Rect bounds) = 4;

    /** False if the display is gone or the event was rejected. */
    boolean injectMotion(int displayId, in MotionEvent event) = 5;
    boolean injectKey(int displayId, in KeyEvent event) = 6;

    /** The windows on the car display, topmost first. The first one has input focus. */
    List<CarWindow> windows(int displayId) = 7;

    /** Brings a window to the front and gives it input focus. False if it is not on the display. */
    boolean focus(int displayId, int taskId) = 8;

    /** Gives a window new bounds. Unlike launch it does not disturb the app. False if it is gone. */
    boolean resize(int displayId, int taskId, in Rect bounds) = 10;

    /**
     * Starts an assistant listening: the phone's own if action is empty, else the given activity, where
     * listener is the app that records for it. It picks a display itself, so if it opens on the
     * phone it is moved to the car display. Returns once it is there; false if it never appeared.
     * Assistants use a screenshot of the phone as their background, which looks wrong on the car.
     * Without it they are see-through; Android's setting for it is turned off for that moment.
     */
    boolean startAssistant(int displayId, String packageName, String className, String action, String listener, in Rect bounds, boolean screenshot) = 11;

    /** The media session that is playing, else the most recent one, else null. */
    @nullable MediaSession.Token mediaSession() = 9;

    /**
     * Registers a LOOP_BACK audio capture policy for [channel] (0=media, 1=prompts, 2=voip, 3=anything else an assistant plays, 4=notifications, 5=the other person in a mobile call) and
     * returns the read end of a pipe carrying 16-bit LE PCM at [sampleRate] Hz with [channels].
     */
    @nullable ParcelFileDescriptor openAudioCapture(int channel, int sampleRate, int channels) = 12;

    /** Stops and unregisters the capture policy for [channel], returning audio to the phone. */
    void closeAudioCapture(int channel) = 13;

    /**
     * Registers a LOOP_BACK microphone injector policy (matching [uid] when >= 0, or the
     * VOICE_COMMUNICATION capture preset when < 0) and returns the write end of a pipe accepting
     * 16-bit LE PCM at [sampleRate] Hz with [channels].
     */
    @nullable ParcelFileDescriptor openMicInjection(int uid, int sampleRate, int channels) = 14;

    /** Stops and unregisters microphone injection, returning the phone's real microphone. */
    void closeMicInjection() = 15;

    /** Atomically moves a freeform window to the top of the display Z-order and sets its bounds. */
    boolean raiseAndResize(int displayId, int taskId, in Rect bounds) = 16;

    /** Returns the phone's real hardware Bluetooth MAC address (XX:XX:XX:XX:XX:XX), or null if unavailable. */
    @nullable String bluetoothAddress() = 17;

    /** Sends the service's log lines to [sink], starting with recent ones nobody has received yet. */
    void setLogSink(@nullable ICarLogSink sink) = 18;

    /** Whether a window that was on the car display is on the phone's own screen now, visible or not. */
    boolean isOnPhone(int taskId) = 19;

    /**
     * Makes a window that left the car display full screen on the phone. It keeps the car's window
     * mode otherwise and would be a pop-up there. Normally done already when it arrives.
     */
    void fillPhone(int taskId) = 20;

    /**
     * Paints round corners over the apps. Three numbers for each corner: x, y and which one,
     * clockwise from the top left. A window at [card] that floats over others gets a frame around
     * it, frameWidth wide, because painted corners would show on what is below. Replaces what was
     * there before.
     */
    void setCorners(int displayId, in int[] corners, int radius, int color, in @nullable Rect card, int frameWidth) = 21;

    /** Covers the apps in [area] with a card for each pane while they are resized. Null icons keep the ones of before. */
    void cover(int displayId, in Rect area, in Rect[] panes, in @nullable List<Bitmap> icons, int cardColor) = 22;

    /** Fades the cards out after the apps had a moment to redraw. */
    void uncover(int displayId) = 23;

    /** Gives several windows new bounds in one step. Windows that are gone are left out. */
    void arrange(int displayId, in int[] taskIds, in Rect[] bounds) = 24;

    /** A coloured light on the display while the assistant listens; one of the LIGHT constants. */
    void glow(int displayId, int light) = 25;

    const int LIGHT_OFF = 0;
    const int LIGHT_AROUND = 1;
    const int LIGHT_FROM_BELOW = 2;

    /** Whether this app is recording, which tells when an assistant listens that has no window on the car display. */
    boolean isListening(String packageName) = 26;

    /** Whether a text field on the display has the cursor; one of the FIELD constants. */
    int textField(int displayId) = 27;

    const int FIELD_NONE = 0;
    const int FIELD_ACTIVE = 1;
    /** And the phone's keyboard is open for it. */
    const int FIELD_WITH_KEYBOARD = 2;

    /** Shows a picture of the letters for the knob over the apps in [area]. It takes no touches itself. */
    void showWheel(int displayId, in Rect area, in Bitmap picture) = 28;

    void hideWheel(int displayId) = 29;

    /** Whether text fields on the display open the keyboard on the phone instead of there. */
    void setKeyboardOnPhone(int displayId, boolean onPhone) = 30;

    /**
     * Tries during a call whether the other person can be heard, and sends them beeps in three ways. Takes about
     * 15 seconds. Returns CALL_TEST_NO_CALL, CALL_TEST_BUSY, or which of the others are true, added up.
     */
    int testCall() = 31;

    /** Whether a mobile call is going on whose sound may go to the car. Never true for an emergency call. */
    boolean canCarryCall() = 32;

    /** Keeps the phone's own earpiece or speaker quiet while channel 5 is open, or lets it sound again. */
    void setPhoneSilent(boolean silent) = 33;

    /** Lets this app see the phone's calls, answer and end them, or takes that away again. False if Android refused. */
    boolean followCalls(boolean allowed) = 34;

    const int CALL_TEST_NO_CALL = -1;
    const int CALL_TEST_BUSY = -2;
    const int CALL_TEST_HEARD = 1;
    const int CALL_TEST_ONE_BEEP = 2;
    const int CALL_TEST_TWO_BEEPS = 4;
    const int CALL_TEST_THREE_BEEPS = 8;
}
