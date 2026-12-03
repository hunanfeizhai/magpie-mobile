package app.magpie.mobile;

import android.content.res.AssetManager;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Connects the native gateway through Android's active network and DNS resolver. */
final class LoopbackProxy implements Closeable {
    private static final String PLUGIN_FILE = "dsh-magpie-mobile-sync.tgz";
    private final AssetManager assets;
    private final ServerSocket listener = new ServerSocket();
    private final Set<Socket> sockets = new HashSet<>();
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final String password = UUID.randomUUID().toString();
    private final String authorization = "Basic " + Base64.getEncoder().encodeToString(bytes("magpie:" + password));

    LoopbackProxy(AssetManager assets) throws IOException {
        this.assets = assets;
        listener.bind(new InetSocketAddress("127.0.0.1", 0));
        workers.execute(this::accept);
    }

    String url() {
        return "http://magpie:" + password + "@127.0.0.1:" + listener.getLocalPort();
    }

    String pluginUrl() {
        return "http://127.0.0.1:" + listener.getLocalPort() + "/" + PLUGIN_FILE;
    }

    private void accept() {
        while (!listener.isClosed()) {
            try {
                Socket client = track(listener.accept());
                workers.execute(() -> serve(client));
            } catch (IOException | RejectedExecutionException e) {
                return;
            }
        }
    }

    private synchronized Socket track(Socket socket) throws IOException {
        if (listener.isClosed()) {
            socket.close();
            throw new IOException("代理已关闭");
        }
        sockets.add(socket);
        return socket;
    }

    private synchronized void release(Socket socket) {
        if (socket != null) {
            sockets.remove(socket);
            closeQuietly(socket);
        }
    }

    @Override public synchronized void close() {
        closeQuietly(listener);
        for (Socket socket : sockets) closeQuietly(socket);
        sockets.clear();
        workers.shutdownNow();
    }

    private static void closeQuietly(Closeable thing) {
        try { thing.close(); } catch (IOException ignored) { }
    }

    private void serve(Socket client) {
        Socket remote = null;
        boolean replying = false;
        try {
            client.setSoTimeout(15000);
            InputStream input = new BufferedInputStream(client.getInputStream());
            OutputStream output = client.getOutputStream();
            String[] first = line(input).split(" ", 3);
            if (first.length != 3) return;
            List<String> headers = headers(input);
            if ("GET".equals(first[0]) && ("/" + PLUGIN_FILE).equals(first[1])
                    && ("127.0.0.1:" + listener.getLocalPort()).equals(value(headers, "Host"))) {
                try (InputStream asset = assets.open(PLUGIN_FILE)) {
                    output.write(bytes("HTTP/1.1 200 OK\r\nContent-Type: application/gzip\r\n"
                            + "Cache-Control: no-store\r\nConnection: close\r\n\r\n"));
                    replying = true;
                    copy(asset, output, Long.MAX_VALUE);
                }
                return;
            }
            if (!authorization.equals(value(headers, "Proxy-Authorization"))) {
                output.write(bytes("HTTP/1.1 407 Proxy Authentication Required\r\n"
                        + "Proxy-Authenticate: Basic realm=\"Magpie\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                return;
            }
            boolean tunnel = "CONNECT".equals(first[0]);
            URI target = URI.create(tunnel ? "https://" + first[1] : first[1]);
            if (target.getHost() == null || target.getUserInfo() != null
                    || !(tunnel || "http".equalsIgnoreCase(target.getScheme()))) {
                output.write(bytes("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                return;
            }

            Proxy route = systemRoute(target);
            boolean viaHttpProxy = route.type() == Proxy.Type.HTTP;
            int port = target.getPort() > 0 ? target.getPort() : tunnel ? 443 : 80;
            InetSocketAddress address = viaHttpProxy ? (InetSocketAddress) route.address()
                    : InetSocketAddress.createUnresolved(target.getHost(), port);
            remote = connect(address, route);
            InputStream fromRemote = new BufferedInputStream(remote.getInputStream());
            OutputStream toRemote = remote.getOutputStream();

            if (tunnel) {
                if (viaHttpProxy) {
                    String authority = target.getRawAuthority();
                    toRemote.write(bytes("CONNECT " + authority + " HTTP/1.1\r\nHost: " + authority + "\r\n\r\n"));
                    remote.setSoTimeout(15000);
                    String status = line(fromRemote);
                    headers(fromRemote);
                    if (!status.matches("HTTP/1\\.[01] 2[0-9]{2}( .*)?")) throw new IOException("上游代理拒绝连接");
                    remote.setSoTimeout(0);
                }
                output.write(bytes("HTTP/1.1 200 Connection Established\r\n\r\n"));
                replying = true;
            } else {
                String path = target.getRawPath();
                if (path == null || path.isEmpty()) path = "/";
                if (target.getRawQuery() != null) path += "?" + target.getRawQuery();
                String requestTarget = viaHttpProxy ? target.getScheme() + "://" + target.getRawAuthority() + path : path;
                toRemote.write(bytes(first[0] + " " + requestTarget + " HTTP/1.1\r\n"));
                for (String header : headers) {
                    String name = name(header);
                    if (!name.regionMatches(true, 0, "Proxy-", 0, 6) && !name.equalsIgnoreCase("Connection")
                            && !name.equalsIgnoreCase("Host")) {
                        toRemote.write(bytes(header + "\r\n"));
                    }
                }
                toRemote.write(bytes("Host: " + target.getRawAuthority() + "\r\nConnection: close\r\n\r\n"));
            }
            client.setSoTimeout(0);
            Socket upstream = remote;
            workers.execute(() -> upload(input, upstream, headers, tunnel));
            replying = true;
            copy(fromRemote, output, Long.MAX_VALUE);
        } catch (IOException | IllegalArgumentException | RejectedExecutionException e) {
            if (!replying) {
                try {
                    client.getOutputStream().write(bytes("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                } catch (IOException ignored) { }
            }
        } finally {
            release(remote);
            release(client);
        }
    }

    private Proxy systemRoute(URI target) {
        ProxySelector selector = ProxySelector.getDefault();
        if (selector == null) return Proxy.NO_PROXY;
        List<Proxy> routes = selector.select(target);
        return routes == null || routes.isEmpty() ? Proxy.NO_PROXY : routes.get(0);
    }

    private Socket connect(InetSocketAddress target, Proxy route) throws IOException {
        if (route.type() == Proxy.Type.SOCKS) {
            return open(new Socket(route), target);
        }
        IOException failure = null;
        for (InetAddress ip : InetAddress.getAllByName(target.getHostString())) {
            try {
                return open(new Socket(Proxy.NO_PROXY), new InetSocketAddress(ip, target.getPort()));
            } catch (IOException e) {
                failure = e;
                if (listener.isClosed()) throw e;
            }
        }
        throw failure == null ? new IOException("无法解析上游地址") : failure;
    }

    private Socket open(Socket socket, InetSocketAddress address) throws IOException {
        track(socket);
        try {
            socket.connect(address, 5000);
            socket.setTcpNoDelay(true);
            return socket;
        } catch (IOException e) {
            release(socket);
            throw e;
        }
    }

    private static void upload(InputStream client, Socket remote, List<String> headers, boolean tunnel) {
        try {
            OutputStream out = remote.getOutputStream();
            if (tunnel) {
                copy(client, out, Long.MAX_VALUE);
                remote.shutdownOutput();
            } else if (value(headers, "Transfer-Encoding").toLowerCase(java.util.Locale.ROOT).contains("chunked")) {
                for (;;) {
                    String chunk = line(client);
                    long length = Long.parseLong(chunk.split(";", 2)[0].trim(), 16);
                    if (length < 0) throw new IOException("分块长度无效");
                    out.write(bytes(chunk + "\r\n"));
                    if (length == 0) {
                        for (String trailer : headers(client)) out.write(bytes(trailer + "\r\n"));
                        out.write(bytes("\r\n"));
                        break;
                    }
                    if (copy(client, out, length) != length || !line(client).isEmpty()) throw new EOFException();
                    out.write(bytes("\r\n"));
                }
            } else {
                String raw = value(headers, "Content-Length");
                long length = raw.isEmpty() ? 0 : Long.parseLong(raw);
                if (length < 0 || copy(client, out, length) != length) throw new EOFException();
            }
        } catch (IOException | IllegalArgumentException e) {
            closeQuietly(remote);
        }
    }

    private static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[16384];
        long sent = 0;
        while (sent < limit) {
            int count = in.read(buffer, 0, (int) Math.min(buffer.length, limit - sent));
            if (count == -1) break;
            out.write(buffer, 0, count);
            sent += count;
        }
        return sent;
    }

    private static List<String> headers(InputStream in) throws IOException {
        List<String> headers = new ArrayList<>();
        for (int total = 0; total < 131072;) {
            String line = line(in);
            if (line.isEmpty()) return headers;
            headers.add(line);
            total += line.length() + 2;
        }
        throw new IOException("HTTP 头过大");
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        while (buf.size() < 65536) {
            int b = in.read();
            if (b == -1) throw new EOFException();
            if (b == '\n') {
                String s = buf.toString("ISO-8859-1");
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            buf.write(b);
        }
        throw new IOException("HTTP 行过长");
    }

    private static String name(String header) {
        int colon = header.indexOf(':');
        return colon < 0 ? "" : header.substring(0, colon);
    }

    private static String value(List<String> headers, String key) {
        for (String header : headers) {
            if (name(header).equalsIgnoreCase(key)) return header.substring(key.length() + 1).trim();
        }
        return "";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
