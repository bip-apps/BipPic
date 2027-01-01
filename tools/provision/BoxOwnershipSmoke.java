package app.bipconnect;
public final class BoxOwnershipSmoke {
    static void reject(Runnable task) {
        try { task.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected refusal");
    }
    public static void main(String[] ignored) {
        String id="a".repeat(32), pin="b".repeat(64), claim="c".repeat(64);
        BoxOwnership.Label label=BoxOwnership.parse("bipbox:v1:"+id+":"+pin+":"+claim);
        if(!label.id.equals(id)||!label.pin.equals(pin)) throw new AssertionError();
        reject(()->BoxOwnership.parse("bipbox:v2:"+id+":"+pin+":"+claim));
        reject(()->BoxOwnership.parse("bipbox:v1:"+id+":"+pin+":"+claim+":x"));
        for(String ip:new String[]{"8.8.8.8","127.0.0.1","100.64.0.1","192.168.01.1","localhost","10.0.0.256","::1"})
            reject(()->new BoxOwnership.Endpoint(ip,8478));
        reject(()->new BoxOwnership.Endpoint("192.168.1.1",22));
        if(!new BoxOwnership.Endpoint("192.168.1.1",8478).host.equals("192.168.1.1")) throw new AssertionError();
        String owner=BoxOwnership.newOwner();
        if(!owner.matches("[0-9a-f]{64}") || owner.equals(BoxOwnership.newOwner())) throw new AssertionError();
        System.out.println("Box ownership label, endpoint, and independent-secret checks passed");
    }
}
