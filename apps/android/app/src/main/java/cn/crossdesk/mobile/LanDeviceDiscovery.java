package cn.crossdesk.mobile;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * 局域网免外网自动发现（NSD `_crossdesk._tcp.` + UDP 52889 广播探测兜底）。
 * 仅在前台首页启动，离开首页或进入后台立即停止并释放 MulticastLock。
 */
final class LanDeviceDiscovery {
    static final String SERVICE_TYPE = "_crossdesk._tcp.";
    static final int DISCOVERY_UDP_PORT = 52889;
    static final String PROBE_PAYLOAD = "{\"crossdesk_discover\":1}";

    static final class LanPeer {
        final String hostName;
        final String platform;
        final String endpoint;
        final String fingerprintPrefix;
        final String deviceIdHash;
        final long seenAtMs;

        LanPeer(String hostName, String platform, String endpoint,
                String fingerprintPrefix, String deviceIdHash, long seenAtMs) {
            this.hostName = hostName == null ? "" : hostName;
            this.platform = platform == null ? "" : platform.toLowerCase(Locale.ROOT);
            this.endpoint = endpoint == null ? "" : endpoint;
            this.fingerprintPrefix = fingerprintPrefix == null ? "" : fingerprintPrefix.toLowerCase(Locale.ROOT);
            this.deviceIdHash = deviceIdHash == null ? "" : deviceIdHash.toLowerCase(Locale.ROOT);
            this.seenAtMs = seenAtMs;
        }

        String dedupeKey() {
            return !fingerprintPrefix.isEmpty() ? "fp:" + fingerprintPrefix : "ep:" + endpoint;
        }
    }

    private final Context context;
    private final NsdManager nsdManager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable onChanged;
    private final Map<String, LanPeer> peerMap = new LinkedHashMap<>();
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private final Map<String, String> serviceNameToKey = new HashMap<>();
    private Runnable resolveTimeoutRunnable;

    private WifiManager.MulticastLock multicastLock;
    private NsdManager.DiscoveryListener discoveryListener;
    private boolean running;
    private boolean resolving;
    private boolean scanning;
    private int generation;
    private ExecutorService udpExecutor;
    private volatile DatagramSocket activeProbeSocket;

    private final Runnable scanIdleRunnable;

    LanDeviceDiscovery(Context context, Runnable onChanged) {
        this.context = context.getApplicationContext();
        this.nsdManager = (NsdManager) this.context.getSystemService(Context.NSD_SERVICE);
        this.onChanged = onChanged;
        this.scanIdleRunnable = () -> {
            if (!running) return;
            scanning = false;
            this.onChanged.run();
        };
    }

    boolean isScanning() {
        return scanning;
    }

    List<LanPeer> peers() {
        List<LanPeer> result = new ArrayList<>(peerMap.values());
        result.sort(Comparator.comparing(p -> p.hostName.toLowerCase(Locale.ROOT)));
        return result;
    }

    LanPeer matchByDeviceId(String deviceId) {
        if (deviceId == null || !deviceId.matches("[0-9]{9}")) return null;
        String hash = sha256Prefix16(deviceId);
        if (hash.isEmpty()) return null;
        for (LanPeer peer : peerMap.values()) {
            if (hash.equals(peer.deviceIdHash)) return peer;
        }
        return null;
    }

    LanPeer matchRecent(JSONObject item) {
        if (item == null) return null;
        String id = item.optString("id");
        if (id.matches("[0-9]{9}")) {
            return matchByDeviceId(id);
        }
        if (id.contains(":")) {
            String fp = RecentConnections.fingerprint(item);
            if (fp.length() >= 16) {
                String prefix = fp.substring(0, 16).toLowerCase(Locale.ROOT);
                for (LanPeer peer : peerMap.values()) {
                    if (prefix.equals(peer.fingerprintPrefix)) return peer;
                }
            }
            for (LanPeer peer : peerMap.values()) {
                if (id.equalsIgnoreCase(peer.endpoint)) return peer;
            }
        }
        return null;
    }

    static String sha256Prefix16(String text) {
        if (text == null || text.isEmpty()) return "";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    void start() {
        if (running) return;
        running = true;
        scanning = true;
        int token = ++generation;
        acquireMulticastLock();
        startNsd(token);
        sendUdpProbe(token);
        main.removeCallbacks(scanIdleRunnable);
        main.postDelayed(scanIdleRunnable, 4000);
        onChanged.run();
    }

    void refresh() {
        if (!running) {
            start();
            return;
        }
        int token = ++generation;
        scanning = true;
        stopNsdOnly();
        resolveQueue.clear();
        cancelResolveTimeout();
        peerMap.clear();
        serviceNameToKey.clear();
        startNsd(token);
        sendUdpProbe(token);
        main.removeCallbacks(scanIdleRunnable);
        main.postDelayed(scanIdleRunnable, 4000);
        onChanged.run();
    }

    void stop() {
        if (!running) return;
        running = false;
        scanning = false;
        ++generation;
        main.removeCallbacks(scanIdleRunnable);
        cancelResolveTimeout();
        resolveQueue.clear();
        resolving = false;
        peerMap.clear();
        serviceNameToKey.clear();
        stopNsdOnly();
        closeProbeSocket();
        if (udpExecutor != null) {
            udpExecutor.shutdownNow();
            udpExecutor = null;
        }
        releaseMulticastLock();
    }

    private void cancelResolveTimeout() {
        if (resolveTimeoutRunnable != null) {
            main.removeCallbacks(resolveTimeoutRunnable);
            resolveTimeoutRunnable = null;
        }
    }

    private void acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
                if (wifi != null) {
                    multicastLock = wifi.createMulticastLock("CrossDeskLanDiscovery");
                    multicastLock.setReferenceCounted(false);
                }
            }
            if (multicastLock != null && !multicastLock.isHeld()) {
                multicastLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseMulticastLock() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void startNsd(int token) {
        if (nsdManager == null) return;
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String regType) {}
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                main.post(() -> {
                    if (generation == token && discoveryListener == this) discoveryListener = null;
                });
            }
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (serviceInfo == null) return;
                main.post(() -> {
                    if (!running || generation != token) return;
                    resolveQueue.addLast(serviceInfo);
                    drainResolveQueue(token);
                });
            }
            @Override public void onServiceLost(NsdServiceInfo serviceInfo) {
                if (serviceInfo == null) return;
                String name = serviceInfo.getServiceName();
                if (name == null) return;
                main.post(() -> {
                    if (!running || generation != token) return;
                    String key = serviceNameToKey.remove(name);
                    if (key != null && peerMap.remove(key) != null) {
                        onChanged.run();
                    }
                });
            }
        };
        discoveryListener = listener;
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception ignored) {
            discoveryListener = null;
        }
    }

    private void stopNsdOnly() {
        NsdManager.DiscoveryListener listener = discoveryListener;
        discoveryListener = null;
        if (listener != null && nsdManager != null) {
            try { nsdManager.stopServiceDiscovery(listener); } catch (Exception ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private void drainResolveQueue(int token) {
        if (!running || generation != token || resolving || nsdManager == null) return;
        NsdServiceInfo next = resolveQueue.pollFirst();
        if (next == null) return;
        resolving = true;
        cancelResolveTimeout();
        final Runnable timeoutTask = () -> {
            if (!running || generation != token || !resolving) return;
            resolving = false;
            resolveTimeoutRunnable = null;
            drainResolveQueue(token);
        };
        resolveTimeoutRunnable = timeoutTask;
        main.postDelayed(timeoutTask, 2500);
        try {
            nsdManager.resolveService(next, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                    main.post(() -> {
                        if (generation != token) return;
                        cancelResolveTimeout();
                        resolving = false;
                        drainResolveQueue(token);
                    });
                }

                @Override public void onServiceResolved(NsdServiceInfo resolved) {
                    main.post(() -> {
                        if (generation != token) return;
                        cancelResolveTimeout();
                        resolving = false;
                        if (running && resolved != null) {
                            handleResolvedNsd(resolved);
                        }
                        drainResolveQueue(token);
                    });
                }
            });
        } catch (Exception ignored) {
            cancelResolveTimeout();
            resolving = false;
            drainResolveQueue(token);
        }
    }

    @SuppressWarnings("deprecation")
    private void handleResolvedNsd(NsdServiceInfo info) {
        int port = info.getPort();
        if (port <= 0 || port > 65535) return;
        InetAddress host = null;
        if (Build.VERSION.SDK_INT >= 34) {
            List<InetAddress> addrs = info.getHostAddresses();
            for (InetAddress addr : addrs) {
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    host = addr;
                    break;
                }
            }
            if (host == null) {
                for (InetAddress addr : addrs) {
                    if (addr instanceof Inet6Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        host = addr;
                        break;
                    }
                }
            }
        }
        if (host == null) host = info.getHost();
        if (host == null || host.isLoopbackAddress() || host.isAnyLocalAddress() || host.isLinkLocalAddress()) return;
        String ip = host.getHostAddress();
        if (ip == null || ip.isEmpty()) return;
        int pct = ip.indexOf('%');
        if (pct > 0) ip = ip.substring(0, pct);
        String endpoint = NativeSession.directEndpoint(
                host instanceof Inet6Address ? "[" + ip + "]:" + port : ip + ":" + port);
        if (endpoint.isEmpty()) return;

        Map<String, String> txt = new HashMap<>();
        Map<String, byte[]> attrs = info.getAttributes();
        if (attrs != null) {
            for (Map.Entry<String, byte[]> entry : attrs.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    txt.put(entry.getKey().toLowerCase(Locale.ROOT),
                            new String(entry.getValue(), StandardCharsets.UTF_8));
                }
            }
        }
        String hostName = txt.getOrDefault("host", info.getServiceName());
        if (hostName == null || hostName.isEmpty()) hostName = ip;
        String plat = txt.getOrDefault("plat", "");
        String fp = txt.getOrDefault("fp", "");
        String didh = txt.getOrDefault("didh", "");
        LanPeer peer = new LanPeer(hostName, plat, endpoint, fp, didh, System.currentTimeMillis());
        if (info.getServiceName() != null) {
            serviceNameToKey.put(info.getServiceName(), peer.dedupeKey());
        }
        upsertPeer(peer);
    }

    private void sendUdpProbe(int token) {
        closeProbeSocket();
        if (udpExecutor == null) {
            udpExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "CrossDesk LAN discovery");
                t.setDaemon(true);
                return t;
            });
        }
        udpExecutor.execute(() -> {
            DatagramSocket socket = null;
            try {
                socket = new DatagramSocket();
                socket.setBroadcast(true);
                socket.setSoTimeout(350);
                activeProbeSocket = socket;
                byte[] query = PROBE_PAYLOAD.getBytes(StandardCharsets.UTF_8);
                List<InetAddress> targets = collectBroadcastTargets();
                for (InetAddress target : targets) {
                    if (!running || generation != token) return;
                    try {
                        socket.send(new DatagramPacket(query, query.length, target, DISCOVERY_UDP_PORT));
                    } catch (Exception ignored) {
                    }
                }
                long deadline = System.currentTimeMillis() + 2600;
                byte[] buf = new byte[1024];
                while (running && generation == token && System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        socket.receive(pkt);
                        String text = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                        JSONObject json = new JSONObject(text);
                        if (json.optInt("crossdesk_peer", 0) != 1) continue;
                        int port = json.optInt("port", 0);
                        if (port <= 0 || port > 65535) continue;
                        InetAddress sender = pkt.getAddress();
                        if (sender == null || sender.isLoopbackAddress() || sender.isAnyLocalAddress() || sender.isLinkLocalAddress()) continue;
                        String ip = sender.getHostAddress();
                        if (ip == null || ip.isEmpty()) continue;
                        int pct = ip.indexOf('%');
                        if (pct > 0) ip = ip.substring(0, pct);
                        String endpoint = NativeSession.directEndpoint(
                                sender instanceof Inet6Address ? "[" + ip + "]:" + port : ip + ":" + port);
                        if (endpoint.isEmpty()) continue;
                        String hostName = json.optString("host", ip);
                        String plat = json.optString("plat", "");
                        String fp = json.optString("fp", "");
                        String didh = json.optString("didh", "");
                        LanPeer peer = new LanPeer(hostName, plat, endpoint, fp, didh, System.currentTimeMillis());
                        main.post(() -> {
                            if (running && generation == token) upsertPeer(peer);
                        });
                    } catch (java.net.SocketTimeoutException ignored) {
                        // continue until deadline
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (activeProbeSocket == socket) activeProbeSocket = null;
                if (socket != null) socket.close();
            }
        });
    }

    private void closeProbeSocket() {
        DatagramSocket s = activeProbeSocket;
        activeProbeSocket = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static List<InetAddress> collectBroadcastTargets() {
        List<InetAddress> targets = new ArrayList<>();
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                for (NetworkInterface iface : Collections.list(interfaces)) {
                    if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) continue;
                    String name = iface.getName() == null ? "" : iface.getName().toLowerCase(Locale.ROOT);
                    if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp")) continue;
                    for (InterfaceAddress ia : iface.getInterfaceAddresses()) {
                        InetAddress bcast = ia.getBroadcast();
                        if (bcast != null && !targets.contains(bcast)) targets.add(bcast);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return targets;
    }

    private void upsertPeer(LanPeer next) {
        String key = next.dedupeKey();
        LanPeer existing = peerMap.get(key);
        if (existing != null
                && existing.endpoint.equals(next.endpoint)
                && existing.hostName.equals(next.hostName)
                && existing.platform.equals(next.platform)
                && existing.deviceIdHash.equals(next.deviceIdHash)) {
            return;
        }
        peerMap.put(key, next);
        onChanged.run();
    }
}
