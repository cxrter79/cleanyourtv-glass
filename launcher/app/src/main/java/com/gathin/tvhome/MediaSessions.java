package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Which media session counts as "now playing", shared by Home's player ({@link NowPlaying}) and the Control Center's
 * tile so both always show the same app. The sessions come from MediaSessionManager, which hands them only to an
 * enabled notification listener (MediaListener).
 */
final class MediaSessions {

    private static final String TAG = "MediaSessions";
    /** A paused session stays shown this long, then steps aside (apps like Spotify keep it for days). */
    static final long PAUSED_KEEP_MS = 10 * 60_000;

    private MediaSessions() {
    }

    static ComponentName listener(Context context) {
        return new ComponentName(context, MediaListener.class);
    }

    /** The active sessions, or none without notification access. */
    static List<MediaController> active(MediaSessionManager sessions, ComponentName listener) {
        if (sessions == null) return new ArrayList<>();
        try {
            return sessions.getActiveSessions(listener);
        } catch (SecurityException e) {
            return new ArrayList<>();
        }
    }

    /** The session to show: the first one playing, else the first paused one with a track; null for none. */
    static MediaController choose(List<MediaController> list) {
        MediaController best = null;
        if (list == null) return null;
        for (MediaController c : list) {
            PlaybackState s = c.getPlaybackState();
            if (s == null) continue;
            int st = s.getState();
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) return c;
            if (best == null && st == PlaybackState.STATE_PAUSED && !pausedTooLong(s) && hasTrack(c.getMetadata())) best = c;
        }
        return best;
    }

    /** Playing, paused, buffering or connecting, with a track that hasn't been paused too long. */
    static boolean showable(MediaController c) {
        if (c == null) return false;
        PlaybackState state = c.getPlaybackState();
        int st = state == null ? PlaybackState.STATE_NONE : state.getState();
        boolean active = st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_PAUSED
                || st == PlaybackState.STATE_BUFFERING || st == PlaybackState.STATE_CONNECTING;
        return active && !pausedTooLong(state) && hasTrack(c.getMetadata());
    }

    static boolean pausedTooLong(PlaybackState s) {
        return s != null && s.getState() == PlaybackState.STATE_PAUSED && s.getLastPositionUpdateTime() > 0
                && SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime() > PAUSED_KEEP_MS;
    }

    static boolean hasTrack(MediaMetadata m) {
        return m != null && m.getString(MediaMetadata.METADATA_KEY_TITLE) != null;
    }

    static boolean isPlaying(PlaybackState s) {
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    static String firstOf(MediaMetadata meta, String... keys) {
        for (String k : keys) {
            String v = meta.getString(k);
            if (v != null && !v.isEmpty()) return v;
        }
        return null;
    }

    static String artist(MediaMetadata meta) {
        return firstOf(meta, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
    }

    static long duration(MediaMetadata m) {
        return m == null ? 0 : Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
    }

    /** Where the track is now: the session's last position moved on by the time since, at its speed. */
    static long position(PlaybackState s, long duration) {
        if (s == null) return 0;
        long pos = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0) {
            pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        }
        return Math.max(0, duration > 0 ? Math.min(pos, duration) : pos);
    }

    /** The track's artwork from the metadata or a local URI; never fetched over the network (no INTERNET permission). */
    static Bitmap artwork(Context context, MediaMetadata meta) {
        for (String k : new String[] {MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON}) {
            Bitmap b = meta.getBitmap(k);
            if (b != null) return b;
        }
        for (String k : new String[] {MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI}) {
            String s = meta.getString(k);
            if (s == null) continue;
            Uri uri = Uri.parse(s);
            String scheme = uri.getScheme();
            if (!"content".equals(scheme) && !"file".equals(scheme) && !"android.resource".equals(scheme)) continue;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                Bitmap b = BitmapFactory.decodeStream(in, null, o);
                if (b != null) return b;
            } catch (Exception e) {
                Log.i(TAG, "artwork " + uri + ": " + e);
            }
        }
        return null;
    }
}
