package app.bipconnect;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UserInfo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phone-only SSH preflight and locally authorized setup wizard tunnel. The QR is a public
 * identity obtained at the owner's trusted server console. It is NOT an invite.
 * No TOFU, root login, arbitrary remote command, sudo, credentials in output,
 * saved SSH password, or remote privilege elevation. JSch is the SSH transport;
 * SHA-256 is provided by the platform JCA.
 */
public final class SshProvisionCheck {
    private SshProvisionCheck() {}
    private static final Pattern CODE = Pattern.compile(
        "biphome-ssh:v1:([0-9.]{7,15}):([0-9]{1,5}):SHA256:([A-Za-z0-9+/]{43})");
    private static final Pattern WIZARD = Pattern.compile(
        "biphome-web:v1:([0-9.]{7,15}):([0-9]{1,5}):SHA256:([A-Za-z0-9+/]{43}):([0-9a-f]{48})");
    private static final Pattern USER = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_.-]{0,31}");
    private static final String COMMAND =
        "LC_ALL=C; export LC_ALL; printf 'BIP_CHECK_V1\\n'; " +
        "printf 'os=%s\\n' \"$(uname -s)\"; printf 'arch=%s\\n' \"$(uname -m)\"; " +
        "printf 'memory_kib=%s\\n' \"$(awk '/^MemTotal:/ {print $2;exit}' /proc/meminfo 2>/dev/null)\"; " +
        "printf 'disk_kib=%s\\n' \"$(df -Pk /opt 2>/dev/null | awk 'NR==2 {print $4}')\"; " +
        "if command -v docker >/dev/null 2>&1; then printf 'docker=1\\n'; else printf 'docker=0\\n'; fi; " +
        "if [ -e /opt/bip-home/bip.conf ] || [ -e /opt/bip-home/.setup-done ]; then printf 'existing=1\\n'; " +
        "elif [ -d /opt/bip-home ]; then printf 'existing=unknown\\n'; else printf 'existing=0\\n'; fi; " +
        "printf 'END_BIP_CHECK\\n'";

    public static final class Target {
        public final String host;
        public final int port;
        public final String fingerprint;
        private final String wizardToken;
        private Target(String host, int port, String fingerprint) { this(host, port, fingerprint, null); }
        private Target(String host, int port, String fingerprint, String wizardToken) {
            this.host = host; this.port = port; this.fingerprint = fingerprint; this.wizardToken = wizardToken;
        }
        public boolean isWizard() { return wizardToken != null; }
    }

    public static Target parse(String raw) {
        if (raw == null || raw.length() > 200) throw new IllegalArgumentException("Invalid setup code");
        Matcher m = WIZARD.matcher(raw.trim());
        boolean wizard = m.matches();
        if (!wizard) m = CODE.matcher(raw.trim());
        if (!m.matches() || !privateAddress(m.group(1))) throw new IllegalArgumentException("Invalid local setup code");
        int port = Integer.parseInt(m.group(2));
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid SSH port");
        byte[] fp = Base64.getDecoder().decode(m.group(3));
        if (fp.length != 32 || !Base64.getEncoder().withoutPadding().encodeToString(fp).equals(m.group(3))) {
            throw new IllegalArgumentException("Invalid SSH fingerprint");
        }
        return new Target(m.group(1), port, "SHA256:" + m.group(3), wizard ? m.group(4) : null);
    }

    private static boolean privateAddress(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] a = new int[4];
        for (int j=0;j<4;j++) {
            if (parts[j].length() < 1 || parts[j].length() > 3 ||
                (parts[j].length() > 1 && parts[j].startsWith("0"))) return false;
            a[j] = Integer.parseInt(parts[j]);
            if (a[j] > 255) return false;
        }
        return a[0] == 10 || (a[0] == 172 && a[1] >= 16 && a[1] <= 31) ||
               (a[0] == 192 && a[1] == 168) || (a[0] == 100 && a[1] >= 64 && a[1] <= 127);
    }

    public static boolean validUser(String username) {
        return username != null && USER.matcher(username).matches() && !"root".equalsIgnoreCase(username);
    }

    // Do not allow JSch to remember or auto-accept any unverified host.
    static final class PinnedRepository implements HostKeyRepository {
        private final byte[] expected;
        PinnedRepository(Target target) { expected = Base64.getDecoder().decode(target.fingerprint.substring(7)); }
        @Override public int check(String host, byte[] key) {
            try {
                return MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(key))
                    ? OK : CHANGED;
            } catch (Exception ignored) { return CHANGED; }
        }
        @Override public void add(HostKey key, UserInfo user) { throw new SecurityException("Cannot add SSH keys"); }
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
        @Override public String getKnownHostsRepositoryID() { return "Bip Home one-time verified identity"; }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return new HostKey[0]; }
    }

    private static final class LimitedOutput extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        @Override public synchronized void write(int b) throws IOException {
            if (bytes.size() >= 8192) throw new IOException("Response too large");
            bytes.write(b);
        }
        @Override public synchronized void write(byte[] b, int off, int len) throws IOException {
            if (len > 8192-bytes.size()) throw new IOException("Response too large");
            bytes.write(b,off,len);
        }
        synchronized String text() { return new String(bytes.toByteArray(), StandardCharsets.UTF_8); }
    }

    public static final class Report {
        public final String os, arch, existing;
        public final long memoryKiB, diskKiB;
        public final boolean docker;
        Report(String os, String arch, long memoryKiB, long diskKiB, boolean docker, String existing) {
            this.os=os; this.arch=arch; this.memoryKiB=memoryKiB; this.diskKiB=diskKiB; this.docker=docker; this.existing=existing;
        }
        public boolean meetsBasicRequirements() {
            return "Linux".equals(os) && ("x86_64".equals(arch)||"aarch64".equals(arch)) &&
                memoryKiB>=2L*1024*1024 && diskKiB>=10L*1024*1024 && "0".equals(existing);
        }
    }

    static Report parseReport(String raw) {
        if (raw.length()>8192) throw new IllegalArgumentException("Invalid report");
        String[] lines=raw.trim().split("\\r?\\n");
        if (lines.length!=8 || !"BIP_CHECK_V1".equals(lines[0]) || !"END_BIP_CHECK".equals(lines[7]))
            throw new IllegalArgumentException("Invalid report");
        Map<String,String> fields=new HashMap<>();
        for(int i=1;i<7;i++) {
            int pos=lines[i].indexOf('=');
            if(pos<1 || fields.put(lines[i].substring(0,pos),lines[i].substring(pos+1))!=null)
                throw new IllegalArgumentException("Invalid report");
        }
        String os=fields.get("os"), arch=fields.get("arch"), existing=fields.get("existing"), docker=fields.get("docker");
        if(os==null || arch==null || !os.matches("[A-Za-z0-9_-]{1,32}") || !arch.matches("[A-Za-z0-9_-]{1,32}") ||
            (!"0".equals(existing)&&!"1".equals(existing)&&!"unknown".equals(existing)) ||
            (!"0".equals(docker)&&!"1".equals(docker))) throw new IllegalArgumentException("Invalid report");
        long mem=Long.parseLong(fields.get("memory_kib")), disk=Long.parseLong(fields.get("disk_kib"));
        if(mem<1 || disk<0) throw new IllegalArgumentException("Invalid resources");
        return new Report(os,arch,mem,disk,"1".equals(docker),existing);
    }

    private static Session connect(Target target, String username, byte[] password) throws Exception {
        if (target==null || !validUser(username) || password==null || password.length==0 || password.length>1024)
            throw new IllegalArgumentException("Invalid account");
        JSch jsch=new JSch();
        jsch.setHostKeyRepository(new PinnedRepository(target));
        Session session=jsch.getSession(username,target.host,target.port);
        try {
            session.setConfig("StrictHostKeyChecking","yes");
            session.setConfig("server_host_key","ecdsa-sha2-nistp256");
            session.setConfig("PreferredAuthentications","password");
            session.setConfig("NumberOfPasswordPrompts","1");
            session.setPassword(password);
            session.setTimeout(10000);
            session.connect(10000);
            return session;
        } catch (Exception e) { session.disconnect(); throw e; }
    }

    /**
     * Only the fixed server loopback setup port is forwarded. Nothing opens on Wi-Fi;
     * this class never invokes sudo or executes commands for the wizard.
     * A separate local console action authorizes the root-owned server wizard.
     */
    public static final class WizardSession implements AutoCloseable {
        private final Session session;
        private String token;
        private final int localPort;
        private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t=new Thread(r,"bip-wizard-expiry"); t.setDaemon(true); return t;
        });
        private WizardSession(Session session, String token, int localPort) {
            this.session=session; this.token=token; this.localPort=localPort;
            timer.schedule(this::close,30,TimeUnit.MINUTES);
        }
        public synchronized boolean isConnected() { return session.isConnected() && !timer.isShutdown(); }
        /** Consume URL once, never put it in preferences or logs. */
        public synchronized String takeSetupUrl() {
            if (!isConnected() || token==null) throw new IllegalStateException("Setup link unavailable");
            String url="http://127.0.0.1:"+localPort+"/setup?token="+token;
            token=null;
            return url;
        }
        public synchronized String homeUrl() {
            if (!isConnected()) throw new IllegalStateException("Wizard disconnected");
            return "http://127.0.0.1:"+localPort+"/";
        }
        @Override public synchronized void close() {
            token=null;
            session.disconnect();
            timer.shutdownNow();
        }
    }

    public static WizardSession openWizard(Target target, String username, byte[] password) throws Exception {
        return openWizard(target,username,password,8090);
    }

    private static WizardSession openWizard(Target target, String username, byte[] password, int localPort) throws Exception {
        Session session=null;
        try {
            if (target==null || !target.isWizard()) throw new IllegalArgumentException("Private setup code required");
            session=connect(target,username,password);
            session.setServerAliveInterval(10000);
            session.setServerAliveCountMax(3);
            // Fixed port matches the server's strict Host allowlist. A busy phone port is an error.
            int boundPort=session.setPortForwardingL("127.0.0.1",localPort,"127.0.0.1",8090);
            WizardSession wizard=new WizardSession(session,target.wizardToken,boundPort);
            session=null;
            return wizard;
        } finally {
            if(session!=null) session.disconnect();
            if(password!=null) Arrays.fill(password,(byte)0);
        }
    }

    public static Report check(Target target, String username, byte[] password) throws Exception {
        Session session=null; ChannelExec channel=null;
        try {
            if (target==null || target.isWizard()) throw new IllegalArgumentException("Read-only setup code required");
            session=connect(target,username,password);
            channel=(ChannelExec)session.openChannel("exec");
            channel.setCommand(COMMAND);
            channel.setInputStream(null);
            LimitedOutput out=new LimitedOutput(), err=new LimitedOutput();
            channel.setOutputStream(out); channel.setErrStream(err);
            channel.connect(5000);
            long deadline=System.nanoTime()+12_000_000_000L;
            while(!channel.isClosed() && System.nanoTime()<deadline) Thread.sleep(100);
            if(!channel.isClosed() || channel.getExitStatus()!=0) throw new IOException("Preflight failed");
            return parseReport(out.text());
        } finally {
            if(channel!=null) channel.disconnect();
            if(session!=null) session.disconnect();
            if(password!=null) Arrays.fill(password,(byte)0);
        }
    }
}
