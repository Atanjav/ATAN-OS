package org.atanos.controlcenter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Embedded ATAN LAN discovery and health service.
 * TLS protects LAN API traffic. Account operations are still governed by the
 * existing bearer-token and owner-role checks in the loopback Python API.
 */
public final class EmbeddedServerService extends Service {
    public static final int PORT = 18765;
    private static final String CHANNEL = "atan_embedded_server";
    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private ExecutorService workers;
    private final AtomicInteger activeClients = new AtomicInteger(0);
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener registrationListener;
    private volatile boolean nsdRegistered;
    private WifiManager.MulticastLock multicastLock;

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder.setContentTitle("ATAN Central Server")
                .setContentText("خادم ATAN الداخلي يعمل على المنفذ " + PORT)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setOngoing(true).build();
        startForeground(18765, notification);
        workers = new ThreadPoolExecutor(4, 8, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.AbortPolicy());
        running = true;
        workers.execute(this::serve);
    }

    private void serve() {
        try {
            SSLServerSocket socket = (SSLServerSocket) AtanTlsIdentity.serverContext(this)
                    .getServerSocketFactory().createServerSocket(PORT, 32);
            List<String> enabled = new ArrayList<>();
            for (String protocol : socket.getSupportedProtocols()) {
                if ("TLSv1.3".equals(protocol) || "TLSv1.2".equals(protocol)) enabled.add(protocol);
            }
            if (enabled.isEmpty()) throw new IllegalStateException("No supported secure TLS protocol");
            socket.setEnabledProtocols(enabled.toArray(new String[0]));
            serverSocket = socket;
            registerLanDiscovery();
            while (running) {
                Socket client = socket.accept();
                try {
                    workers.execute(() -> handle(client));
                } catch (RuntimeException rejected) {
                    try { client.close(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            if (running) android.util.Log.e("ATAN_SERVER", "Server stopped unexpectedly", e);
        } finally {
            serverSocket = null;
            running = false;
            stopSelf();
        }
    }

    private void handle(Socket socket) {
        activeClients.incrementAndGet();
        try (SSLSocket client = (SSLSocket) socket) {
            client.setSoTimeout(10000);
            client.startHandshake();
            BufferedInputStream input = new BufferedInputStream(client.getInputStream());
            ByteArrayOutputStream headerBytes = new ByteArrayOutputStream();
            int matched = 0;
            while (headerBytes.size() <= 8192) {
                int value = input.read();
                if (value < 0) return;
                headerBytes.write(value);
                if ((matched == 0 || matched == 2) && value == '\r') matched++;
                else if ((matched == 1 || matched == 3) && value == '\n') {
                    matched++;
                    if (matched == 4) break;
                } else matched = value == '\r' ? 1 : 0;
            }
            if (matched != 4 || headerBytes.size() > 8192) {
                writeError(client.getOutputStream(), 400, "bad_headers");
                return;
            }
            String header = new String(headerBytes.toByteArray(), StandardCharsets.US_ASCII);
            String[] lines = header.split("\r\n");
            if (lines.length == 0) return;
            String[] request = lines[0].split(" ");
            if (request.length < 3 || !"HTTP/1.1".equals(request[2]) && !"HTTP/1.0".equals(request[2])) {
                writeError(client.getOutputStream(), 400, "bad_request");
                return;
            }
            String method = request[0];
            String path = request[1].split("\\?", 2)[0];
            if ("GET".equals(method) && "/health".equals(path)) {
                String fingerprint = AtanTlsIdentity.fingerprint(this);
                String body = "{\"service\":\"ATAN Central Server\",\"status\":\"online\","
                        + "\"scope\":\"all-network-interfaces\",\"transport\":\"https\","
                        + "\"tls_fingerprint\":\"" + fingerprint + "\","
                        + "\"protocol_version\":1,\"discovery\":\"_atan-central._tcp\","
                        + "\"port\":" + PORT + ",\"addresses\":" + jsonAddresses()
                        + ",\"active_clients\":" + activeClients.get() + "}";
                writeJson(client.getOutputStream(), 200, body);
                return;
            }
            if (!path.startsWith("/api/")) {
                writeError(client.getOutputStream(), 404, "not_found");
                return;
            }
            int contentLength = 0;
            boolean contentLengthSeen = false;
            StringBuilder forwardedHeaders = new StringBuilder(lines[0]).append("\r\n");
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.isEmpty()) continue;
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                if ("Content-Length".equalsIgnoreCase(name)) {
                    if (contentLengthSeen) {
                        writeError(client.getOutputStream(), 400, "duplicate_content_length");
                        return;
                    }
                    contentLengthSeen = true;
                    try { contentLength = Integer.parseInt(value); }
                    catch (NumberFormatException badLength) {
                        writeError(client.getOutputStream(), 400, "bad_length");
                        return;
                    }
                }
                if ("Transfer-Encoding".equalsIgnoreCase(name)) {
                    writeError(client.getOutputStream(), 400, "transfer_encoding_not_supported");
                    return;
                }
                if (!"Connection".equalsIgnoreCase(name)
                        && !"Proxy-Connection".equalsIgnoreCase(name)
                        && !"X-Forwarded-For".equalsIgnoreCase(name)
                        && !"X-Forwarded-Proto".equalsIgnoreCase(name)) {
                    forwardedHeaders.append(line).append("\r\n");
                }
            }
            if (contentLength < 0 || contentLength > 16384) {
                writeError(client.getOutputStream(), 413, "unsupported_body");
                return;
            }
            byte[] body = new byte[contentLength];
            int offset = 0;
            while (offset < contentLength) {
                int count = input.read(body, offset, contentLength - offset);
                if (count < 0) { writeError(client.getOutputStream(), 400, "incomplete_body"); return; }
                offset += count;
            }
            forwardedHeaders.append("X-Forwarded-For: ")
                    .append(client.getInetAddress().getHostAddress()).append("\r\n");
            forwardedHeaders.append("X-Forwarded-Proto: https\r\n");
            forwardedHeaders.append("Connection: close\r\n\r\n");
            try (Socket upstream = new Socket()) {
                upstream.connect(new java.net.InetSocketAddress("127.0.0.1", 8765), 5000);
                upstream.setSoTimeout(15000);
                OutputStream upstreamOut = upstream.getOutputStream();
                upstreamOut.write(forwardedHeaders.toString().getBytes(StandardCharsets.US_ASCII));
                if (body.length > 0) upstreamOut.write(body);
                upstreamOut.flush();
                InputStream response = upstream.getInputStream();
                OutputStream clientOut = client.getOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = response.read(buffer)) != -1) {
                    clientOut.write(buffer, 0, count);
                }
                clientOut.flush();
            } catch (Exception upstreamError) {
                android.util.Log.w("ATAN_SERVER", "Local API proxy failed", upstreamError);
                writeError(client.getOutputStream(), 503, "local_api_unavailable");
            }
        } catch (Exception e) {
            android.util.Log.w("ATAN_SERVER", "TLS client request failed", e);
        } finally {
            activeClients.decrementAndGet();
        }
    }

    private void writeJson(OutputStream out, int code, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String response = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\nStrict-Transport-Security: max-age=31536000\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void writeError(OutputStream out, int code, String error) throws Exception {
        String body = "{\"error\":\"" + error + "\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String label = code == 404 ? "Not Found" : code == 413 ? "Payload Too Large"
                : code == 503 ? "Service Unavailable" : "Bad Request";
        String response = "HTTP/1.1 " + code + " " + label + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\nStrict-Transport-Security: max-age=31536000\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private void registerLanDiscovery() {
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null && multicastLock == null) {
                multicastLock = wifi.createMulticastLock("ATAN-Central-Discovery");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
            nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
            if (nsdManager == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("ATAN-Central");
            info.setServiceType("_atan-central._tcp.");
            info.setPort(PORT);
            info.setAttribute("protocol", "1");
            info.setAttribute("scope", "lan");
            registrationListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo serviceInfo) {
                    nsdRegistered = true;
                    android.util.Log.i("ATAN_SERVER", "LAN discovery registered: " + serviceInfo.getServiceName());
                }
                @Override public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    nsdRegistered = false;
                    android.util.Log.w("ATAN_SERVER", "LAN discovery registration failed: " + errorCode);
                }
                @Override public void onServiceUnregistered(NsdServiceInfo serviceInfo) {
                    nsdRegistered = false;
                }
                @Override public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    android.util.Log.w("ATAN_SERVER", "LAN discovery unregister failed: " + errorCode);
                }
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener);
        } catch (Exception e) {
            android.util.Log.w("ATAN_SERVER", "LAN discovery unavailable", e);
        }
    }

    private void unregisterLanDiscovery() {
        try {
            if (nsdManager != null && registrationListener != null && nsdRegistered) {
                nsdManager.unregisterService(registrationListener);
            }
        } catch (Exception e) {
            android.util.Log.w("ATAN_SERVER", "LAN discovery cleanup failed", e);
        } finally {
            nsdRegistered = false;
            registrationListener = null;
            if (multicastLock != null && multicastLock.isHeld()) {
                try { multicastLock.release(); } catch (Exception ignored) {}
            }
            multicastLock = null;
        }
    }

    private String jsonAddresses() {
        List<String> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface network : Collections.list(interfaces)) {
                if (!network.isUp() || network.isLoopback()) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
                    String value = address.getHostAddress();
                    if (value != null && !value.contains("%")) addresses.add(value);
                }
            }
        } catch (Exception e) {
            android.util.Log.w("ATAN_SERVER", "Could not enumerate network addresses", e);
        }
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < addresses.size(); i++) {
            if (i > 0) json.append(',');
            json.append('\"').append(addresses.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('\"');
        }
        return json.append(']').toString();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "ATAN Server",
                    NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        unregisterLanDiscovery();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        if (workers != null) workers.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}