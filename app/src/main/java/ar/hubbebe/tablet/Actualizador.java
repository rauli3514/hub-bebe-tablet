package ar.hubbebe.tablet;

import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Actualización automática desde GitHub Releases (repositorio público, APK firmada con la llave del proyecto).
 * Con la app como dueña del dispositivo (modo kiosco total) se instala sola; si no, Android pide confirmar.
 */
public class Actualizador {
    static final String API = "https://api.github.com/repos/rauli3514/hub-bebe-tablet/releases/latest";
    static volatile String estado = "";
    static volatile boolean trabajando = false;

    static long versionInstalada(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    static String nombreVersion(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    /** Busca una versión nueva y, si hay, la baja y la instala. Se llama en un hilo aparte. */
    static void buscar(Context c, boolean instalar) {
        if (trabajando) return;
        trabajando = true;
        try {
            estado = "Buscando actualización…";
            JSONObject rel = new JSONObject(bajarTexto(API));
            String tag = rel.optString("tag_name", "");           // v1.0.N
            long nueva = Long.parseLong(tag.substring(tag.lastIndexOf('.') + 1));
            if (nueva <= versionInstalada(c)) { estado = "Está al día (" + nombreVersion(c) + ")"; return; }
            String url = null;
            JSONArray assets = rel.optJSONArray("assets");
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").endsWith(".apk")) { url = a.getString("browser_download_url"); break; }
            }
            if (url == null) { estado = "La versión " + tag + " no trae APK"; return; }
            if (!instalar) { estado = "Hay una versión nueva: " + tag; return; }
            estado = "Bajando " + tag + "…";
            File apk = new File(c.getCacheDir(), "nueva.apk");
            bajarArchivo(url, apk);
            estado = "Instalando " + tag + "…";
            instalarApk(c, apk);
        } catch (Exception e) {
            estado = "No se pudo actualizar: " + e.getMessage();
        } finally {
            trabajando = false;
        }
    }

    static void instalarApk(Context c, File apk) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream out = s.openWrite("app.apk", 0, apk.length()); InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent i = new Intent(c, Resultado.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(c, id, i, flags).getIntentSender());
        }
    }

    static String bajarTexto(String u) throws Exception {
        HttpURLConnection c = abrir(u);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream b = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    static void bajarArchivo(String u, File destino) throws Exception {
        // GitHub redirige al almacenamiento de archivos; se sigue la redirección a mano por si cambia de dominio.
        String actual = u;
        for (int saltos = 0; saltos < 5; saltos++) {
            HttpURLConnection c = abrir(actual);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) { actual = c.getHeaderField("Location"); c.disconnect(); continue; }
            if (code != 200) { c.disconnect(); throw new Exception("descarga " + code); }
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(destino)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally { c.disconnect(); }
            return;
        }
        throw new Exception("demasiadas redirecciones");
    }

    static HttpURLConnection abrir(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "HubBebeTablet");
        return c;
    }

    static boolean esDueno(Context c) {
        DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isDeviceOwnerApp(c.getPackageName());
    }

    /** Recibe el resultado de la instalación. Si Android pide confirmación, muestra su pantalla. */
    public static class Resultado extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirmar = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirmar != null) {
                    confirmar.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { c.startActivity(confirmar); } catch (Exception ignored) {}
                }
                estado = "Esperando que confirmes la instalación";
            } else if (st == PackageInstaller.STATUS_SUCCESS) {
                estado = "Actualizada";
            } else {
                estado = "La instalación falló: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            }
        }
    }

    /** Después de actualizarse, vuelve a abrir la app. */
    public static class Reabrir extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
            try { c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {}
        }
    }
}
