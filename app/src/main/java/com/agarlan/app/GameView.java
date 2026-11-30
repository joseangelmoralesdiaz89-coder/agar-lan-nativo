package com.agarlan.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

/** Cliente nativo: red TCP + render Canvas a ~60 FPS con interpolación, joystick flotante y botones. */
public class GameView extends SurfaceView implements SurfaceHolder.Callback, Runnable {
    public interface Listener { void onLeave(String msg); }

    static final int[] PAL = new int[12];
    static {
        String[] s = {"#ff4d6d", "#ff9f1c", "#ffd60a", "#7bd957", "#2ec4b6", "#3a86ff", "#8338ec", "#ff5dc8", "#00e5ff", "#b5e48c", "#f4a261", "#e5e5e5"};
        for (int i = 0; i < 12; i++) PAL[i] = Color.parseColor(s[i]);
    }
    static class E {
        float x, y, m, rx, ry, rm; int o, c; boolean seen;
        E(float x, float y, float m) { this.x = this.rx = x; this.y = this.ry = y; this.m = this.rm = m; }
    }
    static class Pl { String n = ""; int c, s; }

    private final Listener ls;
    private final String host, name, info;
    private final int color, skin;
    private final float dp;
    private volatile boolean running = true, connected = false, left = false;
    private Socket sock; private volatile DataOutputStream out;
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();

    // estado de juego (protegido por lock)
    private int myId = -1; private float WW = 5000, WH = 5000, myTotal;
    private boolean dead; private String deadMsg = ""; private long ping;
    private final HashMap<Integer, E> cells = new HashMap<>(), virs = new HashMap<>(), pels = new HashMap<>();
    private final HashMap<Integer, Pl> players = new HashMap<>();
    private float[] foods = new float[0]; private int foodN;
    private int[] lbId = new int[0], lbSc = new int[0], mmId = new int[0]; private float[] mmX = new float[0], mmY = new float[0];
    private float camX = 2500, camY = 2500, camZ = 0.5f, tx = 2500, ty = 2500, tz = 0.5f; private boolean camInit;
    private int sw, sh;
    // entrada
    private int joyId = -1, splitId = -1, ejectId = -1; private float joyOx, joyOy, joyKx, joyKy, joyX, joyY;
    // pinceles
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), tp = new Paint(Paint.ANTI_ALIAS_FLAG), ts = new Paint(Paint.ANTI_ALIAS_FLAG), hp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    public GameView(Context ctx, Listener ls, String host, String name, int color, int skin, String info) {
        super(ctx);
        this.ls = ls; this.host = host; this.name = name; this.color = color; this.skin = skin; this.info = info;
        dp = ctx.getResources().getDisplayMetrics().density;
        getHolder().addCallback(this);
        tp.setTextAlign(Paint.Align.CENTER); tp.setColor(Color.WHITE); tp.setFakeBoldText(true);
        ts.setTextAlign(Paint.Align.CENTER); ts.setStyle(Paint.Style.STROKE); ts.setColor(0xB3000000); ts.setFakeBoldText(true);
        hp.setFakeBoldText(true);
        new Thread(this::connect, "net").start();
        new Thread(this, "render").start();
    }

    @Override public void surfaceCreated(SurfaceHolder h) { }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
    @Override public void surfaceDestroyed(SurfaceHolder h) { }

    public void stop() {
        running = false;
        try { if (sock != null) sock.close(); } catch (IOException e) { }
        sender.shutdownNow();
    }
    private void leave(String msg) {
        if (left) return; left = true; stop(); ls.onLeave(msg);
    }

    // ---------- red ----------
    private void connect() {
        try {
            Socket s = new Socket(); s.connect(new InetSocketAddress(host, GameServer.PORT), 4000); s.setTcpNoDelay(true);
            sock = s; connected = true;
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            sendJoin();
            while (running) {
                int len = in.readInt();
                if (len < 1 || len > 300000) break;
                byte[] b = new byte[len]; in.readFully(b);
                handle(new DataInputStream(new ByteArrayInputStream(b)));
            }
            if (running) leave("Conexión cerrada");
        } catch (IOException e) {
            if (running) leave(connected ? "Conexión perdida" : "No pude conectar a " + host + ". ¿Mismo Wi-Fi y anfitrión activo?");
        }
    }
    private void post(final byte[] body) {
        try {
            sender.execute(() -> {
                try { DataOutputStream o = out; if (o == null) return; o.writeInt(body.length); o.write(body); o.flush(); } catch (IOException e) { }
            });
        } catch (RejectedExecutionException e) { }
    }
    private void tx(int t) { post(new byte[]{(byte) t}); }
    private void txInput(float x, float y) { post(ByteBuffer.allocate(9).put((byte) 2).putFloat(x).putFloat(y).array()); }
    private void txPing() { post(ByteBuffer.allocate(9).put((byte) 5).putLong(System.currentTimeMillis()).array()); }
    private void sendJoin() {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(b);
        try { d.writeByte(1); d.writeUTF(name); d.writeByte(color); d.writeByte(skin); } catch (IOException e) { }
        post(b.toByteArray());
    }

    private void handle(DataInputStream d) throws IOException {
        int t = d.readUnsignedByte();
        synchronized (lock) {
            switch (t) {
                case 1: myId = d.readShort(); WW = d.readInt(); WH = d.readInt(); break;
                case 11: {
                    int n = d.readUnsignedShort(); players.clear();
                    for (int i = 0; i < n; i++) { int id = d.readShort(); Pl pl = new Pl(); pl.n = d.readUTF(); pl.c = d.readUnsignedByte() % 12; pl.s = d.readUnsignedByte(); players.put(id, pl); }
                    break;
                }
                case 12: {
                    dead = true; deadMsg = "Masa máxima: " + d.readInt(); String by = d.readUTF();
                    if (!by.isEmpty()) deadMsg += "  ·  Te comió: " + by;
                    ejectId = -1; splitId = -1; break;
                }
                case 13: ping = System.currentTimeMillis() - d.readLong(); break;
                case 10: parseState(d); break;
            }
        }
    }
    private void parseState(DataInputStream d) throws IOException {
        d.readInt();
        for (E e : cells.values()) e.seen = false;
        for (E e : virs.values()) e.seen = false;
        for (E e : pels.values()) e.seen = false;
        int n = d.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            int id = d.readInt(), o = d.readShort(), x = d.readShort(), y = d.readShort(); float m = d.readFloat();
            E e = cells.get(id); if (e == null) { e = new E(x, y, m); cells.put(id, e); }
            e.o = o; e.x = x; e.y = y; e.m = m; e.seen = true;
        }
        n = d.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            int id = d.readInt(), x = d.readShort(), y = d.readShort();
            E e = virs.get(id); if (e == null) { e = new E(x, y, 100); virs.put(id, e); }
            e.x = x; e.y = y; e.m = 100; e.seen = true;
        }
        n = d.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            int id = d.readInt(), x = d.readShort(), y = d.readShort(), c = d.readUnsignedByte();
            E e = pels.get(id); if (e == null) { e = new E(x, y, 0); pels.put(id, e); }
            e.x = x; e.y = y; e.c = c % 12; e.seen = true;
        }
        cells.values().removeIf(q -> !q.seen); virs.values().removeIf(q -> !q.seen); pels.values().removeIf(q -> !q.seen);
        if (d.readUnsignedByte() == 1) {
            int nf = d.readUnsignedShort(); float[] a = new float[nf * 3];
            for (int i = 0; i < nf; i++) { a[i * 3] = d.readShort(); a[i * 3 + 1] = d.readShort(); a[i * 3 + 2] = d.readUnsignedByte() % 12; }
            foods = a; foodN = nf;
        }
        if (d.readUnsignedByte() == 1) {
            int k = d.readUnsignedByte(); lbId = new int[k]; lbSc = new int[k];
            for (int i = 0; i < k; i++) { lbId[i] = d.readShort(); lbSc[i] = d.readInt(); }
        }
        if (d.readUnsignedByte() == 1) {
            int k = d.readUnsignedByte(); mmId = new int[k]; mmX = new float[k]; mmY = new float[k];
            for (int i = 0; i < k; i++) { mmId[i] = d.readShort(); mmX[i] = d.readShort(); mmY[i] = d.readShort(); }
        }
    }

    // ---------- bucle de render ----------
    @Override public void run() {
        long last = System.nanoTime(), lastIn = 0, lastEj = 0, lastPing = 0; float lx = 9, ly = 9;
        while (running) {
            long t0 = System.nanoTime();
            SurfaceHolder h = getHolder(); Canvas c = null;
            if (h.getSurface().isValid()) {
                try {
                    c = h.lockCanvas();
                    if (c != null) {
                        float dt = Math.min(0.1f, (t0 - last) / 1e9f); last = t0;
                        synchronized (lock) { sw = c.getWidth(); sh = c.getHeight(); update(dt); renderFrame(c); }
                    }
                } catch (Exception ex) { }
                finally { if (c != null) { try { h.unlockCanvasAndPost(c); } catch (Exception ex) { } } }
            }
            float ix, iy; boolean ej, dd;
            synchronized (lock) { ix = joyX; iy = joyY; ej = ejectId != -1; dd = dead; }
            long now = System.currentTimeMillis();
            if (connected && !dd) {
                ix = Math.round(ix * 100) / 100f; iy = Math.round(iy * 100) / 100f;
                if (ix != lx || iy != ly || now - lastIn > 250) { lx = ix; ly = iy; lastIn = now; txInput(ix, iy); }
                if (ej && now - lastEj > 90) { tx(4); lastEj = now; }
            }
            if (connected && now - lastPing > 2000) { lastPing = now; txPing(); }
            long el = (System.nanoTime() - t0) / 1_000_000;
            if (el < 16) { try { Thread.sleep(16 - el); } catch (InterruptedException ie) { return; } }
        }
    }

    private static float zf(float tm) { return (float) Math.pow(Math.min(1, 17.5 / Math.sqrt(Math.max(tm, 1))), 0.5); }
    private static float rad(float m) { return 4f * (float) Math.sqrt(Math.max(m, 1)); }

    private void update(float dt) {
        if (sw == 0) return;
        float k = 1 - (float) Math.exp(-dt * 22), km = 1 - (float) Math.exp(-dt * 10);
        for (E e : cells.values()) { e.rx += (e.x - e.rx) * k; e.ry += (e.y - e.ry) * k; e.rm += (e.m - e.rm) * km; }
        for (E e : virs.values()) { e.rx += (e.x - e.rx) * k; e.ry += (e.y - e.ry) * k; }
        for (E e : pels.values()) { e.rx += (e.x - e.rx) * k; e.ry += (e.y - e.ry) * k; }
        float tm = 0, sx = 0, sy = 0; int n = 0;
        for (E e : cells.values()) if (e.o == myId) { tm += e.rm; sx += e.rx * e.rm; sy += e.ry * e.rm; n++; }
        if (n > 0) {
            myTotal = tm; tx = sx / tm; ty = sy / tm; tz = Math.min(sw, sh) / 800f * zf(tm);
            if (!camInit) { camX = tx; camY = ty; camZ = tz; camInit = true; }
        }
        float kc = 1 - (float) Math.exp(-dt * 9);
        camX += (tx - camX) * kc; camY += (ty - camY) * kc; camZ += (tz - camZ) * (1 - (float) Math.exp(-dt * 3));
    }

    private void label(Canvas c, String s, float x, float y, float size) {
        tp.setTextSize(size); ts.setTextSize(size); ts.setStrokeWidth(Math.max(2f, size * 0.14f));
        c.drawText(s, x, y + size * 0.35f, ts); c.drawText(s, x, y + size * 0.35f, tp);
    }
    private void text(Canvas c, String s, float x, float y, float size, int col, Paint.Align al) {
        hp.setStyle(Paint.Style.FILL); hp.setTextSize(size); hp.setColor(col); hp.setTextAlign(al); c.drawText(s, x, y, hp);
    }

    private void drawCell(Canvas c, E e) {
        float r = rad(e.rm), x = e.rx, y = e.ry;
        Pl pl = players.get(e.o); if (pl == null) { pl = new Pl(); pl.c = 11; }
        p.setStyle(Paint.Style.FILL); p.setColor(PAL[pl.c]); c.drawCircle(x, y, r, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(2f, r * 0.07f)); p.setColor(0x47000000); c.drawCircle(x, y, r, p);
        p.setStyle(Paint.Style.FILL);
        if (pl.s == 1) {
            p.setColor(Color.WHITE); c.drawCircle(x - .3f * r, y - .2f * r, .13f * r, p); c.drawCircle(x + .3f * r, y - .2f * r, .13f * r, p);
            p.setColor(0xFF111111); c.drawCircle(x - .3f * r, y - .2f * r, .06f * r, p); c.drawCircle(x + .3f * r, y - .2f * r, .06f * r, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r * .07f);
            rect.set(x - .45f * r, y - .4f * r, x + .45f * r, y + .5f * r); c.drawArc(rect, 27, 126, false, p);
            p.setStyle(Paint.Style.FILL);
        } else if (pl.s == 2) {
            path.reset(); path.addCircle(x, y, r, Path.Direction.CW); c.save(); c.clipPath(path); p.setColor(0x33000000);
            for (float i = -r; i < r; i += r * .5f) c.drawRect(x - r, y + i, x + r, y + i + r * .22f, p);
            c.restore();
        } else if (pl.s == 3) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r * .1f); p.setColor(0x80FFFFFF); c.drawCircle(x, y, r * .6f, p); p.setStyle(Paint.Style.FILL);
        } else if (pl.s == 4) {
            p.setColor(0x73FFFFFF);
            float[][] d = {{.35f, -.3f}, {-.4f, -.1f}, {.1f, .4f}, {-.15f, -.5f}, {.5f, .25f}};
            for (float[] q : d) c.drawCircle(x + q[0] * r, y + q[1] * r, .12f * r, p);
        }
        if (r > 16) {
            float fs = Math.max(12f, r * .42f);
            label(c, pl.n, x, y, fs);
            if (e.o == myId && r > 30) label(c, "" + (int) e.rm, x, y + fs * .8f, fs * .6f);
        }
    }
    private void drawVirus(Canvas c, E e) {
        float r = rad(e.m), x = e.rx, y = e.ry;
        path.reset();
        for (int i = 0; i < 44; i++) {
            double a = Math.PI * i / 22; float rr = (i % 2 == 0) ? r * 1.08f : r * .9f;
            float px = x + (float) Math.cos(a) * rr, py = y + (float) Math.sin(a) * rr;
            if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
        }
        path.close();
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF3DDC84); c.drawPath(path, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3); p.setColor(0xFF1C9C55); c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL); p.setColor(0x1FFFFFFF); c.drawCircle(x, y, r * .7f, p);
    }

    private void renderFrame(Canvas c) {
        c.drawColor(0xFF0B1020);
        float z = camZ <= 0 ? 0.5f : camZ;
        c.save(); c.translate(sw / 2f, sh / 2f); c.scale(z, z); c.translate(-camX, -camY);
        float vw = sw / z / 2 + 60, vh = sh / z / 2 + 60, x0 = camX - vw, x1 = camX + vw, y0 = camY - vh, y1 = camY + vh;
        p.setStyle(Paint.Style.FILL); p.setColor(0xFF121A33); c.drawRect(0, 0, WW, WH, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f); p.setColor(0x12FFFFFF);
        float gx0 = Math.max(0, x0), gx1 = Math.min(WW, x1), gy0 = Math.max(0, y0), gy1 = Math.min(WH, y1);
        for (float x = (float) Math.ceil(gx0 / 100) * 100; x <= gx1; x += 100) c.drawLine(x, gy0, x, gy1, p);
        for (float y = (float) Math.ceil(gy0 / 100) * 100; y <= gy1; y += 100) c.drawLine(gx0, y, gx1, y, p);
        p.setStrokeWidth(8); p.setColor(0xFFFF4D6D); c.drawRect(0, 0, WW, WH, p);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < foodN; i++) {
            float fx = foods[i * 3], fy = foods[i * 3 + 1];
            if (fx < x0 || fx > x1 || fy < y0 || fy > y1) continue;
            p.setColor(PAL[(int) foods[i * 3 + 2]]); c.drawCircle(fx, fy, 4.5f, p);
        }
        for (E e : pels.values()) {
            p.setStyle(Paint.Style.FILL); p.setColor(PAL[e.c]); c.drawCircle(e.rx, e.ry, 13, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2); p.setColor(0x4D000000); c.drawCircle(e.rx, e.ry, 13, p);
        }
        ArrayList<E> arr = new ArrayList<>();
        for (E e : cells.values()) { float r = rad(e.rm); if (e.rx + r < x0 || e.rx - r > x1 || e.ry + r < y0 || e.ry - r > y1) continue; arr.add(e); }
        Collections.sort(arr, (a, b) -> Float.compare(a.rm, b.rm));
        for (E e : arr) drawCell(c, e);
        for (E e : virs.values()) drawVirus(c, e);
        c.restore();
        hud(c);
    }

    private float splitCx() { return sw - 62 * dp; }
    private float splitCy() { return sh - 70 * dp; }
    private float splitR() { return 46 * dp; }
    private float ejCx() { return splitCx() - 100 * dp; }
    private float ejCy() { return splitCy() + 16 * dp; }
    private float ejR() { return 34 * dp; }
    private RectF againRect() { return new RectF(sw / 2f - 120 * dp, sh / 2f + 10 * dp, sw / 2f + 120 * dp, sh / 2f + 66 * dp); }
    private RectF menuRect() { return new RectF(sw / 2f - 120 * dp, sh / 2f + 80 * dp, sw / 2f + 120 * dp, sh / 2f + 136 * dp); }

    private void hud(Canvas c) {
        float mw = Math.min(110 * dp, sw * .28f), top = 10 * dp, left = 10 * dp;
        p.setStyle(Paint.Style.FILL); p.setColor(0x73000000); c.drawRect(left, top, left + mw, top + mw, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1); p.setColor(0x66FFFFFF); c.drawRect(left, top, left + mw, top + mw, p);
        float s = mw / WW, z = camZ <= 0 ? .5f : camZ;
        p.setColor(0x59FFFFFF); c.drawRect(left + (camX - sw / z / 2) * s, top + (camY - sh / z / 2) * s, left + (camX + sw / z / 2) * s, top + (camY + sh / z / 2) * s, p);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < mmId.length; i++) {
            Pl pl = players.get(mmId[i]);
            p.setColor(mmId[i] == myId ? Color.WHITE : (pl != null ? PAL[pl.c] : 0xFF888888));
            c.drawCircle(left + mmX[i] * s, top + mmY[i] * s, mmId[i] == myId ? 4 * dp : 2.5f * dp, p);
        }
        if (!dead) text(c, "Masa: " + (int) myTotal, left + 2 * dp, top + mw + 20 * dp, 14 * dp, Color.WHITE, Paint.Align.LEFT);
        // clasificación
        float lw = Math.min(160 * dp, sw * .42f), lx = sw - lw - 10 * dp, rowH = 18 * dp;
        p.setColor(0x73000000); c.drawRect(lx, top, lx + lw, top + 28 * dp + lbId.length * rowH, p);
        text(c, "Clasificación", lx + lw / 2, top + 18 * dp, 13 * dp, Color.WHITE, Paint.Align.CENTER);
        for (int i = 0; i < lbId.length; i++) {
            float y = top + 28 * dp + (i + 1) * rowH - 5 * dp; Pl pl = players.get(lbId[i]);
            String n = pl != null ? pl.n : "?"; if (n.length() > 11) n = n.substring(0, 10) + "…";
            int col = lbId[i] == myId ? 0xFFFFD60A : Color.WHITE;
            text(c, (i + 1) + ". " + n, lx + 8 * dp, y, 12 * dp, col, Paint.Align.LEFT);
            text(c, "" + lbSc[i], lx + lw - 8 * dp, y, 12 * dp, col, Paint.Align.RIGHT);
        }
        text(c, "ping " + ping + " ms", sw - 10 * dp, top + 40 * dp + lbId.length * rowH, 11 * dp, 0x80FFFFFF, Paint.Align.RIGHT);
        if (!info.isEmpty()) text(c, info, 12 * dp, sh - 12 * dp, 11 * dp, 0x99FFFFFF, Paint.Align.LEFT);
        if (!connected) text(c, "Conectando…", sw / 2f, sh / 2f, 18 * dp, Color.WHITE, Paint.Align.CENTER);
        // joystick
        if (joyId != -1) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * dp); p.setColor(0x4DFFFFFF); c.drawCircle(joyOx, joyOy, 58 * dp, p);
            p.setStyle(Paint.Style.FILL); p.setColor(0x66FFFFFF); c.drawCircle(joyKx, joyKy, 26 * dp, p);
        }
        // botones
        if (!dead) {
            drawBtn(c, splitCx(), splitCy(), splitR(), "DIVIDIR", splitId != -1);
            drawBtn(c, ejCx(), ejCy(), ejR(), "EXPULSAR", ejectId != -1);
        } else {
            p.setStyle(Paint.Style.FILL); p.setColor(0xB3050814); c.drawRect(0, 0, sw, sh, p);
            text(c, "¡Te comieron! 💀", sw / 2f, sh / 2f - 50 * dp, 28 * dp, Color.WHITE, Paint.Align.CENTER);
            text(c, deadMsg, sw / 2f, sh / 2f - 15 * dp, 14 * dp, 0xFFAFC0F0, Paint.Align.CENTER);
            RectF a = againRect(), m = menuRect();
            p.setColor(0xFF3A86FF); c.drawRoundRect(a, 14 * dp, 14 * dp, p);
            p.setColor(0xFF2B3A6B); c.drawRoundRect(m, 14 * dp, 14 * dp, p);
            text(c, "JUGAR DE NUEVO", a.centerX(), a.centerY() + 7 * dp, 19 * dp, Color.WHITE, Paint.Align.CENTER);
            text(c, "MENÚ", m.centerX(), m.centerY() + 7 * dp, 19 * dp, Color.WHITE, Paint.Align.CENTER);
        }
    }
    private void drawBtn(Canvas c, float x, float y, float r, String s, boolean down) {
        p.setStyle(Paint.Style.FILL); p.setColor(down ? 0x66FFFFFF : 0x24FFFFFF); c.drawCircle(x, y, r, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * dp); p.setColor(0x8CFFFFFF); c.drawCircle(x, y, r, p);
        text(c, s, x, y + 4 * dp, 11 * dp, Color.WHITE, Paint.Align.CENTER);
    }

    // ---------- táctil ----------
    private boolean hit(float x, float y, float cx, float cy, float r) { return Math.hypot(x - cx, y - cy) <= r + 8 * dp; }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked(), idx = e.getActionIndex();
        synchronized (lock) {
            switch (a) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    int id = e.getPointerId(idx); float x = e.getX(idx), y = e.getY(idx);
                    if (dead) {
                        if (againRect().contains(x, y)) { dead = false; camInit = false; sendJoin(); }
                        else if (menuRect().contains(x, y)) { leave(""); }
                    } else if (hit(x, y, splitCx(), splitCy(), splitR())) { splitId = id; tx(3); }
                    else if (hit(x, y, ejCx(), ejCy(), ejR())) { ejectId = id; }
                    else if (joyId == -1) { joyId = id; joyOx = joyKx = x; joyOy = joyKy = y; joyX = joyY = 0; }
                    break;
                }
                case MotionEvent.ACTION_MOVE:
                    for (int i = 0; i < e.getPointerCount(); i++) if (e.getPointerId(i) == joyId) {
                        float dx = e.getX(i) - joyOx, dy = e.getY(i) - joyOy, l = (float) Math.hypot(dx, dy), max = 58 * dp, k = Math.min(1f, l / max);
                        joyX = l > 0 ? dx / l * k : 0; joyY = l > 0 ? dy / l * k : 0; joyKx = joyOx + joyX * max; joyKy = joyOy + joyY * max;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    int id = e.getPointerId(idx);
                    if (id == joyId) { joyId = -1; joyX = joyY = 0; }
                    if (id == splitId) splitId = -1;
                    if (id == ejectId) ejectId = -1;
                    break;
                }
                case MotionEvent.ACTION_CANCEL: joyId = splitId = ejectId = -1; joyX = joyY = 0; break;
            }
        }
        return true;
    }
}
