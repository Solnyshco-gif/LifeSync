package org.lifesync.client;
public class EndpointTest {
    static void ok(String url, boolean http) { Endpoint.validate(url,http); }
    static void reject(String url, boolean http) {
        try { Endpoint.validate(url,http); }
        catch (IllegalArgumentException e) { return; }
        throw new AssertionError("Should reject "+url);
    }
    public static void main(String[] args) {
        ok("https://server.local:8765",false);
        ok("https://192.168.1.1/",false);
        ok("http://192.168.1.2:8765",true);
        ok("http://10.1.2.3",true);
        ok("http://172.31.1.2",true);
        reject("http://192.168.1.1",false);
        reject("http://8.8.8.8",true);
        reject("http://172.32.0.1",true);
        reject("http://example.com",true);
        reject("http://127.1",true);
        reject("http://192.168.01.2",true);
        reject("https://user:pw@server.local",false);
        reject("https://server.local/api",false);
        reject("https://server.local?x=1",false);
        reject("https://server.local#frag",false);
        reject("https://server.local:99999",false);
        System.out.println("16 endpoint validation checks passed");
    }
}
