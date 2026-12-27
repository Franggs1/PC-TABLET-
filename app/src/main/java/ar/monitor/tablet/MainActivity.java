package ar.monitor.tablet;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.media.MediaMetadata;
import android.media.session.*;
import android.media.session.MediaController;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.List;

public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView song, stats;
    private LinearLayout procs;
    private MediaController player;
    private SharedPreferences prefs;
    private volatile boolean running;
    private Thread worker;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("cfg", MODE_PRIVATE);

        LinearLayout root = column();
        root.setPadding(32, 24, 32, 24);
        TextClock clock = new TextClock(this);
        clock.setFormat24Hour("HH:mm");
        clock.setFormat12Hour("h:mm");
        clock.setTextSize(72);
        clock.setGravity(Gravity.CENTER);
        root.addView(clock);

        song = text("", 20);
        song.setGravity(Gravity.CENTER);
        song.setOnClickListener(v -> {
            if (player == null) startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        });
        root.addView(song);

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.addView(button("⏮", v -> { if (player != null) player.getTransportControls().skipToPrevious(); }));
        controls.addView(button("⏯", v -> {
            if (player == null) return;
            PlaybackState s = player.getPlaybackState();
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING) player.getTransportControls().pause();
            else player.getTransportControls().play();
        }));
        controls.addView(button("⏭", v -> { if (player != null) player.getTransportControls().skipToNext(); }));
        root.addView(controls);

        stats = text("Conectando…", 24);
        stats.setGravity(Gravity.CENTER);
        root.addView(stats);
        root.addView(button("Configurar PC", v -> configure()));

        procs = column();
        root.addView(procs);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        running = true;
        worker = new Thread(() -> {
            while (running) {
                ui.post(this::updatePlayer);
                try {
                    JSONObject data = new JSONObject(request("/stats", "GET"));
                    ui.post(() -> show(data));
                } catch (Exception e) {
                    ui.post(() -> { stats.setText("Sin conexión con la PC"); procs.removeAllViews(); });
                }
                try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
            }
        });
        worker.start();
    }

    @Override protected void onStop() {
        running = false;
        worker.interrupt();
        super.onStop();
    }

    private void updatePlayer() {
        try {
            MediaSessionManager m = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            List<MediaController> list = m.getActiveSessions(new ComponentName(this, MediaListener.class));
            player = list.isEmpty() ? null : list.get(0);
            if (player == null) { song.setText("Nada en reproducción"); return; }
            MediaMetadata d = player.getMetadata();
            String title = d == null ? null : d.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = d == null ? null : d.getString(MediaMetadata.METADATA_KEY_ARTIST);
            song.setText((title == null ? "Sin título" : title) + (artist == null ? "" : " · " + artist));
        } catch (SecurityException e) {
            player = null;
            song.setText("Tocá aquí para permitir el acceso al reproductor");
        }
    }

    private void show(JSONObject d) {
        String gpu = d.isNull("gpu") ? "--" : d.optInt("gpu") + "%";
        stats.setText("CPU " + d.optInt("cpu") + "%   GPU " + gpu + "   RAM " + d.optInt("ram") + "%");
        procs.removeAllViews();
        JSONArray a = d.optJSONArray("procs");
        for (int i = 0; a != null && i < Math.min(a.length(), 15); i++) {
            JSONObject p = a.optJSONObject(i);
            if (p == null) continue;
            int pid = p.optInt("pid");
            String name = p.optString("name");
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = text(name + "  (" + p.optInt("mem") + " MB)", 16);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(button("Finalizar", v -> confirmKill(pid, name)));
            procs.addView(row);
        }
    }

    private void confirmKill(int pid, String name) {
        new AlertDialog.Builder(this)
            .setMessage("¿Finalizar " + name + "? Se puede perder trabajo sin guardar.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Finalizar", (d, w) -> new Thread(() -> {
                String msg;
                try { request("/kill?pid=" + pid, "POST"); msg = "Proceso finalizado"; }
                catch (Exception e) { msg = "No se pudo finalizar"; }
                String result = msg;
                ui.post(() -> Toast.makeText(this, result, Toast.LENGTH_SHORT).show());
            }).start())
            .show();
    }

    private String request(String path, String method) throws IOException {
        URL url = new URL("http://" + prefs.getString("ip", "") + ":8765" + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(2000);
        c.setReadTimeout(4000);
        c.setRequestProperty("X-Token", prefs.getString("token", ""));
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder s = new StringBuilder();
            for (String line; (line = r.readLine()) != null; ) s.append(line);
            r.close();
            return s.toString();
        } finally { c.disconnect(); }
    }

    private void configure() {
        LinearLayout box = column();
        EditText ip = field("IP de la PC (ej. 192.168.0.10)", "ip");
        EditText token = field("Clave (la misma que en la PC)", "token");
        box.addView(ip);
        box.addView(token);
        new AlertDialog.Builder(this).setView(box)
            .setPositiveButton("Guardar", (d, w) -> prefs.edit()
                .putString("ip", ip.getText().toString().trim())
                .putString("token", token.getText().toString().trim()).apply())
            .show();
    }

    private EditText field(String hint, String key) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine();
        e.setText(prefs.getString(key, ""));
        return e;
    }
    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    private TextView text(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setPadding(0, 12, 0, 12);
        return t;
    }
    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setOnClickListener(l);
        return b;
    }
}
