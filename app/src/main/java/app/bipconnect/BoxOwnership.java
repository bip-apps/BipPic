package app.bipconnect;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import java.util.regex.*;
import javax.net.ssl.*;

/** Shared Bip Box ownership protocol; only certificate-pinned CLAIM and STATUS. */
public final class BoxOwnership {
    private BoxOwnership() {}
    private static final Pattern LABEL = Pattern.compile("bipbox:v1:([0-9a-f]{32}):([0-9a-f]{64}):([0-9a-f]{64})");
    private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");
    public static final class Label {
        public final String id, pin;
        private final String claim;
        private Label(String id, String pin, String claim) {
            this.id=id; this.pin=pin; this.claim=claim;
        }
    }
    public static Label parse(String value) {
        if (value == null || value.length() > 180) throw new IllegalArgumentException("Invalid owner QR");
        Matcher m=LABEL.matcher(value.trim());
        if (!m.matches()) throw new IllegalArgumentException("Invalid owner QR");
        return new Label(m.group(1),m.group(2),m.group(3));
    }
    public static final class Endpoint {
        public final String host;
        public final int port;
        private final InetAddress address;
        public Endpoint(String host,int port) {
            if (host == null) throw new IllegalArgumentException("Invalid private endpoint");
            String[] parts=host.split("\\.",-1);
            if (parts.length!=4 || port<1024 || port>65535) throw new IllegalArgumentException("Invalid private endpoint");
            byte[] b=new byte[4]; int[] n=new int[4];
            for(int i=0;i<4;i++) {
                if (!parts[i].matches("[0-9]{1,3}")) throw new IllegalArgumentException("Invalid private endpoint");
                n[i]=Integer.parseInt(parts[i]);
                if(n[i]>255 || !Integer.toString(n[i]).equals(parts[i])) throw new IllegalArgumentException("Invalid private endpoint");
                b[i]=(byte)n[i];
            }
            if (!(n[0]==10 || n[0]==172 && n[1]>=16 && n[1]<=31 || n[0]==192 && n[1]==168))
                throw new IllegalArgumentException("Private LAN required");
            try { address=InetAddress.getByAddress(b); } catch(UnknownHostException e) { throw new IllegalArgumentException(e); }
            this.host=host; this.port=port;
        }
    }
    public static String newOwner() {
        byte[] b=new byte[32]; new SecureRandom().nextBytes(b);
        StringBuilder s=new StringBuilder(64);
        for(byte x:b) s.append(String.format(Locale.ROOT,"%02x",x & 255));
        Arrays.fill(b,(byte)0);
        return s.toString();
    }
    private static byte[] decode(String s) {
        byte[] out=new byte[32];
        for(int i=0;i<32;i++) out[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);
        return out;
    }
    static SSLContext context(Label label) throws GeneralSecurityException {
        byte[] pin=decode(label.pin);
        SSLContext ctx=SSLContext.getInstance("TLS");
        ctx.init(null,new TrustManager[]{new X509TrustManager(){
            public X509Certificate[] getAcceptedIssuers(){ return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain,String auth) throws CertificateException { throw new CertificateException("Client certificate unsupported"); }
            public void checkServerTrusted(X509Certificate[] chain,String auth) throws CertificateException {
                if(chain==null || chain.length==0) throw new CertificateException("No certificate");
                chain[0].checkValidity();
                try {
                    if(!MessageDigest.isEqual(pin,MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
                        throw new CertificateException("Certificate mismatch");
                } catch(GeneralSecurityException e) { throw new CertificateException("Certificate rejected",e); }
            }
        }},new SecureRandom());
        return ctx;
    }
    public static boolean status(Label label, Endpoint endpoint, String owner) throws IOException,GeneralSecurityException {
        return request(label,endpoint,owner,false);
    }
    public static boolean claim(Label label, Endpoint endpoint, String owner) throws IOException,GeneralSecurityException {
        return request(label,endpoint,owner,true);
    }
    private static void validateOwner(Label label, String owner) {
        if(label==null || owner==null || !HEX.matcher(owner).matches() || owner.equals(label.claim))
            throw new IllegalArgumentException("Invalid owner secret");
    }
    // Kept package-private so both variants can test exact protocol messages without a real box.
    static String encodeRequest(Label label, String owner, boolean claim) {
        validateOwner(label, owner);
        return "{\"op\":\""+(claim?"CLAIM":"STATUS")+"\",\"device\":\""+label.id+"\",\"owner\":\""+owner+"\""
                +(claim?",\"claim\":\""+label.claim+"\"":"")+"}\n";
    }
    static boolean parseReply(String reply) throws IOException {
        if ("{\"ok\":true,\"state\":\"claimed\"}".equals(reply)) return true;
        if ("{\"ok\":false}".equals(reply)) return false;
        throw new IOException("Invalid ownership response");
    }
    private static boolean request(Label label,Endpoint endpoint,String owner,boolean claim) throws IOException,GeneralSecurityException {
        validateOwner(label, owner);
        if(endpoint==null) throw new IllegalArgumentException("Invalid private endpoint");
        try(SSLSocket s=(SSLSocket)context(label).getSocketFactory().createSocket()){
            s.connect(new InetSocketAddress(endpoint.address,endpoint.port),4000);
            s.setSoTimeout(4000);
            List<String> protocols=new ArrayList<>();
            for(String p:s.getSupportedProtocols()) if(p.equals("TLSv1.2") || p.equals("TLSv1.3")) protocols.add(p);
            s.setEnabledProtocols(protocols.toArray(new String[0]));
            s.startHandshake(); // pin verification happens before any secret is written
            String msg=encodeRequest(label,owner,claim);
            s.getOutputStream().write(msg.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            ByteArrayOutputStream b=new ByteArrayOutputStream();
            long deadline=System.nanoTime()+4_000_000_000L;
            InputStream in=s.getInputStream();
            while(b.size()<80){
                long remaining=deadline-System.nanoTime();
                if(remaining<=0) throw new SocketTimeoutException();
                s.setSoTimeout((int)Math.max(1,remaining/1_000_000L));
                int ch=in.read();
                if(ch<0) break;
                if(ch=='\n') {
                    return parseReply(b.toString("US-ASCII"));
                }
                b.write(ch);
            }
            throw new IOException("Invalid ownership response");
        }
    }
}

