package ar.hubbebe.tablet;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import java.util.ArrayList;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Locale;

/**
 * Hub Bebé para la tablet: muestra la app web en pantalla completa, la mantiene siempre al frente
 * y cuida la batería y la temperatura de un equipo que pasa todo el día enchufado.
 */
public class MainActivity extends Activity {
    static String VERSION = "1.0";

    WebView web;
    Prefs prefs;
    final Handler ui = new Handler(Looper.getMainLooper());
    TextToSpeech tts;
    LocalApi api;
    SpeechRecognizer oido;
    Ringtone timbre;
    static final int PERMISO_MIC = 42;
    final Runnable pararTimbre = this::callar;
    volatile boolean enPrimerPlano = true;
    static final int AVISO_ID = 7;

    // Estado de la batería
    volatile int nivel = -1;
    volatile boolean cargando = false;
    volatile float temp = 0f;
    volatile String salud = "";
    volatile String enchufe = "";

    // Brillo
    long ultimoToque = System.currentTimeMillis();
    float brilloActual = -1f;
    float brilloManual = -1f;
    long manualHasta = 0;

    // Eventos ya avisados (para mandar cada aviso una sola vez por cambio)
    boolean avisoCargaAlta = false, avisoCargaBaja = false, avisoTemp = false, avisoCorte = false;

    // Menú oculto: 5 toques seguidos en la esquina superior izquierda
    int toquesEsquina = 0;
    long primerToque = 0;

    ValueCallback<Uri[]> archivoCallback;
    static final int ELEGIR_ARCHIVO = 41;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        VERSION = Actualizador.nombreVersion(this);
        reinicioSiFalla();

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }

        WebView.setWebContentsDebuggingEnabled(false);
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0F4C5C"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " HubBebeTablet/" + VERSION);
        web.addJavascriptInterface(new Puente(), "AndroidHub");
        web.setWebViewClient(new Cliente());
        web.setWebChromeClient(new Cromo());
        setContentView(web);

        String url = prefs.url();
        web.loadUrl(url + (url.contains("#") ? "" : "#hub"));

        registerReceiver(bateria, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        tts = new TextToSpeech(this, st -> { if (st == TextToSpeech.SUCCESS) aplicarVoz(); });
        if (prefs.apiActiva()) { api = new LocalApi(this, 2323); api.iniciar(); }
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        enPrimerPlano = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        enPrimerPlano = true;
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(AVISO_ID); } catch (Exception ignored) {}
        pantallaCompleta();
        kiosco();
        web.onResume();
    }

    @Override
    public void onWindowFocusChanged(boolean foco) {
        super.onWindowFocusChanged(foco);
        if (foco) pantallaCompleta();
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(bateria); } catch (Exception ignored) {}
        if (api != null) api.detener();
        if (tts != null) tts.shutdown();
        callar();
        if (oido != null) oido.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // Nunca sale de la app: "atrás" solo navega dentro de la página.
        if (web.canGoBack()) web.goBack();
    }

    // ---------------------------------------------------------------- pantalla y kiosco

    void pantallaCompleta() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    boolean esDueno() {
        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isDeviceOwnerApp(getPackageName());
    }

    /** Con la app como dueña del dispositivo se bloquea en la app (sin barra, sin salir). Si no, igual queda como pantalla de inicio. */
    void kiosco() {
        if (!esDueno() || prefs.bool("kioscoPausado")) return;
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
            ComponentName admin = new ComponentName(this, Admin.class);
            dpm.setLockTaskPackages(admin, new String[]{getPackageName()});
            dpm.setKeyguardDisabled(admin, true);
            dpm.setStatusBarDisabled(admin, true);
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE) startLockTask();
        } catch (Exception ignored) {}
    }

    void salirDelKiosco() {
        prefs.set("kioscoPausado", true);
        try { stopLockTask(); } catch (Exception ignored) {}
        try {
            if (esDueno()) {
                DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(DEVICE_POLICY_SERVICE);
                ComponentName admin = new ComponentName(this, Admin.class);
                dpm.setStatusBarDisabled(admin, false);
                dpm.setKeyguardDisabled(admin, false);
            }
        } catch (Exception ignored) {}
        startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Si la app se cierra por un error, vuelve a abrirse a los 3 segundos. */
    void reinicioSiFalla() {
        Thread.UncaughtExceptionHandler previo = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
                ((AlarmManager) getSystemService(ALARM_SERVICE)).set(AlarmManager.RTC, System.currentTimeMillis() + 3000, pi);
            } catch (Exception ignored) {}
            if (previo != null) previo.uncaughtException(t, e); else System.exit(2);
        });
    }

    // ---------------------------------------------------------------- toques y brillo

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN) {
            boolean estabaAtenuada = brilloActual >= 0 && brilloActual < 0.06f && atenuadaPorReposo();
            ultimoToque = System.currentTimeMillis();
            if (estabaAtenuada) { aplicarBrillo(); return true; } // el primer toque solo despierta la pantalla
            aplicarBrillo();
            if (ev.getX() < 120 && ev.getY() < 120) {
                long ahora = System.currentTimeMillis();
                if (ahora - primerToque > 3000) { toquesEsquina = 0; primerToque = ahora; }
                if (++toquesEsquina >= 5) { toquesEsquina = 0; pedirPin(); }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    boolean esDeNoche() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int d = prefs.nocheDesde(), a = prefs.nocheHasta();
        return d > a ? (h >= d || h < a) : (h >= d && h < a);
    }

    boolean atenuadaPorReposo() {
        int min = prefs.atenuarMin();
        return min > 0 && System.currentTimeMillis() - ultimoToque > min * 60_000L;
    }

    float brilloObjetivo() {
        float b = (esDeNoche() ? prefs.brilloNoche() : prefs.brilloDia()) / 100f;
        if (brilloManual >= 0 && System.currentTimeMillis() < manualHasta) b = brilloManual;
        if (atenuadaPorReposo()) b = Math.min(b, 0.03f);
        if (temp >= prefs.tempAviso()) b = Math.min(b, 0.08f);   // menos brillo = menos calor
        if (temp >= prefs.tempCorte()) b = 0.01f;
        return Math.max(0.01f, Math.min(1f, b));
    }

    void aplicarBrillo() {
        float b = brilloObjetivo();
        if (Math.abs(b - brilloActual) < 0.005f) return;
        brilloActual = b;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = b;
        getWindow().setAttributes(lp);
    }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            aplicarBrillo();
            revisarBateria();
            revisarActualizacion();
            ui.postDelayed(this, 30_000);
        }
    };

    // ---------------------------------------------------------------- actualización automática

    long ultimaBusqueda = 0;
    volatile boolean hayNueva = false;

    /** Cada 6 horas busca una versión nueva; la instala recién cuando nadie toca la tablet hace 10 minutos. */
    void revisarActualizacion() {
        long ahora = System.currentTimeMillis();
        boolean quieta = ahora - ultimoToque > 10 * 60_000L;
        if (Actualizador.trabajando) return;
        if (hayNueva && quieta) {
            hayNueva = false; ultimaBusqueda = ahora;
            new Thread(() -> Actualizador.buscar(this, true)).start();
            return;
        }
        if (ahora - ultimaBusqueda < 6 * 3600_000L) return;
        ultimaBusqueda = ahora;
        new Thread(() -> {
            Actualizador.buscar(this, quieta);
            if (Actualizador.estado.startsWith("Hay una versión nueva")) hayNueva = true;
        }).start();
    }

    void actualizarAhora() {
        new Thread(() -> {
            Actualizador.buscar(this, true);
            ui.post(() -> new AlertDialog.Builder(this).setTitle("Actualización").setMessage(Actualizador.estado).setPositiveButton("Cerrar", null).show());
        }).start();
    }

    // ---------------------------------------------------------------- batería y temperatura

    final BroadcastReceiver bateria = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), esc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            nivel = l < 0 ? -1 : Math.round(100f * l / Math.max(1, esc));
            int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            cargando = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
            int pl = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            enchufe = pl == BatteryManager.BATTERY_PLUGGED_AC ? "cargador" : pl == BatteryManager.BATTERY_PLUGGED_USB ? "usb" : pl == 0 ? "desenchufada" : "otro";
            int h = i.getIntExtra(BatteryManager.EXTRA_HEALTH, 0);
            salud = h == BatteryManager.BATTERY_HEALTH_GOOD ? "buena" : h == BatteryManager.BATTERY_HEALTH_OVERHEAT ? "recalentada"
                : h == BatteryManager.BATTERY_HEALTH_DEAD ? "agotada" : h == BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE ? "sobrevoltaje" : "desconocida";
            revisarBateria();
        }
    };

    /** Avisa una vez por cada cambio: a la página (que manda el aviso al celular) y al webhook de Home Assistant. */
    void revisarBateria() {
        if (nivel < 0) return;
        boolean enchufada = !"desenchufada".equals(enchufe);
        if (enchufada && nivel >= prefs.cargaMax()) { if (!avisoCargaAlta) { avisoCargaAlta = true; evento("carga_completa"); } }
        else avisoCargaAlta = false;
        if (!enchufada && nivel <= prefs.cargaMin()) { if (!avisoCargaBaja) { avisoCargaBaja = true; evento("carga_baja"); } }
        else avisoCargaBaja = false;
        if (temp >= prefs.tempAviso()) { if (!avisoTemp) { avisoTemp = true; evento("temperatura_alta"); aplicarBrillo(); } }
        else if (temp <= prefs.tempAviso() - 2) { if (avisoTemp) { avisoTemp = false; evento("temperatura_normal"); aplicarBrillo(); } }
        if (temp >= prefs.tempCorte()) { if (!avisoCorte) { avisoCorte = true; evento("temperatura_critica"); aplicarBrillo(); } }
        else if (temp <= prefs.tempCorte() - 3) avisoCorte = false;
    }

    void evento(String nombre) {
        final String json = estado().toString();
        // A la página web: la app la reenvía al servidor y de ahí al celular por ntfy.
        ui.post(() -> web.evaluateJavascript("window.dispatchEvent(new CustomEvent('tablet',{detail:{evento:'" + nombre + "',estado:" + json + "}}))", null));
        // Al webhook de Home Assistant (por ejemplo, para apagar o prender el enchufe del cargador).
        String w = prefs.webhook();
        if (w.isEmpty()) return;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(w).openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(5000); c.setReadTimeout(5000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                JSONObject o = new JSONObject(json); o.put("evento", nombre);
                try (OutputStream os = c.getOutputStream()) { os.write(o.toString().getBytes(StandardCharsets.UTF_8)); }
                c.getResponseCode(); c.disconnect();
            } catch (Exception ignored) {}
        }).start();
    }

    /** Reenvía un aviso de la página (SOS, toma, remedio) al webhook de Home Assistant, que lo manda a los celulares. */
    void avisarHA(String json) {
        String w = prefs.webhook();
        if (w.isEmpty() || json == null) return;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject(json);
                HttpURLConnection c = (HttpURLConnection) new URL(w).openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(5000); c.setReadTimeout(5000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream os = c.getOutputStream()) { os.write(o.toString().getBytes(StandardCharsets.UTF_8)); }
                c.getResponseCode(); c.disconnect();
            } catch (Exception ignored) {}
        }).start();
    }

    JSONObject estado() {
        JSONObject o = new JSONObject();
        try {
            o.put("bateria", nivel);
            o.put("cargando", cargando);
            o.put("enchufe", enchufe);
            o.put("temperatura", temp);
            o.put("salud", salud);
            o.put("brillo", Math.round(brilloActual * 100));
            o.put("noche", esDeNoche());
            o.put("reposo", atenuadaPorReposo());
            o.put("kiosco", esDueno() && !prefs.bool("kioscoPausado"));
            o.put("ip", ip());
            o.put("modelo", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("android", Build.VERSION.RELEASE);
            o.put("version", VERSION);
            o.put("cargaMax", prefs.cargaMax());
            o.put("cargaMin", prefs.cargaMin());
            o.put("tempAviso", prefs.tempAviso());
        } catch (Exception ignored) {}
        return o;
    }

    String ip() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            int a = wm.getConnectionInfo().getIpAddress();
            if (a == 0) return "";
            return (a & 255) + "." + (a >> 8 & 255) + "." + (a >> 16 & 255) + "." + (a >> 24 & 255);
        } catch (Exception e) { return ""; }
    }

    // ---------------------------------------------------------------- acciones (usadas por la página y por la API local)

    void hablar(String texto) {
        if (tts == null || texto == null || texto.isEmpty()) return;
        // Voz suave: de noche, más bajita.
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean noche = prefs.nocheDesde() > prefs.nocheHasta() ? (h >= prefs.nocheDesde() || h < prefs.nocheHasta()) : (h >= prefs.nocheDesde() && h < prefs.nocheHasta());
        Bundle b = new Bundle();
        b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, noche ? 0.45f : 0.8f);
        tts.speak(texto, TextToSpeech.QUEUE_ADD, b, "hub" + System.nanoTime());
    }

    void fijarBrillo(int porc, int minutos) {
        ui.post(() -> {
            brilloManual = Math.max(1, Math.min(100, porc)) / 100f;
            manualHasta = System.currentTimeMillis() + Math.max(1, minutos) * 60_000L;
            ultimoToque = System.currentTimeMillis();
            aplicarBrillo();
        });
    }

    void despertar() { ui.post(() -> { ultimoToque = System.currentTimeMillis(); aplicarBrillo(); }); }

    void recargar() { ui.post(() -> web.reload()); }

    /** Le pasa un evento a la página, por ejemplo {"accion":"pis"} desde Home Assistant o un botón. */
    void aLaPagina(String json) {
        ui.post(() -> web.evaluateJavascript("window.dispatchEvent(new CustomEvent('hubcomando',{detail:" + json + "}))", null));
    }

    class Puente {
        @JavascriptInterface public String estado() { return MainActivity.this.estado().toString(); }
        @JavascriptInterface public void hablar(String t) { MainActivity.this.hablar(t); }
        @JavascriptInterface public void brillo(int porc, int minutos) { fijarBrillo(porc, minutos); }
        @JavascriptInterface public void despertar() { MainActivity.this.despertar(); }
        @JavascriptInterface public void recargar() { MainActivity.this.recargar(); }
        @JavascriptInterface public String version() { return VERSION; }
        @JavascriptInterface public void escuchar() { MainActivity.this.escuchar(); }
        @JavascriptInterface public void sonar(int segundos) { MainActivity.this.sonar(segundos); }
        @JavascriptInterface public void callar() { MainActivity.this.callar(); }
        @JavascriptInterface public void alerta(String titulo, String texto, int segundos) { MainActivity.this.alerta(titulo, texto, segundos); }
        @JavascriptInterface public boolean enPantalla() { return enPrimerPlano; }
        @JavascriptInterface public void avisarHA(String json) { MainActivity.this.avisarHA(json); }
        @JavascriptInterface public String voces() { return MainActivity.this.voces(); }
        @JavascriptInterface public String vozActual() {
            try { return new JSONObject().put("nombre", prefs.vozNombre()).put("tono", prefs.vozTono()).put("velocidad", prefs.vozVelocidad()).toString(); }
            catch (Exception e) { return "{}"; }
        }
        @JavascriptInterface public void configurarVoz(String nombre, int tono, int velocidad) {
            prefs.set("vozNombre", nombre == null ? "" : nombre);
            prefs.set("vozTono", Math.max(50, Math.min(200, tono)));
            prefs.set("vozVelocidad", Math.max(50, Math.min(150, velocidad)));
            ui.post(MainActivity.this::aplicarVoz);
        }
    }

    // ---------------------------------------------------------------- voz y alarma

    /** Le pasa a la página lo que se escuchó: evento 'hubvoz' con {texto} o {error}. */
    void voz(String clave, String valor) {
        String json = JSONObject.quote(valor == null ? "" : valor);
        ui.post(() -> web.evaluateJavascript("window.dispatchEvent(new CustomEvent('hubvoz',{detail:{" + clave + ":" + json + "}}))", null));
    }

    /** Escucha una frase con el reconocimiento de voz de Android (Google), en español. */
    void escuchar() {
        ui.post(() -> {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, PERMISO_MIC);
                return;
            }
            if (!SpeechRecognizer.isRecognitionAvailable(this)) { voz("error", "sin_reconocimiento"); return; }
            ultimoToque = System.currentTimeMillis(); aplicarBrillo();
            if (oido == null) {
                oido = SpeechRecognizer.createSpeechRecognizer(this);
                oido.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle p) { voz("estado", "escuchando"); }
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float r) {}
                    @Override public void onBufferReceived(byte[] b) {}
                    @Override public void onEndOfSpeech() { voz("estado", "procesando"); }
                    @Override public void onError(int e) { voz("error", e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? "no_entendi" : "error_" + e); }
                    @Override public void onResults(Bundle r) {
                        ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (l == null || l.isEmpty()) voz("error", "no_entendi"); else voz("texto", l.get(0));
                    }
                    @Override public void onPartialResults(Bundle r) {}
                    @Override public void onEvent(int t, Bundle p) {}
                });
            }
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-AR");
            i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            try { oido.cancel(); oido.startListening(i); } catch (Exception e) { voz("error", "error_inicio"); }
        });
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == PERMISO_MIC) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) escuchar();
            else voz("error", "sin_permiso");
        }
    }

    /** Suena el tono de alarma del sistema (volumen de alarmas) durante unos segundos y enciende la pantalla. */
    void sonar(int segundos) {
        ui.post(() -> {
            try {
                callar();
                Uri u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (u == null) u = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                timbre = RingtoneManager.getRingtone(this, u);
                if (timbre == null) return;
                timbre.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                if (Build.VERSION.SDK_INT >= 28) timbre.setLooping(true);
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null && am.getStreamVolume(AudioManager.STREAM_ALARM) == 0)
                    am.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_ALARM) / 2), 0);
                timbre.play();
                ultimoToque = System.currentTimeMillis(); aplicarBrillo();
                ui.removeCallbacks(pararTimbre);
                ui.postDelayed(pararTimbre, Math.max(3, Math.min(120, segundos)) * 1000L);
            } catch (Exception ignored) {}
        });
    }

    /** Aplica la voz elegida, con tono un poco más agudo y más lenta para que suene suave. */
    void aplicarVoz() {
        if (tts == null) return;
        try {
            tts.setLanguage(new Locale("es", "AR"));
            String n = prefs.vozNombre();
            if (!n.isEmpty() && tts.getVoices() != null)
                for (android.speech.tts.Voice v : tts.getVoices()) if (v.getName().equals(n)) { tts.setVoice(v); break; }
            tts.setPitch(prefs.vozTono() / 100f);
            tts.setSpeechRate(prefs.vozVelocidad() / 100f);
        } catch (Exception ignored) {}
    }

    /** Lista de voces en español instaladas en la tablet. */
    String voces() {
        org.json.JSONArray a = new org.json.JSONArray();
        try {
            if (tts != null && tts.getVoices() != null)
                for (android.speech.tts.Voice v : tts.getVoices()) {
                    if (!"es".equals(v.getLocale().getLanguage())) continue;
                    a.put(new JSONObject().put("nombre", v.getName()).put("pais", v.getLocale().getCountry())
                            .put("red", v.isNetworkConnectionRequired()).put("calidad", v.getQuality()));
                }
        } catch (Exception ignored) {}
        return a.toString();
    }

    /** Alarma completa: suena y, si hay otra app adelante (por ejemplo Spotify), muestra un aviso que vuelve al hub. */
    void alerta(String titulo, String texto, int segundos) {
        sonar(segundos);
        if (enPrimerPlano) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("alarmas") == null) {
                NotificationChannel ch = new NotificationChannel("alarmas", "Alarmas del bebé", NotificationManager.IMPORTANCE_HIGH);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
            Intent abrir = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            PendingIntent pi = PendingIntent.getActivity(this, 1, abrir, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, "alarmas")
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(titulo).setContentText(texto)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setContentIntent(pi).setFullScreenIntent(pi, true)
                    .setAutoCancel(true).build();
            nm.notify(AVISO_ID, n);
            try { startActivity(abrir); } catch (Exception ignored) {} // si Android lo permite, vuelve directo al hub
        } catch (Exception ignored) {}
    }

    void callar() {
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(AVISO_ID); } catch (Exception ignored) {}
        try { if (timbre != null && timbre.isPlaying()) timbre.stop(); } catch (Exception ignored) {}
    }

    // ---------------------------------------------------------------- web

    class Cliente extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            String host = u.getHost() == null ? "" : u.getHost();
            String propio = Uri.parse(prefs.url()).getHost();
            if (("http".equals(u.getScheme()) || "https".equals(u.getScheme())) && (host.equals(propio) || host.endsWith(".supabase.co"))) return false;
            try { startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {}
            return true;
        }

        @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
            if (!r.isForMainFrame()) return;
            v.loadData("<html><body style='background:#0F4C5C;color:#fff;font:22px sans-serif;display:grid;place-items:center;height:90vh;text-align:center'>"
                + "<div>Sin conexión a internet.<br><small>Reintentando en unos segundos…</small></div></body></html>", "text/html; charset=utf-8", "utf-8");
            ui.postDelayed(() -> v.loadUrl(prefs.url()), 15_000);
        }
    }

    class Cromo extends WebChromeClient {
        @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
            if (archivoCallback != null) archivoCallback.onReceiveValue(null);
            archivoCallback = cb;
            try { startActivityForResult(params.createIntent(), ELEGIR_ARCHIVO); }
            catch (Exception e) { archivoCallback = null; return false; }
            return true;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == ELEGIR_ARCHIVO && archivoCallback != null) {
            archivoCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            archivoCallback = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    // ---------------------------------------------------------------- menú oculto

    void pedirPin() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setHint("PIN");
        new AlertDialog.Builder(this).setTitle("Menú de la tablet").setView(in)
            .setPositiveButton("Entrar", (d, w) -> { if (in.getText().toString().equals(prefs.pin())) menu(); })
            .setNegativeButton("Cancelar", null).show();
    }

    void menu() {
        String[] op = {"Recargar la página", "Ajustes de pantalla, batería y temperatura", "Estado y API para Home Assistant",
            "Buscar actualización ahora",
            esDueno() && !prefs.bool("kioscoPausado") ? "Salir del modo kiosco (ir a Ajustes de Android)" : "Volver a activar el modo kiosco"};
        new AlertDialog.Builder(this).setTitle("Hub Bebé " + VERSION).setItems(op, (d, i) -> {
            if (i == 0) recargar();
            else if (i == 1) ajustes();
            else if (i == 2) infoApi();
            else if (i == 3) actualizarAhora();
            else if (op[4].startsWith("Salir")) salirDelKiosco();
            else { prefs.set("kioscoPausado", false); kiosco(); }
        }).show();
    }

    void ajustes() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(48, 16, 48, 16);
        String[][] campos = {
            {"brilloDia", "Brillo de día (%)"}, {"brilloNoche", "Brillo de noche (%)"},
            {"nocheDesde", "La noche empieza a las (hora)"}, {"nocheHasta", "La noche termina a las (hora)"},
            {"atenuarMin", "Atenuar tras minutos sin tocar (0 = nunca)"},
            {"tempAviso", "Temperatura de aviso (°C)"}, {"tempCorte", "Temperatura crítica: pantalla al mínimo (°C)"},
            {"cargaMax", "Aviso para cortar carga al llegar a (%)"}, {"cargaMin", "Aviso para volver a cargar al bajar a (%)"},
        };
        int[] val = {prefs.brilloDia(), prefs.brilloNoche(), prefs.nocheDesde(), prefs.nocheHasta(), prefs.atenuarMin(),
            prefs.tempAviso(), prefs.tempCorte(), prefs.cargaMax(), prefs.cargaMin()};
        EditText[] ed = new EditText[campos.length];
        for (int i = 0; i < campos.length; i++) {
            TextView t = new TextView(this); t.setText(campos[i][1]); t.setPadding(0, 18, 0, 0); l.addView(t);
            ed[i] = new EditText(this); ed[i].setInputType(InputType.TYPE_CLASS_NUMBER); ed[i].setText(String.valueOf(val[i])); l.addView(ed[i]);
        }
        TextView tw = new TextView(this); tw.setText("Webhook de Home Assistant (opcional)"); tw.setPadding(0, 18, 0, 0); l.addView(tw);
        EditText wh = new EditText(this); wh.setInputType(InputType.TYPE_TEXT_VARIATION_URI); wh.setText(prefs.webhook());
        wh.setHint("http://192.168.0.10:8123/api/webhook/tablet_bebe"); l.addView(wh);
        TextView tu = new TextView(this); tu.setText("Dirección de la app"); tu.setPadding(0, 18, 0, 0); l.addView(tu);
        EditText ur = new EditText(this); ur.setInputType(InputType.TYPE_TEXT_VARIATION_URI); ur.setText(prefs.url()); l.addView(ur);
        TextView tp = new TextView(this); tp.setText("PIN de este menú"); tp.setPadding(0, 18, 0, 0); l.addView(tp);
        EditText pin = new EditText(this); pin.setInputType(InputType.TYPE_CLASS_NUMBER); pin.setText(prefs.pin()); l.addView(pin);
        ScrollView sv = new ScrollView(this); sv.addView(l);
        new AlertDialog.Builder(this).setTitle("Ajustes").setView(sv).setPositiveButton("Guardar", (d, w) -> {
            for (int i = 0; i < campos.length; i++) {
                try { prefs.set(campos[i][0], Integer.parseInt(ed[i].getText().toString().trim())); } catch (Exception ignored) {}
            }
            prefs.set("webhook", wh.getText().toString().trim());
            String u = ur.getText().toString().trim();
            if (u.startsWith("https://")) prefs.set("url", u.endsWith("/") ? u : u + "/");
            if (pin.getText().toString().trim().length() >= 4) prefs.set("pin", pin.getText().toString().trim());
            brilloActual = -1; aplicarBrillo(); revisarBateria();
        }).setNegativeButton("Cancelar", null).show();
    }

    void infoApi() {
        String ip = ip();
        String txt = "Batería: " + nivel + "% · " + (cargando ? "cargando" : "sin cargar") + " (" + enchufe + ")\n"
            + "Temperatura: " + temp + " °C · salud: " + salud + "\n"
            + "Modo kiosco total: " + (esDueno() ? "sí" : "no (ver LEEME)") + "\n"
            + "Versión: " + VERSION + (Actualizador.estado.isEmpty() ? "" : " · " + Actualizador.estado) + "\n\n"
            + "API local para Home Assistant\n"
            + "Dirección: http://" + (ip.isEmpty() ? "IP-de-la-tablet" : ip) + ":2323\n"
            + "Clave: " + prefs.apiToken() + "\n\n"
            + "Ejemplos:\n/estado?clave=…\n/brillo?valor=30&minutos=10&clave=…\n/hablar?texto=Hola&clave=…\n/despertar?clave=…\n/recargar?clave=…\n/comando?accion=pis&clave=…";
        new AlertDialog.Builder(this).setTitle("Estado de la tablet").setMessage(txt).setPositiveButton("Cerrar", null).show();
    }
}
