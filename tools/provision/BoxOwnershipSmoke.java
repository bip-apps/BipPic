package app.bipconnect;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** Synthetic protocol & loopback TLS checks; never contacts a live appliance. */
public final class BoxOwnershipSmoke {
    static void reject(Runnable task) {
        try { task.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected refusal");
    }
    static void check(boolean value) { if (!value) throw new AssertionError("Unexpected result"); }
    static void invalidReply(String value) {
        try { BoxOwnership.parseReply(value); } catch (IOException expected) { return; }
        throw new AssertionError("Expected malformed reply refusal");
    }
    static BoxOwnership.Label label(String pin) {
        return BoxOwnership.parse("bipbox:v1:"+"a".repeat(32)+":"+pin+":"+"c".repeat(64));
    }
    static void protocolChecks() throws Exception {
        String id="a".repeat(32), pin="b".repeat(64), claim="c".repeat(64), owner="d".repeat(64);
        BoxOwnership.Label l=label(pin);
        check(l.id.equals(id)&&l.pin.equals(pin));
        reject(()->BoxOwnership.parse(null));
        reject(()->BoxOwnership.parse("bipbox:v2:"+id+":"+pin+":"+claim));
        reject(()->BoxOwnership.parse("bipbox:v1:"+id+":"+pin+":"+claim+":x"));
        reject(()->BoxOwnership.parse("bipbox:v1:"+id+":"+pin.toUpperCase()+":"+claim));
        for(String ip:new String[]{null,"8.8.8.8","127.0.0.1","100.64.0.1","192.168.01.1","localhost","10.0.0.256","::1","172.32.0.1"})
            reject(()->new BoxOwnership.Endpoint(ip,8478));
        reject(()->new BoxOwnership.Endpoint("192.168.1.1",22));
        reject(()->new BoxOwnership.Endpoint("192.168.1.1",65536));
        for(String ip:new String[]{"192.168.1.1","10.0.0.1","172.16.0.1","172.31.255.254"})
            check(new BoxOwnership.Endpoint(ip,8478).host.equals(ip));
        String generated=BoxOwnership.newOwner();
        check(generated.matches("[0-9a-f]{64}")&&!generated.equals(BoxOwnership.newOwner()));
        reject(()->BoxOwnership.encodeRequest(l,claim,true));
        reject(()->BoxOwnership.encodeRequest(l,"bad",false));
        reject(()->BoxOwnership.encodeRequest(null,owner,false));
        check(BoxOwnership.encodeRequest(l,owner,true).equals("{\"op\":\"CLAIM\",\"device\":\""+id+"\",\"owner\":\""+owner+"\",\"claim\":\""+claim+"\"}\n"));
        check(BoxOwnership.encodeRequest(l,owner,false).equals("{\"op\":\"STATUS\",\"device\":\""+id+"\",\"owner\":\""+owner+"\"}\n"));
        check(BoxOwnership.parseReply("{\"ok\":true,\"state\":\"claimed\"}"));
        check(!BoxOwnership.parseReply("{\"ok\":false}"));
        for(String reply:new String[]{null,"", "{\"ok\":true}","{\"ok\":true,\"state\":\"unclaimed\"}","{\"ok\":false}extra"}) invalidReply(reply);
        System.out.println("PASS: QR, restricted address, independent secret, exact CLAIM/STATUS and response validation");
    }
    static void handshake(SSLContext serverContext, String pin, boolean expected) throws Exception {
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try(SSLServerSocket server=(SSLServerSocket)serverContext.getServerSocketFactory().createServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(4000);
            Future<Integer> received=worker.submit(()-> {
                try(SSLSocket peer=(SSLSocket)server.accept()) {
                    peer.setSoTimeout(4000); peer.startHandshake(); return peer.getInputStream().read();
                } catch(IOException rejected) { return -1; }
            });
            boolean accepted;
            try(SSLSocket client=(SSLSocket)BoxOwnership.context(label(pin)).getSocketFactory().createSocket(InetAddress.getLoopbackAddress(),server.getLocalPort())) {
                client.setSoTimeout(4000); client.startHandshake(); accepted=true;
                // Not a credential; only test that application data follows successful pin verification.
                client.getOutputStream().write(42); client.getOutputStream().flush();
            } catch(SSLHandshakeException rejected) { accepted=false; }
            check(accepted==expected);
            check(received.get(6,TimeUnit.SECONDS)==(expected?42:-1));
        } finally { worker.shutdownNow(); }
    }
    static void tlsChecks(Path fixture) throws Exception {
        char[] pass="fixturepass".toCharArray();
        KeyStore ks=KeyStore.getInstance("PKCS12");
        try(InputStream in=Files.newInputStream(fixture)) { ks.load(in,pass); }
        X509Certificate cert=(X509Certificate)ks.getCertificate("fixture");
        String pin=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));
        KeyManagerFactory km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(ks,pass);
        SSLContext server=SSLContext.getInstance("TLS"); server.init(km.getKeyManagers(),null,new SecureRandom());
        handshake(server,pin,true);
        String wrong=(pin.charAt(0)=='0'?"1":"0")+pin.substring(1);
        handshake(server,wrong,false);
        System.out.println("PASS: real loopback TLS accepts exact certificate pin; wrong pin transfers no application data");
    }
    public static void main(String[] args) throws Exception {
        protocolChecks();
        if(args.length==1) tlsChecks(Path.of(args[0]));
        else if(args.length!=0) throw new IllegalArgumentException("expected optional test PKCS12 fixture");
    }
}
