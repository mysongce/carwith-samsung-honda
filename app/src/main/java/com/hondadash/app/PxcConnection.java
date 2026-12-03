package com.hondadash.app;

import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import android.view.MotionEvent;

import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import android.net.Network;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;

/**
 * 本田（五羊本田 / 新大洲本田）PXC / EasyConn 投屏会话。
 *
 * <p>拓扑（实车抓包确认，与 iOS 端 CarWithin-wuyang 的 App/PxcConnection.swift 一致）：
 * <ol>
 *   <li>手机是服务端，监听 10920（视频）/ 10921（媒体）/ 10922（控制）；</li>
 *   <li>手机向 仪表:10930 发一次探测帧 0x70000010，仪表回 {"status":true} 后手机主动断开；</li>
 *   <li>仪表反过来连回三个端口，在 10922 上做通道选择、身份、SN 校验；</li>
 *   <li>10921 上仪表下发采集配置与开流请求，10920 上用 114 逐帧「拉」裸 H.264。</li>
 * </ol>
 */
final class PxcConnection implements AutoCloseable {
    /** 仪表触摸回传（NWZ 等带触摸车机在媒体通道上报）。坐标已归一化到 0..1。 */
    interface TouchSink { void touch(int action, float x, float y); }

    private static final int PORT_VIDEO = 10920, PORT_MEDIA = 10921, PORT_CONTROL = 10922, PORT_PROBE = 10930;

    private final Route route;
    private final MirrorSession.Listener listener;
    private final String label;
    private final List<Closeable> resources = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "pxc-touch");
        thread.setDaemon(true);
        return thread;
    });
    private final CountDownLatch identified = new CountDownLatch(1), videoArrived = new CountDownLatch(1), mediaStarted = new CountDownLatch(1);
    private final Semaphore frameRequests = new Semaphore(0);

    private final android.content.Context context;
    private KeyPair keys;
    private String phoneId;
    private volatile String instrumentIdentity;
    private volatile String instrumentName = "";
    private volatile byte[] signedIdentity;
    private boolean reportedLearning;

    private volatile boolean closed;
    private volatile IOException failure;
    private volatile Socket video;
    private volatile TouchSink touchSink;
    private boolean videoPrefixSent;
    private volatile boolean pullSeen;
    private volatile boolean pushMode;
    private int framesSent;
    private final java.util.Map<Integer, Integer> seenCommands = new java.util.concurrent.ConcurrentHashMap<>();

    // 媒体协商结果（回给仪表的实际尺寸）
    private volatile int mediaWidth, mediaHeight, mediaFps = 30;
    private volatile boolean configured;

    // 触摸去抖：车机不发独立抬起码，静默 50ms 视为抬手
    private float touchX, touchY;
    private long lastTouchDownAt, lastTouchEventAt;
    private ScheduledFuture<?> touchRelease;

    PxcConnection(android.content.Context context, Route route, MirrorSession.Listener listener) {
        this.context = context;
        this.route = route;
        this.listener = listener;
        this.label = route.name();
        this.mediaWidth = 480;
        this.mediaHeight = 640;
    }

    void touchSink(TouchSink sink) { touchSink = sink; }

    int mediaWidth() { return mediaWidth; }
    int mediaHeight() { return mediaHeight; }
    int mediaFps() { return mediaFps; }

    /** true = 没收到拉帧请求，正在主动推送。 */
    boolean pushing() { return pushMode; }

    private <T extends Closeable> T track(T c) throws IOException {
        resources.add(c);
        if (closed) { c.close(); throw new IOException("会话已停止"); }
        return c;
    }

    // ------------------------------------------------------------ 连接

    void start() throws Exception {
        loadIdentity();
        // 三个监听必须先就绪，再向仪表宣告本机
        for (int port : new int[]{PORT_CONTROL, PORT_MEDIA, PORT_VIDEO}) {
            ServerSocket server = track(new ServerSocket());
            server.setReuseAddress(true);
            try {
                server.bind(new InetSocketAddress(route.local(), port));
            } catch (BindException e) {
                throw new IOException("TCP " + port + " 被占用，请退出官方投屏 App 后重试", e);
            }
            threads.execute(() -> accept(server, port));
        }
        listener.stats(label + " · 正在协商投屏会话");
        probe();
        listener.log(label + " 仪表同意投屏，等待它回连 10920/10921/10922");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!closed && failure == null && (identified.getCount() != 0 || videoArrived.getCount() != 0 || mediaStarted.getCount() != 0)) {
            if (System.nanoTime() >= deadline)
                throw new SocketTimeoutException("会话未就绪：请确认仪表停在「手机互联」页面、官方投屏已退出");
            Thread.sleep(50);
        }
        check();
        listener.log(label + " 投屏会话就绪：" + mediaWidth + "×" + mediaHeight + "@" + mediaFps);
    }

    /** 向仪表 10930 探测；仪表可能比我们晚就绪，失败重试 3 次。 */
    private void probe() throws Exception {
        String payload = new JSONObject()
                .put("phoneType", "Android")
                .put("packageName", context.getPackageName())
                .toString();
        Exception last = null;
        for (int attempt = 1; attempt <= 3 && !closed; attempt++) {
            try (Socket s = outbound(PORT_PROBE)) {
                s.getOutputStream().write(PxcProtocol.message(0x70000010, payload));
                PxcProtocol.Message reply = PxcProtocol.read(s.getInputStream(), true);
                String text = new String(reply.payload(), StandardCharsets.UTF_8);
                if (reply.command() != 0x70000011 || !json(reply).optBoolean("status"))
                    throw new IOException("仪表拒绝投屏探测（0x" + Integer.toHexString(reply.command()) + " " + text + "）");
                listener.log(label + " 探测#" + attempt + " 成功：" + text);
                return;
            } catch (Exception e) {
                last = e;
                listener.log(label + " 探测仪表 " + route.remote().getHostAddress() + ":" + PORT_PROBE
                        + " 第 " + attempt + " 次失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                if (attempt < 3) Thread.sleep(1000);
            }
        }
        throw last instanceof Exception ? last : new IOException("探测仪表失败");
    }

    /** 与本机身份绑定：RSA-1024 密钥与 phoneUUID 首次生成后固定，仪表据此认设备。 */
    private void loadIdentity() throws Exception {
        synchronized (PxcConnection.class) {
            android.content.SharedPreferences prefs = context.getSharedPreferences("pxc_identity", android.content.Context.MODE_PRIVATE);
            String pub = prefs.getString("public", null), priv = prefs.getString("private", null);
            if (pub != null && priv != null) {
                KeyFactory f = KeyFactory.getInstance("RSA");
                keys = new KeyPair(f.generatePublic(new X509EncodedKeySpec(Base64.decode(pub, Base64.NO_WRAP))),
                        f.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(priv, Base64.NO_WRAP))));
            } else {
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(1024);
                keys = g.generateKeyPair();
            }
            phoneId = prefs.getString("phone_id", null);
            if (phoneId == null) phoneId = UUID.randomUUID().toString();
            if (!prefs.edit().putString("public", Base64.encodeToString(keys.getPublic().getEncoded(), Base64.NO_WRAP))
                    .putString("private", Base64.encodeToString(keys.getPrivate().getEncoded(), Base64.NO_WRAP))
                    .putString("phone_id", phoneId).commit())
                throw new IOException("无法保存本机投屏身份");
        }
    }

    private Socket outbound(int port) throws IOException {
        try {
            return outbound(port, true);
        } catch (IOException first) {
            listener.log(label + " 首次连接失败（" + first.getMessage() + "），改用不绑定源地址重试一次");
            return outbound(port, false);
        }
    }

    private Socket outbound(int port, boolean bindLocal) throws IOException {
        Socket s = track(new Socket());
        Network network = route.network();
        if (network != null) {
            try {
                network.bindSocket(s);
            } catch (Exception e) {
                // 部分机型（OPPO/ColorOS 常见，或开着 VPN 时）会拒绝把 socket 强绑到 Wi-Fi 网络，
                // 返回 EPERM。这里不能当成致命错误：下面仍会把源地址绑到 Wi-Fi 的 IPv4，
                // Linux 会按目的地址走该网卡，效果一样。
                listener.log(label + " 未能绑定到网络 " + network + "（" + e.getMessage() + "），改用系统默认路由");
            }
        }
        if (bindLocal) {
            try {
                // 源地址绑定到仪表所在网段的 IPv4：即使上面没绑成功，发往仪表的流量也会走对网卡。
                s.bind(new InetSocketAddress(route.local(), 0));
            } catch (IOException e) {
                listener.log(label + " 绑定源地址 " + route.local().getHostAddress() + " 失败：" + e.getMessage() + "，交给系统选路");
            }
        }
        s.connect(new InetSocketAddress(route.remote(), port), 3000);
        s.setSoTimeout(3000);
        return s;
    }

    private void accept(ServerSocket server, int port) {
        try {
            while (!closed) {
                Socket s = track(server.accept());
                if (!route.remote().equals(s.getInetAddress())) { s.close(); continue; }
                s.setTcpNoDelay(true);
                // 控制/媒体通道是长连接：读超时发生在半帧中间会让字节流错位，
                // 所以不设超时，连接结束只由 close() 或对端 RST 触发。
                s.setSoTimeout(0);
                if (port == PORT_VIDEO) {
                    if (video != null) { s.close(); continue; }
                    video = s;
                    videoArrived.countDown();
                    listener.log(label + " ★ 仪表已回连视频通道");
                    threads.execute(() -> videoReader(s));
                } else {
                    if (port == PORT_MEDIA) listener.log(label + " ★ 仪表已回连媒体通道");
                    threads.execute(() -> handle(s, port));
                }
            }
        } catch (Exception e) {
            fail(e);
        }
    }

    /**
     * 视频通道上的入站字节：不同厂商的仪表把「逐帧拉取」放在不同通道、不同格式上。
     * 已知两种：8 字节 0x72（极核风格）与配套帧头 114。其余一律 dump 出来供分析。
     */
    private void videoReader(Socket s) {
        try {
            InputStream in = s.getInputStream();
            byte[] head = new byte[8];
            while (!closed) {
                int first = in.read();
                if (first < 0) break;
                head[0] = (byte) first;
                PxcProtocol.exact(in, 7);
                java.nio.ByteBuffer body = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                int command = body.getShort(0) & 0xffff;
                long all = 0;
                for (byte b : head) all |= (b & 0xff);
                if ((first & 0xff) == 0x72 && all == 0x72) {
                    frameRequests.release();
                    markPull("视频通道 0x72");
                } else if (command == 114) {
                    frameRequests.release();
                    markPull("视频通道 114");
                } else {
                    listener.log(label + " 视频通道收到未知 " + preview(head));
                }
            }
        } catch (Exception e) {
            if (!closed) listener.log(label + " 视频通道读取结束：" + e.getMessage());
        }
        if (!closed) listener.log(label + " 视频通道已断开");
    }

    private void markPull(String source) {
        if (!pullSeen) {
            pullSeen = true;
            listener.log(label + " 首次收到拉帧请求（" + source + "）");
        }
    }

    /** 拉帧策略：先等 1.5 秒请求；等不到就改为主动推送（部分仪表只收不请求）。 */
    private void ensureSendMode() {
        if (pushMode || pullSeen) return;
        if (!awaitFrameRequest(1_500)) {
            pushMode = true;
            listener.log(label + " 未收到逐帧拉取请求，改为主动推送（不再逐帧等待）");
        }
    }

    private void handle(Socket s, int port) {
        try {
            if (port == PORT_MEDIA) { media(s); return; }
            listener.log(label + " ★ 仪表已回连控制通道");
            InputStream in = s.getInputStream();
            while (!closed) control(s, PxcProtocol.read(in, true));
        } catch (Exception e) {
            fail(e);
        }
    }

    // ------------------------------------------------------------ 控制面（10922）

    private void control(Socket s, PxcProtocol.Message m) throws Exception {
        int cmd = m.command();
        switch (cmd) {
            case 0x10010: clientInfo(s, m); return;
            case 0x10450: sendControl(s, cmd + 1, timePayload()); return;
            case 0x103e0: serialNumber(s, m); return;
            case 0x10200: nightMode(s, m); return;
            case 0x70000000: // 仪表心跳，保持与已验证会话相同的空应答。
                sendControl(s, 0x70000001, null);
                return;
            case 0x10000: case 0x20000: // 通道选择。
            case 0x10040: // 仪表能力。
            case 0x10690: // 链路状态。
                logCommand("控制", cmd, m.payload());
                sendControl(s, cmd + 1, null);
                return;
            case 0x104a0: // 此仪表上报辅助端口与凭据，投屏仅需确认收到。
                logCommand("控制", cmd, m.payload(), false);
                sendControl(s, cmd + 1, null);
                return;
            // 只收不回：这些是仪表对上一轮的应答/通知，回复会形成往返循环。
            case 0x0: case 0x20021: case 0x20031: case 0x204c1: case 0x20491:
            case 0x20051: case 0x20591: case 0x205a1: case 0x70000001: case 0x80000010:
                return;
            default:
                // 未知命令一律回 +1；前两次把内容 dump 出来，方便对比仪表到底要什么。
                logCommand("控制", cmd, m.payload());
                sendControl(s, cmd + 1, null);
        }
    }

    private void clientInfo(Socket s, PxcProtocol.Message m) throws Exception {
        JSONObject info = json(m);
        String name = info.optString("HUName", info.optString("huName", "-"));
        String huid = info.optString("HUID", info.optString("huid", ""));
        if (huid.isEmpty()) throw new IOException("仪表自报身份缺少 HUID");
        instrumentIdentity = huid;
        instrumentName = name;
        sendControl(s, m.command() + 1, phoneInfo(huid));
        identified.countDown();
        listener.log(label + " 仪表型号=" + name + " HUID=" + huid
                + " channel=" + info.optString("channel", "-") + " flavor=" + info.optString("flavor", "-")
                + "，已回应本机 RSA 身份");
    }

    /** SN 校验：先回 +1 空应答，再主动下发 0x201c0 结果。 */
    private void serialNumber(Socket s, PxcProtocol.Message m) throws Exception {
        String sn = json(m).optString("sn");
        listener.log(label + " SN 校验：" + new String(m.payload(), StandardCharsets.UTF_8));
        sendControl(s, m.command() + 1, null);
        sendControl(s, 0x201c0, new JSONObject().put("isOk", true).put("errCode", 0)
                .put("errMsg", "").put("id", sn).put("client_set", "easy_conn").toString());
        listener.log(label + " → SN 校验通过");
    }

    /** NWZ 等带触摸的本田车机上报日夜模式；Android 侧只记录。 */
    private void nightMode(Socket s, PxcProtocol.Message m) throws Exception {
        JSONObject object = json(m);
        if (object.has("night")) listener.log(label + " 仪表切换为" + (object.optBoolean("night") ? "夜间" : "白天") + "外观");
        sendControl(s, m.command() + 1, null);
    }

    private String timePayload() throws Exception {
        long time = System.currentTimeMillis();
        return new JSONObject().put("time", time).put("currentTime", time + TimeZone.getDefault().getOffset(time))
                .put("currentTimeZone", TimeZone.getDefault().getID()).toString();
    }

    private void sendControl(Socket s, int command, String json) throws IOException {
        synchronized (s) {
            s.getOutputStream().write(PxcProtocol.message(command, json));
            s.getOutputStream().flush();
        }
    }

    private static JSONObject json(PxcProtocol.Message m) throws Exception {
        return new JSONObject(new String(m.payload(), StandardCharsets.UTF_8));
    }

    private String phoneInfo(String huid) throws Exception {
        Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.ENCRYPT_MODE, keys.getPrivate());
        byte[] identity = huid.getBytes(StandardCharsets.UTF_8);
        if (identity.length > 117) throw new IOException("仪表身份长度异常");
        signedIdentity = rsa.doFinal(identity);
        return new JSONObject()
                .put("pxcVersion", "1.0.2")
                .put("phoneUUID", phoneId)
                .put("phoneBrand", Build.BRAND)
                .put("phoneModel", Build.MODEL)
                .put("phoneOsVersion", Integer.toString(Build.VERSION.SDK_INT))
                .put("phoneOs", "Android")
                .put("package", context.getPackageName())
                .put("versionCode", BuildConfig.VERSION_CODE)
                .put("token", 0)
                .put("pubkey", Base64.encodeToString(keys.getPublic().getEncoded(), Base64.NO_WRAP))
                .put("encryptedHUID", Base64.encodeToString(signedIdentity, Base64.NO_WRAP))
                .put("bluetoothName", "")
                .put("supportH264IFrame", true)
                .put("supportFunction", 0)
                .put("appVersionFingerPrint", "hondadash")
                .toString();
    }

    // ------------------------------------------------------------ 媒体面（10921）

    /**
     * 逐条对应 iOS PxcConnection.media()：
     * 16 采集配置 → 回 17；48 版本 → 回 49；64 心跳 → 回 65；96 扩展配置 → 回 97；
     * 112 开流 → 回 113；114 逐帧拉取 → 不回复，只放行一帧；32 触摸 → 转发。
     */
    private void media(Socket s) throws Exception {
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        s.setSoTimeout(0);
        while (!closed) {
            PxcProtocol.Auxiliary request = PxcProtocol.readAuxiliary(in);
            int command = request.command(), token = request.token();
            byte[] payload = request.payload();
            switch (command) {
                case 16: {
                    HondaMedia.Negotiated negotiated;
                    try {
                        negotiated = HondaMedia.parse(payload);
                    } catch (IllegalArgumentException e) {
                        throw new IOException(e.getMessage(), e);
                    }
                    if (configured && (negotiated.width() != mediaWidth || negotiated.height() != mediaHeight))
                        throw new IOException("仪表会话内媒体尺寸发生变化，请重新连接");
                    out.write(PxcProtocol.auxiliary(17, token, HondaMedia.response(negotiated)));
                    out.flush();
                    mediaWidth = negotiated.width();
                    mediaHeight = negotiated.height();
                    mediaFps = negotiated.fps();
                    configured = true;
                    listener.log(label + " 仪表要求 " + reported(payload) + "，帧率参考=" + negotiated.fps()
                            + "，编码字段=" + negotiated.encoder() + " → 回 17（" + mediaWidth + "×" + mediaHeight + "）");
                    break;
                }
                case 48:
                    out.write(PxcProtocol.auxiliary(49, token,
                            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(3).putInt(1).array()));
                    out.flush();
                    break;
                case 64:
                    out.write(PxcProtocol.auxiliary(65, token, null));
                    out.flush();
                    break;
                case 96:
                    out.write(PxcProtocol.auxiliary(97, token, "{\"state\":0}".getBytes(StandardCharsets.UTF_8)));
                    out.flush();
                    listener.log(label + " 扩展采集配置 " + payload.length + " 字节 → 回 97");
                    break;
                case 112:
                    if (!configured) throw new IOException("仪表在媒体配置前请求开流");
                    out.write(PxcProtocol.auxiliary(113, token, null));
                    out.flush();
                    mediaStarted.countDown();
                    listener.log(label + " 仪表要求开流，已回 113（等待逐帧拉画面）");
                    break;
                case 114:
                    frameRequests.release();
                    break;
                case 32:
                    logCommand("媒体", command, payload);
                    touch(payload);
                    break;
                default:
                    logCommand("媒体", command, payload);
            }
        }
    }

    private static String reported(byte[] payload) {
        if (payload.length < 4) return "?";
        int w = (payload[1] & 0xff) << 8 | (payload[0] & 0xff);
        int h = (payload[3] & 0xff) << 8 | (payload[2] & 0xff);
        return w + "×" + h;
    }

    /**
     * 仪表触摸：u16 action + u16 x + u16 y + …；action 1=按下，2/3=移动（车机不发独立抬起码）。
     * 与 iOS 端一致：100ms 内的重复按下只算一次，位置没变不重发，静默 50ms 视为抬手。
     */
    private void touch(byte[] payload) {
        TouchSink sink = touchSink;
        if (sink == null || payload.length < 6) return;
        ByteBuffer body = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int action = body.getShort() & 0xffff;
        int rawX = body.getShort() & 0xffff, rawY = body.getShort() & 0xffff;
        float x = Math.max(0f, Math.min(1f, rawX / (float) Math.max(1, mediaWidth)));
        float y = Math.max(0f, Math.min(1f, rawY / (float) Math.max(1, mediaHeight)));
        long now = SystemClock.elapsedRealtime();
        if (action == 1) {
            if (now - lastTouchDownAt > 100) {
                sink.touch(MotionEvent.ACTION_DOWN, x, y);
                touchX = x;
                touchY = y;
            }
            lastTouchDownAt = now;
        } else if (Math.abs(x - touchX) > 0.001f || Math.abs(y - touchY) > 0.001f) {
            sink.touch(MotionEvent.ACTION_MOVE, x, y);
            touchX = x;
            touchY = y;
        }
        lastTouchEventAt = now;
        if (touchRelease != null) touchRelease.cancel(false);
        touchRelease = scheduler.schedule(() -> {
            TouchSink active = touchSink;
            if (active != null && SystemClock.elapsedRealtime() - lastTouchEventAt >= 45)
                active.touch(MotionEvent.ACTION_UP, touchX, touchY);
        }, 50, TimeUnit.MILLISECONDS);
    }

    private void logCommand(String channel, int command, byte[] payload) {
        logCommand(channel, command, payload, true);
    }

    private void logCommand(String channel, int command, byte[] payload, boolean logPayload) {
        int count = seenCommands.merge(command * 2 + (channel.equals("媒体") ? 1 : 0), 1, Integer::sum);
        if (count > 2) return;
        String detail = logPayload ? preview(payload) : "（已省略报文内容）";
        listener.log(label + " " + channel + "命令 0x" + Integer.toHexString(command)
                + "（" + payload.length + " 字节）" + detail + (count == 2 ? " …此后同类不再记录" : ""));
    }

    /** 可读就按文本显示，否则按十六进制；最多 300 字符。 */
    private static String preview(byte[] payload) {
        if (payload == null || payload.length == 0) return "";
        try {
            String text = new String(payload, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
            boolean clean = text.chars().noneMatch(c -> c == 0xFFFD || (c < 0x20 && c != '\n' && c != '\r' && c != '\t'));
            if (clean && !text.isEmpty()) return "「" + (text.length() <= 300 ? text : text.substring(0, 300) + "…") + "」";
        } catch (Exception ignored) {
        }
        StringBuilder hex = new StringBuilder("hex=");
        for (int i = 0; i < Math.min(48, payload.length); i++) hex.append(String.format("%02x", payload[i]));
        if (payload.length > 48) hex.append("…");
        return hex.toString();
    }

    // ------------------------------------------------------------ 视频面（10920）

    /** 每帧都要等仪表在媒体通道拉取（114）后再发；第一帧前带 8 字节 0x00（NWF125 实测需要）。 */
    void sendFrame(byte[] annexB) throws IOException {
        check();
        Socket s = video;
        if (s == null) throw new IOException("视频通道未连接");
        if (annexB.length <= 4 || annexB.length > 8 * 1024 * 1024) throw new IOException("H.264 帧无效或过长");
        ensureSendMode();
        if (!pushMode && !awaitFrameRequest(10_000)) throw new IOException("等待仪表逐帧拉取画面超时");
        try {
            OutputStream out = s.getOutputStream();
            if (!videoPrefixSent) {
                out.write(new byte[8]);
                videoPrefixSent = true;
                listener.log(label + " 首帧已加 8 字节 0x00 前缀（NWF125 类仪表要求）");
            }
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
            out.write(annexB);
            out.flush();
        } catch (IOException e) {
            fail(e);
            throw e;
        }
        framesSent++;
        if (framesSent <= 5 || framesSent % 30 == 0)
            listener.log(label + " 第 " + framesSent + " 帧 " + annexB.length + " 字节已送" + (pushMode ? "（主动推送）" : ""));
        if (!reportedLearning) {
            // 只有真的出画了才学习尺寸：协商成功但没出画的比例可能是错的
            reportedLearning = true;
            listener.learned(mediaWidth, mediaHeight, instrumentIdentity == null ? "" : instrumentIdentity, instrumentName);
            listener.log(label + " 出画尺寸 " + mediaWidth + "×" + mediaHeight + " 已记录，下次连接优先使用");
        }
    }

    private boolean awaitFrameRequest(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (!closed && failure == null) {
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) return false;
            try {
                if (frameRequests.tryAcquire(Math.min(left, 200), TimeUnit.MILLISECONDS)) return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 生命周期

    void check() throws IOException {
        if (failure != null) throw failure;
        if (closed) throw new IOException("会话已停止");
    }

    private void fail(Exception e) {
        if (!closed) {
            failure = e instanceof IOException ? (IOException) e : new IOException(e);
            listener.log(label + " 会话失败：" + failure.getMessage());
            close();
        }
    }

    @Override public void close() {
        closed = true;
        for (Closeable c : resources) try { c.close(); } catch (IOException ignored) {}
        threads.shutdownNow();
        scheduler.shutdownNow();
    }
}
