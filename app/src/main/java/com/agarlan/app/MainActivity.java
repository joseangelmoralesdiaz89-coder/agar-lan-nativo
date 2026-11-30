package com.agarlan.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

public class MainActivity extends Activity implements GameView.Listener {
    private SharedPreferences sp;
    private GameServer server;
    private GameView game;
    private ScrollView root;
    private EditText nick, ip;
    private TextView status;
    private GridLayout colorGrid;
    private LinearLayout skinRow;
    private int color, skin;
    private static final String[] SKINS = {"●", "☺", "≡", "◎", "⁘"};

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("agar", MODE_PRIVATE);
        color = sp.getInt("c", 5); skin = sp.getInt("s", 1);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildMenu();
        setContentView(root);
    }

    private GradientDrawable box(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(2), stroke);
        return g;
    }
    private LinearLayout.LayoutParams lp(int topDp) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        l.topMargin = dp(topDp); return l;
    }
    private Button btn(String t, int bg) {
        Button b = new Button(this); b.setText(t); b.setAllCaps(false); b.setTextColor(Color.WHITE); b.setTextSize(18);
        b.setTypeface(null, android.graphics.Typeface.BOLD); b.setBackground(box(bg, 0, 12)); b.setPadding(dp(12), dp(14), dp(12), dp(14));
        return b;
    }
    private EditText field(String hint) {
        EditText e = new EditText(this); e.setHint(hint); e.setHintTextColor(0xFF6677AA); e.setTextColor(Color.WHITE); e.setTextSize(19);
        e.setGravity(Gravity.CENTER); e.setSingleLine(true); e.setBackground(box(0xFF0B1020, 0xFF2A3866, 10)); e.setPadding(dp(10), dp(12), dp(10), dp(12));
        return e;
    }
    private TextView label(String t, int col, float size) {
        TextView v = new TextView(this); v.setText(t); v.setTextColor(col); v.setTextSize(size); v.setGravity(Gravity.CENTER); return v;
    }

    private void buildMenu() {
        root = new ScrollView(this); root.setFillViewport(true); root.setBackgroundColor(0xFF0B1020);
        LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL); col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(22), dp(28), dp(22), dp(28));
        root.addView(col, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = label("AGAR·LAN", Color.WHITE, 32); title.setTypeface(null, android.graphics.Typeface.BOLD);
        col.addView(title, lp(0));
        col.addView(label("Sin internet · solo Wi-Fi local", 0xFF9FB0E0, 13), lp(2));

        nick = field("Tu apodo"); nick.setFilters(new InputFilter[]{new InputFilter.LengthFilter(15)}); nick.setText(sp.getString("n", ""));
        col.addView(nick, lp(18));
        colorGrid = new GridLayout(this); colorGrid.setColumnCount(6);
        col.addView(colorGrid, lp(8));
        skinRow = new LinearLayout(this); skinRow.setGravity(Gravity.CENTER);
        col.addView(skinRow, lp(4));
        refreshPickers();

        Button host = btn("CREAR PARTIDA (SOY ANFITRIÓN)", 0xFF3A86FF);
        host.setOnClickListener(v -> host());
        col.addView(host, lp(18));
        col.addView(label("— o únete a la partida de un amigo —", 0xFF9FB0E0, 13), lp(18));

        ip = field("IP del anfitrión (ej. 192.168.43.1)");
        ip.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        String gw = gateway();
        ip.setText(sp.getString("ip", gw != null ? gw : ""));
        col.addView(ip, lp(8));
        Button join = btn("UNIRME", 0xFF2B7A4B); join.setOnClickListener(v -> join());
        col.addView(join, lp(8));
        Button search = btn("BUSCAR ANFITRIÓN", 0xFF2B3A6B); search.setOnClickListener(v -> search());
        col.addView(search, lp(8));
        status = label("", 0xFFFFD60A, 13);
        col.addView(status, lp(14));
    }

    private void refreshPickers() {
        colorGrid.removeAllViews();
        for (int i = 0; i < 12; i++) {
            final int idx = i;
            View v = new View(this);
            GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(GameView.PAL[i]);
            if (i == color) g.setStroke(dp(3), Color.WHITE);
            v.setBackground(g);
            GridLayout.LayoutParams l = new GridLayout.LayoutParams(); l.width = dp(38); l.height = dp(38); l.setMargins(dp(7), dp(6), dp(7), dp(6));
            v.setOnClickListener(x -> { color = idx; refreshPickers(); });
            colorGrid.addView(v, l);
        }
        skinRow.removeAllViews();
        for (int i = 0; i < SKINS.length; i++) {
            final int idx = i;
            TextView t = label(SKINS[i], Color.WHITE, 20);
            t.setBackground(box(i == skin ? 0xFF1A2A5A : 0xFF0B1020, i == skin ? 0xFF3A86FF : 0xFF2A3866, 10));
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(dp(46), dp(40)); l.setMargins(dp(5), dp(4), dp(5), dp(4));
            t.setOnClickListener(x -> { skin = idx; refreshPickers(); });
            skinRow.addView(t, l);
        }
    }

    private String gateway() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            int g = wm.getDhcpInfo().gateway;
            if (g == 0) return null;
            return (g & 255) + "." + ((g >> 8) & 255) + "." + ((g >> 16) & 255) + "." + ((g >> 24) & 255);
        } catch (Exception e) { return null; }
    }

    private void saveCfg() {
        sp.edit().putString("n", nick.getText().toString().trim()).putInt("c", color).putInt("s", skin).putString("ip", ip.getText().toString().trim()).apply();
    }

    private void host() {
        saveCfg(); stopAll();
        server = new GameServer();
        try { server.start(8); }
        catch (IOException e) { server = null; status.setText("No pude abrir el servidor (¿ya hay una partida abierta?)"); return; }
        startGame("127.0.0.1", "Anfitrión · IPs para tus amigos: " + GameServer.localIps());
    }
    private void join() {
        String h = ip.getText().toString().trim();
        if (h.isEmpty()) { status.setText("Escribe la IP del anfitrión o pulsa BUSCAR"); return; }
        saveCfg(); stopAll(); startGame(h, "");
    }
    private void startGame(String h, String info) {
        if (game != null) game.stop();
        game = new GameView(this, this, h, nick.getText().toString().trim(), color, skin, info);
        setContentView(game);
    }
    private void stopAll() {
        if (game != null) { game.stop(); game = null; }
        if (server != null) { server.stop(); server = null; }
    }

    private void search() {
        status.setText("Buscando…");
        final String gw = gateway();
        new Thread(() -> {
            String found = null;
            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true); ds.setSoTimeout(1500);
                byte[] q = "AGAR?".getBytes();
                ds.send(new DatagramPacket(q, q.length, InetAddress.getByName("255.255.255.255"), GameServer.DISCOVERY));
                if (gw != null) ds.send(new DatagramPacket(q, q.length, InetAddress.getByName(gw), GameServer.DISCOVERY));
                DatagramPacket r = new DatagramPacket(new byte[32], 32);
                ds.receive(r);
                if (new String(r.getData(), 0, r.getLength()).equals("AGAR!")) found = r.getAddress().getHostAddress();
            } catch (Exception e) { }
            final String f = found;
            runOnUiThread(() -> {
                if (f != null) { ip.setText(f); status.setText("Encontrado: " + f + " — pulsa UNIRME"); }
                else status.setText("No encontré partidas. Escribe la IP que ve el anfitrión.");
            });
        }).start();
    }

    @Override public void onLeave(String msg) {
        runOnUiThread(() -> {
            stopAll();
            setContentView(root);
            if (msg != null && !msg.isEmpty()) { status.setText(msg); Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); }
        });
    }

    @Override public void onBackPressed() {
        if (game != null) onLeave(""); else super.onBackPressed();
    }
    @Override protected void onDestroy() { super.onDestroy(); stopAll(); }

    @Override public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }
}
