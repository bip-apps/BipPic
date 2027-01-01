package app.bipconnect;
import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.forward.AcceptAllForwardingFilter;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;

/** Synthetic SSH+HTTP loopback fixture. Never uses a real account, network or server data. */
public class SshWizardSmoke {
    static void ok(boolean b) { if(!b) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        String token="0123456789abcdef".repeat(3);
        var parsed=SshProvisionCheck.parse("biphome-web:v1:192.168.1.2:22:SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA:"+token);
        ok(parsed.isWizard());
        for (String bad : new String[] {"biphome-web:v1:8.8.8.8:22:SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA:"+token,
             "biphome-web:v1:192.168.1.2:22:SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA:"+token+"x"}) {
            try { SshProvisionCheck.parse(bad); throw new AssertionError(); } catch (IllegalArgumentException expected) {}
        }
        Path file=Files.createTempFile("bip-wizard-ecdsa", ".key"); Files.delete(file);
        SshServer server=SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1"); server.setPort(0);
        var provider=new SimpleGeneratorHostKeyProvider(file);
        provider.setAlgorithm("EC"); provider.setKeySize(256); server.setKeyPairProvider(provider);
        AtomicInteger auth=new AtomicInteger();
        server.setPasswordAuthenticator((u,p,s)->{ auth.incrementAndGet(); return u.equals("owner") && p.equals("fixture-pass"); });
        server.setForwardingFilter(AcceptAllForwardingFilter.INSTANCE);
        try(ServerSocket http=new ServerSocket(8090,5,InetAddress.getByName("127.0.0.1"))) {
            http.setSoTimeout(10000);
            Thread responder=new Thread(()->{
                try(Socket accepted=http.accept()) {
                    accepted.setSoTimeout(4000);
                    var in=new BufferedReader(new InputStreamReader(accepted.getInputStream(),StandardCharsets.US_ASCII));
                    String line; while((line=in.readLine())!=null&&!line.isEmpty()) {}
                    accepted.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nBIP!".getBytes(StandardCharsets.US_ASCII));
                    accepted.getOutputStream().flush();
                } catch(Exception ignored) {}
            }); responder.setDaemon(true); responder.start();
            server.start();
            PublicKey key=provider.loadKeys(null).iterator().next().getPublic();
            String fp=KeyUtils.getFingerPrint(BuiltinDigests.sha256,key);
            var ctor=SshProvisionCheck.Target.class.getDeclaredConstructor(String.class,int.class,String.class,String.class);
            ctor.setAccessible(true);
            var wrong=ctor.newInstance("127.0.0.1",server.getPort(),"SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",token);
            byte[] pw="fixture-pass".getBytes(StandardCharsets.UTF_8);
            try { SshProvisionCheck.openWizard(wrong,"owner",pw); throw new AssertionError("wrong pin"); } catch(com.jcraft.jsch.JSchException expected) {}
            ok(auth.get()==0 && pw[0]==0);
            var exact=ctor.newInstance("127.0.0.1",server.getPort(),fp,token);
            // The production path must refuse a busy phone port (8090 is occupied by the fixture).
            pw="fixture-pass".getBytes(StandardCharsets.UTF_8);
            try { SshProvisionCheck.openWizard(exact,"owner",pw); throw new AssertionError("port collision"); } catch(com.jcraft.jsch.JSchException expected) {}
            ok(pw[0]==0);
            // Test-only ephemeral local port avoids a collision in the shared loopback namespace.
            var open=SshProvisionCheck.class.getDeclaredMethod("openWizard",SshProvisionCheck.Target.class,String.class,byte[].class,int.class);
            open.setAccessible(true);
            pw="fixture-pass".getBytes(StandardCharsets.UTF_8);
            SshProvisionCheck.WizardSession w=(SshProvisionCheck.WizardSession)open.invoke(null,exact,"owner",pw,0);
            try {
                ok(w.isConnected() && pw[0]==0);
                URL url=new URL(w.takeSetupUrl()); ok(url.getHost().equals("127.0.0.1") && url.getQuery().equals("token="+token));
                try { w.takeSetupUrl(); throw new AssertionError("token reused"); } catch(IllegalStateException expected) {}
                var conn=(HttpURLConnection)url.openConnection(); conn.setConnectTimeout(5000); conn.setReadTimeout(5000);
                try(InputStream in=conn.getInputStream()) { ok(new String(in.readAllBytes(),StandardCharsets.US_ASCII).equals("BIP!")); }
                conn.disconnect();
                ok(w.homeUrl().equals("http://127.0.0.1:"+url.getPort()+"/"));
                System.out.println("Verified pin, private setup parsing, busy-port refusal, real HTTP-over-SSH loopback forwarding, one-time URL, credential cleanup PASS");
            } finally { w.close(); }
            ok(!w.isConnected());
            try { w.homeUrl(); throw new AssertionError(); } catch(IllegalStateException expected) {}
        } finally { server.stop(true); Files.deleteIfExists(file); }
    }
}
