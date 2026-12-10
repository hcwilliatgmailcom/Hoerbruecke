package at.hoerbruecke.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Ein Bildschirm: Start/Stopp, Verstaerkung, Pegelanzeige, Wahl des Mikrofons. */
public class MainActivity extends Activity {

    private static final int REQ_PERMS = 1;
    private static final int MAX_DB = 30;
    private static final int DEFAULT_DB = 12;

    private Button toggle;
    private TextView status;
    private TextView gainLabel;
    private SeekBar gainBar;
    private ProgressBar levelBar;
    private RadioGroup micGroup;
    private SharedPreferences prefs;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 200);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        prefs = getPreferences(MODE_PRIVATE);

        toggle = findViewById(R.id.toggle);
        status = findViewById(R.id.status);
        gainLabel = findViewById(R.id.gain_label);
        gainBar = findViewById(R.id.gain);
        levelBar = findViewById(R.id.level);
        micGroup = findViewById(R.id.mic_group);

        gainBar.setMax(MAX_DB);
        int db = prefs.getInt("gainDb", DEFAULT_DB);
        gainBar.setProgress(db);
        applyGain(db);
        gainBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                applyGain(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                prefs.edit().putInt("gainDb", seekBar.getProgress()).apply();
            }
        });

        micGroup.check(prefs.getBoolean("headsetMic", true) ? R.id.mic_headset : R.id.mic_phone);
        micGroup.setOnCheckedChangeListener((group, checkedId) ->
                prefs.edit().putBoolean("headsetMic", checkedId == R.id.mic_headset).apply());

        toggle.setOnClickListener(v -> {
            if (RelayService.running) {
                stopService(new Intent(this, RelayService.class));
            } else {
                startWithPermissions();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    private void applyGain(int db) {
        RelayService.gain = (float) Math.pow(10.0, db / 20.0);
        gainLabel.setText(getString(R.string.gain_label, db));
    }

    private void refresh() {
        boolean running = RelayService.running;
        toggle.setText(running ? R.string.stop : R.string.start);
        String text = RelayService.statusText;
        status.setText(text == null || text.isEmpty() ? getString(R.string.idle) : text);
        levelBar.setProgress(running ? RelayService.level : 0);
        for (int i = 0; i < micGroup.getChildCount(); i++) {
            micGroup.getChildAt(i).setEnabled(!running);
        }
    }

    private void startWithPermissions() {
        List<String> missing = new ArrayList<>();
        addIfMissing(missing, Manifest.permission.RECORD_AUDIO);
        addIfMissing(missing, Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT >= 33) {
            addIfMissing(missing, Manifest.permission.POST_NOTIFICATIONS);
        }
        if (missing.isEmpty()) {
            startRelay();
        } else {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    private void addIfMissing(List<String> list, String permission) {
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            list.add(permission);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) {
            return;
        }
        // Nur das Mikrofon ist Pflicht; die anderen Freigaben sind Komfort.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRelay();
        } else {
            RelayService.statusText = getString(R.string.need_mic);
            refresh();
        }
    }

    private void startRelay() {
        RelayService.statusText = getString(R.string.starting);
        Intent intent = new Intent(this, RelayService.class);
        intent.putExtra(RelayService.EXTRA_HEADSET_MIC,
                micGroup.getCheckedRadioButtonId() == R.id.mic_headset);
        startForegroundService(intent);
        refresh();
    }
}
