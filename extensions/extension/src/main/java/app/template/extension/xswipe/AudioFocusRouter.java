package app.template.extension.xswipe;

import android.media.AudioFocusRequest;
import android.media.AudioManager;

/**
 * Single entry point for every AudioManager.requestAudioFocus / abandonAudioFocus call in X.
 * The audio-focus routing patch rewrites the calls (matched by the framework call, never obfuscated)
 * so they land here; what happens then is decided at runtime by AudioMode, so the switch in
 * Piko settings takes effect immediately, without restarting X.
 *
 *  - methods named like the framework ones (requestAudioFocus...) replace calls made anywhere in X:
 *    they are the real call (a ducking request we issued earlier is still given back).
 *  - methods prefixed "lease" replace the calls made by X's central lease manager
 *    (the video player): DUCK turns them into ducking requests, otherwise real.
 *    Spaces fallback, voice notes and Grok keep their own untouched focus calls in DUCK mode.
 *
 * This class and AudioDuck are never rewritten themselves (they make the real calls).
 */
public final class AudioFocusRouter {
    private AudioFocusRouter() { }

    // ------------------------------------------------------------ calls anywhere in X

    public static int requestAudioFocus(AudioManager am,
                                        AudioManager.OnAudioFocusChangeListener listener,
                                        int streamType, int durationHint) {
        return am.requestAudioFocus(listener, streamType, durationHint);
    }

    public static int requestAudioFocus(AudioManager am, AudioFocusRequest request) {
        return am.requestAudioFocus(request);
    }

    public static int abandonAudioFocus(AudioManager am,
                                        AudioManager.OnAudioFocusChangeListener listener) {
        return am.abandonAudioFocus(listener);
    }

    public static int abandonAudioFocusRequest(AudioManager am, AudioFocusRequest request) {
        // A ducking request we issued earlier must always be given back, whatever the mode is now.
        if (AudioDuck.owns(request)) return AudioDuck.abandonAudioFocusRequest(am, request);
        return am.abandonAudioFocusRequest(request);
    }

    // ------------------------------------------------------------ calls from X's lease manager

    public static int leaseRequestAudioFocus(AudioManager am,
                                             AudioManager.OnAudioFocusChangeListener listener,
                                             int streamType, int durationHint) {
        if (AudioMode.current() == AudioMode.DUCK) {
            return AudioDuck.requestAudioFocus(am, listener, streamType, durationHint);
        }
        return am.requestAudioFocus(listener, streamType, durationHint);
    }

    public static int leaseRequestAudioFocus(AudioManager am, AudioFocusRequest request) {
        if (AudioMode.current() == AudioMode.DUCK) {
            return AudioDuck.requestAudioFocus(am, request);
        }
        return am.requestAudioFocus(request);
    }

    public static int leaseAbandonAudioFocus(AudioManager am,
                                             AudioManager.OnAudioFocusChangeListener listener) {
        if (AudioMode.current() == AudioMode.DUCK) {
            return AudioDuck.abandonAudioFocus(am, listener);
        }
        return am.abandonAudioFocus(listener);
    }

    public static int leaseAbandonAudioFocusRequest(AudioManager am, AudioFocusRequest request) {
        if (AudioDuck.owns(request)) return AudioDuck.abandonAudioFocusRequest(am, request);
        return am.abandonAudioFocusRequest(request);
    }
}
