package app.bipconnect;

import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

public final class LanProvisionSmoke {
    public static void main(String[] args) throws Exception {
        String fake = "biphome-lan:v1:192.168.1.25:12345:" + "a".repeat(64) + ":" + "b".repeat(64) + ":" + "c".repeat(48);
        if (!LanProvision.parse(fake).host.equals("192.168.1.25")) throw new AssertionError();
        for (String invalid: new String[]{"100.72.1.2","8.8.8.8","127.0.0.1","192.168.01.1"}) {
            try { LanProvision.parse(fake.replace("192.168.1.25", invalid)); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {}
        }
        if (args.length == 1 && args[0].equals("--parse-only")) {
            System.out.println("LAN setup-code validation passed");
            return;
        }
        // Fixture only: read ephemeral pairing details from stdin, not process args.
        String[] parts = new BufferedReader(new InputStreamReader(System.in)).readLine().split(":");
        InetAddress loopback = InetAddress.getByAddress(new byte[]{127,0,0,1});
        int port = Integer.parseInt(parts[3]);
        LanProvision.Target wrong = new LanProvision.Target(loopback, port, "0".repeat(64), parts[5], parts[6]);
        try { LanProvision.openWizard(wrong); throw new AssertionError("Incorrect pin accepted"); }
        catch (IOException expected) {}
        LanProvision.Target target = new LanProvision.Target(loopback, port, parts[4], parts[5], parts[6]);
        try (LanProvision.Session session = LanProvision.openWizard(target)) {
            if (!session.takeSetupUrl().endsWith(parts[6])) throw new AssertionError("Incorrect setup URL");
            try { session.takeSetupUrl(); throw new AssertionError("URL replay"); } catch (IllegalStateException expected) {}
            try (Socket socket = new Socket(loopback, 8090)) {
                socket.setSoTimeout(5000);
                socket.getOutputStream().write("GET /setup HTTP/1.0\r\nHost: 127.0.0.1:8090\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] b = new byte[4096]; int n;
                while ((n = socket.getInputStream().read(b)) != -1) bytes.write(b,0,n);
                if (!bytes.toString("US-ASCII").endsWith("fixture")) throw new AssertionError("No fixture response");
            }
        }
        System.out.println("LAN client interoperability passed");
    }
}
