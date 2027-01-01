package com.xgimi.dynamicengine;

import android.content.Context;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-dependency embedded HTTP/JSON LAN Web Remote on port 8765 so iPhones (Safari)
 * and desktop browsers can control LUMINAengine v2.0 by IP without an Android APK.
 */
public final class WebRemoteServer {
    private static final String TAG = "LuminaWebRemote";
    public static final int HTTP_PORT = 8765;
    private static final int MAX_HEADER_BYTES = 8192;
    private static final int MAX_BODY_BYTES = 4096;

    private static final Pattern PAT_CMD_ID = Pattern.compile("\"cmdId\"\\s*:\\s*(-?\\d+)");
    private static final Pattern PAT_VAL1 = Pattern.compile("\"val1\"\\s*:\\s*(-?\\d+)");
    private static final Pattern PAT_VAL2 = Pattern.compile("\"val2\"\\s*:\\s*(-?\\d+)");
    private static final Pattern PAT_VAL3 = Pattern.compile("\"val3\"\\s*:\\s*(-?\\d+)");

    private static volatile WebRemoteServer sInstance;

    public static synchronized void ensureStarted(Context context) {
        if (context == null) return;
        if (sInstance == null) {
            sInstance = new WebRemoteServer(context.getApplicationContext());
        }
        sInstance.startIfNeeded();
    }

    public static synchronized void stop() {
        if (sInstance != null) {
            sInstance.stopInternal();
        }
    }

    public static String getAccessUrl() {
        String ip = findLanIpv4();
        return (ip != null && !ip.isEmpty())
                ? ("http://" + ip + ":" + HTTP_PORT)
                : ("http://<IP-Projetor>:" + HTTP_PORT);
    }

    private final Context appCtx;
    private final ConfigStore configStore;
    private volatile boolean started;
    private volatile ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService workerPool;
    private byte[] cachedLogoBytes;
    private byte[] cachedIconBytes;

    private WebRemoteServer(Context appCtx) {
        this.appCtx = appCtx;
        this.configStore = new ConfigStore(appCtx);
    }

    private synchronized void startIfNeeded() {
        if (started && acceptThread != null && acceptThread.isAlive()) return;
        started = true;
        if (workerPool == null || workerPool.isShutdown()) {
            workerPool = Executors.newFixedThreadPool(8);
        }
        acceptThread = new Thread(this::acceptLoop, "LuminaWebAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private synchronized void stopInternal() {
        started = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (IOException ignored) {}
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
            acceptThread = null;
        }
        if (workerPool != null) {
            workerPool.shutdownNow();
            workerPool = null;
        }
    }

    private void acceptLoop() {
        while (started) {
            try (ServerSocket ss = new ServerSocket(HTTP_PORT)) {
                ss.setReuseAddress(true);
                serverSocket = ss;
                Log.i(TAG, "WebRemote listening on " + getAccessUrl());
                while (started && !ss.isClosed()) {
                    Socket client = ss.accept();
                    ExecutorService pool = workerPool;
                    if (pool != null && !pool.isShutdown()) {
                        pool.execute(() -> handleClient(client));
                    } else {
                        try { client.close(); } catch (IOException ignored) {}
                    }
                }
            } catch (Throwable t) {
                if (!started) break;
                Log.w(TAG, "WebRemote accept error: " + t.getMessage());
                try { Thread.sleep(1500L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            } finally {
                serverSocket = null;
            }
        }
    }

    private static boolean isAllowedLanAddress(InetAddress addr) {
        if (addr == null) return false;
        return addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(1500);
            OutputStream out = s.getOutputStream();
            if (!isAllowedLanAddress(s.getInetAddress())) {
                writeResponse(out, 403, "text/plain", "Forbidden".getBytes(StandardCharsets.UTF_8));
                return;
            }
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 2048);

            String reqLine = readLineCrlf(in, 1024);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) {
                writeResponse(out, 400, "text/plain", "Bad Request".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) path = path.substring(0, qIdx);

            int contentLength = 0;
            String contentType = "";
            String hostHdr = "";
            String originHdr = "";
            int headerBytes = 0;
            while (headerBytes < MAX_HEADER_BYTES) {
                String hdr = readLineCrlf(in, 2048);
                if (hdr == null || hdr.isEmpty()) break;
                headerBytes += hdr.length() + 2;
                int colon = hdr.indexOf(':');
                if (colon > 0) {
                    String name = hdr.substring(0, colon).trim().toLowerCase(Locale.US);
                    String val = hdr.substring(colon + 1).trim();
                    if ("content-length".equals(name)) {
                        try {
                            contentLength = Math.max(0, Math.min(MAX_BODY_BYTES, Integer.parseInt(val)));
                        } catch (NumberFormatException ignored) {}
                    } else if ("content-type".equals(name)) {
                        contentType = val.toLowerCase(Locale.US);
                    } else if ("host".equals(name)) {
                        hostHdr = val.toLowerCase(Locale.US);
                    } else if ("origin".equals(name)) {
                        originHdr = val.toLowerCase(Locale.US);
                    }
                }
            }

            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                writeResponse(out, 200, "text/html; charset=utf-8",
                        WEB_UI_HTML.getBytes(StandardCharsets.UTF_8));
            } else if ("GET".equals(method) && "/logo.jpg".equals(path)) {
                byte[] logo = loadRawDrawable(R.drawable.lumina_logo, true);
                if (logo != null) {
                    writeResponse(out, 200, "image/jpeg", logo, "Cache-Control: max-age=86400\r\n");
                } else {
                    writeResponse(out, 404, "text/plain", new byte[0]);
                }
            } else if ("GET".equals(method) && "/icon.png".equals(path)) {
                byte[] icon = loadRawDrawable(R.drawable.ic_launcher, false);
                if (icon != null) {
                    writeResponse(out, 200, "image/png", icon, "Cache-Control: max-age=86400\r\n");
                } else {
                    writeResponse(out, 404, "text/plain", new byte[0]);
                }
            } else if ("GET".equals(method) && "/api/state".equals(path)) {
                String json = buildCurrentStateJson();
                writeResponse(out, 200, "application/json; charset=utf-8",
                        json.getBytes(StandardCharsets.UTF_8), "Cache-Control: no-store\r\n");
            } else if ("POST".equals(method) && "/api/cmd".equals(path)) {
                if (!contentType.contains("application/json")
                        || (!originHdr.isEmpty() && !isSameOrigin(originHdr, hostHdr))) {
                    writeResponse(out, 403, "application/json; charset=utf-8",
                            "{\"ok\":false,\"err\":\"origin\"}".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                byte[] body = readFixedBytes(in, contentLength);
                String bodyStr = new String(body, StandardCharsets.UTF_8);
                BleProtocol.DecodedCommand cmd = parseCommandJson(bodyStr);
                if (cmd == null) {
                    writeResponse(out, 400, "application/json; charset=utf-8",
                            "{\"ok\":false}".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                BleRemoteServer.dispatchRemoteCommand(appCtx, configStore, cmd);
                String json = buildCurrentStateJson();
                writeResponse(out, 200, "application/json; charset=utf-8",
                        json.getBytes(StandardCharsets.UTF_8), "Cache-Control: no-store\r\n");
            } else {
                writeResponse(out, 404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    static boolean isSameOrigin(String originHdr, String hostHdr) {
        if (originHdr == null || originHdr.isEmpty() || hostHdr == null || hostHdr.isEmpty()) {
            return true;
        }
        String o = originHdr;
        int schemeIdx = o.indexOf("://");
        if (schemeIdx >= 0) o = o.substring(schemeIdx + 3);
        int slashIdx = o.indexOf('/');
        if (slashIdx >= 0) o = o.substring(0, slashIdx);
        return o.equalsIgnoreCase(hostHdr);
    }

    private String buildCurrentStateJson() {
        ConfigStore.Settings cfg = configStore.load();
        DynamicEngineService.TelemetrySnapshot snap = BleRemoteServer.resolveLiveOrIdleSnapshot(cfg);
        return buildStateJson(
                cfg,
                snap,
                DynamicEngineService.getLiveBypassState(),
                DynamicEngineService.isOverlayPanelOpen(),
                RemoteHotkeyService.isConnected()
        );
    }

    static BleProtocol.DecodedCommand parseCommandJson(String body) {
        if (body == null) return null;
        String trimmed = body.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null;
        Matcher mId = PAT_CMD_ID.matcher(trimmed);
        if (!mId.find()) return null;
        try {
            BleProtocol.DecodedCommand cmd = new BleProtocol.DecodedCommand();
            cmd.cmdId = Integer.parseInt(mId.group(1));
            Matcher m1 = PAT_VAL1.matcher(trimmed);
            Matcher m2 = PAT_VAL2.matcher(trimmed);
            Matcher m3 = PAT_VAL3.matcher(trimmed);
            cmd.val1 = m1.find() ? Integer.parseInt(m1.group(1)) : 0;
            cmd.val2 = m2.find() ? Integer.parseInt(m2.group(1)) : 0;
            cmd.val3 = m3.find() ? Integer.parseInt(m3.group(1)) : 0;
            return cmd;
        } catch (NumberFormatException nfe) {
            return null;
        }
    }

    static String buildStateJson(
            ConfigStore.Settings cfg,
            DynamicEngineService.TelemetrySnapshot snap,
            boolean liveBypass,
            boolean panelVisible,
            boolean hotkeyConnected
    ) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        sb.append("\"enabled\":").append(cfg.enabled);
        sb.append(",\"serviceRunning\":").append(snap.serviceRunning);
        sb.append(",\"bypassActive\":").append(liveBypass);
        sb.append(",\"isHdr\":").append(snap.isHdr);
        sb.append(",\"hdrFormat\":").append(snap.hdrFormat);
        sb.append(",\"hdrLabel\":\"").append(XgimiHardwareBridge.hdrFormatLabel(snap.hdrFormat)).append('"');
        sb.append(",\"hdrDyTone\":").append(snap.hdrDyTone);
        sb.append(",\"laserBlanked\":").append(snap.laserBlanked);
        sb.append(",\"fastCutActive\":").append(snap.fastCutActive);
        sb.append(",\"hudEnabled\":").append(cfg.hudEnabled);
        sb.append(",\"panelVisible\":").append(panelVisible);
        sb.append(",\"hotkeyConnected\":").append(hotkeyConnected);
        sb.append(",\"halDisplayReady\":").append(snap.halDisplayReady);
        sb.append(",\"halTvReady\":").append(snap.halTvReady);
        sb.append(",\"halLutReady\":").append(snap.halLutReady);
        sb.append(",\"vssOpen\":").append(snap.vssOpen);
        sb.append(",\"vssMonOut\":").append(snap.vssBackend != null && snap.vssBackend.contains("MON_OUT"));
        sb.append(",\"irisMode\":").append(cfg.irisMode);
        sb.append(",\"engineMode\":").append(cfg.engineMode);
        sb.append(",\"dimmingFloor\":").append(cfg.dimmingFloor);
        sb.append(",\"lensDispMode\":").append(snap.lensDispMode);
        sb.append(",\"shadowExpansion\":").append(cfg.shadowExpansion);
        sb.append(",\"simContrastToePct\":").append(cfg.simContrastToePct);
        sb.append(",\"subtitleMaskPct\":").append(cfg.subtitleMaskPct);
        sb.append(",\"fftbEnabled\":").append(cfg.fftbEnabled);
        sb.append(",\"fftbSensitivity\":").append(cfg.fftbSensitivity);
        sb.append(",\"fftbFadeMode\":").append(cfg.fftbFadeMode);
        sb.append(",\"fftbState\":\"").append(escapeJson(snap.fftbState)).append('"');
        sb.append(",\"laserCurveMode\":").append(cfg.laserCurveMode);
        sb.append(",\"trimR\":").append(cfg.lowLaserRedTrimPct);
        sb.append(",\"trimG\":").append(cfg.lowLaserGreenTrimPct);
        sb.append(",\"trimB\":").append(cfg.lowLaserBlueTrimPct);
        sb.append(",\"measuredPeakNits\":").append(cfg.measuredPeakNits);
        sb.append(",\"nativeContrastRatio\":").append(cfg.nativeContrastRatio);
        sb.append(",\"ansiContrastRatio\":").append(cfg.ansiContrastRatio);
        sb.append(",\"screenInches\":").append(cfg.screenInches);
        sb.append(",\"viewingDistanceCm\":").append(cfg.viewingDistanceCm);
        sb.append(",\"appliedLaser\":").append(snap.appliedLaser);
        sb.append(",\"ceilingLaser\":").append(snap.ceilingLaser);
        sb.append(",\"effectiveFloorLaser\":").append(snap.effectiveFloorLaser);
        sb.append(",\"targetOpticalRatio\":").append(String.format(Locale.US, "%.4f", snap.targetOpticalRatio));
        sb.append(",\"intraSceneScatterNits\":").append(String.format(Locale.US, "%.4f", snap.intraSceneScatterNits));
        sb.append(",\"linearAplPct\":").append(String.format(Locale.US, "%.2f", snap.linearAplPct));
        sb.append(",\"p90Pct\":").append(String.format(Locale.US, "%.1f", snap.p90Pct));
        sb.append(",\"p995Pct\":").append(String.format(Locale.US, "%.1f", snap.p995Pct));
        sb.append(",\"maxRgb\":").append(snap.maxRgb);
        sb.append(",\"lbTop\":").append(snap.letterboxTopRows);
        sb.append(",\"lbBot\":").append(snap.letterboxBottomRows);
        sb.append(",\"linearGain\":").append(String.format(Locale.US, "%.2f", snap.linearGain));
        sb.append(",\"effectiveMaxGain\":").append(String.format(Locale.US, "%.2f", snap.effectiveMaxGain));
        sb.append(",\"effectiveKnee\":").append(String.format(Locale.US, "%.3f", snap.effectiveKnee));
        sb.append(",\"loopLatencyMs\":").append(String.format(Locale.US, "%.1f", snap.loopLatencyMs));
        sb.append(",\"systemTempC\":").append(String.format(Locale.US, "%.1f", snap.systemTempC));
        sb.append(",\"tempUltraHigh\":").append(snap.tempUltraHigh);
        sb.append(",\"pictureMode\":").append(snap.pictureMode);
        int cr = (snap.hwCurrentRgb != null && snap.hwCurrentRgb.length >= 3) ? snap.hwCurrentRgb[0] : -1;
        int cg = (snap.hwCurrentRgb != null && snap.hwCurrentRgb.length >= 3) ? snap.hwCurrentRgb[1] : -1;
        int cb = (snap.hwCurrentRgb != null && snap.hwCurrentRgb.length >= 3) ? snap.hwCurrentRgb[2] : -1;
        sb.append(",\"hwR\":").append(cr).append(",\"hwG\":").append(cg).append(",\"hwB\":").append(cb);
        sb.append(",\"lut17\":[");
        for (int k = 0; k < BleProtocol.LUT_CURVE_POINTS; k++) {
            if (k > 0) sb.append(',');
            int v = (snap.lutCurve17 != null && k < snap.lutCurve17.length) ? snap.lutCurve17[k] : (k * 255);
            sb.append(v);
        }
        sb.append("]}");
        return sb.toString();
    }

    private synchronized byte[] loadRawDrawable(int resId, boolean isLogo) {
        byte[] cached = isLogo ? cachedLogoBytes : cachedIconBytes;
        if (cached != null) return cached;
        try (InputStream is = appCtx.getResources().openRawResource(resId)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(40960);
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            byte[] res = bos.toByteArray();
            if (isLogo) cachedLogoBytes = res; else cachedIconBytes = res;
            return res;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String findLanIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return null;
            String fallback = null;
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName() != null ? nif.getName().toLowerCase(Locale.US) : "";
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (name.startsWith("wlan") || name.startsWith("eth")) {
                            return host;
                        }
                        if (fallback == null) fallback = host;
                    }
                }
            }
            return fallback;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readLineCrlf(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int b;
        while (bos.size() < maxLen && (b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        if (bos.size() == 0) return "";
        return bos.toString("UTF-8");
    }

    private static byte[] readFixedBytes(InputStream in, int len) throws IOException {
        if (len <= 0) return new byte[0];
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(out, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return (off == len) ? out : java.util.Arrays.copyOf(out, off);
    }

    private static void writeResponse(OutputStream out, int code, String contentType, byte[] body) throws IOException {
        writeResponse(out, code, contentType, body, "");
    }

    private static void writeResponse(OutputStream out, int code, String contentType, byte[] body, String extraHeaders)
            throws IOException {
        String statusText = (code == 200) ? "OK"
                : (code == 400 ? "Bad Request"
                : (code == 403 ? "Forbidden" : "Not Found"));
        String headers = "HTTP/1.1 " + code + " " + statusText + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "X-Frame-Options: DENY\r\n"
                + "Connection: close\r\n"
                + extraHeaders
                + "\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final String WEB_UI_HTML = ""
            + "<!doctype html><html lang='pt'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover'>"
            + "<meta name='apple-mobile-web-app-capable' content='yes'>"
            + "<meta name='apple-mobile-web-app-title' content='LUMINAremote'>"
            + "<meta name='apple-mobile-web-app-status-bar-style' content='black-translucent'>"
            + "<meta name='theme-color' content='#000000'>"
            + "<link rel='apple-touch-icon' href='/icon.png'>"
            + "<title>LUMINAremote v2.1.1</title>"
            + "<style>"
            + ":root{--bg:#000;--card:#070a10;--elev:#0e1420;--brd:#1a2333;--cy:#22d3ee;--gr:#2dd4bf;--am:#fbbf24;--rd:#ff2e63;--bl:#60a5fa;--tx:#f1f5f9;--mu:#94a3b8}"
            + "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}"
            + "body{margin:0;background:var(--bg);color:var(--tx);font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;padding-bottom:28px}"
            + ".top{background:var(--card);padding:12px 14px;border-bottom:1px solid var(--brd)}"
            + ".row{display:flex;align-items:center;gap:8px}.grow{flex:1}"
            + ".brand{font-weight:800;font-size:17px;letter-spacing:.2px}.ver{color:var(--cy);font-family:monospace;font-size:12px;font-weight:700;margin-left:6px}"
            + ".langBtn{margin-left:auto;background:var(--elev);border:1px solid var(--cy);color:var(--cy);border-radius:9px;padding:3px 9px;font:700 11px monospace;cursor:pointer}"
            + ".pill{background:var(--elev);border:1px solid var(--brd);border-radius:12px;padding:4px 9px;font-size:11.5px;font-weight:700;display:flex;align-items:center;gap:6px}"
            + ".dot{width:8px;height:8px;border-radius:50%;background:var(--am)}"
            + ".badge{background:var(--elev);border:1px solid var(--brd);border-radius:8px;padding:4px 8px;font:700 11px monospace;color:var(--cy)}"
            + ".btn{background:var(--elev);border:1px solid var(--brd);color:var(--tx);border-radius:10px;padding:9px 6px;font-size:12px;font-weight:600;text-align:center;cursor:pointer;width:100%}"
            + ".btn.on{background:rgba(34,211,238,.14);border-color:var(--cy);color:var(--cy)}"
            + ".btn.gr{background:rgba(45,212,191,.15);border-color:var(--gr);color:var(--gr)}"
            + ".btn.am{background:rgba(251,191,36,.16);border-color:var(--am);color:var(--am)}"
            + ".btn.rd{background:rgba(255,46,99,.14);border-color:var(--rd);color:var(--rd)}"
            + ".heroLogo{margin:8px 0;background:#000;border:1px solid var(--brd);border-radius:12px;padding:4px 8px;text-align:center;position:relative;overflow:hidden}"
            + ".heroLogo::after{content:'';position:absolute;left:0;right:0;bottom:0;height:2px;background:linear-gradient(90deg,var(--cy),var(--bl),var(--rd))}"
            + ".heroLogo img{height:94px;width:100%;object-fit:contain;display:block}"
            + ".minis{display:grid;grid-template-columns:repeat(4,1fr);gap:6px}"
            + ".mini{background:#000;border:1px solid var(--brd);border-radius:10px;padding:5px 4px;text-align:center}"
            + ".mini small{display:block;color:var(--mu);font-size:10px}.mini b{font:700 12px monospace}"
            + ".tabs{display:grid;grid-template-columns:repeat(3,1fr);background:var(--card);border-bottom:1px solid var(--brd);position:sticky;top:0;z-index:10}"
            + ".tab{padding:11px 4px;text-align:center;font-size:13px;font-weight:700;color:var(--mu);border-bottom:2px solid transparent;cursor:pointer}"
            + ".tab.act{color:var(--cy);background:rgba(34,211,238,.09);border-bottom-color:var(--cy)}"
            + ".wrap{padding:12px;max-width:560px;margin:0 auto}"
            + ".card{background:var(--card);border:1px solid var(--brd);border-radius:14px;padding:12px;margin-bottom:10px}"
            + ".hdr{display:flex;justify-content:space-between;align-items:center;font-size:13px;font-weight:700;margin-bottom:8px}"
            + ".mono{font:11.5px monospace;color:var(--mu)}"
            + ".grid3{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}"
            + ".grid4{display:grid;grid-template-columns:repeat(4,1fr);gap:5px}"
            + ".grid5{display:grid;grid-template-columns:repeat(5,1fr);gap:4px}"
            + ".grid6{display:grid;grid-template-columns:repeat(6,1fr);gap:4px}"
            + ".grid7{display:grid;grid-template-columns:repeat(7,1fr);gap:4px}"
            + ".grid2{display:grid;grid-template-columns:1fr 1fr;gap:8px}"
            + ".alert{background:rgba(255,46,99,.14);border:1px solid var(--rd);color:#fecdd3;border-radius:12px;padding:9px 11px;font-size:12px;font-weight:600;margin-bottom:10px;display:none}"
            + ".barTrack{height:13px;background:#000;border:1px solid var(--brd);border-radius:8px;overflow:hidden;margin:6px 0}"
            + ".barFill{height:100%;background:linear-gradient(90deg,var(--cy),var(--rd));width:100%;transition:width .15s}"
            + "canvas{width:100%;height:175px;background:#000;border:1px solid var(--brd);border-radius:10px;display:block}"
            + ".calRow{display:flex;align-items:center;gap:6px;padding:7px 0;border-bottom:1px solid var(--brd)}.calRow:last-child{border-bottom:none}"
            + ".calLbl{flex:1}.calLbl b{display:block;font-size:13px}.calLbl small{color:var(--mu);font-size:11px}"
            + ".calStep{width:44px!important;padding:8px 0;font-family:monospace}.calVal{width:84px!important;font-family:monospace}"
            + ".slRow{display:flex;align-items:center;gap:8px;margin-top:6px}.slRow input{flex:1}"
            + "</style></head><body>"
            + "<div class='top'>"
            + "  <div class='row' style='margin-bottom:6px'><span class='brand'>LUMINAremote</span><span class='ver'>v2.1.1 • Wi-Fi</span><button id='bLang' class='langBtn' onclick='togLang()'>PT / EN</button></div>"
            + "  <div class='row'>"
            + "    <div class='pill grow'><span id='dot' class='dot'></span><span id='conn'>A ligar...</span></div>"
            + "    <span id='sig' class='badge'>SDR</span><span id='tap' class='badge'>IDLE</span>"
            + "  </div>"
            + "  <div class='grid2' style='margin-top:8px'>"
            + "    <button id='bEng' class='btn rd' onclick='togEng()'>ENGINE: OFF</button>"
            + "    <button id='bByp' class='btn' onclick='togByp()'>BYPASS A/B: ATIVO</button>"
            + "  </div>"
            + "  <div class='heroLogo'><img src='/logo.jpg' alt='LUMINAengine'></div>"
            + "  <div class='minis'>"
            + "    <div class='mini'><small id='mlLas'>Laser</small><b id='mLas'>--</b></div>"
            + "    <div class='mini'><small id='mlNit'>Pico</small><b id='mNit'>--</b></div>"
            + "    <div class='mini'><small id='mlCr'>Contraste</small><b id='mCr'>--</b></div>"
            + "    <div class='mini'><small id='mlTmp'>Temp</small><b id='mTmp'>--</b></div>"
            + "  </div>"
            + "</div>"
            + "<div class='tabs'>"
            + "  <div id='tb0' class='tab act' onclick='selTab(0)'>1. Cinema</div>"
            + "  <div id='tb1' class='tab' onclick='selTab(1)'>2. Telemetria</div>"
            + "  <div id='tb2' class='tab' onclick='selTab(2)'>3. Calibração</div>"
            + "</div>"
            + "<div class='wrap'>"
            + "  <div id='alertBox' class='alert'></div>"
            + "  <div id='t0'>"
            + "    <div class='card'><div class='hdr'><span id='hIris'>Íris Física (Manual)</span><span id='irisSum' class='mono'></span></div><div id='irisGrid' class='grid3'></div></div>"
            + "    <div class='card'>"
            + "      <div class='hdr'><span id='hMode'>Modo de Motor</span><span id='modeSum' class='mono'></span></div><div id='modeGrid' class='grid5' style='margin-bottom:10px'></div>"
            + "      <div class='hdr'><span id='hFloor'>Piso Mínimo (Floor)</span><span id='floorVal' class='mono'></span></div><div id='floorGrid' class='grid7'></div><div id='floorAuto' class='mono'></div>"
            + "    </div>"
            + "    <div class='card'>"
            + "      <div class='hdr'><span id='hSh'>Shadow Detail</span></div><div id='shGrid' class='grid4' style='margin-bottom:10px'></div>"
            + "      <div class='hdr'><span id='hToe'>Dark-Toe Pull (Contraste Simultâneo)</span><span id='toeVal' class='mono'></span></div><div id='toeGrid' class='grid7' style='margin-bottom:10px'></div>"
            + "      <div class='hdr'><span id='hSub'>Máscara Inferior de Legendas</span></div><div id='subGrid' class='grid6'></div>"
            + "    </div>"
            + "    <div class='card'>"
            + "      <div class='hdr'><span id='hFftb'>FFTB Total Blackout</span><button id='bFftb' class='btn' style='width:76px' onclick='togFftb()'>ON</button></div>"
            + "      <div id='hFs' class='mono' style='margin:6px 0 4px'>Sensibilidade</div><div id='fsGrid' class='grid4'></div>"
            + "      <div id='hFf' class='mono' style='margin:8px 0 4px'>Transição (Fade)</div><div id='ffGrid' class='grid4'></div>"
            + "    </div>"
            + "    <div class='card'><div class='hdr'><span id='hOsd'>Overlays no Ecrã do Projetor</span></div><div class='grid2'><button id='bHud' class='btn' onclick='togHud()'>HUD na Tela</button><button id='bQt' class='btn' onclick='cmd(13,0,0,0)'>Quick-Tune Tela</button></div></div>"
            + "  </div>"
            + "  <div id='t1' style='display:none'>"
            + "    <div class='card'><div class='hdr'><span id='hLas'>Potência Laser em RAM</span><span id='tLas' class='mono'></span></div><div class='barTrack'><div id='lBar' class='barFill'></div></div><div class='row mono'><span id='tFlr' class='grow'></span><span id='tFftb' class='grow' style='text-align:center'></span><span id='tCeil' class='grow' style='text-align:right'></span></div></div>"
            + "    <div class='card'><div class='hdr'><span id='hLut'>Curva Hardware 256-pt LUT</span><span id='tLut' class='mono'></span></div><canvas id='lutC' width='480' height='220'></canvas><div id='tSamp' class='mono' style='text-align:center;margin-top:6px'></div></div>"
            + "    <div class='grid2' style='margin-bottom:10px'><div class='card' style='margin:0'><div id='hOpt' class='mono'>Saída & Preto Seq.</div><b id='tOpt' style='font:700 13px monospace'></b><div id='tSeq' class='mono' style='color:var(--gr)'></div></div><div class='card' style='margin:0'><div id='hAnsi' class='mono'>Intra-Cena (ANSI)</div><b id='tScat' style='font:700 13px monospace'></b><div id='tIntra' class='mono' style='color:var(--cy)'></div></div></div>"
            + "    <div class='card'><div class='hdr'><span id='hVss'>VSS, Díodos & Temperatura</span></div><div id='tScene' style='font:700 12px monospace'></div><div id='tCrop' class='mono' style='margin:4px 0 8px'></div><div id='tHw' style='font:700 12px monospace'></div><div id='tHal' class='mono' style='margin-top:4px'></div></div>"
            + "  </div>"
            + "  <div id='t2' style='display:none'>"
            + "    <div class='card'><div class='hdr'><span id='hCalSlot'>F-Stop a Calibrar</span></div><div id='calIris' class='grid3'></div></div>"
            + "    <div class='card'><div class='hdr'><span id='hCalHdr'>Colorímetro & Sala (Toca p/ editar)</span></div>"
            + "      <div class='calRow'><div class='calLbl'><b>Measured Peak White</b><small>50 .. 600 nits</small></div><button class='btn calStep' onclick='stepCal(-5,0,0)'>-5</button><button id='vNit' class='btn on calVal' onclick='askCal(0)'>--</button><button class='btn calStep' onclick='stepCal(5,0,0)'>+5</button></div>"
            + "      <div class='calRow'><div class='calLbl'><b>Native On/Off Contrast</b><small>1000 .. 20000 : 1</small></div><button class='btn calStep' onclick='stepCal(0,-250,0)'>-250</button><button id='vCr' class='btn on calVal' onclick='askCal(1)'>--</button><button class='btn calStep' onclick='stepCal(0,250,0)'>+250</button></div>"
            + "      <div class='calRow'><div class='calLbl'><b>ANSI Contrast</b><small>150 .. 1500 : 1</small></div><button class='btn calStep' onclick='stepCal(0,0,-25)'>-25</button><button id='vAnsi' class='btn on calVal' onclick='askCal(2)'>--</button><button class='btn calStep' onclick='stepCal(0,0,25)'>+25</button></div>"
            + "      <div class='calRow'><div class='calLbl'><b id='lScr'>Tamanho da Tela (16:9)</b><small id='fovLbl'>40 .. 250\"</small></div><button class='btn calStep' onclick='stepGeom(-5,0)'>-5</button><button id='vScr' class='btn on calVal' onclick='askGeom(0)'>--</button><button class='btn calStep' onclick='stepGeom(5,0)'>+5</button></div>"
            + "      <div class='calRow'><div class='calLbl'><b id='lDst'>Distância de Visionamento</b><small>1.00 .. 10.00 m</small></div><button class='btn calStep' onclick='stepGeom(0,-10)'>-10</button><button id='vDst' class='btn on calVal' onclick='askGeom(1)'>--</button><button class='btn calStep' onclick='stepGeom(0,10)'>+10</button></div>"
            + "      <button id='bRstIris' class='btn' style='margin-top:10px' onclick='cmd(17,0,0,0)'>Repor F-Stop para Fábrica</button>"
            + "    </div>"
            + "    <div class='card'><div class='hdr'><span id='hCv'>Curva Eletro-Ótica (< 18% Laser)</span></div><div id='cvGrid' class='grid3' style='margin-bottom:10px'></div>"
            + "      <div class='hdr'><span>Low-Laser RGB Trim</span><span id='trBlend' class='mono'></span></div>"
            + "      <div class='slRow'><b style='color:var(--rd);width:16px'>R</b><input id='sR' type='range' min='-20' max='20' ontouchstart='trBusy=1' onmousedown='trBusy=1' ontouchend='trBusy=0;sendTrim(1)' onmouseup='trBusy=0;sendTrim(1)' oninput='sendTrim(0)' onchange='sendTrim(1)'><span id='lR' class='mono' style='width:38px;text-align:right'>+0%</span></div>"
            + "      <div class='slRow'><b style='color:var(--gr);width:16px'>G</b><input id='sG' type='range' min='-20' max='20' ontouchstart='trBusy=1' onmousedown='trBusy=1' ontouchend='trBusy=0;sendTrim(1)' onmouseup='trBusy=0;sendTrim(1)' oninput='sendTrim(0)' onchange='sendTrim(1)'><span id='lG' class='mono' style='width:38px;text-align:right'>+0%</span></div>"
            + "      <div class='slRow'><b style='color:var(--cy);width:16px'>B</b><input id='sB' type='range' min='-20' max='20' ontouchstart='trBusy=1' onmousedown='trBusy=1' ontouchend='trBusy=0;sendTrim(1)' onmouseup='trBusy=0;sendTrim(1)' oninput='sendTrim(0)' onchange='sendTrim(1)'><span id='lB' class='mono' style='width:38px;text-align:right'>+0%</span></div>"
            + "      <button class='btn' style='margin-top:10px' onclick='cmd(15,0,0,0)'>Reset RGB Trim (0%)</button>"
            + "    </div>"
            + "  </div>"
            + "</div>"
            + "<script>"
            + "var st={},curTab=0,trBusy=0,trTm=null,lang=(localStorage.getItem('lumina_lang')||'pt'),IRIS=['f/2.0','f/3.0','f/4.0','f/5.5','f/7.0','Dynamic'],"
            + "MODE=['Auto','Auto+','Subtle','Cinema','Deep'],MODE_FULL=['Auto Native (0-Clip)','Auto+ (Dynamic Pop)','Manual Subtle (3.5x)','Manual Cinema (5x)','Manual Deep (7x)'],"
            + "FLOOR=[3,15,25,45,75,120,200],SH=['Off','Low','Med','High'],"
            + "TOE=[0,5,10,15,20,25,30],SUB=[0,10,14,18,22,25],FS=['Strict','Balanced','Video Black','Aggressive'],"
            + "FF=['Instant','Fast','Cinema','Slow'],CV=['Linear','Diode Soft','Diode Deep'];"
            + "var TR={pt:{t0:'1. Cinema',t1:'2. Telemetria',t2:'3. Calibração',mlLas:'Laser',mlNit:'Pico',mlCr:'Contraste',mlTmp:'Temp',"
            + "hIris:'Íris Física (Manual)',hMode:'Modo de Motor',hFloor:'Piso Mínimo (Floor)',hSh:'Shadow Detail (Separação de Sombra)',hToe:'Dark-Toe Pull (Contraste Simultâneo)',hSub:'Máscara Inferior de Legendas',"
            + "hFftb:'FFTB Total Blackout',hFs:'Sensibilidade de Preto',hFf:'Transição (Fade)',hOsd:'Overlays no Ecrã do Projetor',bQt:'Quick-Tune Tela',"
            + "hLas:'Potência Laser em RAM',hLut:'Curva Hardware 256-pt LUT',hOpt:'Saída & Preto Seq.',hAnsi:'Intra-Cena (ANSI)',hVss:'VSS, Díodos & Temperatura',"
            + "hCalSlot:'Selecionar F-Stop a Calibrar',hCalHdr:'Colorímetro & Sala (Toca p/ editar)',lScr:'Tamanho da Tela (16:9)',lDst:'Distância de Visionamento',"
            + "bRstIris:'Repor este F-Stop para Fábrica',hCv:'Curva Eletro-Ótica (< 18% Laser)',hud:'HUD na Tela: ',bypOn:'BYPASS: ORIGINAL',bypOff:'BYPASS A/B: ATIVO',"
            + "ceil:'Teto: ',blend:'Blend atual: ',diodes:'Díodos HW: ',disc:'Sem ligação',nVal:'Novo valor:',pScr:'Polegadas (40..250):',pDst:'Distância cm (100..1000):',"
            + "aTmp:'Temperatura do projetor muito elevada!',aDv:'Dolby Vision ativo (pipeline 3D-LUT próprio).'},"
            + "en:{t0:'1. Cinema',t1:'2. Telemetry',t2:'3. Calibration',mlLas:'Laser',mlNit:'Peak',mlCr:'Contrast',mlTmp:'Temp',"
            + "hIris:'Physical Iris (Manual)',hMode:'Engine Mode',hFloor:'Dimming Floor',hSh:'Shadow Detail (Shadow Separation)',hToe:'Dark-Toe Pull (Simultaneous Contrast)',hSub:'Bottom Subtitle Mask',"
            + "hFftb:'FFTB Total Blackout',hFs:'Black Sensitivity',hFf:'Transition (Fade)',hOsd:'Projector On-Screen Overlays',bQt:'Quick-Tune OSD',"
            + "hLas:'RAM Laser Power',hLut:'256-pt Hardware LUT Curve',hOpt:'Output & Seq. Black',hAnsi:'Intra-Scene (ANSI)',hVss:'VSS, Diodes & Temperature',"
            + "hCalSlot:'Select F-Stop to Calibrate',hCalHdr:'Colorimeter & Room (Tap to edit)',lScr:'Screen Size (16:9)',lDst:'Viewing Distance',"
            + "bRstIris:'Reset F-Stop to Factory Defaults',hCv:'Diode Electro-Optical Curve (< 18% Laser)',hud:'Screen HUD: ',bypOn:'BYPASS: ORIGINAL',bypOff:'BYPASS A/B: ACTIVE',"
            + "ceil:'Ceiling: ',blend:'Current blend: ',diodes:'HW Diodes: ',disc:'Disconnected',nVal:'New value:',pScr:'Inches (40..250):',pDst:'Distance cm (100..1000):',"
            + "aTmp:'Projector system temperature is very high!',aDv:'Dolby Vision active (proprietary 3D-LUT pipeline).'}};"
            + "function applyLang(){var d=TR[lang]||TR.pt;document.getElementById('bLang').textContent=(lang==='pt'?'EN ⇄ PT':'PT ⇄ EN');"
            + "['tb0','tb1','tb2'].forEach(function(id,k){document.getElementById(id).textContent=d['t'+k];});"
            + "['mlLas','mlNit','mlCr','mlTmp','hIris','hMode','hFloor','hSh','hToe','hSub','hFftb','hFs','hFf','hOsd','bQt','hLas','hLut','hOpt','hAnsi','hVss','hCalSlot','hCalHdr','lScr','lDst','bRstIris','hCv'].forEach(function(id){var el=document.getElementById(id);if(el&&d[id])el.textContent=d[id];});}"
            + "function togLang(){lang=(lang==='pt'?'en':'pt');localStorage.setItem('lumina_lang',lang);applyLang();render(st);}"
            + "function mk(id,arr,fn){var e=document.getElementById(id);e.innerHTML='';arr.forEach(function(t,i){var b=document.createElement('button');b.className='btn';b.textContent=t;b.onclick=function(){fn(i,t);};e.appendChild(b);});}"
            + "mk('irisGrid',IRIS,function(i){cmd(3,i,0,0);});mk('calIris',IRIS,function(i){cmd(3,i,0,0);});"
            + "mk('modeGrid',MODE,function(i){cmd(4,i,0,0);});mk('floorGrid',FLOOR.map(function(x){return ''+x;}),function(i){cmd(5,FLOOR[i],0,0);});"
            + "mk('shGrid',SH,function(i){cmd(7,i,0,0);});mk('toeGrid',TOE.map(function(x){return x+'%';}),function(i){cmd(19,TOE[i],0,0);});"
            + "mk('subGrid',SUB.map(function(x){return x+'%';}),function(i){cmd(8,SUB[i],0,0);});"
            + "mk('fsGrid',FS,function(i){cmd(10,i,0,0);});mk('ffGrid',FF,function(i){cmd(11,i,0,0);});mk('cvGrid',CV,function(i){cmd(14,i,0,0);});"
            + "function selTab(k){curTab=k;for(var i=0;i<3;i++){document.getElementById('t'+i).style.display=(i===k)?'block':'none';document.getElementById('tb'+i).className='tab'+(i===k?' act':'');}}"
            + "function cmd(id,v1,v2,v3){fetch('/api/cmd',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({cmdId:id,val1:v1,val2:v2,val3:v3})}).then(function(r){return r.json();}).then(render).catch(function(){});}"
            + "function togEng(){cmd(1,st.enabled?0:1,0,0);}function togByp(){cmd(2,st.bypassActive?0:1,1,0);}"
            + "function togFftb(){cmd(9,st.fftbEnabled?0:1,0,0);}function togHud(){cmd(12,st.hudEnabled?0:1,0,0);}"
            + "function sendCal(n,c,a){var cn=Math.max(50,Math.min(600,n)),cc=Math.max(1000,Math.min(20000,c)),ca=Math.max(150,Math.min(1500,Math.min(cc-100,a)));cmd(16,cn,cc,ca);}"
            + "function sendGeom(i,d){cmd(20,Math.max(40,Math.min(250,i)),Math.max(100,Math.min(1000,d)),0);}"
            + "function stepCal(dn,dc,da){sendCal((st.measuredPeakNits||170)+dn,(st.nativeContrastRatio||6000)+dc,(st.ansiContrastRatio||900)+da);}"
            + "function stepGeom(ds,dd){sendGeom((st.screenInches||119)+ds,(st.viewingDistanceCm||420)+dd);}"
            + "function askCal(k){var d=TR[lang]||TR.pt,cur=[st.measuredPeakNits,st.nativeContrastRatio,st.ansiContrastRatio][k],v=prompt(d.nVal,cur);if(v===null)return;var n=parseInt(v,10);if(isNaN(n))return;if(k===0)sendCal(n,st.nativeContrastRatio,st.ansiContrastRatio);if(k===1)sendCal(st.measuredPeakNits,n,st.ansiContrastRatio);if(k===2)sendCal(st.measuredPeakNits,st.nativeContrastRatio,n);}"
            + "function askGeom(k){var d=TR[lang]||TR.pt,cur=k===0?st.screenInches:st.viewingDistanceCm,v=prompt(k===0?d.pScr:d.pDst,cur);if(v===null)return;var n=parseInt(v,10);if(isNaN(n))return;if(k===0)sendGeom(n,st.viewingDistanceCm);else sendGeom(st.screenInches,n);}"
            + "function lowBlend(l){if(l<=0||l>=250)return 0;if(l<=60)return 1;if(l<=135)return 1-0.25*((l-60)/75);return 0.75*((250-l)/115);}"
            + "function sendTrim(imm){var r=+document.getElementById('sR').value,g=+document.getElementById('sG').value,b=+document.getElementById('sB').value;document.getElementById('lR').textContent=(r>=0?'+':'')+r+'%';document.getElementById('lG').textContent=(g>=0?'+':'')+g+'%';document.getElementById('lB').textContent=(b>=0?'+':'')+b+'%';if(trTm){clearTimeout(trTm);trTm=null;}if(imm){cmd(15,r,g,b);}else{trTm=setTimeout(function(){trTm=null;sendTrim(1);},95);}}"
            + "function setAct(id,idx){var ch=document.getElementById(id).children;for(var i=0;i<ch.length;i++)ch[i].className='btn'+(i===idx?' on':'');}"
            + "function fovDeg(ins,cm){var d=ins*0.0254,dm=Math.max(1,cm/100),w=d*(16/Math.sqrt(337)),h=d*(9/Math.sqrt(337));return (2*Math.atan(w/(2*dm))*180/Math.PI)*(2*Math.atan(h/(2*dm))*180/Math.PI);}"
            + "function drawLut(s){var c=document.getElementById('lutC'),ctx=c.getContext('2d'),w=c.width,h=c.height,p=12,pw=w-2*p,ph=h-2*p;ctx.clearRect(0,0,w,h);"
            + "ctx.strokeStyle='#182232';ctx.lineWidth=1;for(var g=1;g<=3;g++){var f=g*0.25;ctx.beginPath();ctx.moveTo(p,p+ph*(1-f));ctx.lineTo(p+pw,p+ph*(1-f));ctx.moveTo(p+pw*f,p);ctx.lineTo(p+pw*f,p+ph);ctx.stroke();}"
            + "ctx.setLineDash([6,6]);ctx.strokeStyle='#475569';ctx.beginPath();ctx.moveTo(p,p+ph);ctx.lineTo(p+pw,p);ctx.stroke();"
            + "var ky=p+ph*(1-(s.effectiveKnee||0.90));ctx.strokeStyle='#fbbf24';ctx.beginPath();ctx.moveTo(p,ky);ctx.lineTo(p+pw,ky);ctx.stroke();ctx.setLineDash([]);"
            + "ctx.fillStyle='#fbbf24';ctx.font='12px monospace';ctx.fillText('KNEE '+Math.round((s.effectiveKnee||0.90)*100)+'%',w-86,ky+14);"
            + "var pts=s.lut17||[];if(pts.length===17){var bl=lowBlend(s.appliedLaser||1000);"
            + "function dp(sc,col,lw){ctx.strokeStyle=col;ctx.lineWidth=lw;ctx.beginPath();for(var k=0;k<17;k++){var xn=k===16?1:(k*16/255),yn=Math.min(1,Math.max(0,(pts[k]*sc)/4095)),px=p+xn*pw,py=p+(1-yn)*ph;if(k===0)ctx.moveTo(px,py);else ctx.lineTo(px,py);}ctx.stroke();}"
            + "if((s.trimR||s.trimG||s.trimB)&&bl>=0.01){var gR=Math.max(0.5,1+(s.trimR/100)*bl),gG=Math.max(0.5,1+(s.trimG/100)*bl),gB=Math.max(0.5,1+(s.trimB/100)*bl),mG=Math.max(1,gR,gG,gB);dp(gR/mG,'rgba(255,46,99,.8)',1.8);dp(gG/mG,'rgba(45,212,191,.8)',1.8);dp(gB/mG,'rgba(96,165,250,.8)',1.8);}"
            + "dp(1,'#22d3ee',3);[0,1,4,8,16].forEach(function(k){var xn=k===16?1:(k*16/255),yn=pts[k]/4095;ctx.fillStyle='#22d3ee';ctx.beginPath();ctx.arc(p+xn*pw,p+(1-yn)*ph,3.2,0,6.283);ctx.fill();});}}"
            + "function render(s){var d=TR[lang]||TR.pt;if(!s||s.enabled===undefined)return;st=s;document.getElementById('dot').style.background='#2dd4bf';document.getElementById('conn').textContent='Wi-Fi LAN • Titan Noir';"
            + "var dtm=s.hdrDyTone>0?' • DTM ON':(s.hdrDyTone===0?' • DTM OFF':'');document.getElementById('sig').textContent=s.isHdr?((s.hdrLabel||'HDR10')+dtm):'SDR';document.getElementById('sig').style.color=s.isHdr?'var(--am)':'var(--cy)';"
            + "document.getElementById('tap').textContent=s.serviceRunning?(s.vssOpen?(s.vssMonOut?'MON_OUT':'MAIN'):'VSS WAIT'):'IDLE';"
            + "var be=document.getElementById('bEng');be.textContent=s.enabled?'ENGINE: ON':'ENGINE: OFF';be.className='btn '+(s.enabled?'gr':'rd');"
            + "var bb=document.getElementById('bByp');bb.textContent=s.bypassActive?d.bypOn:d.bypOff;bb.className='btn '+(s.bypassActive?'am':'');"
            + "var ceil=Math.max(100,s.ceilingLaser||1000),wEff=(s.measuredPeakNits||170)*(ceil/1000),opt=s.laserBlanked?0:Math.max(0.003,Math.min(1,s.targetOpticalRatio||1)),nits=s.laserBlanked?0:wEff*opt,seqB=s.laserBlanked?0:(wEff/Math.max(1,s.nativeContrastRatio||6000))*opt,seqCr=s.laserBlanked?1e9:(s.nativeContrastRatio||6000)/opt,intraB=s.laserBlanked?0:seqB+(s.intraSceneScatterNits||0),intraCr=(s.laserBlanked||intraB<=1e-7)?1e9:wEff/intraB;"
            + "document.getElementById('mLas').textContent=s.laserBlanked?'OFF (0)':(s.appliedLaser+'/'+ceil);"
            + "document.getElementById('mNit').textContent=nits.toFixed(1)+' n';"
            + "document.getElementById('mCr').textContent=s.laserBlanked?'∞:1':(seqCr>=10000?(seqCr/1000).toFixed(1)+'k:1':Math.round(seqCr)+':1');"
            + "var mt=document.getElementById('mTmp');mt.textContent=(s.systemTempC>=0)?(s.systemTempC.toFixed(0)+'°C'):'--';mt.style.color=s.tempUltraHigh?'var(--rd)':(s.systemTempC>=60?'var(--am)':'var(--tx)');"
            + "var al=[];if(s.tempUltraHigh)al.push(d.aTmp);if(s.hdrFormat===3)al.push(d.aDv);"
            + "var ab=document.getElementById('alertBox');if(al.length){ab.style.display='block';ab.textContent=al.join(' | ');}else{ab.style.display='none';}"
            + "document.getElementById('irisSum').textContent=s.measuredPeakNits+'n • '+s.nativeContrastRatio+':1 • '+s.ansiContrastRatio+' ANSI';"
            + "setAct('irisGrid',s.irisMode);setAct('calIris',s.irisMode);"
            + "var em=s.engineMode||0,isAuto=(em===0||em===1);setAct('modeGrid',em);document.getElementById('modeSum').textContent=MODE_FULL[em]||'Auto';"
            + "document.getElementById('floorGrid').style.display=isAuto?'none':'grid';"
            + "document.getElementById('floorAuto').style.display=isAuto?'block':'none';"
            + "if(isAuto){document.getElementById('floorVal').textContent='Auto '+s.effectiveFloorLaser+' / '+ceil;document.getElementById('floorAuto').textContent='Auto Bounds: Floor '+s.effectiveFloorLaser+'/'+ceil+' • Max '+(s.effectiveMaxGain||7.2).toFixed(1)+'x';}"
            + "else{var fl=s.dimmingFloor||25;document.getElementById('floorVal').textContent=fl+' / 1000';setAct('floorGrid',FLOOR.indexOf(fl));}"
            + "setAct('shGrid',s.shadowExpansion);setAct('toeGrid',TOE.indexOf(s.simContrastToePct));document.getElementById('toeVal').textContent=s.simContrastToePct+'%';"
            + "setAct('subGrid',SUB.indexOf(s.subtitleMaskPct));setAct('fsGrid',s.fftbSensitivity);setAct('ffGrid',s.fftbFadeMode);setAct('cvGrid',s.laserCurveMode);"
            + "var bf=document.getElementById('bFftb');bf.textContent=s.fftbEnabled?'ON':'OFF';bf.className='btn '+(s.fftbEnabled?'on':'');"
            + "var bh=document.getElementById('bHud');bh.textContent=d.hud+(s.hudEnabled?'ON':'OFF');bh.className='btn '+(s.hudEnabled?'on':'');"
            + "document.getElementById('tLas').textContent=s.laserBlanked?'BLANKED (0.0000 nits)':(s.appliedLaser+' / '+ceil+' (L='+(s.targetOpticalRatio||1).toFixed(3)+')'+(s.fastCutActive?' [CUT]':''));"
            + "document.getElementById('lBar').style.width=(s.laserBlanked?0:Math.max(1,Math.min(100,(s.appliedLaser*100/ceil))))+'%';"
            + "document.getElementById('tFlr').textContent='Floor: '+s.effectiveFloorLaser;document.getElementById('tFftb').textContent='FFTB: '+s.fftbState;document.getElementById('tCeil').textContent=d.ceil+ceil;"
            + "document.getElementById('tLut').textContent=s.linearGain.toFixed(2)+'x/'+s.effectiveMaxGain.toFixed(1)+'x • Knee '+Math.round(s.effectiveKnee*100)+'%';"
            + "drawLut(s);var p=s.lut17||[];if(p.length===17)document.getElementById('tSamp').textContent='[0]='+p[0]+' [16]='+p[1]+' [64]='+p[4]+' [128]='+p[8]+' [255]='+p[16];"
            + "document.getElementById('tOpt').textContent=nits.toFixed(1)+' n / '+seqB.toFixed(4)+' n';document.getElementById('tSeq').textContent=s.laserBlanked?'Seq: ∞:1 (FFTB)':'Seq: '+Math.round(seqCr)+':1';"
            + "document.getElementById('tScat').textContent='Scatter: +'+s.intraSceneScatterNits.toFixed(4)+' n';document.getElementById('tIntra').textContent=intraCr>=1e8?'Real: ∞:1':'Real: '+Math.round(intraCr)+':1';"
            + "document.getElementById('tScene').textContent='APL: '+s.linearAplPct+'%  P90: '+s.p90Pct+'%  P99.5: '+s.p995Pct+'%';"
            + "var cropTxt=s.lbBot>=8?('2.39:1 ('+s.lbBot+' rows)'):(s.lbBot>=5?('2.00:1 ('+s.lbBot+' rows)'):(s.lbBot>=2?('1.85:1 ('+s.lbBot+' rows)'):'16:9 Full'));"
            + "document.getElementById('tCrop').textContent='MaxRGB: '+s.maxRgb+'  Crop: '+cropTxt+'  Loop: '+s.loopLatencyMs+' ms';"
            + "document.getElementById('tHw').textContent=d.diodes+(s.hwR>=0?('R='+s.hwR+' G='+s.hwG+' B='+s.hwB):'--')+'  •  Temp: '+(s.systemTempC>=0?(s.systemTempC.toFixed(1)+'°C'):'--');"
            + "document.getElementById('tHal').textContent='Lens:'+(s.lensDispMode===2?'5seg':'3seg')+'  DM:'+(s.halDisplayReady?'OK':'--')+'  LUT:'+(s.halLutReady?'OK':'--')+'  VSS:'+(s.vssOpen?'OK':'--')+'  HK:'+(s.hotkeyConnected?'OK':'OFF')+'  PM:'+s.pictureMode;"
            + "document.getElementById('vNit').textContent=s.measuredPeakNits+' nits';document.getElementById('vCr').textContent=s.nativeContrastRatio+' : 1';document.getElementById('vAnsi').textContent=s.ansiContrastRatio+' : 1';"
            + "document.getElementById('vScr').textContent=s.screenInches+'\"';document.getElementById('vDst').textContent=(s.viewingDistanceCm/100).toFixed(2)+' m';"
            + "document.getElementById('fovLbl').textContent='FOV: '+Math.round(fovDeg(s.screenInches||119,s.viewingDistanceCm||420))+' deg²';"
            + "document.getElementById('trBlend').textContent=d.blend+Math.round(lowBlend(s.appliedLaser||1000)*100)+'%';"
            + "if(!trBusy){document.getElementById('sR').value=s.trimR;document.getElementById('sG').value=s.trimG;document.getElementById('sB').value=s.trimB;"
            + "document.getElementById('lR').textContent=(s.trimR>=0?'+':'')+s.trimR+'%';document.getElementById('lG').textContent=(s.trimG>=0?'+':'')+s.trimG+'%';document.getElementById('lB').textContent=(s.trimB>=0?'+':'')+s.trimB+'%';}}"
            + "function poll(){fetch('/api/state').then(function(r){return r.json();}).then(render).catch(function(){var d=TR[lang]||TR.pt;document.getElementById('dot').style.background='#ff2e63';document.getElementById('conn').textContent=d.disc;});}"
            + "applyLang();poll();setInterval(poll,350);"
            + "</script></body></html>";
}
