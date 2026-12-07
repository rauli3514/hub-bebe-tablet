package ar.hubbebe.tablet;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * API local mínima en el puerto 2323, solo dentro de la red de la casa, para que Home Assistant
 * (o cualquier automatización) consulte y controle la tablet. Toda petición necesita la clave.
 */
public class LocalApi {
    private final MainActivity app;
    private final int puerto;
    private ServerSocket server;
    private volatile boolean activa;

    LocalApi(MainActivity app, int puerto) { this.app = app; this.puerto = puerto; }

    void iniciar() {
        activa = true;
        Thread t = new Thread(() -> {
            try {
                server = new ServerSocket(puerto);
                while (activa) {
                    Socket s = server.accept();
                    new Thread(() -> atender(s)).start();
                }
            } catch (Exception ignored) {}
        }, "api-local");
        t.setDaemon(true);
        t.start();
    }

    void detener() {
        activa = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
    }

    private void atender(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            String linea = in.readLine();
            if (linea == null) return;
            String clave = "";
            String h;
            while ((h = in.readLine()) != null && !h.isEmpty()) {
                int i = h.indexOf(':');
                if (i > 0 && h.substring(0, i).trim().equalsIgnoreCase("X-Clave")) clave = h.substring(i + 1).trim();
            }
            String[] partes = linea.split(" ");
            if (partes.length < 2) return;
            String ruta = partes[1], camino = ruta, query = "";
            int q = ruta.indexOf('?');
            if (q >= 0) { camino = ruta.substring(0, q); query = ruta.substring(q + 1); }
            Map<String, String> p = new HashMap<>();
            for (String kv : query.split("&")) {
                if (kv.isEmpty()) continue;
                int e = kv.indexOf('=');
                String k = URLDecoder.decode(e < 0 ? kv : kv.substring(0, e), "UTF-8");
                String v = e < 0 ? "" : URLDecoder.decode(kv.substring(e + 1), "UTF-8");
                p.put(k, v);
            }
            if (clave.isEmpty()) clave = p.getOrDefault("clave", "");
            if (!clave.equals(app.prefs.apiToken())) { responder(sock, 401, "{\"error\":\"clave incorrecta\"}"); return; }

            JSONObject r = new JSONObject();
            r.put("ok", true);
            switch (camino) {
                case "/estado":
                    responder(sock, 200, app.estado().toString());
                    return;
                case "/brillo":
                    app.fijarBrillo(entero(p.get("valor"), 50), entero(p.get("minutos"), 30));
                    break;
                case "/despertar":
                    app.despertar();
                    break;
                case "/hablar":
                    app.hablar(p.getOrDefault("texto", ""));
                    break;
                case "/recargar":
                    app.recargar();
                    break;
                case "/comando": {
                    JSONObject c = new JSONObject();
                    for (Map.Entry<String, String> e : p.entrySet()) if (!e.getKey().equals("clave")) c.put(e.getKey(), e.getValue());
                    app.aLaPagina(c.toString());
                    break;
                }
                default:
                    responder(sock, 404, "{\"error\":\"no existe\",\"rutas\":[\"/estado\",\"/brillo\",\"/despertar\",\"/hablar\",\"/recargar\",\"/comando\"]}");
                    return;
            }
            responder(sock, 200, r.toString());
        } catch (Exception ignored) {}
    }

    private static int entero(String s, int def) {
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
    }

    private static void responder(Socket s, int codigo, String cuerpo) throws Exception {
        byte[] b = cuerpo.getBytes(StandardCharsets.UTF_8);
        String txt = codigo == 200 ? "OK" : codigo == 401 ? "Unauthorized" : "Not Found";
        OutputStream o = s.getOutputStream();
        o.write(("HTTP/1.1 " + codigo + " " + txt + "\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: " + b.length
            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        o.write(b);
        o.flush();
    }
}
