package app.sempilha;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Fala com a TV nos três protocolos:
 * - Android TV Remote v2 (Android TV e Google TV de qualquer marca): portas 6466/6467, em AtvRemote.
 * - JointSpace v6 (TVs Android, 2016 em diante): HTTPS na porta 1926, Digest e pareamento com PIN.
 * - JointSpace v1 (TVs de 2013 a 2015): HTTP na porta 1925, sem autenticação.
 */
public final class TvClient {

    public enum Protocol { V6, V1, ATV }

    /** Erro com mensagem pronta para o usuário. */
    public static final class Failure extends Exception {
        public Failure(String message) {
            super(message);
        }
    }

    public static final class App {
        public final String label;
        public final String packageName;
        public final JSONObject intent;

        App(String label, String packageName, JSONObject intent) {
            this.label = label;
            this.packageName = packageName;
            this.intent = intent;
        }
    }

    // Chave pública do pareamento das TVs Philips Android (a mesma usada pela biblioteca philtv-js).
    private static final String PAIR_SECRET =
            "ZmVay1EQVFOaZhwQ4Kv81ypLAZNczV9sG4KkseXWn1NEk6cXmPKO/MCa9sryslvLCFMnNe4Z4CPXzToowvhHvA==";
    private static final Pattern CHALLENGE_PARAM = Pattern.compile("(\\w+)=(?:\"([^\"]*)\"|([^,\\s]*))");
    private static final SSLSocketFactory TRUST_ALL = buildTrustAll();

    private final String ip;
    private final Protocol protocol;
    private final String deviceId;
    private final String authKey;
    private final AtvRemote atv;
    private Digest digest;
    private List<App> appsCache;

    public TvClient(String ip, Protocol protocol, String deviceId, String authKey) {
        this.ip = ip;
        this.protocol = protocol;
        this.deviceId = deviceId;
        this.authKey = authKey;
        this.atv = protocol == Protocol.ATV && authKey != null ? new AtvRemote(ip, authKey) : null;
    }

    /** Fecha a conexão permanente (só o protocolo ATV mantém uma). */
    public void close() {
        if (atv != null) atv.close();
    }

    public Protocol protocol() {
        return protocol;
    }

    // ---------- comandos ----------

    public void key(String key) throws Exception {
        if (atv != null) {
            atv.key(androidKeyCode(key));
            return;
        }
        call("POST", "/input/key", new JSONObject().put("key", key).toString());
    }

    public boolean isPowerOn() throws Exception {
        if (atv != null) return atv.isPowerOn();
        JSONObject data = new JSONObject(call("GET", "/powerstate", null));
        return "On".equals(data.optString("powerstate"));
    }

    /** Liga ou desliga. Devolve true se mandou ligar (com Wake-on-LAN quando há MAC). */
    public boolean togglePower(String mac) throws Exception {
        boolean on;
        if (atv != null) {
            try {
                on = atv.isPowerOn();
            } catch (Exception e) {
                if (mac == null || mac.isEmpty()) throw e;
                wakeOnLan(mac);
                return true;
            }
            atv.key(androidKeyCode("Standby"));
            return !on;
        }
        try {
            on = isPowerOn();
        } catch (Exception e) {
            on = false; // sem resposta da API: a TV está desligada de vez
        }
        if (on) {
            key("Standby");
            return false;
        }
        if (mac != null && !mac.isEmpty()) wakeOnLan(mac);
        try {
            call("POST", "/powerstate", new JSONObject().put("powerstate", "On").toString());
        } catch (Exception ignored) {
            // alguns modelos só acordam com o pacote Wake-on-LAN
        }
        return true;
    }

    /** Abre o app cujo pacote contém o trecho dado. Devolve false se a TV informa que não o tem. */
    public boolean openApp(String needle) throws Exception {
        if (atv != null) {
            atv.openLink(appLink(needle));
            return true;
        }
        if (appsCache == null) appsCache = apps();
        for (App app : appsCache) {
            if (app.packageName.toLowerCase(Locale.ROOT).contains(needle)) {
                launch(app.intent);
                return true;
            }
        }
        return false;
    }

    private static String appLink(String needle) throws Failure {
        switch (needle) {
            case "netflix": return "netflix://";
            case "youtube": return "https://www.youtube.com";
            case "amazonvideo": return "https://app.primevideo.com";
            case "disney": return "https://www.disneyplus.com";
            case "globo": return "market://launch?id=com.globo.globotv";
            case "spotify": return "spotify://";
            default: throw new Failure("App desconhecido.");
        }
    }

    private static int androidKeyCode(String key) throws Failure {
        switch (key) {
            case "Standby": return 26;
            case "Home": return 3;
            case "Back": return 4;
            case "CursorUp": return 19;
            case "CursorDown": return 20;
            case "CursorLeft": return 21;
            case "CursorRight": return 22;
            case "Confirm": return 23;
            case "VolumeUp": return 24;
            case "VolumeDown": return 25;
            case "Mute": return 164;
            case "ChannelStepUp": return 166;
            case "ChannelStepDown": return 167;
            case "Options": return 82;
            case "Source": return 178;
            case "PlayPause": return 85;
            case "Rewind": return 89;
            case "FastForward": return 90;
            default: throw new Failure("Botão sem suporte nesta TV.");
        }
    }

    public List<App> apps() throws Exception {
        JSONObject data = new JSONObject(call("GET", "/applications", null));
        JSONArray list = data.optJSONArray("applications");
        List<App> out = new ArrayList<>();
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            JSONObject intent = item.optJSONObject("intent");
            if (intent == null) continue;
            JSONObject component = intent.optJSONObject("component");
            String pkg = component == null ? "" : component.optString("packageName", "");
            out.add(new App(item.optString("label", ""), pkg, intent));
        }
        return out;
    }

    public void launch(JSONObject intent) throws Exception {
        call("POST", "/activities/launch", new JSONObject().put("intent", intent).toString());
    }

    // ---------- pareamento (somente v6) ----------

    /** Resposta do início do pareamento: o timestamp assinado e a chave que vira a senha Digest. */
    public static final class Pairing {
        final long timestamp;
        final String authKey;
        final AtvRemote.Pairing atv;

        Pairing(long timestamp, String authKey) {
            this(timestamp, authKey, null);
        }

        Pairing(long timestamp, String authKey, AtvRemote.Pairing atv) {
            this.timestamp = timestamp;
            this.authKey = authKey;
            this.atv = atv;
        }
    }

    public static String newDeviceId() {
        return hex(randomBytes(16));
    }

    /** Passo 1: a TV mostra um código na tela. */
    public Pairing pairRequest() throws Exception {
        if (protocol == Protocol.ATV) {
            String identity = AtvRemote.newIdentity();
            return new Pairing(0, identity, AtvRemote.startPairing(ip, identity));
        }
        JSONObject body = new JSONObject()
                .put("scope", new JSONArray().put("read").put("write").put("control"))
                .put("device", deviceSpec());
        Response r = send("POST", "/6/pair/request", body.toString(), null);
        JSONObject data = parse(r.body);
        String key = data.optString("auth_key", "");
        if (r.code != 200 || !"SUCCESS".equals(data.optString("error_id")) || key.isEmpty() || !data.has("timestamp")) {
            throw new Failure("A TV não iniciou o pareamento. Deixe-a ligada (não em modo profundo) e tente de novo.");
        }
        return new Pairing(data.getLong("timestamp"), key);
    }

    /** Passo 2: confirma o código digitado. Devolve a chave a guardar (senha Digest nas próximas chamadas). */
    public String pairGrant(Pairing pairing, String pin) throws Exception {
        if (pairing.atv != null) {
            pairing.atv.finish(pin);
            return pairing.authKey;
        }
        if (!pin.matches("\\d{4}")) throw new Failure("O código tem 4 números.");
        JSONObject auth = new JSONObject()
                .put("auth_AppId", "1")
                .put("pin", pin)
                .put("auth_timestamp", pairing.timestamp)
                .put("auth_signature", signPin(pairing.timestamp + pin));
        JSONObject body = new JSONObject().put("auth", auth).put("device", deviceSpec());
        Response r = send("POST", "/6/pair/grant", body.toString(), null);
        if (r.code != 200 || !"SUCCESS".equals(parse(r.body).optString("error_id"))) {
            throw new Failure("Código incorreto ou expirado. Procure a TV de novo para receber outro.");
        }
        return pairing.authKey;
    }

    private JSONObject deviceSpec() throws Exception {
        return new JSONObject()
                .put("app_id", "gapp.id")
                .put("id", deviceId)
                .put("device_name", "Sem Pilha")
                .put("device_os", "Android")
                .put("app_name", "Sem Pilha")
                .put("type", "native");
    }

    private static String signPin(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(Base64.getDecoder().decode(PAIR_SECRET), "HmacSHA1"));
        return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    // ---------- descoberta ----------

    /** Prefixos das redes Wi-Fi/cabo do aparelho, ex.: "192.168.0.". Ignora dados móveis e VPN. */
    public static List<String> localSubnetPrefixes() {
        List<String> prefixes = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = ni.getName();
                if (!ni.isUp() || ni.isLoopback() || name.matches("(rmnet|ccmni|pdp|tun|ppp|dummy|clat|v4-).*")) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        String ip = addr.getHostAddress();
                        String prefix = ip.substring(0, ip.lastIndexOf('.') + 1);
                        if (name.startsWith("wlan")) prefixes.add(0, prefix);
                        else prefixes.add(prefix);
                    }
                }
            }
        } catch (Exception ignored) {
            // sem rede legível
        }
        return prefixes;
    }

    /** IPs da rede com a porta de alguma TV compatível aberta. */
    public static List<String> findOpenHosts(String prefix, ExecutorService pool) throws Exception {
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 1; i <= 254; i++) {
            final String ip = prefix + i;
            futures.add(pool.submit(() -> (isOpen(ip, AtvRemote.REMOTE_PORT) || isOpen(ip, 1926) || isOpen(ip, 1925)) ? ip : null));
        }
        List<String> found = new ArrayList<>();
        for (Future<String> f : futures) {
            String ip = f.get();
            if (ip != null) found.add(ip);
        }
        return found;
    }

    /** Descobre qual protocolo o IP fala. Null se não for uma TV compatível. */
    public static Protocol detect(String ip) {
        if (answersWith(new TvClient(ip, Protocol.V6, null, null), "/6/system", 200, 401)) return Protocol.V6;
        if (answersWith(new TvClient(ip, Protocol.V1, null, null), "/1/system", 200)) return Protocol.V1;
        if (isOpen(ip, AtvRemote.REMOTE_PORT) && isOpen(ip, AtvRemote.PAIR_PORT)) return Protocol.ATV;
        return null;
    }

    private static boolean answersWith(TvClient client, String path, int... okCodes) {
        try {
            int code = client.send("GET", path, null, null).code;
            for (int ok : okCodes) if (code == ok) return true;
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isOpen(String ip, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, port), 800);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Liga a TV pela rede (Wake-on-LAN). */
    public static void wakeOnLan(String mac) throws Exception {
        String hex = mac.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) throw new Failure("MAC inválido. Exemplo: AA:BB:CC:DD:EE:FF");
        byte[] macBytes = new byte[6];
        for (int i = 0; i < 6; i++) {
            macBytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        byte[] packet = new byte[102];
        for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
        for (int rep = 1; rep <= 16; rep++) System.arraycopy(macBytes, 0, packet, rep * 6, 6);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.send(new DatagramPacket(packet, packet.length,
                    InetAddress.getByName("255.255.255.255"), 9));
        }
    }

    // ---------- transporte ----------

    private static final class Response {
        final int code;
        final String body;
        final String challenge;

        Response(int code, String body, String challenge) {
            this.code = code;
            this.body = body;
            this.challenge = challenge;
        }
    }

    private static final class Digest {
        final String realm;
        final String nonce;
        final String qop;
        final String opaque;
        int nc;

        Digest(String realm, String nonce, String qop, String opaque) {
            this.realm = realm;
            this.nonce = nonce;
            this.qop = qop;
            this.opaque = opaque;
        }
    }

    private String call(String method, String path, String body) throws Exception {
        if (protocol == Protocol.V6 && authKey == null) {
            throw new Failure("A TV ainda não foi pareada.");
        }
        String full = (protocol == Protocol.V6 ? "/6" : "/1") + path;
        Response r = send(method, full, body, authorization(method, full));
        if (r.code == 401 && protocol == Protocol.V6) {
            digest = parseDigest(r.challenge);
            r = send(method, full, body, authorization(method, full));
        }
        if (r.code == 401) throw new Failure("A TV recusou o acesso. Pareie de novo.");
        if (r.code >= 400) throw new Failure("A TV respondeu com erro " + r.code + ".");
        return r.body;
    }

    private Response send(String method, String path, String body, String authorization) throws IOException {
        boolean secure = protocol == Protocol.V6;
        URL url = URI.create((secure ? "https://" : "http://") + ip + ":" + (secure ? 1926 : 1925) + path).toURL();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection) {
            // Certificado da TV é autoassinado e o endereço é só da rede local.
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(TRUST_ALL);
            https.setHostnameVerifier((host, session) -> true);
        }
        conn.setRequestMethod(method);
        conn.setConnectTimeout(2000);
        conn.setReadTimeout(4000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Accept", "application/json");
        if (authorization != null) conn.setRequestProperty("Authorization", authorization);
        if (body != null) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        String challenge = conn.getHeaderField("WWW-Authenticate");
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = in == null ? "" : readAll(in);
        return new Response(code, text, challenge);
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONObject parse(String text) {
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    // ---------- Digest (RFC 2617, MD5, qop=auth) ----------

    private static Digest parseDigest(String header) {
        if (header == null) return null;
        String realm = null, nonce = null, qop = null, opaque = null;
        Matcher m = CHALLENGE_PARAM.matcher(header);
        while (m.find()) {
            String value = m.group(2) != null ? m.group(2) : m.group(3);
            switch (m.group(1)) {
                case "realm": realm = value; break;
                case "nonce": nonce = value; break;
                case "qop": qop = value; break;
                case "opaque": opaque = value; break;
                default: break;
            }
        }
        if (nonce == null) return null;
        return new Digest(realm == null ? "" : realm, nonce, qop, opaque);
    }

    private String authorization(String method, String uri) throws Exception {
        if (digest == null || authKey == null) return null;
        digest.nc++;
        String nc = String.format(Locale.ROOT, "%08x", digest.nc);
        String cnonce = hex(randomBytes(8));
        boolean qop = digest.qop != null && digest.qop.contains("auth");

        String ha1 = md5(deviceId + ":" + digest.realm + ":" + authKey);
        String ha2 = md5(method + ":" + uri);
        String response = qop
                ? md5(ha1 + ":" + digest.nonce + ":" + nc + ":" + cnonce + ":auth:" + ha2)
                : md5(ha1 + ":" + digest.nonce + ":" + ha2);

        StringBuilder header = new StringBuilder()
                .append("Digest username=\"").append(deviceId)
                .append("\", realm=\"").append(digest.realm)
                .append("\", nonce=\"").append(digest.nonce)
                .append("\", uri=\"").append(uri)
                .append("\", response=\"").append(response).append('"');
        if (digest.opaque != null) header.append(", opaque=\"").append(digest.opaque).append('"');
        if (qop) header.append(", qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append('"');
        return header.toString();
    }

    // ---------- utilidades ----------

    private static String md5(String text) throws Exception {
        return hex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        return sb.toString();
    }

    private static SSLSocketFactory buildTrustAll() {
        try {
            TrustManager[] trustAll = {
                new X509TrustManager() {
                    @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                    @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
                    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }
            };
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustAll, new SecureRandom());
            return context.getSocketFactory();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
