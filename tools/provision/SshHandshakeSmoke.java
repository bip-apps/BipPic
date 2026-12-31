package app.bipconnect;
import java.io.*;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.PublicKey;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;

/** Synthetic loopback SSH server, isolated container, no live account or remote command execution. */
public class SshHandshakeSmoke {
    static void ok(boolean b) { if(!b) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        AtomicInteger auth = new AtomicInteger(), commands = new AtomicInteger();
        Path file = Paths.get("/tmp/mock-bip-ecdsa-key");
        SshServer server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1"); server.setPort(0);
        SimpleGeneratorHostKeyProvider provider = new SimpleGeneratorHostKeyProvider(file);
        provider.setAlgorithm("EC"); provider.setKeySize(256);
        server.setKeyPairProvider(provider);
        server.setPasswordAuthenticator((u,p,s) -> { auth.incrementAndGet(); return "test-owner".equals(u)&&"fixture-pass".equals(p); });
        server.setCommandFactory((channel, command) -> new Command() {
            OutputStream out; ExitCallback cb;
            public void setInputStream(InputStream in) {}
            public void setOutputStream(OutputStream o) { out=o; }
            public void setErrorStream(OutputStream o) {}
            public void setExitCallback(ExitCallback c) { cb=c; }
            public void start(ChannelSession session, Environment environment) throws IOException {
                commands.incrementAndGet();
                ok(command.startsWith("LC_ALL=C;") && command.contains("BIP_CHECK_V1") &&
                    !command.contains("sudo") && !command.contains("install.sh"));
                String response="BIP_CHECK_V1\nos=Linux\narch=x86_64\nmemory_kib=8388608\ndisk_kib=52428800\ndocker=1\nexisting=0\nEND_BIP_CHECK\n";
                out.write(response.getBytes(StandardCharsets.UTF_8));out.flush();cb.onExit(0);
            }
            public void destroy(ChannelSession channel) {}
        });
        server.start();
        try {
            PublicKey key=provider.loadKeys(null).iterator().next().getPublic();
            String fingerprint=KeyUtils.getFingerPrint(BuiltinDigests.sha256,key);
            Constructor<SshProvisionCheck.Target> ctor=SshProvisionCheck.Target.class.getDeclaredConstructor(String.class,int.class,String.class);
            ctor.setAccessible(true);
            // Loopback is restricted to this fixture; application parsing refuses it.
            SshProvisionCheck.Target wrong=ctor.newInstance("127.0.0.1",server.getPort(),"SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
            byte[] pw="fixture-pass".getBytes(StandardCharsets.UTF_8);
            try { SshProvisionCheck.check(wrong,"test-owner",pw); throw new AssertionError("wrong pin accepted"); }
            catch (com.jcraft.jsch.JSchException expected) {}
            ok(auth.get()==0 && commands.get()==0 && pw[0]==0);
            System.out.println("Wrong pin rejected before password authentication");
            SshProvisionCheck.Target exact=ctor.newInstance("127.0.0.1",server.getPort(),fingerprint);
            pw="fixture-pass".getBytes(StandardCharsets.UTF_8);
            SshProvisionCheck.Report report=SshProvisionCheck.check(exact,"test-owner",pw);
            ok(report.meetsBasicRequirements() && auth.get()==1 && commands.get()==1 && pw[0]==0);
            System.out.println("Exact pin, encrypted login, fixed command, parsed report and credential cleanup PASS");
        } finally { server.stop(true); Files.deleteIfExists(file); }
    }
}
