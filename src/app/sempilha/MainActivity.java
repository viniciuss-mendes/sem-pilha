package app.sempilha;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.method.DigitsKeyListener;
import android.text.style.ForegroundColorSpan;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {

    private static final Pattern IP = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");

    // botão -> tecla enviada à TV; os marcados repetem enquanto segurados
    private static final Object[][] KEYS = {
            {R.id.mudo, "Mute", false},
            {R.id.entrada, "Source", false},
            {R.id.volMais, "VolumeUp", true},
            {R.id.volMenos, "VolumeDown", true},
            {R.id.canalMais, "ChannelStepUp", true},
            {R.id.canalMenos, "ChannelStepDown", true},
            {R.id.voltar, "Back", false},
            {R.id.inicio, "Home", false},
            {R.id.opcoes, "Options", false},
            {R.id.retroceder, "Rewind", false},
            {R.id.tocar, "PlayPause", false},
            {R.id.avancar, "FastForward", false},
    };

    // botão, trecho do pacote do app na TV e cor do marcador
    private static final Object[][] APPS = {
            {R.id.netflix, "netflix", 0xFFFF4B55},
            {R.id.youtube, "youtube", 0xFFFF7A45},
            {R.id.prime, "amazonvideo", 0xFF35C5FF},
            {R.id.disney, "disney", 0xFF7C9BFF},
            {R.id.globoplay, "globo", 0xFFFF5FA8},
            {R.id.spotify, "spotify", 0xFF4BE083},
    };

    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService scanPool = Executors.newFixedThreadPool(64);

    private TvClient tv;
    private boolean scanning;

    private View setupView;
    private View remoteView;
    private View backRow;
    private View progress;
    private View ipBox;
    private View pinBox;
    private View scanButton;
    private TextView statusText;
    private TextView setupMsg;
    private EditText ipInput;
    private EditText macInput;
    private EditText pinInput;

    // pareamento em andamento, entre o pedido do código e a confirmação
    private TvClient pendingClient;
    private TvClient.Pairing pendingPairing;
    private String pendingDeviceId;
    private String pendingIp;
    private String pendingMac;

    // Repetição ao segurar volume e canal.
    private String repeatKey;
    private final AtomicBoolean repeatBusy = new AtomicBoolean(false);
    private final Runnable repeatTick = new Runnable() {
        @Override
        public void run() {
            if (repeatKey == null) return;
            if (repeatBusy.compareAndSet(false, true)) {
                final String key = repeatKey;
                io.execute(() -> {
                    try {
                        TvClient client = tv;
                        if (client != null) client.key(key);
                    } catch (Exception ignored) {
                        // repetição é best-effort; o toque inicial já mostra erros
                    } finally {
                        repeatBusy.set(false);
                    }
                });
            }
            ui.postDelayed(this, 250);
        }
    };

    // ---------- ciclo de vida ----------

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        setContentView(R.layout.activity_main);
        bindViews();

        loadConfig();
        if (isPaired()) {
            showRemote();
        } else {
            showSetup();
            startScan(); // primeira vez: procura e conecta sozinho
        }
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (remoteView.getVisibility() == View.VISIBLE) checkConnection();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopRepeat();
        closeConnection();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
        scanPool.shutdownNow();
    }

    // ---------- tela ----------

    private void bindViews() {
        setupView = findViewById(R.id.conexao);
        remoteView = findViewById(R.id.controle);
        backRow = findViewById(R.id.voltarControle);
        progress = findViewById(R.id.espera);
        ipBox = findViewById(R.id.caixaIp);
        pinBox = findViewById(R.id.caixaCodigo);
        statusText = findViewById(R.id.estado);
        setupMsg = findViewById(R.id.aviso);
        ipInput = findViewById(R.id.ip);
        macInput = findViewById(R.id.mac);
        pinInput = findViewById(R.id.codigo);
        // o teclado numérico padrão aceita um ponto só; o IP precisa de três
        ipInput.setKeyListener(DigitsKeyListener.getInstance("0123456789."));

        findViewById(R.id.ajustes).setOnClickListener(v -> showSetup());
        statusText.setOnClickListener(v -> {
            if (remoteView.getVisibility() != View.VISIBLE) return;
            showSetup();
            startScan();
        });
        scanButton = findViewById(R.id.procurar);
        scanButton.setOnClickListener(v -> startScan());
        findViewById(R.id.manual).setOnClickListener(v -> ipBox.setVisibility(View.VISIBLE));
        findViewById(R.id.conectar).setOnClickListener(v -> connect(
                ipInput.getText().toString().trim(), macInput.getText().toString().trim()));
        findViewById(R.id.confirmar).setOnClickListener(v -> confirmPin());
        pinInput.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            confirmPin();
            return true;
        });
        backRow.setOnClickListener(v -> showRemote());

        findViewById(R.id.ligar).setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            togglePower();
        });
        for (Object[] key : KEYS) bindKey(findViewById((Integer) key[0]), (String) key[1], (Boolean) key[2]);
        for (Object[] app : APPS) {
            TextView button = findViewById((Integer) app[0]);
            String name = button.getText().toString();
            SpannableString label = new SpannableString("●  " + name);
            label.setSpan(new ForegroundColorSpan((Integer) app[2]), 0, 1, 0);
            button.setText(label);
            button.setContentDescription("Abrir " + name);
            button.setOnClickListener(v -> launchApp(name, (String) app[1]));
        }

        DpadView dpad = findViewById(R.id.direcional);
        dpad.setListener(new DpadView.Listener() {
            @Override public void onKeyPressed(String key) {
                press(key, !"Confirm".equals(key));
            }

            @Override public void onKeyReleased() {
                stopRepeat();
            }
        });

        Typeface regular = font(500);
        Typeface bold = font(750);
        applyFont(findViewById(R.id.pagina), regular, bold);
        dpad.setTypeface(bold);
    }

    private Typeface font(int weight) {
        return new Typeface.Builder(getAssets(), "bricolage.ttf")
                .setFontVariationSettings("'wght' " + weight + ", 'opsz' 24")
                .build();
    }

    private void applyFont(View view, Typeface regular, Typeface bold) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            boolean heavy = text.getTypeface() != null && text.getTypeface().isBold();
            text.setTypeface(heavy ? bold : regular);
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) applyFont(group.getChildAt(i), regular, bold);
        }
    }

    private void press(String key, boolean repeats) {
        sendKey(key);
        if (repeats) {
            repeatKey = key;
            ui.removeCallbacks(repeatTick);
            ui.postDelayed(repeatTick, 450);
        }
    }

    private void bindKey(View button, String key, boolean repeats) {
        button.setOnClickListener(v -> sendKey(key)); // teclado e leitor de tela
        button.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.setPressed(true);
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    press(key, repeats);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.setPressed(false);
                    stopRepeat();
                    return true;
                default:
                    return false;
            }
        });
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(setupView.getWindowToken(), 0);
    }

    // ---------- configuração salva ----------

    private void closeConnection() {
        TvClient client = tv;
        if (client != null) io.execute(client::close);
    }

    private void loadConfig() {
        closeConnection();
        String ip = prefs.getString("ip", null);
        String protocol = prefs.getString("protocol", null);
        if (ip == null || protocol == null) {
            tv = null;
            return;
        }
        tv = new TvClient(ip, TvClient.Protocol.valueOf(protocol),
                prefs.getString("deviceId", null), prefs.getString("authKey", null));
    }

    private boolean isPaired() {
        if (tv == null) return false;
        return tv.protocol() == TvClient.Protocol.V1 || prefs.getString("authKey", null) != null;
    }

    private void savePairing(String ip, String mac, TvClient.Protocol protocol, String deviceId, String authKey) {
        prefs.edit()
                .putString("ip", ip)
                .putString("mac", mac)
                .putString("protocol", protocol.name())
                .putString("deviceId", deviceId)
                .putString("authKey", authKey)
                .apply();
        loadConfig();
    }

    // ---------- conexão e pareamento ----------

    private void showSetup() {
        setupView.setVisibility(View.VISIBLE);
        remoteView.setVisibility(View.GONE);
        backRow.setVisibility(isPaired() ? View.VISIBLE : View.GONE);
        statusText.setText(isPaired() ? "Configurando" : "Nenhuma TV conectada");
        ipInput.setText(prefs.getString("ip", ""));
        macInput.setText(prefs.getString("mac", ""));
        ipBox.setVisibility(View.GONE);
        pinBox.setVisibility(View.GONE);
        scanButton.setVisibility(View.VISIBLE);
        setupMsg.setText("Ligue a TV e use a mesma Wi-Fi nos dois.");
    }

    private void showRemote() {
        loadConfig();
        setupView.setVisibility(View.GONE);
        remoteView.setVisibility(View.VISIBLE);
        hideKeyboard();
        pinInput.clearFocus();
        checkConnection();
    }

    private void checkConnection() {
        TvClient client = tv;
        if (client == null) return;
        setStatus("Verificando…", R.color.apoio);
        io.execute(() -> {
            try {
                boolean on = client.isPowerOn();
                ui.post(() -> setStatus(on ? "TV ligada" : "TV em espera", R.color.ok));
            } catch (Exception e) {
                ui.post(() -> setStatus("Sem resposta. Toque para procurar a TV", R.color.ligar));
            }
        });
    }

    private void setStatus(String text, int color) {
        SpannableString line = new SpannableString("●  " + text);
        line.setSpan(new ForegroundColorSpan(getColor(color)), 0, 1, 0);
        statusText.setText(line);
    }

    private void startScan() {
        if (scanning) return;
        scanning = true;
        progress.setVisibility(View.VISIBLE);
        pinBox.setVisibility(View.GONE);
        scanButton.setVisibility(View.GONE);
        setupMsg.setText("Procurando a TV na sua Wi-Fi…");
        new Thread(() -> {
            String found = null;
            String problem = "Não achei a TV. Confira se ela está ligada na mesma Wi-Fi ou digite o IP.";
            try {
                List<String> prefixes = TvClient.localSubnetPrefixes();
                if (prefixes.isEmpty()) problem = "Ligue o Wi-Fi do celular para achar a TV.";
                for (String prefix : prefixes) {
                    for (String ip : TvClient.findOpenHosts(prefix, scanPool)) {
                        if (found == null && TvClient.detect(ip) != null) found = ip;
                    }
                    if (found != null) break;
                }
            } catch (Exception e) {
                problem = "Não consegui procurar na rede. Digite o IP da TV.";
            }
            String ip = found;
            String message = problem;
            ui.post(() -> {
                scanning = false;
                progress.setVisibility(View.GONE);
                scanButton.setVisibility(View.VISIBLE);
                // o usuário pode ter voltado ao controle enquanto a busca corria
                if (setupView.getVisibility() != View.VISIBLE) return;
                if (ip == null) {
                    setupMsg.setText(message);
                } else {
                    ipInput.setText(ip);
                    connect(ip, macInput.getText().toString().trim());
                }
            });
        }, "procura-tv").start();
    }

    private void connect(String ip, String mac) {
        if (!IP.matcher(ip).matches()) {
            setupMsg.setText("IP inválido. Exemplo: 192.168.0.20");
            return;
        }
        setupMsg.setText("Conectando…");
        io.execute(() -> {
            try {
                TvClient.Protocol protocol = TvClient.detect(ip);
                if (protocol == null) {
                    throw new TvClient.Failure("Nenhuma TV compatível nesse IP. Confira o endereço e se ela está ligada.");
                }
                if (protocol == TvClient.Protocol.V1) {
                    ui.post(() -> {
                        savePairing(ip, mac, protocol, null, null);
                        showRemote();
                    });
                    return;
                }
                // reaproveita o pareamento salvo (mesmo que o IP da TV tenha mudado), se ainda for aceito
                String savedId = prefs.getString("deviceId", null);
                String savedKey = prefs.getString("authKey", null);
                if (savedKey != null && protocol.name().equals(prefs.getString("protocol", null))
                        && stillAccepted(new TvClient(ip, protocol, savedId, savedKey))) {
                    ui.post(() -> {
                        savePairing(ip, mac, protocol, savedId, savedKey);
                        showRemote();
                    });
                    return;
                }
                String deviceId = TvClient.newDeviceId();
                TvClient client = new TvClient(ip, protocol, deviceId, null);
                TvClient.Pairing pairing = client.pairRequest();
                ui.post(() -> {
                    pendingClient = client;
                    pendingPairing = pairing;
                    pendingDeviceId = deviceId;
                    pendingIp = ip;
                    pendingMac = mac;
                    pinBox.setVisibility(View.VISIBLE);
                    scanButton.setVisibility(View.GONE);
                    pinInput.requestFocus();
                    setupMsg.setText("Olhe para a TV e digite o código que apareceu.");
                });
            } catch (Exception e) {
                String message = messageOf(e);
                ui.post(() -> setupMsg.setText(message));
            }
        });
    }

    private static boolean stillAccepted(TvClient client) {
        try {
            client.isPowerOn();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            client.close();
        }
    }

    private void confirmPin() {
        TvClient client = pendingClient;
        if (client == null) {
            setupMsg.setText("Procure a TV de novo para receber um código.");
            return;
        }
        String pin = pinInput.getText().toString().trim();
        TvClient.Pairing pairing = pendingPairing;
        String deviceId = pendingDeviceId;
        String ip = pendingIp;
        String mac = pendingMac;
        io.execute(() -> {
            try {
                String authKey = client.pairGrant(pairing, pin);
                ui.post(() -> {
                    savePairing(ip, mac, client.protocol(), deviceId, authKey);
                    pendingClient = null;
                    pinInput.setText("");
                    toast("TV conectada");
                    showRemote();
                });
            } catch (Exception e) {
                String message = messageOf(e);
                ui.post(() -> {
                    setupMsg.setText(message);
                    scanButton.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    // ---------- comandos ----------

    private void sendKey(String key) {
        TvClient client = tv;
        if (client == null) return;
        io.execute(() -> {
            try {
                client.key(key);
            } catch (Exception e) {
                String message = messageOf(e);
                ui.post(() -> toast(message));
            }
        });
    }

    private void togglePower() {
        TvClient client = tv;
        if (client == null) return;
        String mac = prefs.getString("mac", "");
        io.execute(() -> {
            try {
                boolean turningOn = client.togglePower(mac);
                String message = !turningOn ? "Desligando a TV"
                        : mac.isEmpty() ? "Ligando… sem MAC cadastrado, a TV pode não acordar"
                        : "Ligando a TV (pode levar alguns segundos)";
                ui.post(() -> toast(message));
            } catch (Exception e) {
                String message = messageOf(e);
                ui.post(() -> toast(message));
            }
        });
    }

    private void launchApp(String name, String needle) {
        TvClient client = tv;
        if (client == null) return;
        io.execute(() -> {
            try {
                String message = client.openApp(needle) ? "Abrindo " + name : name + " não está instalado nesta TV.";
                ui.post(() -> toast(message));
            } catch (Exception e) {
                String message = messageOf(e);
                ui.post(() -> toast("Não consegui abrir " + name + ". " + message));
            }
        });
    }

    private void stopRepeat() {
        repeatKey = null;
        ui.removeCallbacks(repeatTick);
    }

    private static String messageOf(Exception e) {
        if (e instanceof TvClient.Failure) return e.getMessage();
        return "Não consegui falar com a TV. Ela está ligada e na mesma Wi-Fi?";
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
