package at.hoerbruecke.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;

/**
 * Nimmt das Mikrofon auf (Kopfhoerer oder Handy), verstaerkt und gibt es sofort
 * auf dem Kopfhoerer wieder aus. Laeuft als Vordergrunddienst, damit es bei
 * ausgeschaltetem Bildschirm weitergeht.
 */
public class RelayService extends Service {

    static final String ACTION_STOP = "at.hoerbruecke.app.STOP";
    static final String EXTRA_HEADSET_MIC = "headsetMic";

    private static final String CHANNEL_ID = "relay";
    private static final int NOTIF_ID = 1;

    // Einfache Verbindung zur Oberflaeche: wird von MainActivity gelesen bzw. gesetzt.
    static volatile boolean running = false;
    static volatile float gain = 4f;
    static volatile String statusText = "";
    static volatile int level = 0;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean stopFlag = false;
    private Thread worker;
    private PowerManager.WakeLock wakeLock;
    private boolean headsetMic = true;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) {
            return START_NOT_STICKY;
        }
        headsetMic = intent == null || intent.getBooleanExtra(EXTRA_HEADSET_MIC, true);

        try {
            startForeground(NOTIF_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } catch (RuntimeException e) {
            statusText = getString(R.string.err_start, String.valueOf(e.getMessage()));
            stopSelf();
            return START_NOT_STICKY;
        }

        running = true;
        stopFlag = false;

        PowerManager pm = getSystemService(PowerManager.class);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hoerbruecke:relay");
        wakeLock.acquire(4 * 60 * 60 * 1000L);

        worker = new Thread(this::runLoop, "relay");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopFlag = true;
        Thread w = worker;
        if (w != null) {
            try {
                w.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
        worker = null;
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        running = false;
        level = 0;
        super.onDestroy();
    }

    private Notification buildNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW));

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, RelayService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(R.drawable.ic_stat)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        (Icon) null, getString(R.string.stop), stop).build())
                .build();
    }

    private void runLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);

        final AudioManager am = getSystemService(AudioManager.class);
        final int rate = headsetMic ? 16000 : 48000;
        AudioRecord rec = null;
        AudioTrack track = null;
        String endText = getString(R.string.stopped);

        try {
            AudioDeviceInfo outDev = null;

            if (headsetMic) {
                // Telefonie-Modus: nur so liefern Bluetooth-Kopfhoerer ihr Mikrofon.
                am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                AudioDeviceInfo comm = null;
                for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                    int t = d.getType();
                    if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || t == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                        comm = d;
                        break;
                    }
                }
                if (comm == null) {
                    endText = getString(R.string.err_no_headset);
                    return;
                }
                am.setCommunicationDevice(comm);
                outDev = comm;
                // Der Bluetooth-Sprachkanal braucht einen Moment.
                for (int i = 0; i < 12 && !stopFlag; i++) {
                    sleepQuietly(100);
                }
            } else {
                // Handy-Mikrofon: nur mit Kopfhoerer, sonst pfeift der Lautsprecher.
                for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    if (isHeadphoneOutput(d.getType())) {
                        outDev = d;
                        break;
                    }
                }
                if (outDev == null) {
                    endText = getString(R.string.err_no_headphones);
                    return;
                }
            }
            if (stopFlag) {
                return;
            }

            AudioDeviceInfo inDev = null;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                int t = d.getType();
                boolean match = headsetMic
                        ? (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || t == AudioDeviceInfo.TYPE_BLE_HEADSET)
                        : (t == AudioDeviceInfo.TYPE_BUILTIN_MIC);
                if (match) {
                    inDev = d;
                    break;
                }
            }

            int chunk = rate / 100; // 10 ms
            int minRec = AudioRecord.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int minTrack = AudioTrack.getMinBufferSize(rate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minRec <= 0) {
                minRec = chunk * 2 * 4;
            }
            if (minTrack <= 0) {
                minTrack = chunk * 2 * 4;
            }

            rec = new AudioRecord.Builder()
                    .setAudioSource(headsetMic
                            ? MediaRecorder.AudioSource.MIC
                            : MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minRec, chunk * 2 * 2))
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                endText = getString(R.string.err_mic);
                return;
            }
            if (inDev != null) {
                rec.setPreferredDevice(inDev);
            }

            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(headsetMic
                                    ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                                    : AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minTrack, chunk * 2 * 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                endText = getString(R.string.err_out);
                return;
            }
            track.setPreferredDevice(outDev);

            short[] buf = new short[chunk];
            rec.startRecording();
            track.play();
            statusText = getString(R.string.running);

            int loops = 0;
            while (!stopFlag) {
                int n = rec.read(buf, 0, buf.length);
                if (n < 0) {
                    endText = getString(R.string.err_mic);
                    return;
                }
                if (n == 0) {
                    continue;
                }

                float g = gain;
                int peak = 0;
                for (int i = 0; i < n; i++) {
                    float v = softLimit(buf[i] * g);
                    int s = Math.round(v);
                    int a = Math.abs(s);
                    if (a > peak) {
                        peak = a;
                    }
                    buf[i] = (short) s;
                }
                level = Math.min(100, peak * 100 / 32767);

                track.write(buf, 0, n);

                loops++;
                if (loops % 200 == 100) { // nach 1 s, dann alle 2 s
                    AudioDeviceInfo routedIn = rec.getRoutedDevice();
                    AudioDeviceInfo routedOut = track.getRoutedDevice();
                    if (routedOut != null
                            && routedOut.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        endText = getString(R.string.err_speaker);
                        return;
                    }
                    statusText = getString(R.string.running_detail,
                            describe(routedIn), describe(routedOut));
                }
            }
        } catch (InterruptedException e) {
            // normaler Stopp
        } catch (Exception e) {
            endText = getString(R.string.err_generic,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (rec != null) {
                try {
                    rec.stop();
                } catch (Exception ignored) {
                }
                rec.release();
            }
            if (track != null) {
                try {
                    track.stop();
                } catch (Exception ignored) {
                }
                track.release();
            }
            if (headsetMic) {
                try {
                    am.clearCommunicationDevice();
                    am.setMode(AudioManager.MODE_NORMAL);
                } catch (Exception ignored) {
                }
            }
            statusText = endText;
            level = 0;
            running = false;
            if (!stopFlag) {
                mainHandler.post(this::stopSelf);
            }
        }
    }

    private void sleepQuietly(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }

    /** Weicher Begrenzer: laut, aber ohne hartes Kratzen bei Uebersteuerung. */
    private static float softLimit(float v) {
        final float knee = 20000f;
        final float room = 12767f;
        if (v > knee) {
            float over = v - knee;
            return knee + over / (1f + over / room);
        }
        if (v < -knee) {
            float over = -v - knee;
            return -(knee + over / (1f + over / room));
        }
        return v;
    }

    private static boolean isHeadphoneOutput(int type) {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || type == AudioDeviceInfo.TYPE_USB_HEADSET;
    }

    private String describe(AudioDeviceInfo d) {
        if (d == null) {
            return getString(R.string.dev_unknown);
        }
        String kind;
        switch (d.getType()) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
                kind = getString(R.string.dev_bluetooth);
                break;
            case AudioDeviceInfo.TYPE_BUILTIN_MIC:
                kind = getString(R.string.dev_phone_mic);
                break;
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
                kind = getString(R.string.dev_phone_speaker);
                break;
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE:
                kind = getString(R.string.dev_phone_earpiece);
                break;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
                kind = getString(R.string.dev_wired);
                break;
            default:
                kind = getString(R.string.dev_other, d.getType());
                break;
        }
        CharSequence name = d.getProductName();
        if (name != null && name.length() > 0) {
            return kind + " (" + name + ")";
        }
        return kind;
    }
}
