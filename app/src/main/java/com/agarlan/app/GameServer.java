package com.agarlan.app;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

/** Servidor autoritativo embebido en la app (30 ticks/s, TCP binario, sin dependencias). */
public class GameServer {
    public static final int PORT = 3000, DISCOVERY = 3001;
    static final int W = 5000, H = 5000, TICK = 30, FOOD_MAX = 700, VIRUS_MAX = 12, MAX_CELLS = 16, MAX_HUMANS = 24;
    static final double START = 30, SPLIT_MIN = 36, EJECT_MIN = 35, EJECT_LOSS = 14, EJECT_MASS = 11, EAT = 1.15, VIRUS_M = 100, DT = 1.0 / TICK;
    static final String[] BOT_NAMES = {"Bot Pepe", "Bot Luna", "Bot Rayo", "Bot Nube", "Bot Fuego", "Bot Tito", "Bot Mango", "Bot Zeta", "Bot Coco", "Bot Ñandú", "Bot Sol", "Bot Pico"};

    static double rad(double m) { return 4 * Math.sqrt(m); }
    static double speedOf(double m) { return Math.max(35, 900 / Math.pow(m, 0.45)); }
    static double zf(double tm) { return Math.pow(Math.min(1, 17.5 / Math.sqrt(tm)), 0.5); }
    static long mergeTime(double m) { return (long) (6000 + m * 20); }

    static class Buf {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        final DataOutputStream d = new DataOutputStream(b);
        void u8(int v) { try { d.writeByte(v); } catch (IOException e) { } }
        void i16(int v) { try { d.writeShort(v); } catch (IOException e) { } }
        void i32(int v) { try { d.writeInt(v); } catch (IOException e) { } }
        void i64(long v) { try { d.writeLong(v); } catch (IOException e) { } }
        void f32(float v) { try { d.writeFloat(v); } catch (IOException e) { } }
        void utf(String s) { try { d.writeUTF(s); } catch (IOException e) { } }
        byte[] frame() { byte[] body = b.toByteArray(); return ByteBuffer.allocate(4 + body.length).putInt(body.length).put(body).array(); }
    }
    static class Cell { int id; Player p; double x, y, m, bx, by; long merge; boolean dead; }
    static class Player {
        int id, color, skin; String name = ""; boolean bot, joined, alive; Client client;
        ArrayList<Cell> cells = new ArrayList<>();
        double dx, dy, mag, ldx = 1, ldy = 0, cx = W / 2.0, cy = H / 2.0, total, best, vx = W / 2.0, vy = H / 2.0, vtm = 50, wa;
        long respawnAt, lastSplit, lastEject, wt; Player killer;
    }
    static class Food { double x, y; int c; }
    static class Pellet { double x, y, bx, by, ux, uy; int o, c; long t; }
    static class Virus { double x, y, bx, by, m = VIRUS_M; int feed; }
    static class Client {
        Socket s; Player p; volatile boolean open = true;
        final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
        void enqueue(byte[] f, boolean droppable) { if (!open) return; if (droppable && q.size() > 3) return; q.offer(f); }
    }

    private final Object lock = new Object();
    private final Random R = new Random();
    private final ArrayList<Player> players = new ArrayList<>();
    private final ArrayList<Food> food = new ArrayList<>();
    private final ArrayList<Pellet> pellets = new ArrayList<>();
    private final ArrayList<Virus> viruses = new ArrayList<>();
    private int pid = 1, eid = 1, tickN = 0, minPlayers = 8;
    private boolean plDirty = true;
    private volatile boolean running;
    private ServerSocket ss; private DatagramSocket ds; private ScheduledExecutorService sched;

    double rnd(double a, double b) { return a + R.nextDouble() * (b - a); }

    public void start(int minPlayers) throws IOException {
        this.minPlayers = minPlayers;
        ss = new ServerSocket(); ss.setReuseAddress(true); ss.bind(new InetSocketAddress(PORT));
        running = true;
        for (int i = 0; i < FOOD_MAX; i++) addFood();
        for (int i = 0; i < VIRUS_MAX; i++) addVirus(rnd(300, W - 300), rnd(300, H - 300), 0, 0);
        new Thread(this::acceptLoop, "accept").start();
        new Thread(this::discoveryLoop, "discovery").start();
        sched = Executors.newSingleThreadScheduledExecutor();
        sched.scheduleAtFixedRate(() -> {
            try { synchronized (lock) { tick(); } } catch (Throwable t) { t.printStackTrace(); }
        }, 0, 1_000_000 / TICK, TimeUnit.MICROSECONDS);
    }

    public void stop() {
        running = false;
        try { if (ss != null) ss.close(); } catch (IOException e) { }
        if (ds != null) ds.close();
        if (sched != null) sched.shutdownNow();
        synchronized (lock) {
            for (Player p : players) if (p.client != null) { p.client.open = false; p.client.q.offer(new byte[0]); try { p.client.s.close(); } catch (IOException e) { } }
            players.clear();
        }
    }

    public static String localIps() {
        StringBuilder sb = new StringBuilder();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) sb.append(sb.length() > 0 ? "  " : "").append(a.getHostAddress());
        } catch (Exception e) { }
        return sb.length() == 0 ? "(activa tu Zona Wi-Fi)" : sb.toString();
    }

    private void discoveryLoop() {
        try {
            ds = new DatagramSocket(DISCOVERY); ds.setBroadcast(true);
            byte[] buf = new byte[64];
            while (running) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                ds.receive(p);
                if (new String(p.getData(), 0, p.getLength()).equals("AGAR?")) {
                    byte[] r = "AGAR!".getBytes();
                    ds.send(new DatagramPacket(r, r.length, p.getAddress(), p.getPort()));
                }
            }
        } catch (IOException e) { }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = ss.accept(); s.setTcpNoDelay(true);
                new Thread(() -> serve(s), "client").start();
            } catch (IOException e) { if (!running) break; }
        }
    }

    private int humans() { int n = 0; for (Player p : players) if (!p.bot && p.joined) n++; return n; }

    private void serve(Socket s) {
        final Client c = new Client(); c.s = s; Player p = null;
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            final OutputStream os = new BufferedOutputStream(s.getOutputStream());
            synchronized (lock) {
                if (humans() >= MAX_HUMANS) { s.close(); return; }
                p = newPlayer(false); p.client = c; c.p = p; players.add(p);
            }
            Thread w = new Thread(() -> {
                try { while (c.open) { byte[] b = c.q.take(); if (b.length == 0) break; os.write(b); os.flush(); } } catch (Exception e) { }
                c.open = false; try { s.close(); } catch (IOException e) { }
            }, "writer");
            w.start();
            Buf init = new Buf(); init.u8(1); init.i16(p.id); init.i32(W); init.i32(H);
            c.enqueue(init.frame(), false);
            while (running && c.open) {
                int len = in.readInt();
                if (len < 1 || len > 512) break;
                byte[] b = new byte[len]; in.readFully(b);
                synchronized (lock) { handle(p, new DataInputStream(new ByteArrayInputStream(b))); }
            }
        } catch (IOException e) { }
        finally {
            c.open = false; c.q.offer(new byte[0]);
            synchronized (lock) { if (p != null) { players.remove(p); plDirty = true; } }
            try { s.close(); } catch (IOException e) { }
        }
    }

    private void handle(Player p, DataInputStream d) throws IOException {
        int t = d.readUnsignedByte();
        switch (t) {
            case 1: {
                String n = d.readUTF(); int col = d.readUnsignedByte(), sk = d.readUnsignedByte();
                n = n.replaceAll("[^\\p{L}\\p{N} _.\\-]", "").trim();
                if (n.length() > 15) n = n.substring(0, 15);
                if (n.isEmpty()) n = "Jugador" + (p.id % 100);
                p.name = n; p.color = col % 12; p.skin = sk % 5; p.joined = true;
                if (!p.alive) spawn(p);
                plDirty = true; break;
            }
            case 2: {
                double x = d.readFloat(), y = d.readFloat(), l = Math.hypot(x, y);
                if (!(l >= 0.08) || Double.isInfinite(l)) p.mag = 0;
                else { p.mag = Math.min(1, l); p.dx = x / l; p.dy = y / l; p.ldx = p.dx; p.ldy = p.dy; }
                break;
            }
            case 3: split(p); break;
            case 4: eject(p); break;
            case 5: { Buf b = new Buf(); b.u8(13); b.i64(d.readLong()); p.client.enqueue(b.frame(), false); break; }
        }
    }

    // ---------- Mundo ----------
    private Player newPlayer(boolean bot) { Player p = new Player(); p.id = pid++; p.bot = bot; p.joined = bot; return p; }
    private Cell mkCell(Player p, double x, double y, double m) { Cell c = new Cell(); c.id = eid++; c.p = p; c.x = x; c.y = y; c.m = m; c.merge = System.currentTimeMillis() + mergeTime(m); return c; }
    private void spawn(Player p) {
        double x = rnd(200, W - 200), y = rnd(200, H - 200);
        p.cells = new ArrayList<>(); p.cells.add(mkCell(p, x, y, START));
        p.alive = true; p.best = START; p.cx = p.vx = x; p.cy = p.vy = y; p.total = START; p.killer = null;
    }
    private void addFood() { Food f = new Food(); f.x = rnd(10, W - 10); f.y = rnd(10, H - 10); f.c = R.nextInt(12); food.add(f); }
    private void addVirus(double x, double y, double bx, double by) { Virus v = new Virus(); v.x = x; v.y = y; v.bx = bx; v.by = by; viruses.add(v); }
    private static double clamp(double v, double max) { return v < 0 ? 0 : (v > max ? max : v); }

    private void split(Player p) {
        long now = System.currentTimeMillis();
        if (!p.alive || now - p.lastSplit < 150) return;
        p.lastSplit = now;
        ArrayList<Cell> list = new ArrayList<>(p.cells);
        Collections.sort(list, (a, b) -> Double.compare(b.m, a.m));
        for (Cell c : list) {
            if (p.cells.size() >= MAX_CELLS) break;
            if (c.m < SPLIT_MIN) continue;
            c.m /= 2;
            Cell n = mkCell(p, c.x, c.y, c.m);
            n.bx = p.ldx * 720; n.by = p.ldy * 720;
            c.merge = n.merge = now + mergeTime(c.m);
            p.cells.add(n);
        }
    }
    private void eject(Player p) {
        long now = System.currentTimeMillis();
        if (!p.alive || now - p.lastEject < 80) return;
        p.lastEject = now;
        for (Cell c : p.cells) {
            if (c.m < EJECT_MIN) continue;
            c.m -= EJECT_LOSS;
            double r = rad(c.m);
            Pellet e = new Pellet(); e.x = c.x + p.ldx * r; e.y = c.y + p.ldy * r; e.bx = p.ldx * 600; e.by = p.ldy * 600;
            e.ux = p.ldx; e.uy = p.ldy; e.o = p.id; e.t = now; e.c = p.color;
            pellets.add(e);
        }
        while (pellets.size() > 300) pellets.remove(0);
    }
    private void popCell(Cell c, Virus v, long now) {
        Player p = c.p;
        c.m += v.m;
        int room = MAX_CELLS - p.cells.size();
        int n = Math.min(Math.min(room, 7), (int) Math.floor(c.m / 15) - 1);
        if (n <= 0) return;
        double piece = c.m / (n + 1);
        c.m = piece; c.merge = now + mergeTime(piece);
        double a0 = R.nextDouble() * 6.283;
        for (int k = 0; k < n; k++) {
            double a = a0 + 6.283 * k / n;
            Cell nc = mkCell(p, c.x, c.y, piece);
            nc.bx = Math.cos(a) * 650; nc.by = Math.sin(a) * 650;
            p.cells.add(nc);
        }
    }
    private void resolveOwn(Player p, long now) {
        ArrayList<Cell> a = p.cells;
        for (int i = 0; i < a.size(); i++) {
            Cell A = a.get(i); if (A.dead) continue;
            for (int j = i + 1; j < a.size(); j++) {
                Cell B = a.get(j); if (B.dead) continue;
                double dx = B.x - A.x, dy = B.y - A.y, d = Math.hypot(dx, dy), rA = rad(A.m), rB = rad(B.m);
                if (now >= A.merge && now >= B.merge) {
                    if (d < Math.max(rA, rB) * 0.8) {
                        Cell big = A.m >= B.m ? A : B, sm = big == A ? B : A;
                        big.m += sm.m; sm.dead = true;
                        if (sm == A) break;
                    }
                } else if (d < rA + rB) {
                    if (d < 0.01) { dx = 1; dy = 0; d = 1; }
                    double ov = (rA + rB - d) * 0.35, nx = dx / d, ny = dy / d, tm = A.m + B.m;
                    A.x -= nx * ov * (B.m / tm); A.y -= ny * ov * (B.m / tm);
                    B.x += nx * ov * (A.m / tm); B.y += ny * ov * (A.m / tm);
                }
            }
        }
    }

    // ---------- Bots ----------
    private void manageBots() {
        int want = Math.max(0, minPlayers - humans());
        ArrayList<Player> bots = new ArrayList<>();
        for (Player p : players) if (p.bot) bots.add(p);
        while (bots.size() < want) {
            Player b = newPlayer(true);
            b.name = BOT_NAMES[(b.id + bots.size()) % BOT_NAMES.length]; b.color = R.nextInt(12); b.skin = R.nextInt(5);
            players.add(b); spawn(b); bots.add(b); plDirty = true;
        }
        while (bots.size() > want) { Player b = bots.remove(bots.size() - 1); players.remove(b); plDirty = true; }
    }
    private void think(Player p, ArrayList<Cell> all, long now) {
        if (p.cells.isEmpty()) return;
        Cell big = p.cells.get(0); for (Cell c : p.cells) if (c.m > big.m) big = c;
        double Rr = rad(big.m), cx = p.cx, cy = p.cy, fx = 0, fy = 0, pd = 1e9, dx, dy;
        boolean danger = false; Cell prey = null;
        for (Cell o : all) {
            if (o.p == p || o.dead) continue;
            double ex = o.x - cx, ey = o.y - cy, d = Math.hypot(ex, ey); if (d < 1) d = 1;
            if (d > 800) continue;
            double ro = rad(o.m);
            if (o.m >= big.m * EAT) { if (d < ro + Rr + 260) { fx -= ex / d; fy -= ey / d; danger = true; } }
            else if (big.m >= o.m * 1.25 && d < pd) { pd = d; prey = o; }
        }
        if (big.m > VIRUS_M * 1.2) for (Virus v : viruses) {
            double ex = v.x - cx, ey = v.y - cy, d = Math.hypot(ex, ey); if (d < 1) d = 1;
            if (d < Rr + rad(v.m) + 70) { fx -= ex / d; fy -= ey / d; danger = true; }
        }
        if (danger) { double l = Math.hypot(fx, fy); if (l < 1e-6) l = 1; dx = fx / l; dy = fy / l; }
        else if (prey != null) {
            double ex = prey.x - cx, ey = prey.y - cy, l = Math.hypot(ex, ey); if (l < 1e-6) l = 1; dx = ex / l; dy = ey / l;
            if (big.m > prey.m * 2.7 && big.m > 120 && pd < Rr * 2 + 120 && p.cells.size() < 4 && now - p.lastSplit > 4000) { p.ldx = dx; p.ldy = dy; split(p); }
        } else {
            double bd = 600.0 * 600.0; Food bf = null;
            for (Food f : food) { double ex = f.x - cx, ey = f.y - cy, d2 = ex * ex + ey * ey; if (d2 < bd) { bd = d2; bf = f; } }
            if (bf != null) { double ex = bf.x - cx, ey = bf.y - cy, l = Math.hypot(ex, ey); if (l < 1e-6) l = 1; dx = ex / l; dy = ey / l; }
            else {
                if (now > p.wt) { p.wa = R.nextDouble() * 6.283; p.wt = now + 3000 + R.nextInt(2000); }
                dx = Math.cos(p.wa); dy = Math.sin(p.wa);
            }
        }
        if (cx < 250 && dx < 0) dx = -dx;
        if (cx > W - 250 && dx > 0) dx = -dx;
        if (cy < 250 && dy < 0) dy = -dy;
        if (cy > H - 250 && dy > 0) dy = -dy;
        p.dx = dx; p.dy = dy; p.mag = 1; p.ldx = dx; p.ldy = dy;
    }

    // ---------- Tick ----------
    private void die(Player p, long now) {
        p.alive = false; p.respawnAt = now + 3000;
        if (p.client != null) { Buf b = new Buf(); b.u8(12); b.i32((int) p.best); b.utf(p.killer != null ? p.killer.name : ""); p.client.enqueue(b.frame(), false); }
    }
    private void tick() {
        long now = System.currentTimeMillis(); tickN++;
        for (int i = 0; i < 6 && food.size() < FOOD_MAX; i++) addFood();
        if (viruses.size() < VIRUS_MAX && tickN % 60 == 0) addVirus(rnd(300, W - 300), rnd(300, H - 300), 0, 0);
        if (tickN % 30 == 1) manageBots();
        for (Player p : players) if (p.bot && !p.alive && now >= p.respawnAt) spawn(p);
        ArrayList<Cell> all = new ArrayList<>();
        for (Player p : players) if (p.alive) all.addAll(p.cells);
        if (tickN % 4 == 0) for (Player p : players) if (p.bot && p.alive) think(p, all, now);

        for (Player p : players) {
            if (!p.alive) continue;
            for (Cell c : p.cells) {
                double sp = speedOf(c.m) * p.mag * DT;
                c.x += p.dx * sp + c.bx * DT; c.y += p.dy * sp + c.by * DT;
                c.bx *= 0.88; c.by *= 0.88;
                if (c.m > 40) c.m -= c.m * 0.002 * DT;
                c.x = clamp(c.x, W); c.y = clamp(c.y, H);
            }
            resolveOwn(p, now);
        }
        for (Pellet e : pellets) { e.x = clamp(e.x + e.bx * DT, W); e.y = clamp(e.y + e.by * DT, H); e.bx *= 0.9; e.by *= 0.9; }
        for (Virus v : viruses) { v.x = clamp(v.x + v.bx * DT, W); v.y = clamp(v.y + v.by * DT, H); v.bx *= 0.9; v.by *= 0.9; }
        all.removeIf(c -> c.dead);

        for (Cell c : all) {
            double r = rad(c.m), r2 = r * r;
            for (int i = 0; i < food.size(); i++) {
                Food f = food.get(i);
                double dx = f.x - c.x; if (dx > r || dx < -r) continue;
                double dy = f.y - c.y; if (dy > r || dy < -r) continue;
                if (dx * dx + dy * dy < r2) { c.m += 1; int last = food.size() - 1; food.set(i, food.get(last)); food.remove(last); i--; }
            }
            for (int i = 0; i < pellets.size(); i++) {
                Pellet e = pellets.get(i);
                if (e.o == c.p.id && now - e.t < 600) continue;
                double dx = e.x - c.x, dy = e.y - c.y;
                if (dx * dx + dy * dy < r2) { c.m += EJECT_MASS; pellets.remove(i); i--; }
            }
            for (int i = 0; i < viruses.size(); i++) {
                Virus v = viruses.get(i);
                if (c.m <= v.m * EAT) continue;
                if (Math.hypot(v.x - c.x, v.y - c.y) < r - rad(v.m) * 0.4) { viruses.remove(i); i--; popCell(c, v, now); }
            }
        }
        ArrayList<Virus> add = new ArrayList<>();
        for (int i = 0; i < pellets.size(); i++) {
            Pellet e = pellets.get(i);
            for (Virus v : viruses) {
                if (Math.hypot(e.x - v.x, e.y - v.y) < rad(v.m)) {
                    pellets.remove(i); i--;
                    if (++v.feed >= 7) {
                        v.feed = 0;
                        if (viruses.size() + add.size() < VIRUS_MAX + 6) { Virus nv = new Virus(); nv.x = v.x + e.ux * rad(v.m); nv.y = v.y + e.uy * rad(v.m); nv.bx = e.ux * 450; nv.by = e.uy * 450; add.add(nv); }
                    }
                    break;
                }
            }
        }
        viruses.addAll(add);
        for (int i = 0; i < all.size(); i++) {
            Cell a = all.get(i);
            for (int j = i + 1; j < all.size(); j++) {
                if (a.dead) break;
                Cell b = all.get(j); if (b.dead || a.p == b.p) continue;
                Cell big = b.m > a.m ? b : a, small = big == a ? b : a;
                if (big.m < small.m * EAT) continue;
                if (Math.hypot(big.x - small.x, big.y - small.y) < rad(big.m) - rad(small.m) * 0.4) { big.m += small.m; small.dead = true; small.p.killer = big.p; }
            }
        }
        ArrayList<Player> alive = new ArrayList<>();
        for (Player p : players) {
            if (!p.alive) continue;
            p.cells.removeIf(c -> c.dead);
            if (p.cells.isEmpty()) { die(p, now); continue; }
            double tm = 0, sx = 0, sy = 0;
            for (Cell c : p.cells) { tm += c.m; sx += c.x * c.m; sy += c.y * c.m; }
            p.total = tm; p.cx = p.vx = sx / tm; p.cy = p.vy = sy / tm; p.vtm = tm;
            if (tm > p.best) p.best = tm;
            alive.add(p);
        }
        all.clear(); for (Player p : alive) all.addAll(p.cells);
        broadcast(alive, all);
    }

    private void broadcast(ArrayList<Player> alive, ArrayList<Cell> all) {
        if (plDirty) {
            plDirty = false;
            Buf b = new Buf(); b.u8(11);
            int n = 0; for (Player p : players) if (p.joined) n++;
            b.i16(n);
            for (Player p : players) if (p.joined) { b.i16(p.id); b.utf(p.name); b.u8(p.color); b.u8(p.skin); }
            byte[] f = b.frame();
            for (Player p : players) if (p.client != null) p.client.enqueue(f, false);
        }
        ArrayList<Player> top = null;
        if (tickN % 10 == 0) { top = new ArrayList<>(alive); Collections.sort(top, (a, b) -> Double.compare(b.total, a.total)); if (top.size() > 10) top = new ArrayList<>(top.subList(0, 10)); }
        boolean withMm = tickN % 6 == 0, withFood = tickN % 3 == 0;
        for (Player p : players) {
            Client cl = p.client;
            if (cl == null || !p.joined || !cl.open) continue;
            double half = 1300 / zf(p.alive ? p.total : p.vtm), cx = p.vx, cy = p.vy;
            Buf b = new Buf(); b.u8(10); b.i32(tickN);
            ArrayList<Cell> vc = new ArrayList<>();
            for (Cell c : all) if (Math.abs(c.x - cx) < half && Math.abs(c.y - cy) < half) vc.add(c);
            b.i16(vc.size());
            for (Cell c : vc) { b.i32(c.id); b.i16(c.p.id); b.i16((int) c.x); b.i16((int) c.y); b.f32((float) c.m); }
            ArrayList<Virus> vv = new ArrayList<>();
            for (int i = 0; i < viruses.size(); i++) { Virus v = viruses.get(i); if (Math.abs(v.x - cx) < half && Math.abs(v.y - cy) < half) vv.add(v); }
            b.i16(vv.size());
            for (Virus v : vv) { b.i32(System.identityHashCode(v)); b.i16((int) v.x); b.i16((int) v.y); }
            ArrayList<Pellet> vp = new ArrayList<>();
            for (Pellet e : pellets) if (Math.abs(e.x - cx) < half && Math.abs(e.y - cy) < half) vp.add(e);
            b.i16(vp.size());
            for (Pellet e : vp) { b.i32(System.identityHashCode(e)); b.i16((int) e.x); b.i16((int) e.y); b.u8(e.c); }
            if (withFood) {
                ArrayList<Food> vf = new ArrayList<>();
                for (Food f : food) if (Math.abs(f.x - cx) < half && Math.abs(f.y - cy) < half) vf.add(f);
                b.u8(1); b.i16(vf.size());
                for (Food f : vf) { b.i16((int) f.x); b.i16((int) f.y); b.u8(f.c); }
            } else b.u8(0);
            if (top != null) { b.u8(1); b.u8(top.size()); for (Player t : top) { b.i16(t.id); b.i32((int) t.total); } } else b.u8(0);
            if (withMm) { b.u8(1); b.u8(Math.min(255, alive.size())); int k = 0; for (Player t : alive) { if (k++ >= 255) break; b.i16(t.id); b.i16((int) t.cx); b.i16((int) t.cy); } } else b.u8(0);
            cl.enqueue(b.frame(), true);
        }
    }
}
