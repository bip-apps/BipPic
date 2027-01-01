package app.bipconnect;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import javax.net.ssl.*;

/** Short-lived, owner-authorized setup transport. No credentials are persisted. */
public final class LanProvision {
    private LanProvision() {}
    private static final Pattern CODE = Pattern.compile(
        "biphome-lan:v1:([0-9]{1,3}(?:\\.[0-9]{1,3}){3}):([0-9]{1,5}):([0-9a-f]{64}):([0-9a-f]{64}):([0-9a-f]{48})");
    private static final int TIMEOUT = 4000;
    private static final int LOCAL_PORT = 8090;
    private static final int MAX_CONNECTIONS = 8;

    public static final class Target {
        public final String host;
        public final int port;
        public final String fingerprint;
        private final InetAddress address;
        private final String claim, webToken;
        // Package-private constructor for isolated JVM fixture testing.
        Target(InetAddress address, int port, String pin, String claim, String webToken) {
            this.address = address; this.host = address.getHostAddress(); this.port = port;
            this.fingerprint = pin; this.claim = claim; this.webToken = webToken;
        }
    }

    public static Target parse(String value) {
        if (value == null || value.length() > 320) throw new IllegalArgumentException("Invalid setup code");
        Matcher m = CODE.matcher(value.trim());
        if (!m.matches()) throw new IllegalArgumentException("Invalid setup code");
        String[] parts = m.group(1).split("\\.");
        byte[] ip = new byte[4];
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            n[i] = Integer.parseInt(parts[i]);
            if (n[i] > 255 || !Integer.toString(n[i]).equals(parts[i]))
                throw new IllegalArgumentException("Invalid private address");
            ip[i] = (byte)n[i];
        }
        if (!(n[0] == 10 || n[0] == 172 && n[1] >= 16 && n[1] <= 31 || n[0] == 192 && n[1] == 168))
            throw new IllegalArgumentException("Private LAN required");
        int port = Integer.parseInt(m.group(2));
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid port");
        try {
            return new Target(InetAddress.getByAddress(ip), port, m.group(3), m.group(4), m.group(5));
        } catch (UnknownHostException e) { throw new IllegalArgumentException("Invalid address", e); }
    }

    private static byte[] decode(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte)Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    private static SSLContext context(Target target) throws GeneralSecurityException {
        final byte[] expected = decode(target.fingerprint);
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(null, new TrustManager[]{new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                throw new CertificateException("Client trust is unsupported");
            }
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("No certificate");
                chain[0].checkValidity();
                try {
                    if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
                        throw new CertificateException("Unexpected certificate");
                } catch (GeneralSecurityException e) { throw new CertificateException("Certificate rejected", e); }
            }
        }}, new SecureRandom());
        return c;
    }

    private static SSLSocket connect(Target t, SSLContext ctx, Session owner) throws IOException {
        SSLSocket socket = (SSLSocket)ctx.getSocketFactory().createSocket();
        try {
            if (owner != null) owner.track(socket);
            socket.connect(new InetSocketAddress(t.address, t.port), TIMEOUT);
            socket.setSoTimeout(TIMEOUT);
            List<String> protocols = new ArrayList<>();
            for (String p : socket.getSupportedProtocols())
                if (p.equals("TLSv1.2") || p.equals("TLSv1.3")) protocols.add(p);
            socket.setEnabledProtocols(protocols.toArray(new String[0]));
            socket.startHandshake(); // Never send the claim or session before pin verification.
            return socket;
        } catch (IOException | RuntimeException e) {
            closeQuietly(socket);
            if (owner != null) owner.untrack(socket);
            throw e;
        }
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (b.size() < 80 && System.nanoTime() < end) {
            int ch = in.read();
            if (ch == '\n') return b.toString("US-ASCII");
            if (ch < 0) break;
            b.write(ch);
        }
        throw new IOException("Invalid pairing response");
    }

    private static void send(Socket s, String line) throws IOException {
        s.getOutputStream().write((line + "\n").getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();
    }

    public static Session openWizard(Target t) throws IOException, GeneralSecurityException {
        SSLContext ctx = context(t);
        // Bind local port first so an occupied port cannot burn a valid claim.
        ServerSocket local = new ServerSocket();
        try {
            local.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}), LOCAL_PORT), MAX_CONNECTIONS);
            String secret;
            try (SSLSocket tls = connect(t, ctx, null)) {
                send(tls, "CLAIM " + t.claim);
                String reply = line(tls.getInputStream());
                if (!reply.matches("OK [0-9a-f]{64}")) throw new IOException("Pairing refused");
                secret = reply.substring(3);
            }
            return new Session(t, ctx, local, secret);
        } catch (IOException | RuntimeException e) {
            closeQuietly(local);
            throw e;
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) {}
    }

    public static final class Session implements AutoCloseable {
        private final Target target;
        private final SSLContext context;
        private final ServerSocket local;
        private String session, setupUrl;
        private boolean closed;
        private final Set<Socket> sockets = new HashSet<>();
        private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);
        private final ExecutorService workers = Executors.newFixedThreadPool(MAX_CONNECTIONS, r -> {
            Thread t = new Thread(r, "Bip setup tunnel"); t.setDaemon(true); return t;
        });
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Bip setup expiry"); t.setDaemon(true); return t;
        });

        Session(Target target, SSLContext context, ServerSocket local, String session) {
            this.target=target; this.context=context; this.local=local; this.session=session;
            setupUrl = "http://127.0.0.1:" + LOCAL_PORT + "/setup?token=" + target.webToken;
            Thread accept = new Thread(this::accept, "Bip setup listener");
            accept.setDaemon(true);
            timer.schedule(this::close, 30, TimeUnit.MINUTES);
            accept.start();
        }

        public synchronized String takeSetupUrl() {
            if (closed || setupUrl == null) throw new IllegalStateException("Setup URL unavailable");
            String url=setupUrl; setupUrl=null; return url;
        }

        public synchronized String homeUrl() {
            if (closed) throw new IllegalStateException("Connection closed");
            return "http://127.0.0.1:" + LOCAL_PORT + "/";
        }

        private synchronized boolean isClosed() { return closed; }

        private synchronized void track(Socket s) throws IOException {
            if (closed) { closeQuietly(s); throw new IOException("Connection closed"); }
            sockets.add(s);
        }
        private synchronized void untrack(Socket s) { sockets.remove(s); }

        private void accept() {
            try {
                while (!isClosed()) {
                    Socket s = local.accept();
                    if (!slots.tryAcquire()) { closeQuietly(s); continue; }
                    try {
                        track(s);
                        workers.execute(() -> forward(s));
                    } catch (IOException | RejectedExecutionException e) {
                        closeQuietly(s); untrack(s); slots.release();
                    }
                }
            } catch (IOException ignored) {
            } finally { close(); }
        }

        // Two bounded directions; closing either shuts down both.
        private static void copy(Socket from, Socket to) {
            try {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                byte[] buffer = new byte[16384];
                int len;
                while ((len = in.read(buffer)) != -1) { out.write(buffer, 0, len); out.flush(); }
            } catch (IOException ignored) {
            } finally { closeQuietly(from); closeQuietly(to); }
        }

        private void forward(Socket browser) {
            SSLSocket remote = null;
            try {
                String key;
                synchronized (this) { if (closed) return; key = session; }
                remote = connect(target, context, this);
                send(remote, "OPEN " + key);
                if (!line(remote.getInputStream()).equals("OK")) return;
                remote.setSoTimeout(0);
                final SSLSocket verified = remote;
                Thread upload = new Thread(() -> copy(browser, verified), "Bip setup upload");
                upload.setDaemon(true);
                upload.start();
                copy(verified, browser);
            } catch (IOException | RuntimeException ignored) {
            } finally {
                closeQuietly(browser);
                closeQuietly(remote);
                untrack(browser);
                if (remote != null) untrack(remote);
                slots.release();
            }
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true; setupUrl = null; session = null;
            closeQuietly(local);
            for (Socket s : sockets) closeQuietly(s);
            sockets.clear();
            workers.shutdownNow();
            timer.shutdownNow();
        }
    }
}
