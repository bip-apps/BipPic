package app.bipconnect;
import java.security.MessageDigest;
import java.util.Base64;
import com.jcraft.jsch.HostKeyRepository;
public final class SshProvisionCheckSmoke {
    static void ok(boolean b) { if (!b) throw new AssertionError(); }
    static void refuse(Runnable r) { try { r.run(); throw new AssertionError("accepted"); } catch (IllegalArgumentException expected) {} }
    public static void main(String[] args) throws Exception {
        byte[] key = new byte[]{1, 2, 3};
        String fp = Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key));
        String suffix = ":22:SHA256:" + fp;
        for (String host : new String[]{"10.0.0.2", "172.16.0.2", "192.168.0.2", "100.64.0.2"})
            ok(SshProvisionCheck.parse("biphome-ssh:v1:"+host+suffix).host.equals(host));
        for (String host : new String[]{"8.8.8.8","127.0.0.1","100.128.0.2","172.32.0.2","10.0.0.999","010.0.0.2","10..0.2","example.org"})
            refuse(() -> SshProvisionCheck.parse("biphome-ssh:v1:"+host+suffix));
        refuse(() -> SshProvisionCheck.parse("biphome-ssh:v1:10.0.0.2:0:SHA256:"+fp));
        refuse(() -> SshProvisionCheck.parse("biphome-ssh:v1:10.0.0.2:65536:SHA256:"+fp));
        refuse(() -> SshProvisionCheck.parse("biphome-ssh:v1:10.0.0.2:22:SHA256:"+fp+";sudo"));
        SshProvisionCheck.Target t = SshProvisionCheck.parse("biphome-ssh:v1:10.0.0.2"+suffix);
        SshProvisionCheck.PinnedRepository repo = new SshProvisionCheck.PinnedRepository(t);
        ok(repo.check("ignored", key)==HostKeyRepository.OK);
        ok(repo.check("ignored", new byte[]{1,2,4})==HostKeyRepository.CHANGED);
        ok(!SshProvisionCheck.validUser("root") && !SshProvisionCheck.validUser("x;sudo") && SshProvisionCheck.validUser("owner"));
        String good="BIP_CHECK_V1\nos=Linux\narch=x86_64\nmemory_kib=8388608\ndisk_kib=52428800\ndocker=1\nexisting=0\nEND_BIP_CHECK\n";
        ok(SshProvisionCheck.parseReport(good).meetsBasicRequirements());
        ok(!SshProvisionCheck.parseReport(good.replace("existing=0","existing=1")).meetsBasicRequirements());
        ok(!SshProvisionCheck.parseReport(good.replace("existing=0","existing=unknown")).meetsBasicRequirements());
        ok(!SshProvisionCheck.parseReport(good.replace("disk_kib=52428800","disk_kib=1000")).meetsBasicRequirements());
        refuse(() -> SshProvisionCheck.parseReport(good.replace("existing=0","docker=0")));
        refuse(() -> SshProvisionCheck.parseReport(good+"extra"));
        byte[] pass={1,2,3};
        try { SshProvisionCheck.check(t,"root",pass); throw new AssertionError(); } catch (IllegalArgumentException expected) {}
        ok(pass[0]==0 && pass[1]==0 && pass[2]==0);
        System.out.println("SSH target parsing, exact pin, root refusal, report validation, resource gates and credential cleanup PASS");
    }
}
