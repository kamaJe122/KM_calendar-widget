package io.github.kamaje122.calwidget;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.TextUtils;

import java.time.LocalTime;
import java.util.List;
import java.util.Locale;

/**
 * Rings until stopped: loops the phone's alarm sound at alarm volume, vibrates, and every few
 * seconds turns the sound down to read the event's name aloud.
 */
public final class EventAlarmService extends Service {

    static final String ACTION_RING = "io.github.kamaje122.calwidget.ALARM_RING";
    static final String ACTION_STOP = "io.github.kamaje122.calwidget.ALARM_STOP";
    static final String ACTION_SNOOZE = "io.github.kamaje122.calwidget.ALARM_SNOOZE";
    /** The full-screen page is showing, so the pop-up notification can step back. */
    static final String ACTION_UI_SHOWN = "io.github.kamaje122.calwidget.ALARM_UI_SHOWN";

    static final String CHANNEL_RINGING = "km_event_alarm";
    static final String CHANNEL_QUIET = "km_event_alarm_quiet";
    static final int NOTIFICATION_ID = 940_001;

    private static final long RING_BEFORE_SPEECH_MS = 3_000L;
    private static final long SPEECH_TIMEOUT_MS = 30_000L;
    private static final float DUCKED = 0.12f;
    private static final String UTTERANCE = "km_event_alarm";

    /** What is ringing right now; null when silent. Main thread writes, activities read. */
    private static volatile EventAlarmManager.Ring current;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private TextToSpeech tts;
    private boolean ttsReady;
    private Vibrator vibrator;
    private PowerManager.WakeLock wakeLock;
    private AudioFocusRequest focus;
    private String speech = "";

    static EventAlarmManager.Ring current() {
        return current;
    }

    static void ring(Context context, EventAlarmManager.Ring ring) {
        if (ring.titles.isEmpty()) return;
        Intent i = ring.writeTo(new Intent(context, EventAlarmService.class).setAction(ACTION_RING));
        try {
            context.startForegroundService(i);
        } catch (RuntimeException e) {
            // The system refused a background start: a pop-up notification is still better than silence.
            ensureChannels(context);
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, base(context, ring, CHANNEL_RINGING).setAutoCancel(true).build());
            }
        }
    }

    static Intent command(Context context, String action) {
        return new Intent(context, EventAlarmService.class).setAction(action);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_RING.equals(action)) {
            startRinging(EventAlarmManager.Ring.from(intent));
        } else if (current == null) {
            stopSelf();
        } else if (ACTION_STOP.equals(action)) {
            stopRinging();
        } else if (ACTION_SNOOZE.equals(action)) {
            EventAlarmManager.snooze(this, current, AppPrefs.getSnoozeMinutes(this));
            stopRinging();
        } else if (ACTION_UI_SHOWN.equals(action)) {
            startForeground(NOTIFICATION_ID, buildNotification(CHANNEL_QUIET));
        }
        return START_NOT_STICKY;
    }

    private void startRinging(EventAlarmManager.Ring added) {
        boolean alreadyRinging = current != null;
        EventAlarmManager.Ring ring = new EventAlarmManager.Ring();
        if (alreadyRinging) {
            ring.titles.addAll(current.titles);
            ring.details.addAll(current.details);
        }
        for (int i = 0; i < added.titles.size(); i++) {
            int at = ring.titles.indexOf(added.titles.get(i));
            if (at >= 0 && ring.details.get(at).equals(added.details.get(i))) continue;
            ring.titles.add(added.titles.get(i));
            ring.details.add(added.details.get(i));
        }
        current = ring;
        speech = buildSpeech(LocalTime.now(), ring.titles);
        ensureChannels(this);
        startForeground(NOTIFICATION_ID, buildNotification(CHANNEL_RINGING));
        EventAlarmActivity.refreshIfOpen();
        if (alreadyRinging) return; // the running loop reads the new names on its next round

        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KMCalendar:alarm");
            wakeLock.acquire();
        }
        requestFocus();
        startSound();
        startVibration();
        startSpeech();
    }

    // ===================== Sound =====================

    private static AudioAttributes attributes(int contentType) {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(contentType)
                .build();
    }

    private void requestFocus() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes(AudioAttributes.CONTENT_TYPE_SONIFICATION))
                .build();
        am.requestAudioFocus(focus);
    }

    private void startSound() {
        int[] types = {RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION};
        for (int type : types) {
            Uri actual = null;
            try {
                actual = RingtoneManager.getActualDefaultRingtoneUri(this, type);
            } catch (RuntimeException ignored) {
            }
            if (play(actual) || play(RingtoneManager.getDefaultUri(type))) return;
        }
    }

    private boolean play(Uri uri) {
        if (uri == null) return false;
        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(attributes(AudioAttributes.CONTENT_TYPE_SONIFICATION));
            p.setDataSource(this, uri);
            p.setLooping(true);
            p.prepare();
            p.start();
            player = p;
            return true;
        } catch (Exception e) {
            p.release();
            return false;
        }
    }

    private void setSoundVolume(float v) {
        if (player == null) return;
        try {
            player.setVolume(v, v);
        } catch (IllegalStateException ignored) {
        }
    }

    private void startVibration() {
        VibratorManager vm = getSystemService(VibratorManager.class);
        if (vm == null) return;
        vibrator = vm.getDefaultVibrator();
        VibrationEffect effect = VibrationEffect.createWaveform(new long[]{0, 500, 300, 500, 300, 1000}, 0);
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM));
        } else {
            vibrator.vibrate(effect, attributes(AudioAttributes.CONTENT_TYPE_SONIFICATION));
        }
    }

    // ===================== Reading the name aloud =====================

    private void startSpeech() {
        // If no speech engine is available the alarm sound simply keeps ringing.
        tts = new TextToSpeech(getApplicationContext(), status -> handler.post(() -> {
            if (current == null || tts == null || status != TextToSpeech.SUCCESS) return;
            int lang = tts.setLanguage(Locale.TAIWAN);
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.CHINESE);
            }
            tts.setAudioAttributes(attributes(AudioAttributes.CONTENT_TYPE_SPEECH));
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String id) {
                }

                @Override
                public void onDone(String id) {
                    handler.post(EventAlarmService.this::afterSpeech);
                }

                @Override
                public void onError(String id) {
                    handler.post(EventAlarmService.this::afterSpeech);
                }
            });
            ttsReady = true;
            handler.postDelayed(speakRound, RING_BEFORE_SPEECH_MS);
        }));
    }

    private final Runnable speechTimeout = this::afterSpeech;

    private final Runnable speakRound = new Runnable() {
        @Override
        public void run() {
            if (current == null || !ttsReady) return;
            setSoundVolume(DUCKED);
            handler.postDelayed(speechTimeout, SPEECH_TIMEOUT_MS);
            if (tts.speak(speech, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE) != TextToSpeech.SUCCESS) {
                afterSpeech();
            }
        }
    };

    private void afterSpeech() {
        handler.removeCallbacks(speechTimeout);
        handler.removeCallbacks(speakRound);
        if (current == null) return;
        setSoundVolume(1f);
        handler.postDelayed(speakRound, RING_BEFORE_SPEECH_MS);
    }

    /** 「已經下午2點30分囉！專案會議」 */
    static String buildSpeech(LocalTime now, List<String> titles) {
        int h = now.getHour();
        String period = h < 5 ? "凌晨" : h < 11 ? "早上" : h < 13 ? "中午" : h < 18 ? "下午" : "晚上";
        int h12 = h % 12 == 0 ? 12 : h % 12;
        StringBuilder names = new StringBuilder();
        for (String t : titles) {
            String s = speakable(t);
            if (s.isEmpty()) continue;
            if (names.length() > 0) names.append("，還有，");
            names.append(s);
        }
        return "已經" + period + h12 + "點" + (now.getMinute() == 0 ? "整" : now.getMinute() + "分") + "囉！"
                + (names.length() == 0 ? "行程時間到了" : names.toString());
    }

    /** Links and emoji are not read out. */
    private static String speakable(String title) {
        String s = title.replaceAll("https?://\\S+", " ");
        StringBuilder out = new StringBuilder();
        s.codePoints().forEach(cp -> {
            int type = Character.getType(cp);
            boolean emojiPart = type == Character.OTHER_SYMBOL || type == Character.SURROGATE
                    || type == Character.UNASSIGNED || cp == 0xFE0F || cp == 0x200D
                    || (cp >= 0x1F3FB && cp <= 0x1F3FF);
            out.appendCodePoint(emojiPart ? ' ' : cp);
        });
        return out.toString().replaceAll("\\s+", " ").trim();
    }

    // ===================== Stop =====================

    private void stopRinging() {
        releaseAll();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void releaseAll() {
        current = null;
        handler.removeCallbacksAndMessages(null);
        ttsReady = false;
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        if (player != null) {
            try {
                player.stop();
            } catch (IllegalStateException ignored) {
            }
            player.release();
            player = null;
        }
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
        AudioManager am = getSystemService(AudioManager.class);
        if (am != null && focus != null) am.abandonAudioFocusRequest(focus);
        focus = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
        EventAlarmActivity.refreshIfOpen();
    }

    @Override
    public void onDestroy() {
        if (current != null) releaseAll();
        super.onDestroy();
    }

    // ===================== Notification =====================

    private static void ensureChannels(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        // The service itself plays the sound and vibrates, so both channels stay silent.
        NotificationChannel ringing = new NotificationChannel(
                CHANNEL_RINGING, "行程鬧鐘", NotificationManager.IMPORTANCE_HIGH);
        ringing.setDescription("行程時間到時持續響鈴並唸出名稱");
        ringing.setSound(null, null);
        ringing.enableVibration(false);
        ringing.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ringing);
        NotificationChannel quiet = new NotificationChannel(
                CHANNEL_QUIET, "行程鬧鐘（響鈴畫面已開啟）", NotificationManager.IMPORTANCE_LOW);
        quiet.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(quiet);
    }

    private static Notification.Builder base(Context context, EventAlarmManager.Ring ring, String channel) {
        Intent open = new Intent(context, EventAlarmActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(context, NOTIFICATION_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_calendar_31)
                .setContentTitle(TextUtils.join("、", ring.titles))
                .setContentText(ring.details.size() == 1 && !ring.details.get(0).isEmpty()
                        ? ring.details.get(0) : "行程鬧鐘")
                .setCategory(Notification.CATEGORY_ALARM)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openPi);
        if (CHANNEL_RINGING.equals(channel)) b.setFullScreenIntent(openPi, true);
        return b;
    }

    private Notification buildNotification(String channel) {
        return base(this, current, channel)
                .setOngoing(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(action("停止", ACTION_STOP, 1))
                .addAction(action("延後 " + AppPrefs.getSnoozeMinutes(this) + " 分鐘", ACTION_SNOOZE, 2))
                .build();
    }

    private Notification.Action action(String label, String action, int offset) {
        PendingIntent pi = PendingIntent.getService(this, NOTIFICATION_ID + offset, command(this, action),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder((Icon) null, label, pi).build();
    }
}
