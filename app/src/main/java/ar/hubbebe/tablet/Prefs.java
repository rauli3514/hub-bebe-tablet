package ar.hubbebe.tablet;

import android.content.Context;
import android.content.SharedPreferences;
import java.security.SecureRandom;

/** Ajustes guardados en la tablet. Se cambian desde el menú oculto (5 toques en la esquina superior izquierda). */
public class Prefs {
    private final SharedPreferences p;

    Prefs(Context c) {
        p = c.getSharedPreferences("hub", Context.MODE_PRIVATE);
        if (p.getString("apiToken", "").isEmpty()) {
            // Clave para la API local (Home Assistant): se genera una sola vez.
            String abc = "abcdefghjkmnpqrstuvwxyz23456789";
            SecureRandom r = new SecureRandom();
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 20; i++) s.append(abc.charAt(r.nextInt(abc.length())));
            p.edit().putString("apiToken", s.toString()).apply();
        }
    }

    String pin() { return p.getString("pin", "1234"); }
    String url() { return p.getString("url", "https://hub-bebe.vercel.app/"); }
    int brilloDia() { return p.getInt("brilloDia", 70); }
    int brilloNoche() { return p.getInt("brilloNoche", 12); }
    int nocheDesde() { return p.getInt("nocheDesde", 22); }
    int nocheHasta() { return p.getInt("nocheHasta", 7); }
    int atenuarMin() { return p.getInt("atenuarMin", 5); }
    int tempAviso() { return p.getInt("tempAviso", 40); }
    int tempCorte() { return p.getInt("tempCorte", 45); }
    int cargaMax() { return p.getInt("cargaMax", 80); }
    int cargaMin() { return p.getInt("cargaMin", 40); }
    String webhook() { return p.getString("webhook", ""); }
    String apiToken() { return p.getString("apiToken", ""); }
    boolean apiActiva() { return p.getBoolean("apiActiva", true); }
    boolean bool(String k) { return p.getBoolean(k, false); }
    // Voz: tono y velocidad en centésimas (115 = 1.15), nombre de la voz elegida ("" = la del sistema)
    int vozTono() { return p.getInt("vozTono", 115); }
    int vozVelocidad() { return p.getInt("vozVelocidad", 85); }
    String vozNombre() { return p.getString("vozNombre", ""); }

    void set(String k, int v) { p.edit().putInt(k, v).apply(); }
    void set(String k, String v) { p.edit().putString(k, v).apply(); }
    void set(String k, boolean v) { p.edit().putBoolean(k, v).apply(); }
}
