package app.sempilha;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Android TV Remote v2, o protocolo do app Google TV: pareamento na porta 6467 e comandos na 6466,
 * os dois sobre TLS com certificado do cliente. Mensagens protobuf com o tamanho na frente.
 */
final class AtvRemote {

    static final int REMOTE_PORT = 6466;
    static final int PAIR_PORT = 6467;

    // ping, teclas, ligar/desligar, volume e abrir apps
    private static final int FEATURES = 1 | 2 | 32 | 64 | 512;
    private static final int SHORT_PRESS = 3;

    private final String host;
    private final String identity;
    private Session session;

    AtvRemote(String host, String identity) {
        this.host = host;
        this.identity = identity;
    }

    // ---------- identidade do aparelho ----------

    /** Gera a chave e o certificado autoassinado que a TV passa a reconhecer depois do pareamento. */
    static String newIdentity() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();

        byte[] algorithm = der(0x30, der(0x06, new byte[] {
                0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B}), der(0x05));
        byte[] name = der(0x30, der(0x31, der(0x30,
                der(0x06, new byte[] {0x55, 0x04, 0x03}),
                der(0x0C, "Sem Pilha".getBytes(StandardCharsets.UTF_8)))));
        byte[] validity = der(0x30,
                der(0x17, "200101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] serial = der(0x02, BigInteger.valueOf(System.currentTimeMillis()).toByteArray());
        byte[] body = der(0x30, serial, algorithm, name, validity, name, pair.getPublic().getEncoded());

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(body);
        byte[] cert = der(0x30, body, algorithm, der(0x03, new byte[] {0}, signer.sign()));

        Base64.Encoder base64 = Base64.getEncoder();
        return base64.encodeToString(pair.getPrivate().getEncoded()) + "." + base64.encodeToString(cert);
    }

    private static byte[] der(int tag, byte[]... parts) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] part : parts) content.write(part);
        int length = content.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (length < 128) {
            out.write(length);
        } else if (length < 256) {
            out.write(0x81);
            out.write(length);
        } else {
            out.write(0x82);
            out.write(length >> 8);
            out.write(length);
        }
        content.writeTo(out);
        return out.toByteArray();
    }

    private static Certificate certificateOf(String identity) throws Exception {
        byte[] cert = Base64.getDecoder().decode(identity.substring(identity.indexOf('.') + 1));
        return CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(cert));
    }

    private static SSLSocket open(String host, int port, String identity, int readTimeout) throws Exception {
        PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(
                Base64.getDecoder().decode(identity.substring(0, identity.indexOf('.')))));
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry("tv", key, new char[0], new Certificate[] {certificateOf(identity)});
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, new char[0]);

        // A TV usa certificado autoassinado; a confiança vem do código digitado no pareamento.
        TrustManager[] trustTv = {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trustTv, new SecureRandom());

        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(host, port), 3000);
        plain.setSoTimeout(readTimeout);
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(plain, host, port, true);
        socket.startHandshake();
        return socket;
    }

    // ---------- pareamento ----------

    /** Pareamento aberto: a TV está mostrando um código de 6 caracteres. */
    static final class Pairing {
        private final SSLSocket socket;
        private final String identity;

        private Pairing(SSLSocket socket, String identity) {
            this.socket = socket;
            this.identity = identity;
        }

        /** Envia o código digitado. */
        void finish(String code) throws Exception {
            String clean = code.trim().toUpperCase(java.util.Locale.ROOT);
            if (!clean.matches("[0-9A-F]{6}")) {
                throw new TvClient.Failure("O código tem 6 caracteres (números e letras de A a F).");
            }
            RSAPublicKey client = (RSAPublicKey) certificateOf(identity).getPublicKey();
            RSAPublicKey server = (RSAPublicKey) socket.getSession().getPeerCertificates()[0].getPublicKey();
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(unsigned(client.getModulus()));
            sha.update(unsigned(client.getPublicExponent()));
            sha.update(unsigned(server.getModulus()));
            sha.update(unsigned(server.getPublicExponent()));
            sha.update((byte) Integer.parseInt(clean.substring(2, 4), 16));
            sha.update((byte) Integer.parseInt(clean.substring(4, 6), 16));
            byte[] secret = sha.digest();
            if ((secret[0] & 0xFF) != Integer.parseInt(clean.substring(0, 2), 16)) {
                throw new TvClient.Failure("Código incorreto. Confira o que está na tela da TV.");
            }
            try {
                writeFrame(socket.getOutputStream(), outer(40, new Proto().bytes(1, secret)));
                expect(socket.getInputStream(), 41);
            } finally {
                socket.setSoTimeout(500); // o close do TLS espera a resposta da TV
                socket.close();
            }
        }
    }

    static Pairing startPairing(String host, String identity) throws Exception {
        SSLSocket socket = open(host, PAIR_PORT, identity, 10000);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            writeFrame(out, outer(10, new Proto().string(1, "atvremote").string(2, "Sem Pilha")));
            expect(in, 11);
            Proto hex = new Proto().number(1, 3).number(2, 6);
            writeFrame(out, outer(20, new Proto().message(1, hex).number(3, 1)));
            expect(in, 20);
            writeFrame(out, outer(30, new Proto().message(1, hex).number(2, 1)));
            expect(in, 31);
            // o usuário pode demorar para digitar o código
            socket.setSoTimeout(30000);
            return new Pairing(socket, identity);
        } catch (Exception e) {
            socket.close();
            throw e;
        }
    }

    private static Proto outer(int field, Proto payload) {
        return new Proto().number(1, 2).number(2, 200).message(field, payload);
    }

    private static void expect(InputStream in, int field) throws Exception {
        boolean ok = false;
        boolean found = false;
        for (Field f : parse(readFrame(in))) {
            if (f.number == 2) ok = f.value == 200;
            if (f.number == field) found = true;
        }
        if (!ok || !found) throw new TvClient.Failure("A TV recusou o pareamento. Tente de novo.");
    }

    // ---------- comandos ----------

    private final class Session extends Thread {
        final SSLSocket socket;
        final CountDownLatch ready = new CountDownLatch(1);
        volatile boolean alive = true;
        volatile boolean powered;

        Session(SSLSocket socket) {
            this.socket = socket;
            setDaemon(true);
        }

        synchronized void send(Proto message) throws IOException {
            writeFrame(socket.getOutputStream(), message);
        }

        @Override
        public void run() {
            try {
                InputStream in = socket.getInputStream();
                while (true) handle(parse(readFrame(in)));
            } catch (Exception e) {
                // conexão encerrada; o próximo comando reconecta
            } finally {
                shutdown();
                ready.countDown();
            }
        }

        private void handle(List<Field> message) throws Exception {
            for (Field f : message) {
                if (f.number == 1) {          // configuração
                    Proto device = new Proto().number(3, 1).string(4, "1")
                            .string(5, "atvremote").string(6, "1.0.0");
                    send(new Proto().message(1, new Proto().number(1, FEATURES).message(2, device)));
                } else if (f.number == 2) {   // ativar
                    send(new Proto().message(2, new Proto().number(1, FEATURES)));
                } else if (f.number == 8) {   // ping
                    long value = 0;
                    for (Field p : parse(f.data)) if (p.number == 1) value = p.value;
                    send(new Proto().message(9, new Proto().number(1, value)));
                } else if (f.number == 40) {  // ligada ou em espera
                    powered = false;
                    for (Field p : parse(f.data)) if (p.number == 1) powered = p.value != 0;
                    ready.countDown();
                }
            }
        }

        void shutdown() {
            alive = false;
            try {
                socket.setSoTimeout(500);
                socket.close();
            } catch (IOException ignored) {
                // já fechado
            }
        }
    }

    private synchronized Session session() throws Exception {
        if (session != null && session.alive) return session;
        // a TV manda um ping a cada 5 s; 16 s de silêncio é conexão morta
        Session fresh = new Session(open(host, REMOTE_PORT, identity, 16000));
        fresh.start();
        if (!fresh.ready.await(6, TimeUnit.SECONDS) || !fresh.alive) {
            fresh.shutdown();
            throw new TvClient.Failure("A TV recusou o acesso. Pareie de novo.");
        }
        session = fresh;
        return fresh;
    }

    private void send(Proto message) throws Exception {
        try {
            session().send(message);
        } catch (IOException first) {
            close();
            session().send(message);
        }
    }

    void key(int keyCode) throws Exception {
        send(new Proto().message(10, new Proto().number(1, keyCode).number(2, SHORT_PRESS)));
    }

    void openLink(String link) throws Exception {
        send(new Proto().message(90, new Proto().string(1, link)));
    }

    boolean isPowerOn() throws Exception {
        return session().powered;
    }

    synchronized void close() {
        if (session != null) session.shutdown();
        session = null;
    }

    // ---------- protobuf ----------

    private static final class Proto {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Proto number(int field, long value) {
            varint(out, (long) field << 3);
            varint(out, value);
            return this;
        }

        Proto bytes(int field, byte[] data) {
            varint(out, ((long) field << 3) | 2);
            varint(out, data.length);
            out.write(data, 0, data.length);
            return this;
        }

        Proto string(int field, String value) {
            return bytes(field, value.getBytes(StandardCharsets.UTF_8));
        }

        Proto message(int field, Proto value) {
            return bytes(field, value.out.toByteArray());
        }
    }

    private static final class Field {
        int number;
        long value;
        byte[] data = new byte[0];
    }

    private static void varint(OutputStream out, long value) {
        try {
            while ((value & ~0x7FL) != 0) {
                out.write((int) ((value & 0x7F) | 0x80));
                value >>>= 7;
            }
            out.write((int) value);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long readVarint(InputStream in) throws IOException {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("varint inválido");
    }

    private static byte[] readExact(InputStream in, long length) throws IOException {
        if (length < 0 || length > 1 << 20) throw new IOException("tamanho inválido");
        byte[] data = new byte[(int) length];
        int done = 0;
        while (done < data.length) {
            int n = in.read(data, done, data.length - done);
            if (n < 0) throw new EOFException();
            done += n;
        }
        return data;
    }

    private static byte[] readFrame(InputStream in) throws IOException {
        return readExact(in, readVarint(in));
    }

    private static void writeFrame(OutputStream out, Proto message) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        varint(frame, message.out.size());
        message.out.writeTo(frame);
        out.write(frame.toByteArray());
        out.flush();
    }

    private static List<Field> parse(byte[] data) throws IOException {
        InputStream in = new java.io.ByteArrayInputStream(data);
        List<Field> fields = new ArrayList<>();
        while (in.available() > 0) {
            long tag = readVarint(in);
            Field f = new Field();
            f.number = (int) (tag >>> 3);
            int type = (int) (tag & 7);
            if (type == 0) f.value = readVarint(in);
            else if (type == 2) f.data = readExact(in, readVarint(in));
            else if (type == 1) readExact(in, 8);
            else if (type == 5) readExact(in, 4);
            else throw new IOException("protobuf inválido");
            fields.add(f);
        }
        return fields;
    }

    private static byte[] unsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes[0] != 0) return bytes;
        return java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
    }
}
