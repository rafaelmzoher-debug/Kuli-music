package com.kuli.ordenes;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// KULI ORDENES: escribes el nº de orden, haces la foto del material y la app la guarda
// en una carpeta de esa orden con el nº de orden, el día y la hora escritos encima.
public class MainActivity extends Activity {
    static final String AUTORIDAD = BuildConfig.APPLICATION_ID + ".fotos";
    static final int PIDE_FOTO = 1, PIDE_GALERIA = 2, PERMISO = 3;
    static final int LADO_MAX = 3200; // calidad suficiente para leer etiquetas y códigos

    private final int NEGRO = Color.rgb(6, 42, 92);              // fondo azul marino
    private final int DORADO = Color.rgb(255, 255, 255);         // acento principal: blanco
    private final int ORO = Color.rgb(255, 205, 80);             // detalles dorados
    private final int GRIS = Color.rgb(170, 200, 235);
    private final int TARJETA = Color.rgb(12, 74, 146);

    private File raiz;
    private File carpetaOrdenes; // V257: todas las carpetas de órdenes juntas en «Almacen de Rafa/Ordenes»
    private FrameLayout contenido;
    private String ordenAbierta = null;       // null = pantalla de inicio
    private String ultOrden = "", ultNota = "";
    private String ordenPendiente = "", notaPendiente = "";
    private String rutaTemporal = null;
    private Dialog visor;
    private Almacen almacen;
    private boolean enAlmacen = false;

    private final ExecutorService hilos = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(30 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };

    static final class Resumen { String nombre; int fotos; int mat; long ultima; boolean cerrada; String datos = ""; double metros; }
    private String filtro = "";
    private int limiteOrdenes = 30; // V232: cuántas órdenes se enseñan antes de «Ver más»

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        File nueva = new File(Environment.getExternalStorageDirectory(), "" + BuildConfig.RAIZ + "");
        File vieja = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "KULI ORDENES");
        if (!nueva.exists() && vieja.exists()) vieja.renameTo(nueva); // pasa lo que ya tenías a la carpeta nueva
        raiz = (nueva.exists() || nueva.mkdirs()) ? nueva : vieja;
        almacen = new Almacen(raiz);
        carpetaOrdenes = new File(raiz, "Ordenes");
        migrarOrdenes();
        Almacen.alFallar = msg -> runOnUiThread(() -> avisoLargo(msg)); // V223
        contenido = new FrameLayout(this);
        contenido.setBackgroundColor(NEGRO);
        setContentView(contenido);
        if (b != null) {
            ordenAbierta = b.getString("abierta");
            ultOrden = b.getString("ultOrden", "");
            ultNota = b.getString("ultNota", "");
            ordenPendiente = b.getString("ordenPend", "");
            notaPendiente = b.getString("notaPend", "");
            rutaTemporal = b.getString("temporal");
        }
        android.content.SharedPreferences spU = getSharedPreferences("ordenes", MODE_PRIVATE);
        boolean pideUbic = !spU.getBoolean("pidio_ubic", false)
            && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED;
        if (!tienePermiso() || pideUbic) {
            if (pideUbic) spU.edit().putBoolean("pidio_ubic", true).apply();
            requestPermissions(new String[]{
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                android.Manifest.permission.ACCESS_FINE_LOCATION}, PERMISO); // V223: la ubicación se pide una vez, para poner la calle en la foto
        }
        if (ordenAbierta != null) mostrarOrden(ordenAbierta); else mostrarInicio();
        copiaDiaria();
    }

    @Override protected void onSaveInstanceState(Bundle o) {
        super.onSaveInstanceState(o);
        o.putString("abierta", ordenAbierta);
        o.putString("ultOrden", ultOrden);
        o.putString("ultNota", ultNota);
        o.putString("ordenPend", ordenPendiente);
        o.putString("notaPend", notaPendiente);
        o.putString("temporal", rutaTemporal);
    }

    @Override public void onBackPressed() {
        if (ordenAbierta != null || enAlmacen) mostrarInicio(); else super.onBackPressed();
    }

    // ---------- V265: seguridad de la versión equipo (bloqueo del móvil + caducidad) ----------
    private static final int PIDE_CLAVE = 9091;
    private static boolean desbloqueado = false, pidiendoClave = false, caducadaMostrada = false, avisoCadDado = false;
    private static long ultimaPausa = 0;

    private static long fechaCaducidad() {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Europe/Madrid"));
        c.clear();
        c.set(2027, java.util.Calendar.MARCH, 31, 23, 59, 59);
        return c.getTimeInMillis();
    }

    @Override protected void onResume() {
        super.onResume();
        if (BuildConfig.EQUIPO) seguridadEquipo();
    }

    private void seguridadEquipo() {
        long ahora = System.currentTimeMillis();
        long cad = fechaCaducidad();
        if (ahora > cad) {
            if (!caducadaMostrada) {
                caducadaMostrada = true;
                new AlertDialog.Builder(this).setTitle("⌛ Versión caducada")
                    .setMessage("Esta versión caducó el 31/03/2027.\n\nPide la última versión a Rafa e instálala encima: no pierdes nada.")
                    .setCancelable(false)
                    .setPositiveButton("CERRAR", (d, w) -> { caducadaMostrada = false; finish(); }).show();
            }
            return;
        }
        if (cad - ahora < 15L * 86400000L && !avisoCadDado) {
            avisoCadDado = true;
            aviso("Esta versión caduca el 31/03/2027. Pide la nueva a Rafa.");
        }
        if (pidiendoClave) return;
        if (desbloqueado && ahora - ultimaPausa < 5 * 60000L) return;
        desbloqueado = false;
        try {
            android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null && km.isDeviceSecure()) {
                Intent i = km.createConfirmDeviceCredentialIntent("CIRCET ORDENES EQUIPO", "Desbloquea para entrar");
                if (i != null) {
                    pidiendoClave = true;
                    startActivityForResult(i, PIDE_CLAVE);
                    return;
                }
            }
        } catch (Exception ignorar) { }
        new AlertDialog.Builder(this).setTitle("🔒 Falta el bloqueo del móvil")
            .setMessage("Para usar esta app el móvil debe tener PIN, patrón o huella (Ajustes → Seguridad → Bloqueo de pantalla).\n\nPonlo y vuelve a abrir la app.")
            .setCancelable(false)
            .setPositiveButton("CERRAR", (d, w) -> finish()).show();
    }

    @Override protected void onPause() {
        super.onPause();
        if (!pidiendoClave) ultimaPausa = System.currentTimeMillis();
        try {
            android.content.SharedPreferences sp = getSharedPreferences("ordenes", MODE_PRIVATE);
            long ahora = System.currentTimeMillis();
            if (ahora - sp.getLong("ult_resp", 0) > 180000) {
                sp.edit().putLong("ult_resp", ahora).apply();
                respaldoNas(false);
            }
        } catch (Exception ignorar) { }
    }

    // Una vez al día (si ha pasado más de 20 h) copia sola al NAS al abrir la app, si hay wifi.
    private void purgarPapelera() {
        try {
            File[] fs = new File(raiz, "Papelera").listFiles();
            if (fs == null) return;
            long limite = System.currentTimeMillis() - 7L * 24 * 3600000L;
            for (File f : fs) if (f.isFile() && f.lastModified() < limite) f.delete();
        } catch (Throwable ignorar) { }
    }

    private void copiaDiaria() {
        purgarPapelera();
        final android.content.SharedPreferences sp = getSharedPreferences("ordenes", MODE_PRIVATE);
        if (System.currentTimeMillis() - sp.getLong("nas_ok", 0) < 20L * 3600000L) return;
        hilos.execute(() -> {
            try {
                if (!Respaldo.hayWifi(this)) return;
                Respaldo.subir(this, raiz);
                sp.edit().putLong("nas_ok", System.currentTimeMillis()).apply();
            } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Copia diaria", t); }
        });
    }

    private void respaldoNas(final boolean manual) {
        if (BuildConfig.EQUIPO) return; // V265: la versión equipo no tiene NAS
        if (manual) aviso("Copiando al NAS…");
        hilos.execute(() -> {
            try {
                if (!Respaldo.hayWifi(this)) throw new java.io.IOException("No hay wifi");
                final int n = Respaldo.subir(this, raiz);
                getSharedPreferences("ordenes", MODE_PRIVATE).edit().putLong("nas_ok", System.currentTimeMillis()).apply();
                if (manual) runOnUiThread(() -> aviso("✓ Copia hecha en el NAS (" + n + " archivos nuevos)"));
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Copia al NAS", t);
                if (manual) runOnUiThread(() -> aviso("No se pudo copiar al NAS. ¿Estás en el wifi de casa?"));
            }
        });
    }

    private void cargarAlbaran() {
        final File dir = new File(raiz, "Albaranes");
        dir.mkdirs();
        File hoy = new File(dir, "albaran_1925340.txt");
        if (!hoy.exists()) {
            try (FileOutputStream o = new FileOutputStream(hoy)) { o.write(Albaran.comoTexto().getBytes("UTF-8")); }
            catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Creando albarán", e); }
        }
        final File[] fs = dir.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".txt"));
        if (fs == null || fs.length == 0) {
            new AlertDialog.Builder(this).setTitle("No hay albaranes")
                .setMessage("Guarda el archivo del albarán en la carpeta «" + BuildConfig.RAIZ + " / Albaranes» del móvil y vuelve a pulsar.")
                .setPositiveButton("OK", null).show();
            return;
        }
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String[] nombres = new String[fs.length];
        for (int i = 0; i < fs.length; i++) nombres[i] = fs[i].getName();
        new AlertDialog.Builder(this).setTitle("¿Qué albarán cargo?")
            .setItems(nombres, (d, i) -> confirmarAlbaran(fs[i]))
            .setPositiveButton("📄 DESDE PDF", (d, w) -> elegirPdf())
            .setNeutralButton("📋 PEGAR TEXTO", (d, w) -> pegarAlbaran(dir))
            .setNegativeButton("CANCELAR", null).show();
    }

    // Sin pasar archivos: se copia el texto del albarán o de los gastos desde el chat y se pega aquí.
    private void pegarAlbaran(final File dir) {
        final EditText campo = new EditText(this);
        campo.setHint("Pega aquí el texto (empieza por «ALBARAN;…»)");
        campo.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        campo.setMinLines(6);
        campo.setGravity(Gravity.TOP);
        campo.setTextSize(13);
        new AlertDialog.Builder(this).setTitle("Pegar texto del albarán").setView(campo)
            .setPositiveButton("CARGAR", (d, w) -> {
                String t = campo.getText().toString().trim();
                if (t.isEmpty()) { aviso("No has pegado nada"); return; }
                File f = new File(dir, "pegado_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date()) + ".txt");
                try (FileOutputStream o = new FileOutputStream(f)) { o.write((t + "\n").getBytes("UTF-8")); }
                catch (Exception e) { aviso("No he podido guardar el texto"); return; }
                hacerAlbaran(f, false);
            })
            .setNegativeButton("CANCELAR", null).show();
    }

    private void confirmarAlbaran(final File f) {
        new AlertDialog.Builder(this).setTitle("Cargar " + f.getName())
            .setMessage("Se suma a lo que ya tienes en el almacén. Los equipos ya contados no se repiten.")
            .setPositiveButton("CARGAR", (d, w) -> hacerAlbaran(f, false))
            .setNeutralButton("VACIAR Y CARGAR", (d, w) -> hacerAlbaran(f, true))
            .setNegativeButton("CANCELAR", null).show();
    }

    private java.util.TreeMap<String, Integer> fotoAlmacen() {
        java.util.TreeMap<String, Integer> m = new java.util.TreeMap<>();
        for (Almacen.Item it : almacen.lista()) m.put(it.nombre + "|" + it.codigo, it.cantidad);
        return m;
    }

    // ---------- Fotos a salvo: si las borras de la galería del móvil, se recuperan ----------
    private boolean respaldoFotosHecho = false;

    private void copiarArchivo(File a, File b) throws Exception {
        b.getParentFile().mkdirs();
        try (InputStream in = new java.io.FileInputStream(a); FileOutputStream o = new FileOutputStream(b)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) o.write(buf, 0, n);
        }
    }

    // V234: copia espejo de cada foto en la Galería (Pictures/KULI Respaldo/). Si borras «Almacen de Rafa»,
    // las fotos siguen ahí y se recuperan solas; además la papelera de la Galería las guarda 30 días.
    private File espejoRaiz() {
        return new File(raiz, ".espejo_galeria"); // V253: todo dentro de «Almacen de Rafa» (carpeta oculta), ya no hay «KULI Respaldo» en Imágenes
    }

    // V253: pasa las fotos de la vieja carpeta Imágenes/KULI Respaldo a la oculta dentro de «Almacen de Rafa»
    private void migrarEspejoViejo() {
        try {
            File viejo = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "KULI Respaldo");
            File nuevo = espejoRaiz();
            nuevo.mkdirs();
            new File(nuevo, ".nomedia").createNewFile();
            File[] fs = viejo.listFiles();
            if (fs == null) return;
            ArrayList<String> rutas = new ArrayList<>();
            boolean todo = true;
            for (File f : fs) {
                if (!f.isFile()) { todo = false; continue; }
                File d = new File(nuevo, f.getName());
                rutas.add(f.getAbsolutePath());
                if (d.exists()) { f.delete(); continue; }
                if (!f.renameTo(d)) {
                    copiarArchivo(f, d);
                    if (d.length() == f.length()) f.delete(); else todo = false;
                }
            }
            if (!rutas.isEmpty()) MediaScannerConnection.scanFile(this, rutas.toArray(new String[0]), null, null);
            if (todo) viejo.delete(); // solo se borra si ha quedado vacía
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Migrar espejo", t); }
    }

    // V236: una sola carpeta en la Galería (nada de un álbum por orden). El nombre lleva la orden: <orden>__<foto>.jpg
    private File espejoDe(File foto) {
        return new File(espejoRaiz(), foto.getParentFile().getName() + "__" + foto.getName());
    }

    private void guardarEspejo(File foto) {
        try {
            File e = espejoDe(foto);
            if (e.exists()) return;
            copiarArchivo(foto, e);
            MediaScannerConnection.scanFile(this, new String[]{e.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Espejo de la foto", t); }
    }

    // V234: en cuanto se guarda una foto, se sube al NAS si hay wifi (sin esperar a la copia diaria).
    private final java.util.concurrent.atomic.AtomicBoolean subiendoYa = new java.util.concurrent.atomic.AtomicBoolean(false);

    private void subirYa() {
        hilos.execute(() -> {
            if (!subiendoYa.compareAndSet(false, true)) return;
            try {
                if (!Respaldo.hayWifi(this)) return;
                Respaldo.subir(this, raiz);
                getSharedPreferences("ordenes", MODE_PRIVATE).edit().putLong("nas_ok", System.currentTimeMillis()).apply();
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Subida inmediata", t);
            } finally { subiendoYa.set(false); }
        });
    }

    // V234: borrar una foto ya no es definitivo: va 7 días a «Almacen de Rafa/Papelera» (nombre: orden__foto).
    private boolean enviarAPapelera(File f) {
        try {
            File pap = new File(raiz, "Papelera");
            pap.mkdirs();
            File dest = new File(pap, System.currentTimeMillis() + "_" + f.getParentFile().getName() + "__" + f.getName());
            if (!f.renameTo(dest)) {
                copiarArchivo(f, dest);
                if (!f.delete()) return false;
            }
            dest.setLastModified(System.currentTimeMillis());
            guardarConteoFotos(f.getParentFile().getName()); // V238: borrar con 🗑 no cuenta como foto perdida
            File e = espejoDe(f);
            if (e.delete()) MediaScannerConnection.scanFile(this, new String[]{e.getAbsolutePath()}, null, null);
            respaldoDe(f).delete();
            return true;
        } catch (Throwable t) {
            android.util.Log.e("KULI_ORDENES", "Papelera de fotos", t);
            return false;
        }
    }

    private File respaldoDe(File foto) {
        return new File(new File(new File(raiz, ".respaldo_fotos"), foto.getParentFile().getName()), foto.getName());
    }

    private void sincronizarFotos() {
        if (respaldoFotosHecho || !tienePermiso()) return;
        respaldoFotosHecho = true;
        hilos.execute(() -> {
            int restauradas = 0;
            try {
                File rb = new File(raiz, ".respaldo_fotos");
                rb.mkdirs();
                new File(rb, ".nomedia").createNewFile();
                File[] ords = rb.listFiles();
                if (ords != null) for (File od : ords) {
                    if (!od.isDirectory()) continue;
                    File[] fs = od.listFiles();
                    if (fs == null) continue;
                    for (File b : fs) {
                        File orig = new File(new File(carpetaOrdenes, od.getName()), b.getName());
                        if (!orig.exists()) { copiarArchivo(b, orig); restauradas++; }
                    }
                }
                migrarEspejoViejo(); // V253
                File er = espejoRaiz(); // V236
                File[] eitems = er.listFiles();
                ArrayList<String> rutasEsp = new ArrayList<>();
                if (eitems != null) for (File it : eitems) {
                    if (!it.isDirectory()) continue; // pasa las carpetas por orden de la versión anterior a la carpeta única
                    File[] sub = it.listFiles();
                    if (sub != null) for (File sb : sub) {
                        if (!sb.isFile()) continue;
                        File plano = new File(er, it.getName() + "__" + sb.getName());
                        rutasEsp.add(sb.getAbsolutePath());
                        if (plano.exists()) sb.delete(); else if (sb.renameTo(plano)) rutasEsp.add(plano.getAbsolutePath());
                    }
                    it.delete(); // solo se borra si ha quedado vacía
                }
                if (!rutasEsp.isEmpty()) MediaScannerConnection.scanFile(this, rutasEsp.toArray(new String[0]), null, null);
                File[] planos = er.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg") && n.contains("__")); // V234: recupera desde la copia de la Galería
                if (planos != null) for (File pb : planos) {
                    String pn = pb.getName();
                    int k = pn.lastIndexOf("__");
                    File orig = new File(new File(carpetaOrdenes, pn.substring(0, k)), pn.substring(k + 2));
                    if (!orig.exists()) { copiarArchivo(pb, orig); restauradas++; }
                }
                File[] dirs = carpetasOrden();
                if (dirs != null) for (File d : dirs) {
                    if (!d.isDirectory() || d.getName().startsWith(".") || d.getName().equals("Papelera")) continue;
                    File[] fs = d.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg"));
                    if (fs == null) continue;
                    for (File f : fs) {
                        File b = respaldoDe(f); if (!b.exists()) copiarArchivo(f, b);
                        guardarEspejo(f);
                    }
                }
            } catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Respaldo de fotos", e); }
            revisarFotosPerdidas(); // V238
            ui_cierreMes(); // V243
            final int n = restauradas;
            if (n > 0) runOnUiThread(() -> avisoLargo("↩ He recuperado " + n + (n == 1 ? " foto" : " fotos") + " que se habían borrado del móvil"));
        });
    }

    private void hacerAlbaran(File f, boolean vaciar) { hacerAlbaran(f, vaciar, null); }

    // ---------- V242: Excel del mes (CSV con ; que abre Excel) ----------
    private String csv(String v) { return "\"" + (v == null ? "" : v.replace("\"", "\"\"")) + "\""; }

    private void excelDelMes() {
        new AlertDialog.Builder(this).setTitle("📊 Excel del mes")
            .setItems(new String[]{"Este mes", "El mes pasado"}, (d, i) -> excelDelMes(i)).setNegativeButton("CANCELAR", null).show();
    }

    // V243: el día 1 (o la primera vez que abres la app en el mes nuevo) guarda solo el Excel del mes anterior.
    private void ui_cierreMes() {
        try {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.add(java.util.Calendar.MONTH, -1);
            final String clave = new SimpleDateFormat("yyyy-MM", Locale.US).format(cal.getTime());
            android.content.SharedPreferences sp = getSharedPreferences("kuli_cierre_mes", MODE_PRIVATE);
            String ultimo = sp.getString("ultimo", null);
            if (ultimo == null) { sp.edit().putString("ultimo", clave).apply(); return; } // primera vez: no genera nada antiguo
            if (clave.equals(ultimo)) return;
            runOnUiThread(() -> excelDelMes(1, true));
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Cierre de mes", t); }
    }

    private void excelDelMes(final int atras) { excelDelMes(atras, false); }

    private void excelDelMes(final int atras, final boolean auto) {
        if (!auto) aviso("Preparando el Excel…");
        hilos.execute(() -> {
            try {
                java.util.Calendar cal = java.util.Calendar.getInstance();
                cal.add(java.util.Calendar.MONTH, -atras);
                final String mes = new SimpleDateFormat("MM/yyyy", Locale.US).format(cal.getTime());
                final String nombre = "Material_" + new SimpleDateFormat("yyyy-MM", Locale.US).format(cal.getTime()) + ".csv";
                java.util.TreeMap<String, String> filas = new java.util.TreeMap<>();
                int n = 0;
                File[] dirs = carpetasOrden();
                if (dirs != null) for (File dd : dirs) {
                    if (!dd.isDirectory() || dd.getName().startsWith(".") || dd.getName().equals("Albaranes") || dd.getName().equals("Trabajos")) continue;
                    String[] dt = leerDatos(dd.getName());
                    String datos = (dt[0] + " " + dt[1]).trim();
                    for (String l : leerMaterial(dd.getName())) {
                        String[] q = l.split(" \\| ");
                        if (q.length < 2) continue;
                        String ts = q[0].trim().replaceAll("\\s+", " ");
                        if (ts.length() < 10 || !ts.substring(3, 10).equals(mes)) continue;
                        String fecha = ts.substring(0, 10), hora = ts.length() > 11 ? ts.substring(11) : "";
                        String nom = q[1].trim(), tipo = "Instalado";
                        if (nom.startsWith("RETIRADO")) { tipo = "Retirado"; nom = nom.replace("RETIRADO · ", "").replace("RETIRADO", "").trim(); }
                        else if (nom.startsWith("(no estaba")) tipo = "No estaba en el almacén";
                        String cod = q.length > 2 ? q[2].trim() : "", codMat = q.length > 3 ? q[3].trim() : "";
                        String clave = ts.substring(6, 10) + ts.substring(3, 5) + ts.substring(0, 2) + hora + "_" + (n++);
                        filas.put(clave, csv(fecha) + ";" + csv(hora) + ";" + csv(dd.getName()) + ";" + csv(datos) + ";" + csv(tipo) + ";" + csv(nom) + ";" + csv(cod) + ";" + csv(codMat));
                    }
                }
                StringBuilder sb = new StringBuilder("\uFEFFFecha;Hora;Orden;Datos;Tipo;Material;Código o serie;Código material\n");
                for (String f : filas.values()) sb.append(f).append("\n");
                File dirT = new File(getCacheDir(), "tmp");
                dirT.mkdirs();
                try (FileOutputStream o = new FileOutputStream(new File(dirT, nombre))) { o.write(sb.toString().getBytes("UTF-8")); }
                File ex = new File(raiz, "Excel");
                ex.mkdirs();
                try (FileOutputStream o = new FileOutputStream(new File(ex, nombre))) { o.write(sb.toString().getBytes("UTF-8")); }
                final int total = filas.size();
                final Uri uri = Uri.parse("content://" + AUTORIDAD + "/" + Uri.encode(nombre));
                if (auto) {
                    getSharedPreferences("kuli_cierre_mes", MODE_PRIVATE).edit().putString("ultimo", nombre.substring(9, 16)).apply();
                    runOnUiThread(() -> { if (total > 0) avisoLargo("📁 Mes cerrado: Excel de " + nombre.substring(9, 16) + " guardado en la carpeta Excel (" + total + " líneas). Puedes enviarlo desde 📊 Excel del mes → El mes pasado"); });
                    return;
                }
                runOnUiThread(() -> {
                    if (total == 0) { aviso("No hay material apuntado en ese mes"); return; }
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/csv");
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.putExtra(Intent.EXTRA_SUBJECT, nombre);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Enviar Excel (" + total + " líneas)"));
                });
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Excel del mes", t);
                if (!auto) runOnUiThread(() -> aviso("No se pudo hacer el Excel"));
            }
        });
    }

    // V242: lo gastado que el almacén todavía no ha repuesto (por equipo)
    private String textoReposicionPendiente() {
        ArrayList<String> ls = leerGastos();
        if (ls.isEmpty()) return "";
        java.util.TreeMap<String, Integer> g = new java.util.TreeMap<>();
        for (String l : ls) { String c = l.split(";")[0].trim(); g.put(c, g.containsKey(c) ? g.get(c) + 1 : 1); }
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> e : g.entrySet()) {
            Almacen.Item it = almacen.buscar(e.getKey());
            String nm = it != null ? it.nombre : (Albaran.nombre(e.getKey()).isEmpty() ? e.getKey() : Albaran.nombre(e.getKey()));
            if (sb.length() > 0) sb.append(", ");
            sb.append(nm).append(" ×").append(e.getValue());
        }
        return "📦 Esperando reposición del almacén: " + ls.size() + " → " + sb;
    }

    // ---------- Gastos pendientes de reponer ----------
    private File fGastos() { return new File(raiz, "gastos_pendientes.txt"); }

    private ArrayList<String> leerGastos() {
        ArrayList<String> r = new ArrayList<>();
        try {
            if (!fGastos().exists()) return r;
            try (InputStream in = new java.io.FileInputStream(fGastos())) {
                for (String l : new String(leerTodo(in), "UTF-8").split("\\r?\\n")) if (!l.trim().isEmpty()) r.add(l.trim());
            }
        } catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Leyendo gastos", e); }
        return r;
    }

    private void escribirGastos(ArrayList<String> ls) {
        try (FileOutputStream o = new FileOutputStream(fGastos())) {
            o.write((android.text.TextUtils.join("\n", ls) + (ls.isEmpty() ? "" : "\n")).getBytes("UTF-8"));
        } catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Guardando gastos", e); }
    }

    private void apuntarGasto(String codigo, String orden) {
        ArrayList<String> ls = leerGastos();
        ls.add(codigo + ";" + orden + ";" + new SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(new Date()));
        escribirGastos(ls);
    }

    private void quitarGasto(String codigo, String orden) {
        ArrayList<String> ls = leerGastos();
        for (int i = ls.size() - 1; i >= 0; i--) {
            String[] p = ls.get(i).split(";");
            if (p.length > 1 && p[0].equals(codigo) && p[1].equals(orden)) { ls.remove(i); break; }
        }
        escribirGastos(ls);
    }

    // Compara lo que has gastado en tus órdenes con lo que trae el albarán, y apunta lo que sigue pendiente.
    private String comprobarReposicion(AlbaranPdf.Resultado r) {
        ArrayList<String> ls = leerGastos();
        java.util.TreeMap<String, Integer> g = new java.util.TreeMap<>();
        for (String l : ls) { String c = l.split(";")[0]; Integer n = g.get(c); g.put(c, n == null ? 1 : n + 1); }
        java.util.TreeSet<String> codigos = new java.util.TreeSet<>(g.keySet());
        codigos.addAll(r.entregado.keySet());
        StringBuilder sb = new StringBuilder();
        int faltan = 0;
        for (String c : codigos) {
            int gas = g.containsKey(c) ? g.get(c) : 0, rep = r.entregado.containsKey(c) ? r.entregado.get(c) : 0;
            String nom = r.nombres.containsKey(c) ? r.nombres.get(c) : (almacen.buscar(c) != null ? almacen.buscar(c).nombre : c);
            if (gas == 0) { sb.append("ℹ ").append(nom).append(": llegan ").append(rep).append(" (sin gasto apuntado)\n"); continue; }
            if (rep >= gas) sb.append("✓ ").append(nom).append(": gastado ").append(gas).append(" · repuesto ").append(rep)
                .append(rep > gas ? " (sobran " + (rep - gas) + ")" : "").append("\n");
            else { sb.append("⚠ ").append(nom).append(": gastado ").append(gas).append(" · repuesto ").append(rep).append(" → FALTAN ").append(gas - rep).append("\n"); faltan += gas - rep; }
            int quitar = Math.min(gas, rep);
            for (int i = ls.size() - 1; i >= 0 && quitar > 0; i--) if (ls.get(i).split(";")[0].equals(c)) { ls.remove(i); quitar--; }
        }
        escribirGastos(ls);
        return "\n\nREPOSICIÓN (lo gastado en tus órdenes contra este albarán):\n" + sb
            + (faltan == 0 ? "\nTodo lo apuntado como gastado está repuesto." : "\nTe faltan " + faltan + " por reponer.");
    }

    // ---------- Historial de albaranes cargados (día y hora) ----------
    private File fHistorial() { return new File(raiz, "Historial_albaranes.txt"); }

    private String datoDe(File f, String clave) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            for (String l : new String(leerTodo(in), "UTF-8").split("\\r?\\n")) {
                l = l.trim();
                if (l.startsWith(clave + ";")) return l.substring(clave.length() + 1).trim();
            }
        } catch (Exception ignorar) { }
        return "";
    }

    private void apuntarHistorial(File f, int antes, int despues, boolean pdf) {
        try {
            String id = datoDe(f, "ALBARAN");
            String fecha = datoDe(f, "FECHA");
            String linea = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ROOT).format(new Date())
                + " | " + (id.isEmpty() ? f.getName() : id)
                + (fecha.isEmpty() ? "" : " | albarán del " + fecha)
                + " | " + (despues >= antes ? "+" : "") + (despues - antes) + " unidades"
                + " | " + (pdf ? "PDF" : "texto") + "\n";
            try (FileOutputStream o = new FileOutputStream(fHistorial(), true)) { o.write(linea.getBytes("UTF-8")); }
        } catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Historial", e); }
    }

    private void mostrarHistorial() {
        ArrayList<String> ls = new ArrayList<>();
        try {
            if (fHistorial().exists()) try (InputStream in = new java.io.FileInputStream(fHistorial())) {
                for (String l : new String(leerTodo(in), "UTF-8").split("\\r?\\n")) if (!l.trim().isEmpty()) ls.add(l.trim());
            }
        } catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Leyendo historial", e); }
        Collections.reverse(ls);
        new AlertDialog.Builder(this).setTitle("🕒 Albaranes cargados")
            .setMessage(ls.isEmpty() ? "Todavía no hay ninguno apuntado. Se apuntan solos al cargar un albarán, con el día y la hora."
                : android.text.TextUtils.join("\n\n", ls))
            .setPositiveButton("CERRAR", null).show();
    }

    // V246: memoria permanente de albaranes cargados (no se borra al poner el almacén a cero).
    private void sembrarAlbaranesCargados() {
        try {
            android.content.SharedPreferences sp = getSharedPreferences("kuli_albaranes", MODE_PRIVATE);
            if (BuildConfig.EQUIPO || sp.getBoolean("sembrado", false)) return;
            java.util.HashSet<String> ids = new java.util.HashSet<>(sp.getStringSet("ids", new java.util.HashSet<String>()));
            for (String linea : CUADRE_ALB) ids.add("26/" + linea.split("\\|")[0]);
            sp.edit().putStringSet("ids", ids).putBoolean("sembrado", true).apply();
        } catch (Throwable ignorar) { }
    }

    private boolean albCargadoAntes(String id) {
        if (id == null || id.isEmpty()) return false;
        try {
            sembrarAlbaranesCargados();
            return getSharedPreferences("kuli_albaranes", MODE_PRIVATE).getStringSet("ids", new java.util.HashSet<String>()).contains(id);
        } catch (Throwable t) { return false; }
    }

    private void marcarAlbCargado(String id) {
        if (id == null || id.isEmpty()) return;
        try {
            android.content.SharedPreferences sp = getSharedPreferences("kuli_albaranes", MODE_PRIVATE);
            java.util.HashSet<String> ids = new java.util.HashSet<>(sp.getStringSet("ids", new java.util.HashSet<String>()));
            ids.add(id);
            sp.edit().putStringSet("ids", ids).apply();
        } catch (Throwable ignorar) { }
    }

    private String idDePdf(String nombre) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^alb[_ -]?(\\d{2})(\\d{7})").matcher(nombre == null ? "" : nombre);
        return m.find() ? m.group(1) + "/" + m.group(2) : "";
    }

    private void hacerAlbaran(final File f, final boolean vaciar, final AlbaranPdf.Resultado pdf) {
        final String idAlb = datoDe(f, "ALBARAN");
        if (!vaciar && albCargadoAntes(idAlb)) {
            new AlertDialog.Builder(this).setTitle("⚠ Albarán ya cargado")
                .setMessage("El albarán " + idAlb + " ya lo cargaste antes.\n\nSi lo cargas otra vez, se suma material de más.\n\nSolo cárgalo si estás seguro de que ese material NO está ya contado en el almacén.")
                .setPositiveButton("NO CARGAR", (d, w) -> mostrarAlmacen())
                .setNegativeButton("CARGAR IGUALMENTE", (d, w) -> hacerAlbaranYa(f, vaciar, pdf))
                .setCancelable(false).show();
            return;
        }
        hacerAlbaranYa(f, vaciar, pdf);
    }

    private void hacerAlbaranYa(File f, boolean vaciar, AlbaranPdf.Resultado pdf) {
        try {
            java.util.TreeMap<String, Integer> antes = fotoAlmacen();
            int totalAntes = almacen.total();
            String r = almacen.importarAlbaran(f, vaciar);
            java.util.TreeMap<String, Integer> despues = fotoAlmacen();
            StringBuilder sb = new StringBuilder(r).append("\n\nCambios por material:\n");
            java.util.TreeSet<String> claves = new java.util.TreeSet<>(antes.keySet());
            claves.addAll(despues.keySet());
            int cambios = 0;
            for (String k : claves) {
                int a = antes.containsKey(k) ? antes.get(k) : 0, d = despues.containsKey(k) ? despues.get(k) : 0;
                if (a == d) continue;
                cambios++;
                sb.append(d > a ? "➕ " : "➖ ").append(k.substring(0, k.indexOf('|'))).append(": ").append(d > a ? "+" : "").append(d - a)
                  .append("  (ahora ").append(d).append(")\n");
            }
            if (cambios == 0) sb.append("Ninguno.\n");
            sb.append("\nAlmacén: ").append(totalAntes).append(" → ").append(almacen.total()).append(" unidades");
            if (pdf != null && !pdf.entregado.isEmpty()) sb.append(comprobarReposicion(pdf)); // V251: una devolución no es una reposición
            aviso("✓ " + r);
            apuntarHistorial(f, totalAntes, almacen.total(), pdf != null);
            marcarAlbCargado(datoDe(f, "ALBARAN"));
            sb.insert(0, "Cargado el " + new SimpleDateFormat("dd/MM/yyyy 'a las' HH:mm", Locale.ROOT).format(new Date()) + "\n\n");
            new AlertDialog.Builder(this).setTitle("✓ Albarán cargado").setMessage(sb.toString()).setPositiveButton("OK", null).show();
        } catch (IllegalStateException e) {
            aviso("Ese albarán ya estaba cargado");
        } catch (Exception e) {
            android.util.Log.e("KULI_ORDENES", "Leyendo albarán", e);
            aviso("No he podido leer ese archivo");
        }
        mostrarAlmacen();
    }

    // ---------- Albarán desde el PDF ----------
    private void elegirPdf() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/pdf");
        try { startActivityForResult(i, PIDE_PDF); }
        catch (Exception e) { aviso("No se pudo abrir el selector de archivos"); }
    }

    // Al abrir la app, busca PDF de albaranes nuevos en Descargas y pregunta si cargarlos.
    private void buscarAlbaranesNuevos() {
        try {
            final android.content.SharedPreferences sp = getSharedPreferences("ordenes", MODE_PRIVATE);
            final java.util.Set<String> vistos = new java.util.HashSet<>(sp.getStringSet("pdfs_vistos", new java.util.HashSet<String>()));
            File dl = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
            File[] fs = dl.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".pdf") && n.toLowerCase(Locale.ROOT).startsWith("alb"));
            if (fs == null) return;
            File nuevo = null;
            for (File f : fs) {
                String clave = f.getName() + "|" + f.length();
                if (!vistos.contains(clave) && !albCargadoAntes(idDePdf(f.getName())) && (nuevo == null || f.lastModified() > nuevo.lastModified())) nuevo = f;
            }
            if (nuevo == null) return;
            final File cand = nuevo;
            final String clave = cand.getName() + "|" + cand.length();
            new AlertDialog.Builder(this).setTitle("📄 Albarán nuevo en Descargas")
                .setMessage("He encontrado:\n" + cand.getName() + "\n\n¿Lo cargo al almacén?\n(Si ya lo cargaste, no se suma dos veces.)")
                .setPositiveButton("CARGAR", (d, w) -> {
                    vistos.add(clave);
                    sp.edit().putStringSet("pdfs_vistos", vistos).apply();
                    importarPdf(Uri.fromFile(cand));
                })
                .setNegativeButton("IGNORAR", (d, w) -> {
                    vistos.add(clave);
                    sp.edit().putStringSet("pdfs_vistos", vistos).apply();
                })
                .setNeutralButton("DESPUÉS", null).show();
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Buscando albaranes", t); }
    }

    private boolean albaranesRevisados = false;

    private void importarPdf(final Uri uri) {
        aviso("Leyendo el PDF…");
        hilos.execute(() -> {
            try {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(getApplicationContext());
                InputStream in = getContentResolver().openInputStream(uri);
                byte[] datos;
                try { datos = leerTodo(in); } finally { in.close(); }
                final AlbaranPdf.Resultado r = AlbaranPdf.leer(datos);
                if (r.series + r.cantidades + r.devoluciones == 0) {
                    runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("No he encontrado material")
                        .setMessage("No he podido leer materiales en ese PDF. Mándame una captura del PDF y lo miro.")
                        .setPositiveButton("OK", null).show());
                    return;
                }
                File dir = new File(raiz, "Albaranes");
                dir.mkdirs();
                String nombre = "pdf_" + r.id.replace('/', '_') + ".txt";
                final File f = new File(dir, nombre);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(r.texto.getBytes("UTF-8")); }
                if (!r.trabajos.isEmpty()) {
                    File td = new File(raiz, "Trabajos");
                    td.mkdirs();
                    try (FileOutputStream o = new FileOutputStream(new File(td, r.id.replace('/', '_') + ".txt"))) {
                        o.write(("Albarán " + r.id + " (" + r.fecha + ")\n" + r.trabajos).getBytes("UTF-8"));
                    }
                }
                runOnUiThread(() -> hacerAlbaran(f, false, r));
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Leyendo PDF", t);
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("No he podido leer el PDF")
                    .setMessage("Error: " + t.getClass().getSimpleName() + ". Usa «PEGAR TEXTO» mientras lo arreglo.")
                    .setPositiveButton("OK", null).show());
            }
        });
    }

    // ---------- Copias de seguridad del almacén ----------
    private void mostrarCopias() {
        final ArrayList<File> cs = almacen.copias();
        if (cs.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("🛟 Copias del almacén")
                .setMessage("Todavía no hay copias. Se hacen solas cada vez que cambias el almacén.")
                .setPositiveButton("OK", null).show();
            return;
        }
        String[] nombres = new String[cs.size()];
        for (int i = 0; i < nombres.length; i++) {
            String n = cs.get(i).getName().replace("almacen_", "").replace(".json", "");
            String bonito = n.length() >= 15 ? n.substring(6, 8) + "/" + n.substring(4, 6) + "  " + n.substring(9, 11) + ":" + n.substring(11, 13) : n;
            int u = almacen.unidadesDe(cs.get(i));
            nombres[i] = bonito + "  ·  " + (u < 0 ? "?" : String.valueOf(u)) + " unidades";
        }
        new AlertDialog.Builder(this).setTitle("🛟 Volver a una copia")
            .setItems(nombres, (d, i) -> new AlertDialog.Builder(this).setTitle("¿Volver a esta copia?")
                .setMessage(nombres[i] + "\n\nAntes de cambiar se guarda una copia de lo de ahora.")
                .setPositiveButton("VOLVER", (d2, w) -> {
                    boolean ok = almacen.restaurar(cs.get(i));
                    aviso(ok ? "✓ Almacén recuperado" : "No se pudo recuperar");
                    mostrarAlmacen();
                })
                .setNegativeButton("CANCELAR", null).show())
            .setNegativeButton("CERRAR", null).show();
    }

    // ---------- Resumen de trabajos ----------
    private void resumenTrabajos() {
        StringBuilder sb = new StringBuilder("📍 TRABAJOS · " + formatoLargo(System.currentTimeMillis()) + "\n\n");
        sb.append("ÓRDENES (WK) CON MATERIAL:\n");
        int n = 0;
        for (Resumen r : listarOrdenes()) {
            ArrayList<String> mat = leerMaterial(r.nombre);
            if (mat.isEmpty()) continue;
            n++;
            sb.append("• ").append(r.nombre).append("\n");
            for (String l : mat) {
                String[] p = l.split(" \\| ");
                if (p.length < 2) continue;
                sb.append("    - ").append(p[1].trim());
                if (p.length > 2 && !p[2].trim().isEmpty()) sb.append(" (").append(p[2].trim()).append(")");
                sb.append("\n");
            }
        }
        if (n == 0) sb.append("(ninguna con material apuntado)\n");
        File td = new File(raiz, "Trabajos");
        File[] fs = td.listFiles((x, nm) -> nm.endsWith(".txt"));
        if (fs != null && fs.length > 0) {
            Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            sb.append("\nTRABAJOS DEL ÚLTIMO ALBARÁN PDF (dirección):\n");
            try (InputStream in = new java.io.FileInputStream(fs[0])) { sb.append(new String(leerTodo(in), "UTF-8")); }
            catch (Exception e) { sb.append("(no se pudo leer)\n"); }
        }
        final String texto = sb.toString();
        new AlertDialog.Builder(this).setTitle("📍 Resumen de trabajos").setMessage(texto)
            .setPositiveButton("ENVIAR", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, texto);
                startActivity(Intent.createChooser(i, "Enviar resumen"));
            })
            .setNegativeButton("CERRAR", null).show();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (tono != null) tono.release();
        hilos.shutdown();
    }

    // ---------- Permisos ----------
    private boolean tienePermiso() {
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int cod, String[] p, int[] r) {
        super.onRequestPermissionsResult(cod, p, r);
        if (cod == PERMISO) {
            if (tienePermiso()) { aviso("Permiso concedido"); recreate(); }
            else aviso("Sin el permiso no se pueden guardar las fotos");
        }
    }

    // ---------- Pantalla de inicio ----------
    private void mostrarInicio() {
        sincronizarFotos();
        if (!albaranesRevisados) { albaranesRevisados = true; buscarAlbaranesNuevos(); }
        ordenAbierta = null;
        enAlmacen = false;
        contenido.removeAllViews();
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(20), dp(36), dp(20), dp(12));

        TextView t = texto("CIRCET ÓRDENES", 24, DORADO, true);
        t.setGravity(Gravity.CENTER);
        LinearLayout cabecera = new LinearLayout(this);
        cabecera.setGravity(Gravity.CENTER);
        cabecera.addView(new Escudo(this), new LinearLayout.LayoutParams(dp(30), dp(34)));
        cabecera.addView(t, new LinearLayout.LayoutParams(-2, -2));
        p.addView(cabecera, new LinearLayout.LayoutParams(-1, -2));
        TextView s = texto("Foto del material con el nº de orden, el día y la hora", 13, GRIS, false);
        s.setGravity(Gravity.CENTER);
        p.addView(s);
        TextView hoy = texto(resumenHoy(), 13, ORO, true);
        hoy.setGravity(Gravity.CENTER);
        p.addView(hoy);
        long nasOk = getSharedPreferences("ordenes", MODE_PRIVATE).getLong("nas_ok", 0);
        long horas = nasOk == 0 ? -1 : (System.currentTimeMillis() - nasOk) / 3600000L;
        String txtNas = nasOk == 0 ? "\u26a0\ufe0f Copia en el NAS: todav\u00eda ninguna"
            : "\u2601\ufe0f \u00daltima copia en el NAS: " + new java.text.SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(new java.util.Date(nasOk));
        TextView nasV = texto(txtNas, 12, (nasOk == 0 || horas > 24) ? android.graphics.Color.rgb(217, 48, 37) : GRIS, false);
        nasV.setGravity(Gravity.CENTER);
        if (!BuildConfig.EQUIPO) p.addView(nasV);

        final EditText orden = campo("Nº de orden", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        final TextView hintOrden = texto("", 12, GRIS, false);
        orden.setText(ultOrden);
        orden.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            public void onTextChanged(CharSequence a, int b, int c, int d) { }
            public void afterTextChanged(Editable e) { ultOrden = e.toString(); revisarOrden(e.toString(), hintOrden); }
        });
        p.addView(orden, margen(-1, -2, 18));
        p.addView(hintOrden, margen(-2, -2, 2));
        revisarOrden(ultOrden, hintOrden);

        Button esc0 = boton("🔲  Escanear equipo de esta orden", true);
        esc0.setOnClickListener(v -> {
            String o = ultOrden.trim().toUpperCase(Locale.ROOT);
            if (!datosValidos(o)) return;
            ultOrden = o;
            gastarSeguido(o);
        });
        p.addView(esc0, margen(-1, dp(54), 10));
        Button btnAv0 = boton("🔄 Avería: retirar equipo roto (para devolver)", false);
        btnAv0.setOnClickListener(v -> registrarEquipoAveriado(orden.getText().toString().trim()));
        p.addView(btnAv0, margen(-1, -2, 8));

        final EditText nota = campo("Material (se rellena solo al escanear)", InputType.TYPE_CLASS_TEXT);
        nota.setText(ultNota);
        nota.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            public void onTextChanged(CharSequence a, int b, int c, int d) { }
            public void afterTextChanged(Editable e) { ultNota = e.toString(); }
        });
        p.addView(nota, margen(-1, -2, 8));

        // V227: se enseña la calle antes de hacer la foto
        final TextView gpsTxt = texto(dirPantalla.isEmpty() ? "📍 Buscando ubicación…" : dirPantalla, 13, GRIS, false);
        p.addView(gpsTxt, margen(-1, -2, 6));
        new Thread(() -> {
            final String d = obtenerDireccionGpsActual();
            if (!d.isEmpty()) dirPantalla = d;
            runOnUiThread(() -> gpsTxt.setText(d.isEmpty() ? (dirPantalla.isEmpty() ? "📍 Sin ubicación (activa el GPS y el permiso)" : dirPantalla) : d));
        }).start();
        LinearLayout fila = new LinearLayout(this);
        fila.setOrientation(LinearLayout.HORIZONTAL);
        Button foto = boton("📷  Hacer foto", true);
        foto.setOnClickListener(v -> pedirFoto(ultOrden, ultNota));
        fila.addView(foto, new LinearLayout.LayoutParams(0, dp(54), 1f));
        Button gal = boton("🖼  Galería", false);
        gal.setOnClickListener(v -> pedirGaleria(ultOrden, ultNota));
        LinearLayout.LayoutParams lg = new LinearLayout.LayoutParams(0, dp(54), 1f);
        lg.leftMargin = dp(10);
        fila.addView(gal, lg);
        p.addView(fila, margen(-1, -2, 12));

        Button alm = boton("📦  Almacén  (" + almacen.total() + ")", false);
        alm.setOnClickListener(v -> mostrarAlmacen());
        p.addView(alm, margen(-1, dp(50), 10));
        Button bus = boton("🔎  Buscar equipo (serie)", false);
        bus.setOnClickListener(v -> buscarEquipo());
        p.addView(bus, margen(-1, dp(46), 8));
        LinearLayout filaC = new LinearLayout(this);
        Button med = boton("🧾 Por justificar", false); // V235: el texto largo se cortaba en media pantalla
        med.setTextSize(14);
        med.setOnClickListener(v -> ordenesAMedias());
        filaC.addView(med, new LinearLayout.LayoutParams(0, -2, 1f));
        Button mes = boton("📊 Resumen del mes", false);
        mes.setTextSize(14);
        mes.setMinHeight(dp(46));
        med.setMinHeight(dp(46));
        mes.setOnClickListener(v -> resumenMes(0));
        LinearLayout.LayoutParams lmes = new LinearLayout.LayoutParams(0, -2, 1f);
        lmes.leftMargin = dp(10);
        filaC.addView(mes, lmes);
        p.addView(filaC, margen(-1, -2, 4));
        Button btnRecFotos = boton("↩ Recuperar fotos de Descargas", false);
        btnRecFotos.setOnClickListener(v -> recuperarFotosDeDescargas());
        p.addView(btnRecFotos, margen(-1, dp(46), 4));
        Button res = boton("📍 Resumen de trabajos (WK y direcciones)", false);
        res.setOnClickListener(v -> resumenTrabajos());
        p.addView(res, margen(-1, dp(46), 4));
        Button bo = boton("🔎  Buscar orden (WK, dirección, material)", false);
        bo.setOnClickListener(v -> buscarOrden());
        p.addView(bo, margen(-1, dp(46), 8));
        Button pl = boton("📋  Plantillas de material", false);
        pl.setOnClickListener(v -> plantillas());
        p.addView(pl, margen(-1, dp(46), 8));
        Button inf = boton("📨  Informe del mes (para enviar)", false);
        inf.setOnClickListener(v -> informeMes(0));
        p.addView(inf, margen(-1, dp(46), 4));
        agrupar(p, "📦  Almacén, búsqueda y plantillas", alm, bus, bo, pl);
        Button ped = boton("🛒  Pedido de material (lo que queda poco)", false);
        ped.setOnClickListener(v -> pedidoMaterial());
        p.addView(ped, margen(-1, dp(46), 4));
        Button xl = boton("📊  Excel del mes (material de cada orden)", false);
        xl.setOnClickListener(v -> excelDelMes());
        p.addView(xl, margen(-1, dp(46), 4));
        agrupar(p, "📊  Resúmenes e informe", filaC, res, inf, ped, xl);
        ArrayList<Almacen.Item> bajos = almacen.bajos();
        if (!bajos.isEmpty()) {
            StringBuilder sb = new StringBuilder("⚠ Queda poco: ");
            for (int k = 0; k < bajos.size(); k++) sb.append(k > 0 ? ", " : "").append(bajos.get(k).nombre).append(" (").append(bajos.get(k).cantidad).append(")");
            TextView av = texto(sb.toString(), 13, Color.rgb(255, 130, 110), true);
            av.setPadding(dp(4), dp(4), dp(4), dp(4));
            p.addView(av);
        }


        final android.content.SharedPreferences prefs = getSharedPreferences("ordenes", MODE_PRIVATE);
        long ok = prefs.getLong("nas_ok", 0);
        if (!BuildConfig.EQUIPO && (ok == 0 || System.currentTimeMillis() - ok > 86400000L)) {
            TextView an = texto("⚠ Sin copia al NAS " + (ok == 0 ? "todavía" : "desde " + formatoCorto(ok)) + ". Conéctate al wifi de casa.", 13, Color.rgb(255, 190, 90), true);
            an.setPadding(dp(4), dp(4), dp(4), dp(4));
            p.addView(an);
        }
        final int[] avPend = infoAveriados(); // V238
        if (avPend[0] > 0) {
            TextView tv = texto("🛠️ " + avPend[0] + (avPend[0] == 1 ? " equipo averiado" : " equipos averiados") + " por devolver al almacén"
                + (avPend[1] >= 7 ? " (el más antiguo, hace " + avPend[1] + " días)" : ""), 13, Color.rgb(255, 190, 90), true);
            tv.setPadding(dp(4), dp(4), dp(4), dp(4));
            p.addView(tv);
        }
        try { // V242: reposición pendiente
            String rp = textoReposicionPendiente();
            if (!rp.isEmpty()) {
                TextView tv = texto(rp, 13, Color.rgb(255, 190, 90), true);
                tv.setPadding(dp(4), dp(4), dp(4), dp(4));
                p.addView(tv);
            }
        } catch (Throwable ignorar) { }
        try { // V241: equipos con número de serie que llevan 30 días o más sin usarse
            int viejos = 0; long masViejo = 0;
            for (String[] f : filasExistencias("")) {
                String nm = f[1].toLowerCase(Locale.ROOT);
                if (f[2].isEmpty() || nm.contains("cable") || nm.contains("acom")) continue;
                long dd = Long.parseLong(f[4]);
                if (dd >= 30) { viejos++; masViejo = Math.max(masViejo, dd); }
            }
            if (viejos > 0) {
                TextView tv = texto("⏳ " + viejos + (viejos == 1 ? " equipo lleva" : " equipos llevan") + " más de 30 días sin usarse (el más antiguo, " + masViejo + " días). Instala primero los más antiguos.", 13, Color.rgb(255, 190, 90), true);
                tv.setPadding(dp(4), dp(4), dp(4), dp(4));
                p.addView(tv);
            }
        } catch (Throwable ignorar) { }
        final boolean plegada = prefs.getBoolean("plegada", false);
        final ArrayList<Resumen> ordenes = listarOrdenes();
        if (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) >= 17) {
            java.util.Calendar c0 = java.util.Calendar.getInstance();
            c0.set(java.util.Calendar.HOUR_OF_DAY, 0); c0.set(java.util.Calendar.MINUTE, 0);
            c0.set(java.util.Calendar.SECOND, 0); c0.set(java.util.Calendar.MILLISECOND, 0);
            int abiertas = 0;
            for (Resumen r0 : ordenes) if (!r0.cerrada && r0.ultima >= c0.getTimeInMillis()) abiertas++;
            if (abiertas > 0) {
                TextView rec = texto("🔔 Tienes " + abiertas + (abiertas == 1 ? " orden de hoy sin cerrar" : " órdenes de hoy sin cerrar"), 13, Color.rgb(255, 190, 90), true);
                rec.setPadding(dp(4), dp(4), dp(4), dp(4));
                p.addView(rec);
            }
        }
        if (!filtro.isEmpty()) {
            String q = filtro.toLowerCase(Locale.ROOT);
            for (int k = ordenes.size() - 1; k >= 0; k--) {
                Resumen r = ordenes.get(k);
                boolean ok2 = r.nombre.toLowerCase(Locale.ROOT).contains(q) || r.datos.toLowerCase(Locale.ROOT).contains(q);
                if (!ok2) for (String l : leerMaterial(r.nombre)) if (l.toLowerCase(Locale.ROOT).contains(q)) { ok2 = true; break; }
                if (!ok2) ordenes.remove(k);
            }
            TextView chip = texto("🔎 Filtro: «" + filtro + "»  ✕  (toca para quitar)", 14, ORO, true);
            chip.setPadding(dp(8), dp(8), dp(8), dp(8));
            chip.setBackgroundColor(TARJETA);
            chip.setOnClickListener(v -> { filtro = ""; mostrarInicio(); });
            p.addView(chip, margen(-1, -2, 10));
        }
        // V232: órdenes guardadas ordenadas por día, con filtro Abiertas / Cerradas / Todas
        int nAb = 0, nCe = 0;
        for (Resumen r0 : ordenes) { if (r0.cerrada) nCe++; else nAb++; }
        final int ver = filtro.isEmpty() ? prefs.getInt("ver_ordenes", 2) : 2; // 0 abiertas, 1 cerradas, 2 todas
        if (ver != 2) for (int k = ordenes.size() - 1; k >= 0; k--) if (ordenes.get(k).cerrada != (ver == 1)) ordenes.remove(k);
        TextView cab = texto((plegada ? "▶  " : "▼  ") + "Órdenes guardadas (" + (nAb + nCe) + ")", 16, ORO, true);
        cab.setPadding(dp(4), dp(10), dp(4), dp(6));
        cab.setOnClickListener(v -> { prefs.edit().putBoolean("plegada", !plegada).apply(); mostrarInicio(); });
        p.addView(cab, margen(-2, -2, 14));

        if (!plegada && filtro.isEmpty() && nAb + nCe > 0) {
            LinearLayout chips = new LinearLayout(this);
            String[] nom = { "Abiertas (" + nAb + ")", "Cerradas (" + nCe + ")", "Todas" };
            for (int k = 0; k < 3; k++) {
                final int kk = k;
                TextView ch = texto(nom[k], 13, k == ver ? NEGRO : Color.WHITE, true);
                ch.setGravity(Gravity.CENTER);
                ch.setPadding(dp(6), dp(9), dp(6), dp(9));
                ch.setBackgroundColor(k == ver ? ORO : TARJETA);
                ch.setOnClickListener(v -> { prefs.edit().putInt("ver_ordenes", kk).apply(); limiteOrdenes = 30; mostrarInicio(); });
                LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(0, -2, 1f);
                if (k > 0) lc.leftMargin = dp(6);
                chips.addView(ch, lc);
            }
            p.addView(chips, margen(-1, -2, 4));
        }

        if (plegada) {
            // lista cerrada: se abre tocando el título
        } else if (ordenes.isEmpty()) {
            TextView v = texto(nAb + nCe == 0 ? "Todavía no hay ninguna.\nEscribe un nº de orden y pulsa «Hacer foto»."
                : "No hay órdenes en este apartado.", 14, GRIS, false);
            v.setGravity(Gravity.CENTER);
            p.addView(v, margen(-1, -2, 30));
        } else {
            SimpleDateFormat claveDia = new SimpleDateFormat("yyyyMMdd", Locale.ROOT);
            SimpleDateFormat nombreDia = new SimpleDateFormat("EEEE d 'de' MMMM", new Locale("es", "ES"));
            String hoyK = claveDia.format(new Date());
            String ayerK = claveDia.format(new Date(System.currentTimeMillis() - 86400000L));
            String diaAnt = null;
            int cuantas = Math.min(ordenes.size(), limiteOrdenes);
            for (int i = 0; i < cuantas; i++) {
                final Resumen r = ordenes.get(i);
                String dk = r.ultima == 0 ? "0" : claveDia.format(new Date(r.ultima));
                if (!dk.equals(diaAnt)) {
                    diaAnt = dk;
                    String nd = dk.equals(hoyK) ? "Hoy" : dk.equals(ayerK) ? "Ayer"
                        : r.ultima == 0 ? "Sin fecha" : nombreDia.format(new Date(r.ultima));
                    nd = nd.substring(0, 1).toUpperCase(new Locale("es", "ES")) + nd.substring(1);
                    TextView dia = texto("— " + nd + " —", 13, GRIS, true);
                    dia.setPadding(dp(4), dp(6), dp(4), dp(4));
                    p.addView(dia, margen(-1, -2, 8));
                }
                boolean falta = r.fotos == 0 || r.mat == 0;
                LinearLayout tarjeta = new LinearLayout(this);
                tarjeta.setBackgroundColor(TARJETA);
                View raya = new View(this);
                raya.setBackgroundColor(r.cerrada ? Color.rgb(80, 200, 120) : falta ? Color.rgb(255, 130, 110) : ORO);
                tarjeta.addView(raya, new LinearLayout.LayoutParams(dp(6), -1));
                LinearLayout txt = new LinearLayout(this);
                txt.setOrientation(LinearLayout.VERTICAL);
                txt.setPadding(dp(12), dp(10), dp(12), dp(10));
                LinearLayout fila1 = new LinearLayout(this);
                fila1.setGravity(Gravity.CENTER_VERTICAL);
                fila1.addView(texto("Orden " + r.nombre, 16, Color.WHITE, true), new LinearLayout.LayoutParams(0, -2, 1f));
                fila1.addView(texto(r.cerrada ? "✔ cerrada" : "abierta", 12, r.cerrada ? Color.rgb(120, 230, 150) : ORO, true));
                txt.addView(fila1);
                txt.addView(texto("📷 " + r.fotos + "   📦 " + r.mat + "   ·   " + formatoCorto(r.ultima), 13, GRIS, false));
                if (!r.datos.isEmpty()) txt.addView(texto("📍 " + r.datos, 13, Color.WHITE, false));
                if (falta) txt.addView(texto((r.fotos == 0 ? "⚠ sin foto  " : "") + (r.mat == 0 ? "⚠ sin material" : ""), 12, Color.rgb(255, 150, 130), true));
                tarjeta.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
                tarjeta.setOnClickListener(v -> mostrarOrden(r.nombre));
                p.addView(tarjeta, margen(-1, -2, 6));
            }
            if (ordenes.size() > cuantas) {
                Button mas = boton("Ver más órdenes (" + (ordenes.size() - cuantas) + " más)", false);
                mas.setOnClickListener(v -> { limiteOrdenes += 30; mostrarInicio(); });
                p.addView(mas, margen(-1, dp(46), 10));
            }
        }
        android.widget.ScrollView desliza = new android.widget.ScrollView(this);
        desliza.addView(p, new FrameLayout.LayoutParams(-1, -2));
        contenido.addView(desliza, new FrameLayout.LayoutParams(-1, -1));
    }

    // Escudo propio de KULI (dibujado a mano, original).
    private static final class Escudo extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        Escudo(android.content.Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight();
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(w * 0.08f, h * 0.06f);
            path.lineTo(w * 0.92f, h * 0.06f);
            path.lineTo(w * 0.92f, h * 0.50f);
            path.quadTo(w * 0.92f, h * 0.84f, w * 0.50f, h * 0.97f);
            path.quadTo(w * 0.08f, h * 0.84f, w * 0.08f, h * 0.50f);
            path.close();
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(Color.rgb(5, 28, 62));
            c.drawPath(path, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(w * 0.07f);
            p.setColor(Color.WHITE);
            c.drawPath(path, p);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(Color.rgb(255, 205, 80));
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(h * 0.52f);
            c.drawText("K", w * 0.5f, h * 0.64f, p);
            p.setColor(Color.WHITE);
            c.drawRect(w * 0.22f, h * 0.72f, w * 0.78f, h * 0.76f, p);
        }
    }

    // Cuántas órdenes y materiales llevas hoy.
    private String resumenHoy() {
        String hoy = new SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(new Date());
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0);
        long ini = c.getTimeInMillis();
        int ordenes = 0, materiales = 0;
        for (Resumen r : listarOrdenes()) {
            if (r.ultima >= ini) ordenes++;
            for (String l : leerMaterial(r.nombre)) if (l.startsWith(hoy)) materiales++;
        }
        return "Hoy: " + ordenes + (ordenes == 1 ? " orden" : " órdenes") + " · " + materiales + (materiales == 1 ? " material" : " materiales");
    }

    // Mete varias vistas dentro de una sección que se abre y se cierra tocando el título.
    private void agrupar(LinearLayout panel, final String titulo, View... vistas) {
        int pos = panel.indexOfChild(vistas[0]);
        if (pos < 0) pos = panel.getChildCount();
        final LinearLayout cuerpo = new LinearLayout(this);
        cuerpo.setOrientation(LinearLayout.VERTICAL);
        for (View v : vistas) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            panel.removeView(v);
            cuerpo.addView(v, lp != null ? lp : new LinearLayout.LayoutParams(-1, -2));
        }
        cuerpo.setVisibility(View.GONE);
        final TextView cab = texto("▸  " + titulo.trim(), 14, DORADO, true);
        cab.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        cab.setPadding(dp(14), dp(10), dp(14), dp(10));
        cab.setBackgroundColor(TARJETA);
        cab.setOnClickListener(v -> {
            boolean abrir = cuerpo.getVisibility() != View.VISIBLE;
            cuerpo.setVisibility(abrir ? View.VISIBLE : View.GONE);
            cab.setText((abrir ? "▾  " : "▸  ") + titulo.trim());
        });
        LinearLayout.LayoutParams lpCab = new LinearLayout.LayoutParams(-1, -2);
        lpCab.topMargin = dp(8);
        panel.addView(cab, Math.min(pos, panel.getChildCount()), lpCab);
        panel.addView(cuerpo, Math.min(pos + 1, panel.getChildCount()), new LinearLayout.LayoutParams(-1, -2));
    }

    // V257: mueve a «Almacen de Rafa/Ordenes» las carpetas de órdenes que estén sueltas. No borra ni copia nada:
    // solo las cambia de sitio. Una carpeta se considera orden si tiene fotos o sus archivos de datos.
    private void migrarOrdenes() {
        try {
            if (raiz == null || carpetaOrdenes == null) return;
            File[] hijos = raiz.listFiles();
            if (hijos == null) return;
            java.util.HashSet<String> sistema = new java.util.HashSet<>(java.util.Arrays.asList(
                "Ordenes", "Papelera", "Albaranes", "Trabajos", "Excel", "Copias"));
            for (File d : hijos) {
                String nom = d.getName();
                if (!d.isDirectory() || nom.startsWith(".") || sistema.contains(nom)) continue;
                File[] dentro = d.listFiles();
                if (dentro == null) continue;
                boolean esOrden = false;
                for (File f : dentro) {
                    String fn = f.getName().toLowerCase(Locale.ROOT);
                    if (fn.endsWith(".jpg") || fn.endsWith(".jpeg") || fn.equals("material.txt") || fn.equals("datos.txt")
                        || fn.equals("etiquetas.txt") || fn.equals("incidencia.txt") || fn.equals("cerrada.txt") || fn.equals("reabierta.txt")) { esOrden = true; break; }
                }
                if (!esOrden) continue;
                carpetaOrdenes.mkdirs();
                File destino = new File(carpetaOrdenes, nom);
                if (!destino.exists()) { d.renameTo(destino); continue; }
                // ya existía una con ese nombre: se pasan solo los archivos que falten, sin pisar nada
                boolean todo = true;
                for (File f : dentro) {
                    File t = new File(destino, f.getName());
                    if (t.exists()) { todo = false; continue; }
                    if (!f.renameTo(t)) todo = false;
                }
                if (todo) d.delete();
            }
        } catch (Throwable t) {
            android.util.Log.e("KULI_ORDENES", "Migrando órdenes", t);
        }
    }

    // V237: «Papelera» guarda fotos sueltas y NO es una orden: se salta en todas las listas
    private File[] carpetasOrden() {
        return carpetaOrdenes.listFiles((x, n) -> !n.equals("Papelera") && !n.startsWith(".")); // V257: solo dentro de «Ordenes»
    }

    private ArrayList<Resumen> listarOrdenes() {
        ArrayList<Resumen> r = new ArrayList<>();
        File[] dirs = carpetasOrden();
        if (dirs == null) return r;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            File[] fs = d.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg"));
            File mat = new File(d, "material.txt");
            if ((fs == null || fs.length == 0) && !mat.exists() && !new File(d, "datos.txt").exists()) continue;
            Resumen x = new Resumen();
            x.nombre = d.getName();
            x.fotos = fs == null ? 0 : fs.length;
            x.mat = leerMaterial(d.getName()).size();
            autoCerrar(d.getName()); // V233: se cierra sola si ya tiene todo
            x.cerrada = new File(d, "cerrada.txt").exists();
            String[] dt = leerDatos(d.getName());
            x.datos = (dt[0] + " " + dt[1]).trim();
            x.metros = numero(dt[2]);
            if (fs != null) for (File f : fs) x.ultima = Math.max(x.ultima, fechaDeArchivo(f));
            if (mat.exists()) x.ultima = Math.max(x.ultima, mat.lastModified());
            r.add(x);
        }
        Collections.sort(r, (a, b) -> Long.compare(b.ultima, a.ultima));
        return r;
    }

    // ---------- Detalle de una orden ----------
    private void mostrarOrden(final String nombre) {
        if (autoCerrar(nombre)) aviso("✔ Orden " + nombre + " completa: cerrada sola");
        String auto = notaAuto(nombre);
        if (!nombre.equals(ordenAbierta) || !auto.isEmpty()) ultNota = auto; // el material escaneado pasa solo a la casilla
        ordenAbierta = nombre;
        enAlmacen = false;
        contenido.removeAllViews();
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(12), dp(30), dp(12), dp(8));

        LinearLayout barra = new LinearLayout(this);
        barra.setGravity(Gravity.CENTER_VERTICAL);
        Button atras = boton("‹", false);
        atras.setTextSize(22);
        atras.setOnClickListener(v -> mostrarInicio());
        barra.addView(atras, new LinearLayout.LayoutParams(dp(56), dp(46)));
        TextView t = texto("Orden " + nombre, 20, Color.WHITE, true);
        t.setPadding(dp(12), 0, 0, 0);
        barra.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        p.addView(barra);

        final EditText nota = campo("Material (se rellena solo al escanear)", InputType.TYPE_CLASS_TEXT);
        nota.setText(ultNota);
        nota.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            public void onTextChanged(CharSequence a, int b, int c, int d) { }
            public void afterTextChanged(Editable e) { ultNota = e.toString(); }
        });
        p.addView(nota, margen(-1, -2, 8));
        Button btnAvOrd = boton("🔄 Retirar equipo averiado en esta orden", false);
        btnAvOrd.setOnClickListener(v -> registrarEquipoAveriado(nombre));
        p.addView(btnAvOrd, margen(-1, -2, 8));

        LinearLayout fila = new LinearLayout(this);
        Button mas = boton("📷  Añadir foto", true);
        mas.setOnClickListener(v -> pedirFoto(nombre, ultNota));
        fila.addView(mas, new LinearLayout.LayoutParams(0, dp(50), 1f));
        Button comp = boton("↗  Compartir", false);
        comp.setOnClickListener(v -> compartir(fotosDe(nombre), nombre));
        LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(0, dp(50), 1f);
        lc.leftMargin = dp(10);
        fila.addView(comp, lc);
        p.addView(fila, margen(-1, -2, 10));

        Button mat = boton("🔲  Escanear equipo usado (sale del almacén)", false);
        mat.setOnClickListener(v -> materialUsado(nombre));
        p.addView(mat, margen(-1, dp(46), 8));
        Button rosB = boton("🔌  Rosetas (no tocan el almacén)", false); // V230
        rosB.setOnClickListener(v -> rosetasSinAlmacen(nombre));
        p.addView(rosB, margen(-1, dp(46), 8));
        LinearLayout filaB = new LinearLayout(this);
        Button ret = boton("↩  Equipo retirado", false);
        ret.setOnClickListener(v -> retirarSeguido(nombre));
        filaB.addView(ret, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button des = boton("↶  Deshacer", false);
        des.setOnClickListener(v -> deshacer());
        LinearLayout.LayoutParams ld = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ld.leftMargin = dp(10);
        filaB.addView(des, ld);
        p.addView(filaB, margen(-1, -2, 4));
        LinearLayout filaD = new LinearLayout(this);
        Button dat = boton("✏ Datos", false);
        dat.setOnClickListener(v -> editarDatos(nombre));
        filaD.addView(dat, new LinearLayout.LayoutParams(0, dp(46), 1f));
        final boolean cerr = new File(new File(carpetaOrdenes, limpiar(nombre)), "cerrada.txt").exists();
        Button cer = boton(cerr ? "↺ Reabrir" : "✔ Cerrar", false);
        cer.setOnClickListener(v -> cerrarOrden(nombre, !cerr));
        LinearLayout.LayoutParams lcer = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lcer.leftMargin = dp(8);
        filaD.addView(cer, lcer);
        Button paq = boton("📦 Paquete", false);
        paq.setOnClickListener(v -> paqueteOrden(nombre));
        LinearLayout.LayoutParams lpaq = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lpaq.leftMargin = dp(8);
        filaD.addView(paq, lpaq);
        p.addView(filaD, margen(-1, -2, 4));
        String[] dtos = leerDatos(nombre);
        if (!dtos[0].isEmpty() || !dtos[1].isEmpty() || !dtos[2].isEmpty() || cerr) {
            TextView td = texto((cerr ? "✔ Cerrada" + (dtos[0].isEmpty() && dtos[1].isEmpty() ? "" : "\n") : "")
                + (dtos[0].isEmpty() ? "" : "👤 " + dtos[0]) + (dtos[1].isEmpty() ? "" : (dtos[0].isEmpty() ? "" : "\n") + "📍 " + dtos[1])
                + (dtos[2].isEmpty() ? "" : "\n📏 " + dtos[2] + " m de cable"), 13, GRIS, false);
            td.setPadding(dp(4), dp(8), dp(4), dp(2));
            p.addView(td);
        }
        // V248: incidencia, duración y cómo llegar
        final String durTxt2 = textoDuracion(nombre);
        final String incTxt2 = textoIncidencia(nombre);
        if (!durTxt2.isEmpty() || !incTxt2.isEmpty()) {
            TextView txtDurInc = texto((incTxt2.isEmpty() ? "" : "⚠ " + incTxt2) + (incTxt2.isEmpty() || durTxt2.isEmpty() ? "" : "\n") + durTxt2,
                13, incTxt2.isEmpty() ? GRIS : Color.rgb(255, 190, 90), false);
            txtDurInc.setPadding(dp(4), dp(4), dp(4), dp(2));
            p.addView(txtDurInc);
        }
        LinearLayout filaNavInc = new LinearLayout(this);
        if (!dtos[1].isEmpty()) {
            Button btnIrMapa = boton("🧭 Cómo llegar", false);
            btnIrMapa.setOnClickListener(v -> abrirMapa(dtos[1]));
            filaNavInc.addView(btnIrMapa, new LinearLayout.LayoutParams(0, dp(46), 1f));
        }
        Button btnIncid = boton(incTxt2.isEmpty() ? "⚠ Incidencia" : "⚠ Cambiar incidencia", false);
        btnIncid.setOnClickListener(v -> elegirIncidencia(nombre));
        LinearLayout.LayoutParams lpIncid = new LinearLayout.LayoutParams(0, dp(46), 1f);
        if (!dtos[1].isEmpty()) lpIncid.leftMargin = dp(8);
        filaNavInc.addView(btnIncid, lpIncid);
        p.addView(filaNavInc, margen(-1, -2, 4));
        final ArrayList<String> usado = leerMaterial(nombre);
        if (!usado.isEmpty()) {
            TextView mt = texto("📦 Material usado en esta orden: " + usado.size() + "  (toca para ver o quitar)", 13, GRIS, false);
            mt.setPadding(dp(4), dp(8), dp(4), dp(4));
            mt.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("Material usado · orden " + nombre)
                .setItems(usado.toArray(new String[0]), (d2, i2) -> quitarLineaMaterial(nombre, usado.get(i2))).setPositiveButton("CERRAR", null).show());
            p.addView(mt);
        }

        final ArrayList<File> fotos = fotosDe(nombre);
        final java.util.HashMap<String, String> etiquetas = leerEtiquetas(nombre);
        if (fotos.isEmpty()) {
            TextView v = texto("Esta orden no tiene fotos.", 14, GRIS, false);
            v.setGravity(Gravity.CENTER);
            p.addView(v, margen(-1, -2, 30));
        } else {
            GridView rejilla = new GridView(this);
            rejilla.setNumColumns(3);
            rejilla.setHorizontalSpacing(dp(3));
            rejilla.setVerticalSpacing(dp(3));
            final int lado = (getResources().getDisplayMetrics().widthPixels - dp(24) - dp(6)) / 3;
            rejilla.setAdapter(new BaseAdapter() {
                @Override public int getCount() { return fotos.size(); }
                @Override public Object getItem(int i) { return fotos.get(i); }
                @Override public long getItemId(int i) { return i; }
                @Override public View getView(int i, View v, ViewGroup g) {
                    FrameLayout caja;
                    ImageView img;
                    TextView pie;
                    if (v == null) {
                        caja = new FrameLayout(MainActivity.this);
                        caja.setBackgroundColor(TARJETA);
                        caja.setLayoutParams(new AbsListView.LayoutParams(lado, lado));
                        img = new ImageView(MainActivity.this);
                        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        caja.addView(img, new FrameLayout.LayoutParams(-1, -1));
                        pie = new TextView(MainActivity.this);
                        pie.setTextColor(Color.WHITE);
                        pie.setTextSize(10);
                        pie.setBackgroundColor(Color.argb(150, 0, 0, 0));
                        pie.setPadding(dp(4), dp(2), dp(4), dp(2));
                        caja.addView(pie, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
                        caja.setTag(new View[]{img, pie});
                    } else {
                        caja = (FrameLayout) v;
                    }
                    View[] vs = (View[]) caja.getTag();
                    img = (ImageView) vs[0];
                    pie = (TextView) vs[1];
                    File f = fotos.get(i);
                    String et = etiquetas.get(f.getName());
                    pie.setText((et == null ? "" : et + " · ") + formatoCorto(fechaDeArchivo(f)));
                    img.setTag(f.getAbsolutePath());
                    miniatura(f, img);
                    return caja;
                }
            });
            rejilla.setOnItemClickListener((a, v, i, id) -> abrirFoto(fotos, i, nombre));
            p.addView(rejilla, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        contenido.addView(p, new FrameLayout.LayoutParams(-1, -1));
    }

    private ArrayList<File> fotosDe(String orden) {
        File[] fs = new File(carpetaOrdenes, orden).listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg"));
        ArrayList<File> r = new ArrayList<>();
        if (fs != null) r.addAll(Arrays.asList(fs));
        Collections.sort(r, (a, b) -> b.getName().compareTo(a.getName())); // la más reciente primero
        return r;
    }

    private void miniatura(final File f, final ImageView img) {
        Bitmap b = cache.get(f.getAbsolutePath());
        if (b != null) { img.setImageBitmap(b); return; }
        img.setImageDrawable(null);
        try {
            hilos.execute(() -> {
                Bitmap m = decodificarArchivo(f, 320);
                if (m == null) return;
                cache.put(f.getAbsolutePath(), m);
                runOnUiThread(() -> { if (f.getAbsolutePath().equals(img.getTag())) img.setImageBitmap(m); });
            });
        } catch (Exception ignorar) { }
    }

    // ---------- Ver una foto ----------
    private void abrirFoto(final ArrayList<File> fotos, final int pos, final String orden) {
        visor = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout caja = new FrameLayout(this);
        caja.setBackgroundColor(Color.BLACK);
        final ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        caja.addView(img, new FrameLayout.LayoutParams(-1, -1));
        final File f = fotos.get(pos);
        hilos.execute(() -> {
            final Bitmap b = decodificarArchivo(f, 2048);
            runOnUiThread(() -> { if (b != null) img.setImageBitmap(b); });
        });
        LinearLayout abajo = new LinearLayout(this);
        abajo.setBackgroundColor(Color.argb(170, 0, 0, 0));
        abajo.setGravity(Gravity.CENTER);
        abajo.setPadding(dp(8), dp(8), dp(8), dp(22));
        String etqF = leerEtiquetas(orden).get(f.getName());
        TextView info = texto("Orden " + orden + (etqF == null ? "" : "  ·  " + etqF) + "  ·  " + formatoLargo(fechaDeArchivo(f)), 13, Color.WHITE, false);
        abajo.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
        Button comp = boton("↗", false);
        comp.setOnClickListener(v -> compartir(new ArrayList<>(Arrays.asList(f)), orden));
        abajo.addView(comp, new LinearLayout.LayoutParams(dp(54), dp(44)));
        Button etq = boton("🏷", false);
        etq.setOnClickListener(v -> elegirEtiqueta(orden, f));
        abajo.addView(etq, new LinearLayout.LayoutParams(dp(54), dp(44)));
        Button borrar = boton("🗑", false);
        borrar.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("¿Borrar esta foto?")
            .setMessage("Se guarda 7 días en la Papelera de «" + BuildConfig.RAIZ + "» por si te arrepientes.")
            .setPositiveButton("BORRAR", (d, w) -> {
                if (enviarAPapelera(f)) {
                    MediaScannerConnection.scanFile(this, new String[]{f.getAbsolutePath()}, null, null);
                    cache.remove(f.getAbsolutePath());
                    visor.dismiss();
                    if (fotosDe(orden).isEmpty()) mostrarInicio(); else mostrarOrden(orden);
                } else aviso("No se pudo borrar");
            }).setNegativeButton("CANCELAR", null).show());
        abajo.addView(borrar, new LinearLayout.LayoutParams(dp(54), dp(44)));
        caja.addView(abajo, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        visor.setContentView(caja);
        visor.show();
    }

    // ---------- Compartir ----------
    private void compartir(ArrayList<File> fotos, final String orden) {
        if (fotos.isEmpty()) {
            Intent t = new Intent(Intent.ACTION_SEND);
            t.setType("text/plain");
            t.putExtra(Intent.EXTRA_TEXT, resumenOrden(orden));
            startActivity(Intent.createChooser(t, "Enviar resumen de la orden " + orden));
            return;
        }
        String[] rutas = new String[fotos.size()];
        for (int i = 0; i < rutas.length; i++) rutas[i] = fotos.get(i).getAbsolutePath();
        final ArrayList<Uri> uris = new ArrayList<>();
        final int[] hechos = {0};
        final int total = rutas.length;
        MediaScannerConnection.scanFile(this, rutas, null, (ruta, uri) -> {
            synchronized (uris) {
                if (uri != null) uris.add(uri);
                hechos[0]++;
                if (hechos[0] == total) runOnUiThread(() -> {
                    if (uris.isEmpty()) { aviso("No se pudieron preparar las fotos"); return; }
                    Intent i = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
                    i.setType("image/*");
                    i.putExtra(Intent.EXTRA_TEXT, resumenOrden(orden));
                    if (uris.size() == 1) i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                    else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Compartir fotos de la orden " + orden));
                });
            }
        });
    }

    // ---------- Almacén ----------
    private void escanear(final Consumer<String> alLeer) { escanear(alLeer, null); }

    private Consumer<String> escAlLeer;
    private Runnable escAlTerminar;
    static final int PIDE_ESCANER = 4, PIDE_PDF = 5;

    // Escáner propio (cámara en alta resolución). Si falla, se puede cambiar al de Google desde su pantalla.
    private void escanear(final Consumer<String> alLeer, final Runnable alTerminar) {
        escAlLeer = alLeer;
        escAlTerminar = alTerminar;
        try {
            startActivityForResult(new Intent(this, ScanActivity.class), PIDE_ESCANER);
        } catch (Throwable t) {
            escanearGoogle(alLeer, alTerminar);
        }
    }

    // V223: cuando la etiqueta no se lee, se escribe el número de serie a mano.
    private void escribirSerie(final Consumer<String> alLeer, final Runnable alTerminar) {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("Nº de serie (ej. 88FEB6268920 o 26/009103)");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this).setTitle("✍ Escribir el nº de serie").setView(e)
            .setPositiveButton("OK", (d, w) -> {
                String v = e.getText().toString().trim().replace(" ", "");
                if (v.isEmpty()) { if (alTerminar != null) alTerminar.run(); return; }
                recibirLectura(v, alLeer);
            })
            .setNegativeButton("CANCELAR", (d, w) -> { if (alTerminar != null) alTerminar.run(); })
            .setOnCancelListener(d -> { if (alTerminar != null) alTerminar.run(); }).show();
    }

    private void recibirLectura(String v, Consumer<String> alLeer) {
        String limpio = almacen.limpiarLectura(v);
        if (!limpio.equals(v.trim())) {
            String visto = v.trim().replace('\n', ' ');
            aviso("Leído: " + (visto.length() > 70 ? visto.substring(0, 70) + "…" : visto) + "\n→ " + limpio);
        }
        alLeer.accept(limpio);
    }

    private void escanearGoogle(final Consumer<String> alLeer, final Runnable alTerminar) {
        try {
            GmsBarcodeScannerOptions opc = new GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_93, Barcode.FORMAT_ITF,
                    Barcode.FORMAT_DATA_MATRIX, Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build();
            GmsBarcodeScanner sc = GmsBarcodeScanning.getClient(this, opc);
            sc.startScan()
                .addOnSuccessListener(b -> {
                    String v = b.getRawValue();
                    if (v == null || v.trim().isEmpty()) {
                        aviso("No he podido leer el código");
                        if (alTerminar != null) alTerminar.run();
                    } else {
                        recibirLectura(v.trim(), alLeer);
                    }
                })
                .addOnCanceledListener(() -> { if (alTerminar != null) alTerminar.run(); })
                .addOnFailureListener(e -> {
                    android.util.Log.e("KULI_ORDENES", "Escáner", e);
                    aviso("No se pudo abrir el escáner. Prueba a escribir el código a mano.");
                    if (alTerminar != null) alTerminar.run();
                });
        } catch (Throwable t) {
            aviso("El escáner no está disponible en este móvil");
            if (alTerminar != null) alTerminar.run();
        }
    }

    // ---------- Existencias: una tarjeta por unidad, lo más antiguo primero (como la app de Movistar) ----------
    private String sinAcentos(String t) {
        String n = java.text.Normalizer.normalize(t == null ? "" : t, java.text.Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    private ArrayList<String[]> filasExistencias(String filtro) {
        String q = sinAcentos(filtro.trim());
        long ahora = System.currentTimeMillis();
        ArrayList<String[]> filas = new ArrayList<>();
        for (Almacen.Item it : almacen.lista()) {
            for (String raw : it.raws) {
                if (q.length() >= 3 && !sinAcentos(it.nombre + " " + it.codigo + " " + raw).contains(q)) continue;
                long dias = Math.max(0, (ahora - almacen.fechaDe(it, raw)) / 86400000L);
                filas.add(new String[]{it.codigo, it.nombre, raw, "1", String.valueOf(dias)});
            }
            int sinSerie = it.cantidad - it.raws.size();
            if (sinSerie > 0 && (q.length() < 3 || sinAcentos(it.nombre + " " + it.codigo).contains(q))) {
                long dias = Math.max(0, (ahora - it.fecha) / 86400000L);
                filas.add(new String[]{it.codigo, it.nombre, "", String.valueOf(sinSerie), String.valueOf(dias)});
            }
        }
        Collections.sort(filas, (a, b) -> Long.compare(Long.parseLong(b[4]), Long.parseLong(a[4])));
        return filas;
    }

    private String ordenDestinoDirecto = null;
    
    private void registrarPendienteReponer(String orden, String cod, String nombre, String raw) {
        try {
            File f = new File(android.os.Environment.getExternalStorageDirectory(), "" + BuildConfig.RAIZ + "/pendiente_reponer.txt");
            f.getParentFile().mkdirs();
            String fecha = new java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.US).format(new java.util.Date());
            String linea = fecha + " | Orden: " + orden + " | " + cod + " | " + nombre + (raw != null && !raw.isEmpty() ? " | Serie: " + raw : "") + "\n";
            try (java.io.FileWriter fw = new java.io.FileWriter(f, true)) { fw.write(linea); }
        } catch (Throwable ignored) {}
    }

    
    private void analizarYLimpiarMovil() {
        new Thread(() -> {
            java.util.ArrayList<File> basura = new java.util.ArrayList<>();
            long bytesTotales = 0;
            File root = android.os.Environment.getExternalStorageDirectory();
            File dl = new File(root, "Download");
            java.util.HashSet<String> keepApk = new java.util.HashSet<>(java.util.Arrays.asList(
                "app-debug.apk", "ordenes-debug.apk", "mapas-debug.apk", "fotos-debug.apk", "familia-debug.apk", "arcade-debug.apk"
            ));
            if (dl.exists() && dl.listFiles() != null) {
                for (File f : dl.listFiles()) {
                    String n = f.getName().toLowerCase();
                    if (f.isFile() && n.endsWith(".apk") && !keepApk.contains(f.getName())) {
                        basura.add(f);
                        bytesTotales += f.length();
                    } else if (f.isFile() && (n.endsWith(".tmp") || n.endsWith(".crdownload") || n.startsWith("raw_"))) {
                        basura.add(f);
                        bytesTotales += f.length();
                    }
                }
            }
            java.util.ArrayList<File> vacias = new java.util.ArrayList<>();
            escanearVacias(root, vacias, 0);

            final long mb = bytesTotales / (1024 * 1024);
            final StringBuilder resumen = new StringBuilder();
            resumen.append("📦 APKs viejas / temporales: ").append(basura.size()).append(" archivos (").append(mb).append(" MB)\n");
            for (int i = 0; i < basura.size(); i++) resumen.append("  • ").append(basura.get(i).getName()).append("\n");
            resumen.append("\n📂 Carpetas vacías obsoletas: ").append(vacias.size()).append("\n");
            for (int i = 0; i < vacias.size(); i++) resumen.append("  • ").append(vacias.get(i).getName()).append("\n");

            runOnUiThread(() -> {
                if (basura.isEmpty() && vacias.isEmpty()) {
                    new AlertDialog.Builder(this)
                        .setTitle("✨ Móvil limpio")
                        .setMessage("No hay APKs duplicadas, temporales ni carpetas vacías obsoletas.\n\nTus carpetas " + BuildConfig.RAIZ + ", Music y DCIM están intactas.")
                        .setPositiveButton("Aceptar", null).show();
                    return;
                }
                new AlertDialog.Builder(this)
                    .setTitle("🧹 Limpieza segura disponible")
                    .setMessage(resumen.toString() + "\n(Protegidas: " + BuildConfig.RAIZ + ", Music, DCIM y Documents)")
                    .setPositiveButton("🗑️ Mover a papelera", (d, w) -> {
                        int borrados = 0;
                        // PAPELERA-KULI
                        File pap = new File(raiz, "Papelera");
                        pap.mkdirs();
                        for (File f : basura) if (f.renameTo(new File(pap, System.currentTimeMillis() + "_" + f.getName()))) borrados++;
                        java.util.Collections.sort(vacias, (a, b) -> Integer.compare(b.getAbsolutePath().length(), a.getAbsolutePath().length()));
                        for (File v : vacias) if (v.delete()) borrados++;
                        android.widget.Toast.makeText(this, "✅ Limpieza hecha: " + borrados + " elementos (los archivos est\u00e1n 7 d\u00edas en la Papelera)", android.widget.Toast.LENGTH_LONG).show();
                    })
                    .setNegativeButton("Cancelar", null)
                    .show();
            });
        }).start();
    }

    private void escanearVacias(File dir, java.util.ArrayList<File> out, int nivel) {
        if (dir == null || !dir.isDirectory() || nivel > 4) return;
        String path = dir.getAbsolutePath();
        if (path.contains("/Android") || path.contains("/DCIM") || path.contains("/Music")
            || path.contains("/" + BuildConfig.RAIZ + "") || path.contains("/Documents") || path.contains("/Pictures")) return;
        File[] hijos = dir.listFiles();
        if (hijos == null) return;
        if (hijos.length == 0 && nivel > 0) {
            out.add(dir);
            return;
        }
        for (File h : hijos) if (h.isDirectory()) escanearVacias(h, out, nivel + 1);
    }

    
    private void registrarEquipoAveriado(String ordenInicial) {
        LinearLayout lay = new LinearLayout(this);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(dp(18), dp(12), dp(18), dp(8));

        final EditText edOrd = campo("Nº Orden (WK, WO... o nº empresa)", InputType.TYPE_CLASS_TEXT);
        if (ordenInicial != null && !ordenInicial.isEmpty()) edOrd.setText(ordenInicial);
        lay.addView(edOrd);

        final String[] tipos = {
            "Router Smart WiFi 7 (RTF8316VW / 8317)",
            "Router Smart WiFi 6 / HGU",
            "Deco UHD Movistar+",
            "Amplificador Smart WiFi",
            "ONT / Equipo Fibra",
            "Otro equipo averiado"
        };
        final android.widget.Spinner spTipo = new android.widget.Spinner(this);
        spTipo.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, tipos));
        lay.addView(spTipo, margen(-1, -2, 8));

        final EditText edSerie = campo("Nº de Serie del equipo retirado", InputType.TYPE_CLASS_TEXT);
        lay.addView(edSerie, margen(-1, -2, 8));

        final EditText edMotivo = campo("Motivo avería (ej. No enciende, Sin óptica, WiFi)", InputType.TYPE_CLASS_TEXT);
        lay.addView(edMotivo, margen(-1, -2, 8));

        new AlertDialog.Builder(this)
            .setTitle("🔄 Retirar equipo averiado")
            .setMessage("Se guarda aparte para devolver al almacén sin sumarlo a tu stock bueno.")
            .setView(lay)
            .setPositiveButton("Guardar retirada", (d, w) -> {
                String ord = edOrd.getText().toString().trim().toUpperCase(Locale.ROOT);
                if (ord.isEmpty()) ord = "SIN_ORDEN";
                String tipo = tipos[spTipo.getSelectedItemPosition()];
                String serie = edSerie.getText().toString().trim().toUpperCase(Locale.ROOT);
                if (serie.isEmpty()) serie = "SIN_SERIE";
                String mot = edMotivo.getText().toString().trim();
                if (mot.isEmpty()) mot = "Avería general";
                String fecha = new java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(new java.util.Date());
                String linea = fecha + " | Orden: " + ord + " | " + tipo + " | Serie: " + serie + " | Motivo: " + mot + "\n";
                try {
                    File base = new File(android.os.Environment.getExternalStorageDirectory(), "" + BuildConfig.RAIZ + "");
                    base.mkdirs();
                    File fAv = new File(base, "averiados_devolver.txt");
                    java.io.FileWriter fw = new java.io.FileWriter(fAv, true);
                    fw.write(linea);
                    fw.close();
                    File dirOrd = new File(base, ord);
                    if (dirOrd.exists()) {
                        java.io.FileWriter fw2 = new java.io.FileWriter(new File(dirOrd, "averia_retirada.txt"), true);
                        fw2.write(linea);
                        fw2.close();
                    }
                    android.widget.Toast.makeText(this, "🛠️ Averiado guardado para devolver (" + ord + ")", android.widget.Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    android.widget.Toast.makeText(this, "Error guardando avería: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
                }
            })
            .setNegativeButton("Cancelar", null)
            .show();
    }

    private void verEquiposAveriados() {
        File fAv = new File(new File(android.os.Environment.getExternalStorageDirectory(), "" + BuildConfig.RAIZ + ""), "averiados_devolver.txt");
        String contenido = "";
        if (fAv.exists()) {
            try {
                java.util.List<String> lineas = java.nio.file.Files.readAllLines(fAv.toPath());
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < lineas.size(); i++) {
                    long dd = diasDesdeLinea(lineas.get(i));
                    sb.append(i + 1).append(". ").append(lineas.get(i)).append(dd >= 0 ? "\n   ⏱ hace " + dd + (dd == 1 ? " día" : " días") : "").append("\n\n");
                }
                contenido = sb.toString().trim();
            } catch (Exception ignored) {}
        }
        if (contenido.isEmpty()) {
            new AlertDialog.Builder(this)
                .setTitle("🛠️ Averiados retirados")
                .setMessage("No tienes ningún equipo averiado pendiente de devolver al almacén.")
                .setPositiveButton("Aceptar", null)
                .show();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("🛠️ Averiados para devolver a almacén")
            .setMessage(contenido)
            .setPositiveButton("✅ Ya entregados (vaciar)", (d, w) -> {
                fAv.delete();
                android.widget.Toast.makeText(this, "✅ Lista de averiados entregados puesta a cero", android.widget.Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("Cerrar", null)
            .show();
    }

    private void verPendienteReponer() {
        try {
            File f = new File(android.os.Environment.getExternalStorageDirectory(), "" + BuildConfig.RAIZ + "/pendiente_reponer.txt");
            String texto = "";
            int count = 0;
            if (f.exists()) {
                java.util.List<String> lns = java.nio.file.Files.readAllLines(f.toPath());
                StringBuilder sb = new StringBuilder();
                for (String l : lns) {
                    if (!l.trim().isEmpty()) { count++; sb.append("• ").append(l).append("\n\n"); }
                }
                texto = sb.toString();
            }
            final String contenidoFinal = texto.isEmpty() ? "✅ Todo repuesto. No hay equipos pendientes." : texto;
            new AlertDialog.Builder(this)
                .setTitle("📋 Pendiente de reponer (" + count + " uds.)")
                .setMessage(contenidoFinal)
                .setPositiveButton("📲 Enviar lista", (d, w) -> {
                    Intent sh = new Intent(Intent.ACTION_SEND);
                    sh.setType("text/plain");
                    sh.putExtra(Intent.EXTRA_TEXT, "📋 MATERIAL PENDIENTE DE REPONER - RAFA:\n\n" + contenidoFinal);
                    startActivity(Intent.createChooser(sh, "Compartir parte de reposición"));
                })
                .setNeutralButton("✅ Ya repuesto (Limpiar)", (d, w) -> {
                    try {
                        if (f.exists()) {
                            File hist = new File(f.getParentFile(), "historial_repuestos.txt");
                            try (java.io.FileWriter fw = new java.io.FileWriter(hist, true)) { fw.write(contenidoFinal + "\n---\n"); }
                            f.delete();
                        }
                        android.widget.Toast.makeText(this, "✅ Lista marcada como repuesta y limpiada", android.widget.Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                })
                .setNegativeButton("Cerrar", null)
                .show();
        } catch (Throwable ignored) {}
    }

    private void mostrarExistencias() {
        enAlmacen = true;
        ordenAbierta = null;
        contenido.removeAllViews();
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(14), dp(30), dp(14), dp(8));
        LinearLayout barra = new LinearLayout(this);
        barra.setGravity(Gravity.CENTER_VERTICAL);
        Button atras = boton("‹", false);
        atras.setTextSize(22);
        atras.setOnClickListener(v -> mostrarAlmacen());
        barra.addView(atras, new LinearLayout.LayoutParams(dp(56), dp(46)));
        TextView t = texto("📋 Existencias", 20, Color.WHITE, true);
        t.setPadding(dp(12), 0, 0, 0);
        barra.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        p.addView(barra);

        final EditText buscar = new EditText(this);
        buscar.setHint("Material a buscar (mínimo 3 caracteres)");
        buscar.setSingleLine(true);
        buscar.setTextColor(Color.WHITE);
        buscar.setHintTextColor(GRIS);
        p.addView(buscar, margen(-1, -2, 6));

        TextView banner = texto("ATENCIÓN:\nEs obligatorio instalar, en primer lugar, el material más antiguo", 13, Color.rgb(150, 40, 50), true);
        banner.setGravity(Gravity.CENTER);
        banner.setBackgroundColor(Color.rgb(250, 228, 230));
        banner.setPadding(dp(10), dp(8), dp(10), dp(8));
        p.addView(banner, margen(-1, -2, 8));

        final ArrayList<String[]> filas = filasExistencias("");
        final TextView total = texto("", 12, GRIS, false);
        p.addView(total, margen(-2, -2, 6));
        final BaseAdapter adaptador = new BaseAdapter() {
            @Override public int getCount() { return filas.size(); }
            @Override public Object getItem(int i) { return filas.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View v, ViewGroup g) {
                String[] f = filas.get(i);
                long dias = Long.parseLong(f[4]);
                int color = dias >= 90 ? Color.rgb(214, 40, 40) : dias >= 30 ? Color.rgb(230, 140, 0) : Color.rgb(46, 125, 50);
                LinearLayout caja = new LinearLayout(MainActivity.this);
                caja.setPadding(0, 0, 0, dp(8));
                LinearLayout tarjeta = new LinearLayout(MainActivity.this);
                TextView cod = new TextView(MainActivity.this);
                cod.setText(f[0]);
                cod.setTextColor(Color.rgb(40, 30, 10));
                cod.setTypeface(Typeface.DEFAULT_BOLD);
                cod.setTextSize(15);
                cod.setGravity(Gravity.CENTER);
                cod.setBackgroundColor(Color.rgb(247, 167, 56));
                tarjeta.addView(cod, new LinearLayout.LayoutParams(dp(96), -1));
                TextView det = new TextView(MainActivity.this);
                det.setBackgroundColor(Color.rgb(238, 238, 243));
                det.setTextColor(Color.rgb(30, 30, 35));
                det.setTextSize(14);
                det.setPadding(dp(12), dp(8), dp(10), dp(8));
                String txt = f[1] + "\n" + (f[2].isEmpty() ? "" : "Serie: " + f[2] + "\n")
                    + "Unidades: " + f[3] + "\nAlmacén: " + Almacen.NOMBRE_ALMACEN + "\n● Antigüedad: " + dias + (dias == 1 ? " día" : " días");
                android.text.SpannableString sp = new android.text.SpannableString(txt);
                int punto = txt.lastIndexOf('●');
                sp.setSpan(new android.text.style.ForegroundColorSpan(color), punto, punto + 1, 0);
                sp.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, f[1].length(), 0);
                det.setText(sp);
                tarjeta.addView(det, new LinearLayout.LayoutParams(0, -2, 1f));
                caja.addView(tarjeta, new LinearLayout.LayoutParams(-1, -2));
                return caja;
            }
        };
        java.util.Collections.sort(filas, (a, b) -> {
            int ca = a[1].toLowerCase().contains("router") ? 1 : a[1].toLowerCase().contains("deco") ? 2 : a[1].toLowerCase().contains("amplificador") ? 3 : a[1].toLowerCase().contains("acometida") ? 4 : 5;
            int cb = b[1].toLowerCase().contains("router") ? 1 : b[1].toLowerCase().contains("deco") ? 2 : b[1].toLowerCase().contains("amplificador") ? 3 : b[1].toLowerCase().contains("acometida") ? 4 : 5;
            if (ca != cb) return Integer.compare(ca, cb);
            return a[0].compareTo(b[0]);
        });
        total.setText(filas.size() + " unidades · agrupadas por equipo · mantén pulsada una con serie para ver su ▦ Matrix");
        Button btnVerRep = boton("📋 Pendiente de reponer por almacén", false);
        btnVerRep.setOnClickListener(v -> verPendienteReponer());
        p.addView(btnVerRep, margen(-1, -2, 6));
        final int[] avI = infoAveriados();
        Button btnVerAv = boton("🛠️ Averiados retirados (devolver a almacén)" + (avI[0] > 0 ? " · " + avI[0] : ""), false);
        btnVerAv.setOnClickListener(v -> verEquiposAveriados());
        p.addView(btnVerAv, margen(-1, -2, 6));
        Button btnMatrixNuevo = boton("▦ Crear Matrix de un código", false);
        btnMatrixNuevo.setOnClickListener(v -> pedirTextoMatrix());
        p.addView(btnMatrixNuevo, margen(-1, -2, 6));
        Button btnLimpiar = boton("🧹 Limpiar móvil (APKs y carpetas vacías)", false);
        btnLimpiar.setOnClickListener(v -> analizarYLimpiarMovil());
        p.addView(btnLimpiar, margen(-1, -2, 6));
        ListView lista = new ListView(this);
        lista.setDivider(null);
        lista.setAdapter(adaptador);
        lista.setOnItemClickListener((av, view, pos, id) -> {
            final String[] f = filas.get(pos);
            final String codEq = f[0], nomEq = f[1], serEq = f[2];
            // V231: solo órdenes de verdad (no «Copias» ni carpetas sueltas), la última tocada primero y con su dirección.
            final java.util.ArrayList<String> nOrds = new java.util.ArrayList<>();
            final java.util.ArrayList<String> etiquetas = new java.util.ArrayList<>();
            for (Resumen rs : listarOrdenes()) {
                nOrds.add(rs.nombre);
                etiquetas.add((nOrds.size() == 1 ? "⭐ " : "") + rs.nombre
                    + (rs.datos.isEmpty() ? "" : "\n" + rs.datos)
                    + "\n" + rs.mat + (rs.mat == 1 ? " material" : " materiales") + (rs.cerrada ? " · cerrada ✔" : "")
                    + (nOrds.size() == 1 ? " · la última que has tocado" : ""));
            }
            if (ordenDestinoDirecto != null) {
                String ordSel = ordenDestinoDirecto;
                ordenDestinoDirecto = null;
                gastarCodigo(ordSel, codEq, serEq.isEmpty() ? null : serEq, false);
                android.widget.Toast.makeText(MainActivity.this, "✅ Añadido a orden " + ordSel, android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if (nOrds.isEmpty()) {
                android.widget.Toast.makeText(MainActivity.this, "No hay órdenes abiertas", android.widget.Toast.LENGTH_SHORT).show();
                quitarUnidadDelAlmacen(codEq, nomEq, serEq);
                return;
            }
            final android.widget.ArrayAdapter<String> adOrd = new android.widget.ArrayAdapter<String>(MainActivity.this, android.R.layout.simple_list_item_1, etiquetas) {
                @Override public View getView(int position, View convertView, ViewGroup parent) {
                    View vv = super.getView(position, convertView, parent);
                    if (vv instanceof TextView) {
                        TextView tv = (TextView) vv;
                        tv.setTextSize(15);
                        tv.setPadding(dp(14), dp(10), dp(14), dp(10));
                        if (position == 0) {
                            tv.setBackgroundColor(Color.rgb(95, 72, 10));
                            tv.setTextColor(ORO);
                            tv.setTypeface(Typeface.DEFAULT_BOLD);
                        } else {
                            tv.setBackgroundColor(Color.TRANSPARENT);
                            tv.setTextColor(Color.WHITE);
                            tv.setTypeface(Typeface.DEFAULT);
                        }
                    }
                    return vv;
                }
            };
            new AlertDialog.Builder(MainActivity.this)
                .setTitle("➕ Asignar " + nomEq + (serEq.isEmpty() ? "" : " (" + serEq + ")") + "\n¿A qué orden?")
                .setAdapter(adOrd, (dlg, idx) -> {
                    String ordSel = nOrds.get(idx);
                    gastarCodigo(ordSel, codEq, serEq.isEmpty() ? null : serEq, false);
                    android.widget.Toast.makeText(MainActivity.this, "✅ Añadido a orden " + ordSel, android.widget.Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("🗑 Quitar del almacén", (dlg, w) -> quitarUnidadDelAlmacen(codEq, nomEq, serEq))
                .setNegativeButton("Cancelar", null)
                .show();
        });
        lista.setOnItemLongClickListener((av, view, pos, id) -> {
            String[] f = filas.get(pos);
            if (f[2].isEmpty()) { aviso("Esta unidad no tiene número de serie guardado"); return true; }
            mostrarMatrix(f[1], f[2]);
            return true;
        });
        p.addView(lista, new LinearLayout.LayoutParams(-1, 0, 1f));
        buscar.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                filas.clear();
                filas.addAll(filasExistencias(s.toString()));
                total.setText(filas.size() + " unidades · la más antigua arriba · mantén pulsada una con serie para ver su ▦ Matrix");
                adaptador.notifyDataSetChanged();
            }
        });
        contenido.addView(p, new FrameLayout.LayoutParams(-1, -1));
    }

    // V250: genera el código Data Matrix de un texto (como el de las etiquetas de Movistar) para escanearlo desde la pantalla.
    private android.graphics.Bitmap crearMatrix(String texto, int px) throws Exception {
        com.google.zxing.common.BitMatrix m = new com.google.zxing.datamatrix.DataMatrixWriter()
            .encode(texto, com.google.zxing.BarcodeFormat.DATA_MATRIX, px, px);
        int w = m.getWidth(), h = m.getHeight();
        int[] pix = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) pix[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        bm.setPixels(pix, 0, w, 0, 0, w, h);
        return bm;
    }

    private void mostrarMatrix(String titulo, String texto) {
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int px = Math.min(dm.widthPixels - dp(48), dp(420));
            android.graphics.Bitmap bm = crearMatrix(texto, px);
            LinearLayout caja = new LinearLayout(this);
            caja.setOrientation(LinearLayout.VERTICAL);
            caja.setBackgroundColor(Color.WHITE);
            caja.setPadding(dp(20), dp(20), dp(20), dp(12));
            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setImageBitmap(bm);
            iv.setBackgroundColor(Color.WHITE);
            iv.setPadding(dp(14), dp(14), dp(14), dp(14));
            caja.addView(iv, new LinearLayout.LayoutParams(-1, -2));
            TextView tx = new TextView(this);
            tx.setText(texto);
            tx.setTextColor(Color.BLACK);
            tx.setTextSize(15);
            tx.setGravity(Gravity.CENTER);
            caja.addView(tx, new LinearLayout.LayoutParams(-1, -2));
            TextView ayuda = new TextView(this);
            ayuda.setText("Acerca el escáner de la app de Movistar a la pantalla. Brillo al máximo.");
            ayuda.setTextColor(Color.rgb(90, 90, 90));
            ayuda.setTextSize(12);
            ayuda.setGravity(Gravity.CENTER);
            caja.addView(ayuda, new LinearLayout.LayoutParams(-1, -2));
            AlertDialog d = new AlertDialog.Builder(this).setTitle("▦ " + titulo).setView(caja)
                .setPositiveButton("CERRAR", null).create();
            d.show();
            try {
                android.view.WindowManager.LayoutParams lp = d.getWindow().getAttributes();
                lp.screenBrightness = 1f;
                d.getWindow().setAttributes(lp);
            } catch (Throwable ignorar) { }
        } catch (Throwable t) {
            aviso("No se pudo generar el código Matrix");
        }
    }

    private void pedirTextoMatrix() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("Nº de serie o código");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this).setTitle("▦ Crear Matrix").setView(e)
            .setPositiveButton("CREAR", (d, w) -> {
                String v = e.getText().toString().trim();
                if (!v.isEmpty()) mostrarMatrix("Matrix", v);
            })
            .setNegativeButton("CANCELAR", null).show();
    }

    private void mostrarAlmacen() {
        enAlmacen = true;
        ordenAbierta = null;
        contenido.removeAllViews();
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(14), dp(30), dp(14), dp(8));

        LinearLayout barra = new LinearLayout(this);
        barra.setGravity(Gravity.CENTER_VERTICAL);
        Button atras = boton("‹", false);
        atras.setTextSize(22);
        atras.setOnClickListener(v -> mostrarInicio());
        barra.addView(atras, new LinearLayout.LayoutParams(dp(56), dp(46)));
        TextView t = texto("📦 Almacén", 20, Color.WHITE, true);
        t.setPadding(dp(12), 0, 0, 0);
        barra.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        p.addView(barra);

        final ArrayList<Almacen.Item> items = almacen.lista();
        p.addView(texto(almacen.total() + " unidades · " + items.size() + " materiales", 13, GRIS, false), margen(-2, -2, 6));

        p.addView(texto("Escanea el código corto (serie) de cada equipo, o el largo de las cajas de cable. Al terminar pulsa atrás.", 12, GRIS, false), margen(-2, -2, 6));
        LinearLayout fila = new LinearLayout(this);
        Button esc = boton("📷  Escanear y añadir", true);
        esc.setOnClickListener(v -> escanearSeguido());
        fila.addView(esc, new LinearLayout.LayoutParams(0, dp(52), 1.4f));
        Button man = boton("✎  A mano", false);
        man.setOnClickListener(v -> anadirAMano());
        LinearLayout.LayoutParams lm = new LinearLayout.LayoutParams(0, dp(52), 1f);
        lm.leftMargin = dp(10);
        fila.addView(man, lm);
        p.addView(fila, margen(-1, -2, 8));
        Button lis = boton("📋  Pegar lista con series", false);
        lis.setOnClickListener(v -> anadirListaPegada());
        p.addView(lis, margen(-1, dp(46), 8));
        Button hs = boton("🔎  Historial de un nº de serie", false);
        hs.setOnClickListener(v -> pedirHistorialSerie());
        p.addView(hs, margen(-1, dp(46), 8));
        LinearLayout fila2 = new LinearLayout(this);
        Button alb = boton("📥  Cargar albarán", false);
        alb.setOnClickListener(v -> cargarAlbaran());
        fila2.addView(alb, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button nas = boton("☁  Copia en el NAS", false);
        nas.setOnClickListener(v -> respaldoNas(true));
        LinearLayout.LayoutParams ln = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ln.leftMargin = dp(10);
        if (!BuildConfig.EQUIPO) fila2.addView(nas, ln); // V264: sin NAS en la versión equipo
        p.addView(fila2, margen(-1, -2, 8));
        Button exi = boton("📋  Existencias (por antigüedad)", false);
        exi.setOnClickListener(v -> mostrarExistencias());
        p.addView(exi, margen(-1, dp(46), 8));
        // V249: traspaso de material a un compañero
        LinearLayout filaT = new LinearLayout(this);
        Button tra = boton("🔁 Traspaso a compañero", false);
        tra.setOnClickListener(v -> traspasoInicio());
        filaT.addView(tra, new LinearLayout.LayoutParams(0, dp(46), 1.4f));
        Button traH = boton("📜 Traspasos", false);
        traH.setOnClickListener(v -> verTraspasos());
        LinearLayout.LayoutParams ltr = new LinearLayout.LayoutParams(0, dp(46), 1f);
        ltr.leftMargin = dp(8);
        filaT.addView(traH, ltr);
        p.addView(filaT, margen(-1, -2, 8));
        LinearLayout fila3 = new LinearLayout(this);
        Button inf = boton("📄 Informe", false);
        inf.setOnClickListener(v -> informeAlmacen());
        fila3.addView(inf, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button cua = boton("✔ Cuadre", false);
        cua.setOnClickListener(v -> cuadreAlbaranes());
        LinearLayout.LayoutParams lq = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lq.leftMargin = dp(8);
        fila3.addView(cua, lq);
        if (!BuildConfig.EQUIPO) { // V263: el cuadre desde el 09/11 lleva TUS albaranes
            Button cua2 = boton("📊 Cuadre desde el 09/11", false);
            cua2.setOnClickListener(v -> cuadreDesdeInicio());
            p.addView(cua2, margen(-1, dp(46), 8));
        }
        Button des3 = boton("↶ Deshacer", false);
        des3.setOnClickListener(v -> deshacer());
        LinearLayout.LayoutParams lz = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lz.leftMargin = dp(8);
        fila3.addView(des3, lz);
        p.addView(fila3, margen(-1, -2, 8));
        LinearLayout fila4 = new LinearLayout(this);
        Button rec = boton("⬇ NAS", false);
        rec.setOnClickListener(v -> recuperarNas());
        if (!BuildConfig.EQUIPO) fila4.addView(rec, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button cop = boton("🛟 Copias", false);
        cop.setOnClickListener(v -> mostrarCopias());
        LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lc.leftMargin = dp(8);
        fila4.addView(cop, lc);
        Button his = boton("🕒 Albaranes", false);
        his.setOnClickListener(v -> mostrarHistorial());
        LinearLayout.LayoutParams lh = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lh.leftMargin = dp(8);
        fila4.addView(his, lh);
        p.addView(fila4, margen(-1, -2, 8));
        // V267: 9 materiales de la entrega (captura del Navegador)
        if (!BuildConfig.EQUIPO && !getSharedPreferences("ordenes", MODE_PRIVATE).getBoolean("entrega9_v267", false)) {
            Button r9 = boton("➕  Añadir entrega (6 routers + 3 cables)", true);
            r9.setOnClickListener(v -> anadirEntregaNueve());
            p.addView(r9, margen(-1, dp(46), 8));
        }
        // V266: otros 10 equipos de las fotos del 11/12
        if (!BuildConfig.EQUIPO && !getSharedPreferences("ordenes", MODE_PRIVATE).getBoolean("fotos10_v266", false)) {
            Button r10 = boton("➕  Añadir 10 equipos de las fotos (nuevas)", true);
            r10.setOnClickListener(v -> anadirDiezPorFotos());
            p.addView(r10, margen(-1, dp(46), 8));
        }
        // V262: añadir de golpe los 12 equipos de las fotos (una sola vez)
        if (!BuildConfig.EQUIPO && !getSharedPreferences("ordenes", MODE_PRIVATE).getBoolean("fotos12_v262", false)) {
            Button r12 = boton("➕  Añadir 12 equipos de las fotos", true);
            r12.setOnClickListener(v -> anadirDocePorFotos());
            p.addView(r12, margen(-1, dp(46), 8));
        }
        // V255: añadir de golpe los 3 routers de las fotos de las cajas (una sola vez)
        if (!BuildConfig.EQUIPO && !getSharedPreferences("ordenes", MODE_PRIVATE).getBoolean("fotos3_routers", false)) {
            Button r3 = boton("➕  Añadir 3 routers de las fotos", true);
            r3.setOnClickListener(v -> anadirTresRoutersFotos());
            p.addView(r3, margen(-1, dp(46), 8));
        }
        // V260: quitar 2 routers concretos (los que no llevo en el coche). El botón sale solo mientras estén.
        final String[] quitarSeries = {"88FEB6884460", "88FEB68185A0"};
        boolean hayQuitar = false;
        for (String sr : quitarSeries) if (almacen.buscarPorRaw(sr) != null) hayQuitar = true;
        if (hayQuitar && !BuildConfig.EQUIPO) {
            Button rq = boton("🗑  Quitar 2 routers que no tengo", false);
            rq.setOnClickListener(v -> quitarRoutersQueNoTengo(quitarSeries));
            p.addView(rq, margen(-1, dp(46), 8));
        }

        if (items.isEmpty()) {
            TextView v = texto("El almacén está vacío.\nEscanea el código de una caja para añadirla.", 14, GRIS, false);
            v.setGravity(Gravity.CENTER);
            p.addView(v, margen(-1, -2, 30));
        } else {
            ListView lista = new ListView(this);
            lista.setDivider(null);
            lista.setAdapter(new BaseAdapter() {
                @Override public int getCount() { return items.size(); }
                @Override public Object getItem(int i) { return items.get(i); }
                @Override public long getItemId(int i) { return i; }
                @Override public View getView(int i, View v, ViewGroup g) {
                    Almacen.Item it = items.get(i);
                    TextView tv = new TextView(MainActivity.this);
                    tv.setBackgroundColor(TARJETA);
                    tv.setTextColor(Color.WHITE);
                    tv.setTextSize(15);
                    tv.setPadding(dp(14), dp(10), dp(14), dp(10));
                    boolean bajo = it.minimo > 0 && it.cantidad <= it.minimo;
                    tv.setText(it.nombre + "   ×" + it.cantidad + (bajo ? (it.cantidad == 0 ? "   ⚠ AGOTADO" : "   ⚠ POCO") : "") + "\n" + it.codigo);
                    if (bajo) tv.setTextColor(Color.rgb(255, 130, 110));
                    LinearLayout caja = new LinearLayout(MainActivity.this);
                    caja.setPadding(0, 0, 0, dp(8));
                    caja.addView(tv, new LinearLayout.LayoutParams(-1, -2));
                    return caja;
                }
            });
            lista.setOnItemClickListener((a, v, i, id) -> opcionesDeMaterial(items.get(i)));
            p.addView(lista, new LinearLayout.LayoutParams(-1, 0, 1f));
        }
        contenido.addView(p, new FrameLayout.LayoutParams(-1, -1));
    }

    private String ultMaterial = null; // último material elegido al escanear series

    private void escanearSeguido() {
        escanear(raw -> {
            if (Almacen.esEtiquetaLarga(raw)) {
                final String clave = Almacen.clave(raw);
                Almacen.Item it = almacen.buscar(clave);
                if (it != null) {
                    if (it.raws.contains(raw)) aviso("Esa caja ya estaba contada");
                    else { almacen.sumar(clave, raw); pila("ENTRA", "", clave, it.nombre, raw); aviso("➕ " + it.nombre + " · ahora hay " + it.cantidad); }
                    ultMaterial = clave;
                    escanearSeguido();
                } else {
                    pedirNombreMaterial(clave, raw);
                }
            } else if (Almacen.esSerie(raw)) {
                serieAlmacen(raw.trim().toUpperCase(Locale.ROOT));
            } else {
                aviso("No reconozco ese código. Prueba con el de rayas.");
                escanearSeguido();
            }
        }, () -> mostrarAlmacen());
    }

    // Se ha leído el número de serie de un equipo: se cuenta esa unidad y se le asigna material.
    private void serieAlmacen(final String serie) {
        Almacen.Item ya = almacen.buscarPorRaw(serie);
        if (ya != null) { aviso("Esa unidad ya estaba contada · " + ya.nombre); escanearSeguido(); return; }
        final Almacen.Item ult = ultMaterial == null ? null : almacen.buscar(ultMaterial);
        if (ult == null) { elegirMaterialSerie(serie); return; }
        new AlertDialog.Builder(this).setTitle("Serie " + serie)
            .setMessage("¿Es «" + ult.nombre + "»?")
            .setCancelable(false)
            .setPositiveButton("SÍ", (d, w) -> {
                almacen.sumar(ult.codigo, serie);
                pila("ENTRA", "", ult.codigo, ult.nombre, serie);
                aviso("➕ " + ult.nombre + " · ahora hay " + ult.cantidad);
                escanearSeguido();
            })
            .setNeutralButton("OTRO", (d, w) -> elegirMaterialSerie(serie))
            .setNegativeButton("TERMINAR", (d, w) -> mostrarAlmacen()).show();
    }

    private void elegirMaterialSerie(final String serie) {
        final ArrayList<Almacen.Item> items = almacen.lista();
        String[] nombres = new String[items.size() + 1];
        for (int i = 0; i < items.size(); i++) nombres[i] = items.get(i).nombre + "  ×" + items.get(i).cantidad;
        nombres[items.size()] = "➕ Material nuevo";
        new AlertDialog.Builder(this).setTitle("¿Qué es? · serie " + serie)
            .setCancelable(false)
            .setItems(nombres, (d, i) -> {
                if (i < items.size()) {
                    Almacen.Item it = items.get(i);
                    almacen.sumar(it.codigo, serie);
                    pila("ENTRA", "", it.codigo, it.nombre, serie);
                    ultMaterial = it.codigo;
                    aviso("➕ " + it.nombre + " · ahora hay " + it.cantidad);
                    escanearSeguido();
                } else {
                    final EditText nombre = campo("Nombre (ej. Router WiFi 7)", InputType.TYPE_CLASS_TEXT);
                    new AlertDialog.Builder(this).setTitle("Material nuevo").setView(nombre).setCancelable(false)
                        .setPositiveButton("AÑADIR", (d2, w) -> {
                            String n = nombre.getText().toString().trim();
                            if (n.isEmpty()) n = "Sin nombre";
                            String clave = "MAT-" + n.toUpperCase(Locale.ROOT).replaceAll("\\s+", "-");
                            if (almacen.buscar(clave) != null) almacen.sumar(clave, serie);
                            else almacen.crear(clave, n, serie);
                            pila("ENTRA", "", clave, n, serie);
                            ultMaterial = clave;
                            aviso("✓ Añadido al almacén");
                            escanearSeguido();
                        }).setNegativeButton("TERMINAR", (d2, w) -> mostrarAlmacen()).show();
                }
            })
            .setNegativeButton("TERMINAR", (d, w) -> mostrarAlmacen()).show();
    }

    private void pedirNombreMaterial(final String clave, final String raw) {
        final EditText nombre = campo("¿Qué material es? (ej. Deco 4K)", InputType.TYPE_CLASS_TEXT);
        nombre.setText(Almacen.nombreConocido(clave));
        new AlertDialog.Builder(this).setTitle("Material nuevo")
            .setMessage("Código del material: " + clave + (clave.equals(raw) ? "" : "\n(leído: " + raw + ")"))
            .setView(nombre)
            .setCancelable(false)
            .setPositiveButton("AÑADIR", (d, w) -> {
                almacen.crear(clave, nombre.getText().toString(), raw);
                pila("ENTRA", "", clave, nombre.getText().toString().trim(), raw);
                aviso("✓ Añadido al almacén");
                escanearSeguido();
            }).setNegativeButton("TERMINAR", (d, w) -> mostrarAlmacen()).show();
    }

    // V255: los 3 routers de las fotos (Código Logístico 00412967). Cada serie solo entra una vez.
    // V261: quita del almacén UNA unidad (la de esa serie) sin apuntarla en ninguna orden.
    private void quitarUnidadDelAlmacen(final String codigo, final String nombre, final String serie) {
        new AlertDialog.Builder(this).setTitle("🗑 ¿Quitar del almacén?")
            .setMessage(nombre + (serie.isEmpty() ? "" : "\nSerie: " + serie)
                + "\n\nSe quita esta unidad del almacén y no se apunta en ninguna orden. Las demás unidades no se tocan.")
            .setPositiveButton("QUITAR", (d, w) -> {
                int quedan = serie.isEmpty() ? almacen.gastar(codigo) : almacen.gastar(codigo, serie);
                aviso(quedan < 0 ? "Ya no estaba en el almacén" : "✓ Quitada. Quedan " + quedan);
                mostrarExistencias();
            }).setNegativeButton("CANCELAR", null).show();
    }

    // V260: quita solo estas series; las demás unidades del mismo router no se tocan.
    private void quitarRoutersQueNoTengo(final String[] series) {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < series.length; k++) sb.append(k + 1).append(") ").append(series[k]).append(almacen.buscarPorRaw(series[k]) == null ? "  (ya no está)" : "").append("\n");
        new AlertDialog.Builder(this).setTitle("🗑 Quitar 2 routers del almacén")
            .setMessage("Se quitarán estas series:\n\n" + sb + "\nLas demás unidades del mismo router no se tocan.")
            .setPositiveButton("QUITAR", (d, w) -> {
                int n = 0;
                for (String sr : series) {
                    Almacen.Item it = almacen.buscarPorRaw(sr);
                    if (it != null) { almacen.gastar(it.codigo, sr); n++; }
                }
                aviso("✓ Quitados " + n);
                mostrarAlmacen();
            }).setNegativeButton("CANCELAR", null).show();
    }

    // V262: 12 etiquetas de las fotos: {código, serie}
    private void anadirDocePorFotos() {
        anadirPorFotos("12", "fotos12_v262", new String[][] {
            {"00530166", "25/000793"},
            {"88412546", "189C2702DE94"}, {"88412546", "F88B379131CC"}, {"88412546", "A89FECFB8743"},
            {"00415959", "B014DF25A5D0"}, {"00413012", "88337453D620"},
            {"00412967", "88FEB68139A0"}, {"00412967", "88FEB680A340"}, {"00412967", "88FEB6887CA0"},
            {"00412967", "88FEB605AB10"}, {"00412967", "88FEB604F5D0"}, {"00412967", "88FEB6055E40"}});
    }

    private void anadirEntregaNueve() {
        anadirPorFotos("9 de la entrega", "entrega9_v267", new String[][] {
            {"00412967", "88FEB688CDB0"}, {"00412967", "88FEB6888DC0"}, {"00412967", "88FEB688B0F0"},
            {"00412967", "88FEB6891C50"}, {"00412967", "88FEB6709AC0"}, {"00412967", "88FEB67099C0"},
            {"00530151", "26/000983"}, {"00530152", "26/014893"}, {"00530153", "26/015770"}});
    }

    private void anadirDiezPorFotos() {
        anadirPorFotos("10", "fotos10_v266", new String[][] {
            {"88412546", "F88B3799645F"}, {"88412546", "F88B37925802"}, {"88412546", "189C27094669"},
            {"00413012", "88FEB63DC200"}, {"00413012", "88FEB63D9140"},
            {"00412967", "88FEB66F1110"}, {"00412967", "883374D3CE20"}, {"00412967", "88FEB670C000"},
            {"00415959", "B014DF2488F4"}, {"00415959", "B014DF24898C"}});
    }

    private void anadirPorFotos(final String cuantos, final String pref, final String[][] eq) {
        final StringBuilder sb = new StringBuilder();
        for (int k = 0; k < eq.length; k++) sb.append(k + 1).append(") ").append(eq[k][0]).append("  ").append(eq[k][1]).append("\n");
        new AlertDialog.Builder(this).setTitle("➕ " + cuantos + " equipos de las fotos")
            .setMessage(sb + "\nLos que ya estén contados no se repiten.")
            .setPositiveButton("AÑADIR", (d, w) -> {
                int nuevas = 0, repetidas = 0;
                for (String[] e : eq) {
                    final String clave = e[0], sr = e[1];
                    if (almacen.buscarPorRaw(sr) != null) { repetidas++; continue; }
                    String nom = Almacen.nombreConocido(clave);
                    if (clave.equals("00530166")) nom = "FTTH-ACOM.EXT. 1FO 80 m (00530166)";
                    else if (clave.equals("88412546")) nom = "Equipo Movistar+ (88412546)";
                    Almacen.Item it = almacen.buscar(clave);
                    if (it == null) almacen.crear(clave, nom, sr);
                    else almacen.sumar(clave, sr);
                    Almacen.Item n = almacen.buscar(clave);
                    pila("ENTRA", "", clave, n != null ? n.nombre : clave, sr);
                    nuevas++;
                }
                getSharedPreferences("ordenes", MODE_PRIVATE).edit().putBoolean(pref, true).apply();
                aviso("✓ Añadidos " + nuevas + (repetidas > 0 ? " · " + repetidas + " ya estaban" : ""));
                mostrarAlmacen();
            }).setNegativeButton("AHORA NO", null).show();
    }

    private void anadirTresRoutersFotos() {
        final String[] series = {"88FEB67031A0", "88FEB66F0D00", "88FEB66F70E0"};
        final String clave = "00412967";
        new AlertDialog.Builder(this).setTitle("➕ 3 routers de las fotos")
            .setMessage("Material: " + Almacen.nombreConocido(clave) + " (" + clave + ")\n\n"
                + "1) " + series[0] + "\n2) " + series[1] + "\n3) " + series[2]
                + "\n\nLos que ya estén contados no se repiten.")
            .setPositiveButton("AÑADIR", (d, w) -> {
                int nuevas = 0, repetidas = 0;
                for (String sr : series) {
                    if (almacen.buscarPorRaw(sr) != null) { repetidas++; continue; }
                    Almacen.Item it = almacen.buscar(clave);
                    if (it == null) almacen.crear(clave, Almacen.nombreConocido(clave), sr);
                    else almacen.sumar(clave, sr);
                    Almacen.Item n = almacen.buscar(clave);
                    pila("ENTRA", "", clave, n != null ? n.nombre : clave, sr);
                    nuevas++;
                }
                getSharedPreferences("ordenes", MODE_PRIVATE).edit().putBoolean("fotos3_routers", true).apply();
                aviso("✓ Añadidos " + nuevas + (repetidas > 0 ? " · " + repetidas + " ya estaban" : ""));
                mostrarAlmacen();
            }).setNegativeButton("AHORA NO", null).show();
    }

    // V269: historial de un número de serie (dónde está, cuándo entró y por dónde ha pasado)
    private void pedirHistorialSerie() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint("Nº de serie (ej. 88FEB688CDB0)");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this).setTitle("🔎 Historial de un nº de serie").setView(e)
            .setPositiveButton("BUSCAR", (d, w) -> {
                String v = e.getText().toString().trim().replace(" ", "").toUpperCase(Locale.ROOT);
                if (v.length() < 5) { aviso("Escribe al menos 5 caracteres"); return; }
                mostrarHistorialSerie(v);
            })
            .setNeutralButton("📷 ESCANEAR", (d, w) -> escanear(raw -> mostrarHistorialSerie(raw.trim().toUpperCase(Locale.ROOT))))
            .setNegativeButton("CANCELAR", null).show();
    }

    private void buscarEnFichero(File f, String etiqueta, String serie, StringBuilder sb) {
        if (f == null || !f.isFile()) return;
        int hits = 0;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"))) {
            String linea;
            while ((linea = r.readLine()) != null) {
                if (!linea.toUpperCase(Locale.ROOT).contains(serie)) continue;
                String l = linea.trim();
                if (l.length() > 140) l = l.substring(0, 140) + "…";
                sb.append("• ").append(etiqueta).append(": ").append(l).append("\n");
                if (++hits >= 6) break;
            }
        } catch (Exception ignorar) { }
    }

    private void mostrarHistorialSerie(final String serie) {
        new Thread(() -> {
            final StringBuilder sb = new StringBuilder();
            Almacen.Item it = almacen.buscarPorRaw(serie);
            if (it != null) {
                String raw = it.raws.contains(serie) ? serie : null;
                if (raw == null) for (String x : it.raws) if (x.equalsIgnoreCase(serie)) { raw = x; break; }
                long fe = almacen.fechaDe(it, raw);
                sb.append("📦 EN TU ALMACÉN\n").append(it.nombre).append(" (").append(it.codigo).append(")\n");
                if (fe > 0) sb.append("Entró: ").append(new SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(new Date(fe))).append("\n");
                sb.append("\n");
            } else {
                sb.append("📦 No está ahora en tu almacén.\n\n");
            }
            StringBuilder mov = new StringBuilder();
            buscarEnFichero(ficheroTraspasos(), "Traspaso", serie, mov);
            buscarEnFichero(new File(raiz, "averiados_devolver.txt"), "Averiado", serie, mov);
            buscarEnFichero(new File(raiz, "historial_repuestos.txt"), "Reposición", serie, mov);
            buscarEnFichero(fHistorial(), "Albarán", serie, mov);
            File[] ords = carpetaOrdenes == null ? null : carpetaOrdenes.listFiles();
            if (ords != null) {
                for (File d : ords) {
                    if (!d.isDirectory()) continue;
                    buscarEnFichero(new File(d, "material.txt"), "Orden " + d.getName(), serie, mov);
                    buscarEnFichero(new File(d, "averia_retirada.txt"), "Avería en " + d.getName(), serie, mov);
                }
            }
            if (mov.length() == 0) sb.append("No aparece en traspasos, órdenes ni albaranes guardados.");
            else sb.append("📜 MOVIMIENTOS\n").append(mov);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                new AlertDialog.Builder(this).setTitle("🔎 " + serie).setMessage(sb.toString())
                    .setPositiveButton("OK", null).show();
            });
        }).start();
    }

    // V268: añadir de golpe una lista de números de serie escrita o pegada (sin subir archivos)
    private void anadirListaPegada() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(8), dp(16), 0);
        final EditText codigo = campo("Código del material (8 cifras)", InputType.TYPE_CLASS_NUMBER);
        final EditText lista = new EditText(this);
        lista.setHint("Una serie por línea.\nO «código serie» en cada línea:\n00412967 88FEB688CDB0");
        lista.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        lista.setMinLines(6); lista.setGravity(Gravity.TOP | Gravity.START);
        c.addView(codigo, margen(-1, -2, 4));
        c.addView(lista, margen(-1, -2, 8));
        new AlertDialog.Builder(this).setTitle("📋 Pegar lista con series").setView(c)
            .setPositiveButton("AÑADIR", (d, w) -> {
                String porDefecto = codigo.getText().toString().trim();
                int nuevas = 0, repetidas = 0, sinCodigo = 0;
                java.util.HashSet<String> vistas = new java.util.HashSet<>();
                for (String linea : lista.getText().toString().split("\\r?\\n")) {
                    String[] t = linea.trim().split("[\\s,;]+");
                    String clave = porDefecto;
                    int desde = 0;
                    if (t.length >= 2 && t[0].matches("\\d{8}")) { clave = t[0]; desde = 1; }
                    for (int k = desde; k < t.length; k++) {
                        String sr = t[k].trim().toUpperCase(Locale.ROOT);
                        if (sr.length() < 6) continue;
                        if (clave.isEmpty()) { sinCodigo++; continue; }
                        if (!vistas.add(sr) || almacen.buscarPorRaw(sr) != null) { repetidas++; continue; }
                        Almacen.Item it = almacen.buscar(clave);
                        String nom = Almacen.nombreConocido(clave);
                        if (nom.isEmpty()) nom = it != null ? it.nombre : "Material (" + clave + ")";
                        if (it == null) almacen.crear(clave, nom, sr);
                        else almacen.sumar(clave, sr);
                        Almacen.Item n = almacen.buscar(clave);
                        pila("ENTRA", "", clave, n != null ? n.nombre : clave, sr);
                        nuevas++;
                    }
                }
                aviso("✓ Añadidas " + nuevas + (repetidas > 0 ? " · " + repetidas + " ya estaban" : "")
                    + (sinCodigo > 0 ? " · " + sinCodigo + " sin código (no añadidas)" : ""));
                mostrarAlmacen();
            }).setNegativeButton("CANCELAR", null).show();
    }

    private void anadirAMano() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(8), dp(16), 0);
        final EditText nombre = campo("Material", InputType.TYPE_CLASS_TEXT);
        final EditText codigo = campo("Código (opcional)", InputType.TYPE_CLASS_TEXT);
        final EditText cant = campo("Cantidad", InputType.TYPE_CLASS_NUMBER);
        cant.setText("1");
        c.addView(nombre, margen(-1, -2, 4));
        c.addView(codigo, margen(-1, -2, 8));
        c.addView(cant, margen(-1, -2, 8));
        new AlertDialog.Builder(this).setTitle("Añadir a mano").setView(c)
            .setPositiveButton("AÑADIR", (d, w) -> {
                String n = nombre.getText().toString().trim();
                String cod = codigo.getText().toString().trim();
                int q = 1;
                try { q = Math.max(1, Integer.parseInt(cant.getText().toString().trim())); } catch (Exception ignorar) { }
                if (n.isEmpty() && cod.isEmpty()) { aviso("Escribe al menos el nombre"); return; }
                if (cod.isEmpty()) cod = "MANUAL-" + n.toUpperCase(Locale.ROOT).replaceAll("\\s+", "-");
                almacen.anadir(cod, n, q);
                mostrarAlmacen();
            }).setNegativeButton("CANCELAR", null).show();
    }

    // ---------- V249: Traspaso de material a un compañero ----------
    // Sale de tu almacén y queda apuntado en «Almacen de Rafa/traspasos.txt»
    // (fecha;compañero;material;código;serie). Se puede deshacer con «↶ Deshacer».
    private File ficheroTraspasos() { return new File(raiz, "traspasos.txt"); }

    private void traspasoInicio() {
        if (almacen.lista().isEmpty()) { aviso("El almacén está vacío"); return; }
        new AlertDialog.Builder(this).setTitle("🔁 Traspaso a compañero")
            .setMessage("¿Cómo eliges el material que le pasas?")
            .setPositiveButton("📷 ESCANEAR", (d, w) -> traspasoEscanear())
            .setNeutralButton("📋 DE LA LISTA", (d, w) -> traspasoDeLista())
            .setNegativeButton("CANCELAR", null).show();
    }

    private void traspasoEscanear() {
        escanear(raw -> {
            String r = raw.trim();
            Almacen.Item it = almacen.buscarPorRaw(r);
            if (it == null) it = almacen.buscarPorRaw(r.toUpperCase(Locale.ROOT));
            if (it != null) { traspasoDatos(it, it.raws.contains(r) ? r : r.toUpperCase(Locale.ROOT)); return; }
            if (Almacen.esEtiquetaLarga(r)) {
                Almacen.Item porCod = almacen.buscar(Almacen.clave(r));
                if (porCod != null) { traspasoElegirSerie(porCod); return; }
            }
            new AlertDialog.Builder(this).setTitle("No lo encuentro en tu almacén")
                .setMessage("Ese código no está en tu almacén:\n" + r + "\n\n¿Lo eliges de la lista?")
                .setPositiveButton("ELEGIR DE LA LISTA", (d, w) -> traspasoDeLista())
                .setNegativeButton("CANCELAR", null).show();
        });
    }

    private void traspasoDeLista() {
        final ArrayList<Almacen.Item> items = new ArrayList<>();
        for (Almacen.Item it : almacen.lista()) if (it.cantidad > 0) items.add(it);
        if (items.isEmpty()) { aviso("No tienes material en el almacén"); return; }
        String[] nombres = new String[items.size()];
        for (int i = 0; i < items.size(); i++) nombres[i] = items.get(i).nombre + "  ×" + items.get(i).cantidad;
        new AlertDialog.Builder(this).setTitle("🔁 ¿Qué material le pasas?")
            .setItems(nombres, (d, i) -> traspasoElegirSerie(items.get(i)))
            .setNegativeButton("CANCELAR", null).show();
    }

    // Si el material tiene números de serie, se elige cuál se va.
    private void traspasoElegirSerie(final Almacen.Item it) {
        if (it.cantidad <= 0) { aviso("No te queda «" + it.nombre + "»"); return; }
        final ArrayList<String> series = new ArrayList<>(it.raws);
        if (series.isEmpty()) { traspasoDatos(it, null); return; }
        final boolean haySinSerie = it.cantidad > series.size();
        String[] ops = new String[series.size() + (haySinSerie ? 1 : 0)];
        for (int i = 0; i < series.size(); i++) ops[i] = series.get(i);
        if (haySinSerie) ops[series.size()] = "Una sin número de serie";
        new AlertDialog.Builder(this).setTitle("¿Cuál le pasas? · " + it.nombre)
            .setItems(ops, (d, i) -> traspasoDatos(it, i < series.size() ? series.get(i) : null))
            .setNegativeButton("CANCELAR", null).show();
    }

    private void traspasoDatos(final Almacen.Item it, final String serie) {
        final SimpleDateFormat sf = new SimpleDateFormat("dd/MM/yyyy", Locale.ROOT);
        LinearLayout caja = new LinearLayout(this);
        caja.setOrientation(LinearLayout.VERTICAL);
        caja.setPadding(dp(18), dp(8), dp(18), 0);
        final EditText comp = campo("Nombre del compañero", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        String ultimo = getSharedPreferences("ordenes", MODE_PRIVATE).getString("ultCompanero", "");
        comp.setText(ultimo);
        caja.addView(comp, margen(-1, -2, 0));
        final EditText fecha = campo("Fecha (dd/mm/aaaa)", InputType.TYPE_CLASS_DATETIME);
        fecha.setText(sf.format(new Date()));
        caja.addView(fecha, margen(-1, -2, 8));
        LinearLayout filaF = new LinearLayout(this);
        Button hoyB = boton("Hoy", false);
        hoyB.setOnClickListener(v -> fecha.setText(sf.format(new Date())));
        filaF.addView(hoyB, new LinearLayout.LayoutParams(0, dp(42), 1f));
        Button ayerB = boton("Ayer", false);
        ayerB.setOnClickListener(v -> fecha.setText(sf.format(new Date(System.currentTimeMillis() - 86400000L))));
        LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(0, dp(42), 1f);
        la.leftMargin = dp(8);
        filaF.addView(ayerB, la);
        caja.addView(filaF, margen(-1, -2, 8));
        new AlertDialog.Builder(this)
            .setTitle("🔁 " + it.nombre + (serie == null ? "" : "\nSerie " + serie))
            .setView(caja)
            .setPositiveButton("TRASPASAR", (d, w) -> {
                String c = comp.getText().toString().trim();
                String f = fecha.getText().toString().trim();
                if (c.isEmpty()) { aviso("Pon el nombre del compañero"); traspasoDatos(it, serie); return; }
                if (f.isEmpty()) f = sf.format(new Date());
                hacerTraspaso(it, serie, c, f);
            })
            .setNegativeButton("CANCELAR", null).show();
    }

    private void hacerTraspaso(Almacen.Item it, String serie, String companero, String fecha) {
        String codigo = it.codigo, nombre = it.nombre;
        int quedan = almacen.gastar(codigo, serie);
        String limpio = companero.replace(";", ",").replace("\n", " ");
        try {
            String linea = fecha + ";" + limpio + ";" + nombre.replace(";", ",") + ";" + codigo + ";" + (serie == null ? "" : serie) + "\n";
            try (FileOutputStream o = new FileOutputStream(ficheroTraspasos(), true)) { o.write(linea.getBytes("UTF-8")); }
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Guardando traspaso", t); }
        getSharedPreferences("ordenes", MODE_PRIVATE).edit().putString("ultCompanero", companero).apply();
        pila("TRASPASO", limpio, codigo, nombre, serie == null ? "" : serie);
        new AlertDialog.Builder(this).setTitle("✅ Traspasado a " + companero)
            .setMessage(nombre + (serie == null ? "" : "\nSerie " + serie) + "\nCódigo " + codigo + "\nFecha " + fecha
                + "\n\nYa no está en tu almacén (quedan " + quedan + ")."
                + "\n\nRecuerda hacer también el traspaso en el sistema de la empresa.")
            .setPositiveButton("OK", (d, w) -> mostrarAlmacen())
            .setCancelable(false).show();
    }

    private ArrayList<String> leerTraspasos() {
        ArrayList<String> ls = new ArrayList<>();
        try {
            File f = ficheroTraspasos();
            if (!f.exists()) return ls;
            String txt;
            try (InputStream in = new java.io.FileInputStream(f)) { txt = new String(leerTodo(in), "UTF-8"); }
            for (String l : txt.split("\n")) if (!l.trim().isEmpty()) ls.add(l);
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Leyendo traspasos", t); }
        return ls;
    }

    private void quitarUltimoTraspaso() {
        try {
            ArrayList<String> ls = leerTraspasos();
            if (ls.isEmpty()) return;
            ls.remove(ls.size() - 1);
            try (FileOutputStream o = new FileOutputStream(ficheroTraspasos())) {
                o.write((ls.isEmpty() ? "" : android.text.TextUtils.join("\n", ls) + "\n").getBytes("UTF-8"));
            }
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Quitando traspaso", t); }
    }

    private void verTraspasos() {
        ArrayList<String> ls = leerTraspasos();
        if (ls.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("📜 Traspasos")
                .setMessage("Todavía no has traspasado material a ningún compañero.")
                .setPositiveButton("OK", null).show();
            return;
        }
        String[] filas = new String[ls.size()];
        for (int i = 0; i < ls.size(); i++) {
            String[] f = (ls.get(ls.size() - 1 - i) + ";;;;").split(";", -1); // el más reciente arriba
            filas[i] = f[0] + " → " + f[1] + "\n" + f[2] + (f[4].isEmpty() ? "" : " · Serie " + f[4]) + "\nCódigo " + f[3];
        }
        new AlertDialog.Builder(this).setTitle("📜 Traspasos (" + ls.size() + ")")
            .setItems(filas, null)
            .setPositiveButton("CERRAR", null).show();
    }

    private void opcionesDeMaterial(final Almacen.Item it) {
        new AlertDialog.Builder(this).setTitle(it.nombre + "  ×" + it.cantidad)
            .setItems(new String[]{"➕ Sumar 1", "➖ Restar 1", "✎ Cambiar nombre", "⚠ Avisar cuando quede poco", "🔁 Traspasar a un compañero", "🗑 Quitar del almacén"}, (d, i) -> {
                if (i == 0) { almacen.anadir(it.codigo, it.nombre, 1); mostrarAlmacen(); }
                else if (i == 1) { almacen.gastar(it.codigo); mostrarAlmacen(); }
                else if (i == 2) {
                    final EditText n = campo("Nombre", InputType.TYPE_CLASS_TEXT);
                    n.setText(it.nombre);
                    new AlertDialog.Builder(this).setTitle("Cambiar nombre").setView(n)
                        .setPositiveButton("GUARDAR", (d2, w) -> { almacen.renombrar(it.codigo, n.getText().toString()); mostrarAlmacen(); })
                        .setNegativeButton("CANCELAR", null).show();
                } else if (i == 3) {
                    final EditText m = campo("Avisar cuando queden… (0 = no avisar)", InputType.TYPE_CLASS_NUMBER);
                    m.setText(String.valueOf(it.minimo));
                    new AlertDialog.Builder(this).setTitle("Aviso de «" + it.nombre + "»").setView(m)
                        .setPositiveButton("GUARDAR", (d2, w) -> {
                            int q = 0;
                            try { q = Math.max(0, Integer.parseInt(m.getText().toString().trim())); } catch (Exception ignorar) { }
                            almacen.setMinimo(it.codigo, q);
                            mostrarAlmacen();
                        }).setNegativeButton("CANCELAR", null).show();
                } else if (i == 4) {
                    traspasoElegirSerie(it);
                } else {
                    new AlertDialog.Builder(this).setTitle("¿Quitar «" + it.nombre + "» del almacén?")
                        .setPositiveButton("QUITAR", (d2, w) -> { almacen.quitar(it.codigo); mostrarAlmacen(); })
                        .setNegativeButton("CANCELAR", null).show();
                }
            }).setNegativeButton("CERRAR", null).show();
    }

    // ---------- Aviso con sonido y vibración ----------
    private android.media.ToneGenerator tono;

    private void pitar(boolean ok) {
        try {
            if (tono == null) tono = new android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 70);
            tono.startTone(ok ? android.media.ToneGenerator.TONE_PROP_ACK : android.media.ToneGenerator.TONE_PROP_NACK, ok ? 120 : 300);
            android.os.Vibrator vb = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vb != null) vb.vibrate(ok ? 60 : 250);
        } catch (Throwable ignorar) { }
    }

    // ---------- Revisar el nº de orden ----------
    private void revisarOrden(String t, TextView hint) {
        t = t.trim().toUpperCase(Locale.ROOT);
        if (t.isEmpty()) { hint.setText(""); return; }
        if (t.matches("(WK|WO)\\d{12}")) { // V252: también órdenes WO...
            hint.setText("✓ Formato correcto (Orden " + t.substring(0, 2) + ")");
            hint.setTextColor(Color.rgb(120, 200, 140));
        } else if (t.matches("\\d{5,12}")) {
            hint.setText("✓ Formato correcto (Orden empresa)");
            hint.setTextColor(Color.rgb(120, 200, 140));
        } else {
            hint.setText("⚠ Introduce WK o WO + 12 cifras, o nº de orden de empresa (5-12 cifras).");
            hint.setTextColor(Color.rgb(255, 130, 110));
        }
    }

    // ---------- Órdenes a medias ----------
    private void ordenesAMedias() { // V230: qué falta en cada orden sin cerrar
        File[] dirs = carpetasOrden();
        final ArrayList<String> nombres = new ArrayList<>();
        final ArrayList<String> lineas = new ArrayList<>();
        if (dirs != null) {
            Arrays.sort(dirs);
            for (int k = dirs.length - 1; k >= 0; k--) { // las más recientes primero
                File d = dirs[k];
                if (!d.isDirectory() || d.getName().equals("Albaranes") || new File(d, "cerrada.txt").exists()) continue;
                String o = d.getName();
                ArrayList<String> faltan = new ArrayList<>();
                int fotos = fotosDe(o).size();
                int mat = leerMaterial(o).size();
                if (fotos == 0) faltan.add("fotos");
                if (mat == 0) faltan.add("material");
                java.util.Collection<String> tags = leerEtiquetas(o).values();
                if (fotos > 0) for (String t : new String[]{"ONT", "Roseta", "Test/Potencia"}) if (!tags.contains(t)) faltan.add("foto " + t);
                if (new File(d, "datos.txt").exists() == false) faltan.add("datos");
                nombres.add(o);
                lineas.add(o + "\n   " + (faltan.isEmpty() ? "solo falta cerrarla" : "falta: " + android.text.TextUtils.join(", ", faltan)));
            }
        }
        if (nombres.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("✔ Todas las órdenes cerradas")
                .setMessage("No tienes ninguna orden pendiente de justificar.").setPositiveButton("CERRAR", null).show();
            return;
        }
        int max = Math.min(nombres.size(), 80);
        String[] items = new String[max];
        for (int i = 0; i < max; i++) items[i] = lineas.get(i);
        new AlertDialog.Builder(this).setTitle("🧾 Qué me falta · " + nombres.size() + (nombres.size() == 1 ? " orden" : " órdenes"))
            .setItems(items, (d, i) -> mostrarOrden(nombres.get(i)))
            .setPositiveButton("CERRAR", null).show();
        if (nombres.size() > max) aviso("Se muestran las " + max + " más recientes de " + nombres.size());
    }

    private double numero(String t) {
        try { return t == null || t.isEmpty() ? 0 : Double.parseDouble(t.replace(",", ".")); } catch (Exception e) { return 0; }
    }

    // ---------- Etiquetas de las fotos (antes, después, ONT…) ----------
    private java.util.HashMap<String, String> leerEtiquetas(String orden) {
        java.util.HashMap<String, String> m = new java.util.HashMap<>();
        File f = new File(new File(carpetaOrdenes, limpiar(orden)), "etiquetas.txt");
        if (!f.exists()) return m;
        try (InputStream in = new java.io.FileInputStream(f)) {
            for (String l : new String(leerTodo(in), "UTF-8").split("\n")) {
                int k = l.indexOf('|');
                if (k > 0) m.put(l.substring(0, k), l.substring(k + 1).trim());
            }
        } catch (Throwable ignorar) { }
        return m;
    }

    private void ponerEtiqueta(String orden, File foto, String tag) {
        java.util.HashMap<String, String> m = leerEtiquetas(orden);
        if (tag == null || tag.isEmpty()) m.remove(foto.getName()); else m.put(foto.getName(), tag);
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : m.entrySet()) sb.append(e.getKey()).append("|").append(e.getValue()).append("\n");
        try (FileOutputStream o = new FileOutputStream(new File(new File(carpetaOrdenes, limpiar(orden)), "etiquetas.txt"))) { o.write(sb.toString().getBytes("UTF-8")); }
        catch (Exception e) { aviso("No se pudo guardar la etiqueta"); }
    }

    static final String[] ETIQUETAS = {"Antes", "Después", "ONT", "Roseta", "Test/Potencia", "Otra"};

    private void elegirEtiqueta(final String orden, final File foto) {
        new AlertDialog.Builder(this).setTitle("🏷 ¿Qué foto es?").setItems(ETIQUETAS, (d, i) -> {
            ponerEtiqueta(orden, foto, ETIQUETAS[i]);
            if (visor != null) visor.dismiss();
            mostrarOrden(orden);
        }).setNeutralButton("QUITAR", (d, w) -> {
            ponerEtiqueta(orden, foto, "");
            if (visor != null) visor.dismiss();
            mostrarOrden(orden);
        }).setNegativeButton("CANCELAR", null).show();
    }

    // ---------- Datos de la orden (cliente y dirección) ----------
    private String[] leerDatos(String orden) {
        File f = new File(new File(carpetaOrdenes, limpiar(orden)), "datos.txt");
        String[] r = {"", "", ""};
        if (!f.exists()) return r;
        try (InputStream in = new java.io.FileInputStream(f)) {
            String[] l = new String(leerTodo(in), "UTF-8").split("\n", -1);
            if (l.length > 0) r[0] = l[0].trim();
            if (l.length > 1) r[1] = l[1].trim();
            if (l.length > 2) r[2] = l[2].trim();
        } catch (Throwable ignorar) { }
        return r;
    }

    private void editarDatos(final String orden) {
        String[] actual = leerDatos(orden);
        LinearLayout caja = new LinearLayout(this);
        caja.setOrientation(LinearLayout.VERTICAL);
        caja.setPadding(dp(16), dp(8), dp(16), 0);
        final EditText cli = campo("Cliente (opcional)", InputType.TYPE_CLASS_TEXT);
        cli.setText(actual[0]);
        final EditText dir = campo("Dirección (calle, nº, localidad)", InputType.TYPE_CLASS_TEXT);
        dir.setText(actual[1]);
        final EditText met = campo("Metros de cable usados (opcional)", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        met.setText(actual[2]);
        caja.addView(cli, margen(-1, -2, 4));
        caja.addView(dir, margen(-1, -2, 4));
        caja.addView(met, margen(-1, -2, 8));
        new AlertDialog.Builder(this).setTitle("✏ Datos de la orden " + orden).setView(caja)
            .setPositiveButton("GUARDAR", (d, w) -> {
                File dirOrden = new File(carpetaOrdenes, limpiar(orden));
                dirOrden.mkdirs();
                String txt = cli.getText().toString().replace("\n", " ").trim() + "\n" + dir.getText().toString().replace("\n", " ").trim() + "\n" + met.getText().toString().replace(",", ".").trim() + "\n";
                try (FileOutputStream o = new FileOutputStream(new File(dirOrden, "datos.txt"))) { o.write(txt.getBytes("UTF-8")); }
                catch (Exception e) { aviso("No se pudo guardar"); return; }
                aviso("✓ Datos guardados");
                mostrarOrden(orden);
            }).setNegativeButton("CANCELAR", null).show();
    }

    // ---------- V248: cómo llegar, duración e incidencias ----------
    private void abrirMapa(String dir) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(dir)))); }
        catch (Throwable t) { aviso("No encuentro una app de mapas"); }
    }

    private String textoDuracion(String orden) {
        try {
            long min = Long.MAX_VALUE, max = 0;
            int n = 0;
            for (File f : fotosDe(orden)) {
                long t = fechaDeArchivo(f);
                if (t <= 0) continue;
                n++;
                if (t < min) min = t;
                if (t > max) max = t;
            }
            if (n < 2 || max - min < 60000L || max - min > 12 * 3600000L) return "";
            long m = (max - min) / 60000L;
            SimpleDateFormat hh = new SimpleDateFormat("HH:mm", Locale.ROOT);
            return "⏱ " + (m >= 60 ? (m / 60) + " h " + (m % 60) + " min" : m + " min")
                + "  (" + hh.format(new Date(min)) + " → " + hh.format(new Date(max)) + ")";
        } catch (Throwable t) { return ""; }
    }

    private File incidenciaFile(String orden) { return new File(new File(carpetaOrdenes, limpiar(orden)), "incidencia.txt"); }

    private String textoIncidencia(String orden) {
        File f = incidenciaFile(orden);
        if (!f.exists()) return "";
        try (InputStream in = new java.io.FileInputStream(f)) { return new String(leerTodo(in), "UTF-8").trim(); }
        catch (Throwable t) { return ""; }
    }

    private void elegirIncidencia(final String orden) {
        final String[] motivos = {"Cliente ausente", "Sin acceso (edificio, arqueta o permiso)", "Falta material",
            "Avería de red (no es de la instalación)", "Cliente rechaza o cancela", "Otro motivo"};
        ArrayList<String> op = new ArrayList<>(Arrays.asList(motivos));
        if (incidenciaFile(orden).exists()) op.add("✖ Quitar la incidencia");
        new AlertDialog.Builder(this).setTitle("⚠ Incidencia · orden " + orden)
            .setItems(op.toArray(new String[0]), (d, i) -> {
                File fi = incidenciaFile(orden);
                if (i >= motivos.length) { fi.delete(); aviso("Incidencia quitada"); mostrarOrden(orden); return; }
                try {
                    fi.getParentFile().mkdirs();
                    String txt = motivos[i] + "  (" + new SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(new Date()) + ")";
                    try (FileOutputStream o = new FileOutputStream(fi)) { o.write(txt.getBytes("UTF-8")); }
                    aviso("⚠ Incidencia apuntada");
                } catch (Exception e) { aviso("No se pudo guardar"); }
                mostrarOrden(orden);
            }).setNegativeButton("CANCELAR", null).show();
    }

    // ---------- Cerrar / reabrir una orden ----------
    private void cerrarOrden(final String orden, boolean cerrar) {
        if (cerrar && !new File(new File(carpetaOrdenes, limpiar(orden)), "cerrada.txt").exists()) {
            ArrayList<String> faltan = new ArrayList<>();
            if (fotosDe(orden).isEmpty()) faltan.add("Ninguna foto");
            if (leerMaterial(orden).isEmpty()) faltan.add("Material sin apuntar");
            java.util.Collection<String> tags = leerEtiquetas(orden).values();
            for (String t : new String[]{"ONT", "Roseta", "Test/Potencia"}) if (!tags.contains(t)) faltan.add("Foto «" + t + "» (etiqueta 🏷)");
            if (!faltan.isEmpty()) {
                new AlertDialog.Builder(this).setTitle("✅ Antes de cerrar la orden " + orden)
                    .setMessage("Te falta:\n\n• " + android.text.TextUtils.join("\n• ", faltan) + "\n\n¿La cierras igualmente?")
                    .setPositiveButton("CERRAR IGUAL", (d, w) -> cerrarDeVerdad(orden, true))
                    .setNegativeButton("VOLVER", null).show();
                return;
            }
        }
        cerrarDeVerdad(orden, cerrar);
    }

    // V233: una orden está completa con foto, material y las fotos ONT, Roseta y Test/Potencia
    private boolean ordenCompleta(String orden) {
        if (fotosDe(orden).isEmpty() || leerMaterial(orden).isEmpty()) return false;
        java.util.Collection<String> tags = leerEtiquetas(orden).values();
        for (String t : new String[]{"ONT", "Roseta", "Test/Potencia"}) if (!tags.contains(t)) return false;
        return true;
    }

    // V233: la cierra sola si está completa (salvo que la hayas reabierto tú a mano)
    private boolean autoCerrar(String orden) {
        try {
            File dir = new File(carpetaOrdenes, limpiar(orden));
            if (!dir.isDirectory() || new File(dir, "cerrada.txt").exists() || new File(dir, "reabierta.txt").exists()) return false;
            if (!ordenCompleta(orden)) {
                // V259: pasadas 24 h desde su última foto o material, se cierra sola aunque falte algo (si la reabres tú, ya no)
                long ult = dir.lastModified();
                File[] fts = dir.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg"));
                if (fts != null) for (File f : fts) ult = Math.max(ult, fechaDeArchivo(f));
                File mt = new File(dir, "material.txt");
                if (mt.exists()) ult = Math.max(ult, mt.lastModified());
                if (ult <= 0 || System.currentTimeMillis() - ult < 24L * 3600 * 1000) return false;
            }
            try (FileOutputStream o = new FileOutputStream(new File(dir, "cerrada.txt"))) { o.write(formatoLargo(System.currentTimeMillis()).getBytes("UTF-8")); }
            return true;
        } catch (Exception e) { return false; }
    }

    private void cerrarDeVerdad(String orden, boolean cerrar) {
        File m = new File(new File(carpetaOrdenes, limpiar(orden)), "cerrada.txt");
        if (cerrar) {
            try (FileOutputStream o = new FileOutputStream(m)) { o.write(formatoLargo(System.currentTimeMillis()).getBytes("UTF-8")); }
            catch (Exception e) { aviso("No se pudo cerrar"); return; }
            new File(m.getParentFile(), "reabierta.txt").delete();
            aviso("✔ Orden " + orden + " cerrada");
        } else {
            m.delete();
            try (FileOutputStream o = new FileOutputStream(new File(m.getParentFile(), "reabierta.txt"))) { o.write(formatoLargo(System.currentTimeMillis()).getBytes("UTF-8")); }
            catch (Exception e) { }
            aviso("Orden " + orden + " reabierta");
        }
        mostrarOrden(orden);
    }

    // ---------- Pedido de material ----------
    private void pedidoMaterial() {
        ArrayList<Almacen.Item> bajos = almacen.bajos();
        if (bajos.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("🛒 Pedido de material")
                .setMessage("Ahora mismo no hay nada con poco stock.\n\nPara que un material salga aquí, ponle un mínimo en el almacén.")
                .setPositiveButton("OK", null).show();
            return;
        }
        final StringBuilder sb = new StringBuilder("🛒 PEDIDO DE MATERIAL · " + new SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(new Date()) + "\n\n");
        for (Almacen.Item it : bajos) {
            int pedir = Math.max(it.minimo * 2 - it.cantidad, 1);
            sb.append("• ").append(it.nombre).append(" (").append(it.codigo).append("): quedan ").append(it.cantidad)
                .append(" → pedir ").append(pedir).append("\n");
        }
        new AlertDialog.Builder(this).setTitle("🛒 Pedido de material").setMessage(sb.toString())
            .setPositiveButton("ENVIAR", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, sb.toString());
                startActivity(Intent.createChooser(i, "Enviar pedido de material"));
            }).setNegativeButton("CERRAR", null).show();
    }

    // ---------- Paquete de una orden (zip con fotos + material + datos) ----------
    private void paqueteOrden(final String orden) {
        aviso("Preparando el paquete…");
        hilos.execute(() -> {
            try {
                File dirT = new File(getCacheDir(), "tmp");
                dirT.mkdirs();
                final String nombreZip = "Orden_" + limpiar(orden).replaceAll("[^A-Za-z0-9_-]", "_") + ".zip";
                File zip = new File(dirT, nombreZip);
                try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(new FileOutputStream(zip))) {
                    File dirOrden = new File(carpetaOrdenes, limpiar(orden));
                    File[] fs = dirOrden.listFiles();
                    if (fs != null) for (File f : fs) {
                        String n = f.getName().toLowerCase(Locale.ROOT);
                        if (!f.isFile() || !(n.endsWith(".jpg") || n.equals("material.txt") || n.equals("datos.txt") || n.equals("etiquetas.txt"))) continue;
                        z.putNextEntry(new java.util.zip.ZipEntry(f.getName()));
                        try (InputStream in = new java.io.FileInputStream(f)) {
                            byte[] b = new byte[65536];
                            int k;
                            while ((k = in.read(b)) != -1) z.write(b, 0, k);
                        }
                        z.closeEntry();
                    }
                    z.putNextEntry(new java.util.zip.ZipEntry("resumen.txt"));
                    z.write(resumenOrden(orden).getBytes("UTF-8"));
                    z.closeEntry();
                }
                final Uri uri = Uri.parse("content://" + AUTORIDAD + "/" + Uri.encode(nombreZip));
                runOnUiThread(() -> {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("application/zip");
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.putExtra(Intent.EXTRA_TEXT, resumenOrden(orden));
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Enviar paquete de la orden " + orden));
                });
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Paquete", t);
                runOnUiThread(() -> aviso("No se pudo preparar el paquete"));
            }
        });
    }

    // ---------- Buscar orden ----------
    private void buscarOrden() {
        final EditText q = campo("WK, orden, dirección, cliente o material", InputType.TYPE_CLASS_TEXT);
        q.setText(filtro);
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("🔎 Buscar orden").setView(q)
            .setPositiveButton("BUSCAR", (d, w) -> { filtro = q.getText().toString().trim(); mostrarInicio(); })
            .setNegativeButton("CANCELAR", null);
        if (!filtro.isEmpty()) b.setNeutralButton("QUITAR FILTRO", (d, w) -> { filtro = ""; mostrarInicio(); });
        b.show();
    }

    // ---------- Plantillas de material ----------
    private File archivoPlantillas() { return new File(raiz, "plantillas.txt"); }

    private ArrayList<String[]> leerPlantillas() {
        ArrayList<String[]> r = new ArrayList<>();
        File f = archivoPlantillas();
        if (!f.exists()) return r;
        try (InputStream in = new java.io.FileInputStream(f)) {
            for (String l : new String(leerTodo(in), "UTF-8").split("\n")) {
                String[] p = l.trim().split(";;", 2);
                if (p.length == 2 && !p[0].isEmpty() && !p[1].isEmpty()) r.add(p);
            }
        } catch (Throwable ignorar) { }
        return r;
    }

    private void guardarPlantillas(ArrayList<String[]> l) {
        StringBuilder sb = new StringBuilder();
        for (String[] p : l) sb.append(p[0]).append(";;").append(p[1]).append("\n");
        try (FileOutputStream o = new FileOutputStream(archivoPlantillas())) { o.write(sb.toString().getBytes("UTF-8")); }
        catch (Exception e) { aviso("No se pudo guardar la plantilla"); }
    }

    private void plantillas() {
        final ArrayList<String[]> lista = leerPlantillas();
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("📋 Plantillas de material");
        if (lista.isEmpty()) {
            b.setMessage("Todavía no hay ninguna.\n\nPulsa NUEVA: copia el material de una orden que ya hayas hecho (por ejemplo una instalación normal) y la guarda con un nombre.");
        } else {
            String[] nombres = new String[lista.size()];
            for (int i = 0; i < nombres.length; i++) nombres[i] = lista.get(i)[0];
            b.setItems(nombres, (d, i) -> usarPlantilla(lista.get(i)));
            b.setNeutralButton("BORRAR", (d, w) -> borrarPlantilla());
        }
        b.setPositiveButton("NUEVA", (d, w) -> nuevaPlantilla()).setNegativeButton("CERRAR", null).show();
    }

    private void borrarPlantilla() {
        final ArrayList<String[]> lista = leerPlantillas();
        if (lista.isEmpty()) return;
        String[] nombres = new String[lista.size()];
        for (int i = 0; i < nombres.length; i++) nombres[i] = lista.get(i)[0];
        new AlertDialog.Builder(this).setTitle("¿Cuál borro?").setItems(nombres, (d, i) -> {
            lista.remove(i);
            guardarPlantillas(lista);
            aviso("Plantilla borrada");
        }).setNegativeButton("CANCELAR", null).show();
    }

    private void nuevaPlantilla() {
        LinearLayout caja = new LinearLayout(this);
        caja.setOrientation(LinearLayout.VERTICAL);
        caja.setPadding(dp(16), dp(8), dp(16), 0);
        final EditText ord = campo("Orden de la que copio el material", InputType.TYPE_CLASS_TEXT);
        ord.setText(ultOrden);
        final EditText nom = campo("Nombre (ej. Instalación fibra)", InputType.TYPE_CLASS_TEXT);
        caja.addView(ord, margen(-1, -2, 4));
        caja.addView(nom, margen(-1, -2, 8));
        new AlertDialog.Builder(this).setTitle("Nueva plantilla").setView(caja)
            .setPositiveButton("GUARDAR", (d, w) -> {
                String o = ord.getText().toString().trim().toUpperCase(Locale.ROOT);
                String n = nom.getText().toString().replace(";", "").replace("\n", " ").trim();
                if (o.isEmpty() || n.isEmpty()) { aviso("Falta la orden o el nombre"); return; }
                ArrayList<String> claves = new ArrayList<>();
                for (String l : leerMaterial(o)) {
                    String[] p = l.split(" \\| ");
                    if (p.length < 3) continue;
                    if (p[1].trim().startsWith("RETIRADO") || p[1].trim().startsWith("(no estaba")) continue;
                    claves.add((p.length >= 4 ? p[3] : p[2]).trim());
                }
                if (claves.isEmpty()) { aviso("Esa orden no tiene material apuntado"); return; }
                ArrayList<String[]> lista = leerPlantillas();
                for (int i = lista.size() - 1; i >= 0; i--) if (lista.get(i)[0].equalsIgnoreCase(n)) lista.remove(i);
                lista.add(new String[]{n, android.text.TextUtils.join(",", claves)});
                guardarPlantillas(lista);
                aviso("✓ Plantilla «" + n + "» guardada (" + claves.size() + " piezas)");
            }).setNegativeButton("CANCELAR", null).show();
    }

    private void usarPlantilla(final String[] t) {
        final String orden = ultOrden.trim().toUpperCase(Locale.ROOT);
        if (!datosValidos(orden)) return;
        ultOrden = orden;
        final java.util.LinkedHashMap<String, Integer> cuenta = new java.util.LinkedHashMap<>();
        for (String c : t[1].split(",")) {
            c = c.trim();
            if (c.isEmpty()) continue;
            Integer n = cuenta.get(c);
            cuenta.put(c, n == null ? 1 : n + 1);
        }
        StringBuilder sb = new StringBuilder("Orden " + orden + "\n\nSe gastará del almacén:\n");
        for (java.util.Map.Entry<String, Integer> e : cuenta.entrySet()) {
            Almacen.Item it = almacen.buscar(e.getKey());
            sb.append("• ").append(it == null ? e.getKey() + " (no está en el almacén)" : it.nombre + (it.raws.isEmpty() ? "" : " (lo escaneas tú)")).append(" ×").append(e.getValue()).append("\n");
        }
        new AlertDialog.Builder(this).setTitle("📋 " + t[0]).setMessage(sb.toString())
            .setPositiveButton("APLICAR", (d, w) -> {
                int hechos = 0;
                ArrayList<String> aparte = new ArrayList<>();
                for (java.util.Map.Entry<String, Integer> e : cuenta.entrySet()) {
                    String clave = e.getKey();
                    Almacen.Item it = almacen.buscar(clave);
                    if (it == null) { aparte.add(clave + " (no está en el almacén)"); continue; }
                    if (!it.raws.isEmpty()) { aparte.add(it.nombre + " ×" + e.getValue() + " → escanéalo"); continue; }
                    for (int k = 0; k < e.getValue(); k++) {
                        Almacen.Item cur = almacen.buscar(clave);
                        if (cur == null || cur.cantidad <= 0) { aparte.add(it.nombre + " (se ha acabado)"); break; }
                        String nombre = cur.nombre;
                        almacen.gastar(clave, null);
                        pila("USA", orden, clave, nombre, "");
                        apuntarGasto(clave, orden);
                        anotarMaterial(orden, clave, nombre, clave);
                        hechos++;
                    }
                }
                StringBuilder r = new StringBuilder("✓ Apuntadas " + hechos + " piezas en la orden " + orden + ".");
                if (!aparte.isEmpty()) {
                    r.append("\n\nFalta por hacer:\n");
                    for (String a : aparte) r.append("• ").append(a).append("\n");
                }
                new AlertDialog.Builder(this).setTitle("Plantilla aplicada").setMessage(r.toString()).setCancelable(false)
                    .setPositiveButton("OK", (d2, w2) -> mostrarOrden(orden)).show();
            }).setNegativeButton("CANCELAR", null).show();
    }

    // ---------- Informe del mes (completo, para enviar) ----------
    private void informeMes(final int atras) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.add(java.util.Calendar.MONTH, -atras);
        final String clave = new SimpleDateFormat("MM/yyyy", Locale.US).format(cal.getTime());
        final String titulo = new SimpleDateFormat("MMMM yyyy", new Locale("es", "ES")).format(cal.getTime());
        java.util.HashMap<String, Integer> cuenta = new java.util.HashMap<>();
        StringBuilder ords = new StringBuilder();
        ArrayList<String> retirados = new ArrayList<>();
        int nOrd = 0, total = 0, sinFoto = 0;
        double metrosTotal = 0;
        java.util.TreeMap<String, Integer> porDia = new java.util.TreeMap<>();
        ArrayList<Resumen> todas = listarOrdenes();
        Collections.sort(todas, (a, b) -> a.nombre.compareTo(b.nombre));
        for (Resumen r : todas) {
            int k = 0;
            String diaOrden = null;
            for (String l : leerMaterial(r.nombre)) {
                String[] p = l.split(" \\| ");
                if (p.length < 2) continue;
                String fecha = p[0].trim();
                if (fecha.length() < 10 || !fecha.substring(3, 10).equals(clave)) continue;
                String nom = p[1].trim();
                if (nom.startsWith("RETIRADO")) { retirados.add(r.nombre + ": " + nom + (p.length > 2 ? " " + p[2].trim() : "")); continue; }
                if (nom.startsWith("(no estaba")) nom = "Sin identificar";
                Integer c = cuenta.get(nom);
                cuenta.put(nom, c == null ? 1 : c + 1);
                total++; k++;
                if (diaOrden == null) diaOrden = fecha.substring(0, 5);
            }
            if (k == 0) continue;
            nOrd++;
            metrosTotal += r.metros;
            Integer cd = porDia.get(diaOrden);
            porDia.put(diaOrden, cd == null ? 1 : cd + 1);
            if (r.fotos == 0) sinFoto++;
            ords.append("• ").append(r.nombre).append(r.datos.isEmpty() ? "" : " — " + r.datos).append(r.cerrada ? " ✔" : "").append(": ").append(k).append(k == 1 ? " material" : " materiales")
                .append(r.fotos == 0 ? " (SIN FOTO)" : " · " + r.fotos + (r.fotos == 1 ? " foto" : " fotos")).append("\n");
        }
        ArrayList<java.util.Map.Entry<String, Integer>> lista = new ArrayList<>(cuenta.entrySet());
        Collections.sort(lista, (a, b) -> b.getValue() - a.getValue());
        final StringBuilder sb = new StringBuilder("INFORME DE " + titulo.toUpperCase(new Locale("es", "ES")) + "\n");
        sb.append("Órdenes: ").append(nOrd).append("\nUnidades de material: ").append(total).append("\n");
        if (!porDia.isEmpty()) {
            String mejor = ""; int mx = 0;
            for (java.util.Map.Entry<String, Integer> e : porDia.entrySet()) if (e.getValue() > mx) { mx = e.getValue(); mejor = e.getKey(); }
            sb.append("Días con órdenes: ").append(porDia.size()).append("\nMedia: ").append(String.format(Locale.ROOT, "%.1f", nOrd / (double) porDia.size())).append(" órdenes/día\nMejor día: ").append(mejor).append(" (").append(mx).append(")\n");
        }
        if (metrosTotal > 0) sb.append("Cable usado: ").append(String.format(Locale.ROOT, "%.0f", metrosTotal)).append(" m\n");
        if (sinFoto > 0) sb.append("Órdenes sin foto: ").append(sinFoto).append("\n");
        if (!retirados.isEmpty()) sb.append("Equipos retirados: ").append(retirados.size()).append("\n");
        sb.append("\nMATERIAL USADO\n");
        for (java.util.Map.Entry<String, Integer> e : lista) sb.append("• ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        if (lista.isEmpty()) sb.append("(nada apuntado)\n");
        sb.append("\nÓRDENES\n").append(ords.length() == 0 ? "(ninguna)\n" : ords.toString());
        if (!retirados.isEmpty()) {
            sb.append("\nRETIRADOS\n");
            for (String s : retirados) sb.append("• ").append(s).append("\n");
        }
        new AlertDialog.Builder(this).setTitle("📨 Informe " + titulo).setMessage(sb.toString())
            .setPositiveButton("ENVIAR", (d, w) -> enviarInforme(titulo, sb.toString()))
            .setNeutralButton(atras == 0 ? "MES ANTERIOR" : "ESTE MES", (d, w) -> informeMes(atras == 0 ? 1 : 0))
            .setNegativeButton("CERRAR", null).show();
    }

    private void enviarInforme(final String titulo, final String texto) {
        new AlertDialog.Builder(this).setTitle("¿Cómo lo envías?").setItems(new String[]{"💬 Como texto (WhatsApp, correo)", "📄 Como PDF"}, (d, i) -> {
            if (i == 0) {
                Intent it = new Intent(Intent.ACTION_SEND);
                it.setType("text/plain");
                it.putExtra(Intent.EXTRA_SUBJECT, "Informe " + titulo);
                it.putExtra(Intent.EXTRA_TEXT, texto);
                startActivity(Intent.createChooser(it, "Enviar informe del mes"));
            } else informePdf(titulo, texto);
        }).setNegativeButton("CANCELAR", null).show();
    }

    private void informePdf(final String titulo, final String texto) {
        hilos.execute(() -> {
            try {
                String limpio = texto.replaceAll("[\\uD800-\\uDFFF]", "").replace("✔", "(cerrada)").replace("→", "->").replace("•", "-");
                android.graphics.pdf.PdfDocument doc = new android.graphics.pdf.PdfDocument();
                Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
                pt.setTypeface(Typeface.MONOSPACE);
                pt.setTextSize(10f);
                pt.setColor(Color.BLACK);
                Paint ptT = new Paint(pt);
                ptT.setTextSize(14f);
                ptT.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                ArrayList<String> lineas = new ArrayList<>();
                for (String l : limpio.split("\n")) {
                    while (l.length() > 84) { lineas.add(l.substring(0, 84)); l = "   " + l.substring(84); }
                    lineas.add(l);
                }
                int pagina = 1, y = 0, i = 0;
                android.graphics.pdf.PdfDocument.Page pg = null;
                Canvas cv = null;
                while (i < lineas.size()) {
                    if (pg == null) {
                        pg = doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, pagina).create());
                        cv = pg.getCanvas();
                        y = 50;
                    }
                    cv.drawText(lineas.get(i), 40, y, i == 0 ? ptT : pt);
                    y += i == 0 ? 22 : 14;
                    i++;
                    if (y > 800) { doc.finishPage(pg); pg = null; pagina++; }
                }
                if (pg != null) doc.finishPage(pg);
                File dirT = new File(getCacheDir(), "tmp");
                dirT.mkdirs();
                final String nombre = "Informe_" + titulo.replaceAll("[^A-Za-z0-9_-]", "_") + ".pdf";
                try (FileOutputStream o = new FileOutputStream(new File(dirT, nombre))) { doc.writeTo(o); }
                doc.close();
                final Uri uri = Uri.parse("content://" + AUTORIDAD + "/" + Uri.encode(nombre));
                runOnUiThread(() -> {
                    Intent it = new Intent(Intent.ACTION_SEND);
                    it.setType("application/pdf");
                    it.putExtra(Intent.EXTRA_STREAM, uri);
                    it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(it, "Enviar informe en PDF"));
                });
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Informe PDF", t);
                runOnUiThread(() -> aviso("No se pudo crear el PDF"));
            }
        });
    }

    // ---------- Resumen del mes ----------
    private void resumenMes(final int atras) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.add(java.util.Calendar.MONTH, -atras);
        final String clave = new SimpleDateFormat("MM/yyyy", Locale.US).format(cal.getTime());
        final String titulo = new SimpleDateFormat("MMMM yyyy", new Locale("es", "ES")).format(cal.getTime());
        java.util.HashMap<String, Integer> cuenta = new java.util.HashMap<>();
        int ordenes = 0, retirados = 0, total = 0;
        File[] dirs = carpetasOrden();
        if (dirs != null) {
            for (File d : dirs) {
                if (!d.isDirectory()) continue;
                boolean hay = false;
                for (String l : leerMaterial(d.getName())) {
                    String[] p = l.split(" \\| ");
                    if (p.length < 2) continue;
                    String fecha = p[0].trim();
                    if (fecha.length() < 10 || !fecha.substring(3, 10).equals(clave)) continue;
                    hay = true;
                    String nom = p[1].trim();
                    if (nom.startsWith("RETIRADO")) { retirados++; continue; }
                    if (nom.startsWith("(no estaba")) nom = "Sin identificar";
                    Integer c = cuenta.get(nom);
                    cuenta.put(nom, c == null ? 1 : c + 1);
                    total++;
                }
                if (hay) ordenes++;
            }
        }
        ArrayList<java.util.Map.Entry<String, Integer>> lista = new ArrayList<>(cuenta.entrySet());
        Collections.sort(lista, (a, b) -> b.getValue() - a.getValue());
        final StringBuilder sb = new StringBuilder("📊 " + titulo + "\n\nÓrdenes con material: " + ordenes + "\nUnidades usadas: " + total + "\n");
        if (retirados > 0) sb.append("Equipos retirados: ").append(retirados).append("\n");
        sb.append("\n");
        for (java.util.Map.Entry<String, Integer> e : lista) sb.append("• ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
        if (lista.isEmpty()) sb.append("No hay material apuntado en este mes.");
        new AlertDialog.Builder(this).setTitle("📊 " + titulo).setMessage(sb.toString().substring(sb.toString().indexOf("\n\n") + 2))
            .setPositiveButton("CERRAR", null)
            .setNeutralButton(atras == 0 ? "MES ANTERIOR" : "ESTE MES", (d, w) -> resumenMes(atras == 0 ? 1 : 0))
            .setNegativeButton("ENVIAR", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, sb.toString());
                startActivity(Intent.createChooser(i, "Enviar resumen del mes"));
            }).show();
    }

    // ---------- Recuperar la copia del NAS ----------
    private void recuperarNas() {
        new AlertDialog.Builder(this).setTitle("Recuperar del NAS")
            .setMessage("Trae del NAS las órdenes, fotos y albaranes que falten en este móvil.\n\n«Solo lo que falta» no toca tu almacén actual. «Traer todo» lo sustituye por el que hay en la copia del NAS.")
            .setPositiveButton("SOLO LO QUE FALTA", (d, w) -> bajarNas(false))
            .setNeutralButton("TRAER TODO", (d, w) -> bajarNas(true))
            .setNegativeButton("CANCELAR", null).show();
    }

    private void bajarNas(final boolean reemplazar) {
        aviso("Recuperando del NAS…");
        hilos.execute(() -> {
            try {
                if (!Respaldo.hayWifi(this)) throw new java.io.IOException("No hay wifi");
                final int n = Respaldo.bajar(this, raiz, reemplazar);
                migrarOrdenes();
                runOnUiThread(() -> { almacen.cargar(); aviso("✓ Recuperados " + n + " archivos"); mostrarAlmacen(); });
            } catch (Throwable t) {
                android.util.Log.e("KULI_ORDENES", "Recuperando del NAS", t);
                runOnUiThread(() -> aviso("No se pudo recuperar. ¿Estás en el wifi de casa y hay copia en el NAS?"));
            }
        });
    }

    // ---------- Deshacer ----------
    private final ArrayList<String[]> acciones = new ArrayList<>(); // {tipo, orden, codigo, nombre, raw}

    private void pila(String tipo, String orden, String codigo, String nombre, String raw) {
        acciones.add(new String[]{tipo, orden == null ? "" : orden, codigo, nombre == null ? "" : nombre, raw == null ? "" : raw});
        while (acciones.size() > 50) acciones.remove(0);
    }

    private void deshacer() {
        if (acciones.isEmpty()) { aviso("No hay nada que deshacer"); return; }
        final String[] a = acciones.get(acciones.size() - 1);
        String txt = a[0].equals("TRASPASO") ? "Anular traspaso a " + a[1] + " (vuelve a tu almacén): " + a[3]
            : a[0].equals("USA") ? "Devolver al almacén: " + a[3]
            : a[0].equals("BAJA") ? "Quitar del almacén (equipo retirado): " + a[3]
            : "Quitar del almacén: " + a[3];
        if (!a[4].isEmpty()) txt += "\n" + a[4];
        if (a[0].equals("USA") || a[0].equals("BAJA")) txt += "\n(orden " + a[1] + ")";
        new AlertDialog.Builder(this).setTitle("¿Deshacer lo último?").setMessage(txt)
            .setPositiveButton("DESHACER", (d, w) -> {
                acciones.remove(acciones.size() - 1);
                String raw = a[4].isEmpty() ? null : a[4];
                if (a[0].equals("TRASPASO")) {
                    if (almacen.buscar(a[2]) == null) almacen.crear(a[2], a[3], raw); else almacen.sumar(a[2], raw);
                    quitarUltimoTraspaso();
                } else if (a[0].equals("USA")) {
                    if (almacen.buscar(a[2]) == null) almacen.crear(a[2], a[3], raw); else almacen.sumar(a[2], raw);
                    quitarUltimaLinea(a[1]);
                    quitarGasto(a[2], a[1]);
                } else {
                    almacen.gastar(a[2], raw);
                    if (a[0].equals("BAJA")) quitarUltimaLinea(a[1]);
                }
                aviso("↶ Deshecho");
                if (ordenAbierta != null) mostrarOrden(ordenAbierta);
                else if (enAlmacen) mostrarAlmacen();
                else mostrarInicio();
            }).setNegativeButton("CANCELAR", null).show();
    }

    private void quitarUltimaLinea(String orden) {
        try {
            File f = new File(new File(carpetaOrdenes, limpiar(orden)), "material.txt");
            if (!f.exists()) return;
            String txt;
            try (InputStream in = new java.io.FileInputStream(f)) { txt = new String(leerTodo(in), "UTF-8"); }
            ArrayList<String> ls = new ArrayList<>();
            for (String l : txt.split("\n")) if (!l.trim().isEmpty()) ls.add(l);
            if (ls.isEmpty()) return;
            ls.remove(ls.size() - 1);
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write((ls.isEmpty() ? "" : android.text.TextUtils.join("\n", ls) + "\n").getBytes("UTF-8"));
            }
            ultNota = notaAuto(orden);
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Quitando línea", t); }
    }

    // ---------- Equipo retirado (BAJA): vuelve al almacén ----------
    private void elegirMaterial(final String titulo, final Runnable cancelar, final java.util.function.BiConsumer<String, String> elegido) {
        final ArrayList<Almacen.Item> items = almacen.lista();
        String[] nombres = new String[items.size() + 1];
        for (int i = 0; i < items.size(); i++) nombres[i] = items.get(i).nombre + "  ×" + items.get(i).cantidad;
        nombres[items.size()] = "➕ Material nuevo";
        new AlertDialog.Builder(this).setTitle(titulo).setCancelable(false)
            .setItems(nombres, (d, i) -> {
                if (i < items.size()) {
                    elegido.accept(items.get(i).codigo, items.get(i).nombre);
                } else {
                    final EditText nombre = campo("Nombre (ej. Router WiFi 7)", InputType.TYPE_CLASS_TEXT);
                    new AlertDialog.Builder(this).setTitle("Material nuevo").setView(nombre).setCancelable(false)
                        .setPositiveButton("AÑADIR", (d2, w) -> {
                            String n = nombre.getText().toString().trim();
                            if (n.isEmpty()) n = "Sin nombre";
                            elegido.accept("MAT-" + n.toUpperCase(Locale.ROOT).replaceAll("\\s+", "-"), n);
                        }).setNegativeButton("CANCELAR", (d2, w) -> cancelar.run()).show();
                }
            })
            .setNegativeButton("CANCELAR", (d, w) -> cancelar.run()).show();
    }

    private void retirarSeguido(final String orden) {
        escanear(raw -> {
            if (!Almacen.esSerie(raw)) { aviso("Escanea el código corto (serie) del equipo retirado"); retirarSeguido(orden); return; }
            final String serie = raw.trim().toUpperCase(Locale.ROOT);
            if (almacen.buscarPorRaw(serie) != null) { aviso("Ese equipo ya está en el almacén"); retirarSeguido(orden); return; }
            elegirMaterial("Equipo retirado · serie " + serie, () -> mostrarOrden(orden), (clave, nombre) -> {
                if (almacen.buscar(clave) != null) almacen.sumar(clave, serie); else almacen.crear(clave, nombre, serie);
                anotarMaterial(orden, serie, "RETIRADO · " + nombre);
                pila("BAJA", orden, clave, nombre, serie);
                aviso("↩ " + nombre + " vuelve al almacén");
                retirarSeguido(orden);
            });
        }, () -> mostrarOrden(orden));
    }

    // ---------- Buscar un equipo ----------
    private void buscarEquipo() {
        final EditText q = campo("Serie, código o nombre", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        new AlertDialog.Builder(this).setTitle("🔎 Buscar equipo").setView(q)
            .setPositiveButton("BUSCAR", (d, w) -> resultadoBusqueda(q.getText().toString().trim()))
            .setNeutralButton("ESCANEAR", (d, w) -> escanear(raw -> resultadoBusqueda(raw.trim()), null))
            .setNegativeButton("CANCELAR", null).show();
    }

    private void resultadoBusqueda(String t) {
        if (t.isEmpty()) return;
        String b = t.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Almacen.Item it : almacen.lista()) {
            boolean ok = it.codigo.toLowerCase(Locale.ROOT).contains(b) || it.nombre.toLowerCase(Locale.ROOT).contains(b);
            for (String r : it.raws) if (r.toLowerCase(Locale.ROOT).contains(b)) ok = true;
            if (ok && n < 30) { sb.append("📦 En el almacén: ").append(it.nombre).append(" ×").append(it.cantidad).append("\n\n"); n++; }
        }
        File[] dirs = carpetasOrden();
        if (dirs != null) {
            Arrays.sort(dirs);
            for (File d : dirs) {
                if (!d.isDirectory()) continue;
                for (String l : leerMaterial(d.getName())) {
                    if (l.toLowerCase(Locale.ROOT).contains(b) && n < 30) {
                        sb.append("🧾 Orden ").append(d.getName()).append("\n").append(l).append("\n\n");
                        n++;
                    }
                }
            }
        }
        new AlertDialog.Builder(this).setTitle("«" + t + "»")
            .setMessage(n == 0 ? "No lo encuentro ni en el almacén ni en ninguna orden." : sb.toString().trim())
            .setPositiveButton("CERRAR", null).show();
    }

    // ---------- Resumen de la orden (se envía con las fotos) ----------
    private String resumenOrden(String orden) {
        StringBuilder sb = new StringBuilder("Orden " + orden + "\n");
        String[] dd = leerDatos(orden);
        if (!dd[0].isEmpty()) sb.append("Cliente: ").append(dd[0]).append("\n");
        if (!dd[1].isEmpty()) sb.append("Dirección: ").append(dd[1]).append("\n");
        if (!dd[2].isEmpty()) sb.append("Cable: ").append(dd[2]).append(" m\n");
        ArrayList<File> fs = fotosDe(orden);
        sb.append("Fotos: ").append(fs.size()).append("\n");
        ArrayList<String> u = leerMaterial(orden);
        if (u.isEmpty()) sb.append("Material: (ninguno apuntado)");
        else sb.append("Material:\n").append(android.text.TextUtils.join("\n", u));
        return sb.toString();
    }

    // ---------- Informe del almacén ----------
    private void informeAlmacen() {
        StringBuilder sb = new StringBuilder("📦 ALMACÉN · " + formatoLargo(System.currentTimeMillis()) + "\n\n");
        for (Almacen.Item it : almacen.lista()) {
            sb.append("• ").append(it.nombre).append(" ×").append(it.cantidad).append("  (").append(it.codigo).append(")\n");
            ArrayList<String> series = new ArrayList<>();
            for (String r : it.raws) if (r.length() <= 20) series.add(r);
            if (!series.isEmpty()) sb.append("   ").append(android.text.TextUtils.join(", ", series)).append("\n");
        }
        sb.append("\nTotal: ").append(almacen.total()).append(" unidades\n");
        ArrayList<Almacen.Item> bajos = almacen.bajos();
        if (!bajos.isEmpty()) {
            sb.append("\n⚠ HAY QUE PEDIR:\n");
            for (Almacen.Item it : bajos)
                sb.append("• ").append(it.nombre).append(": quedan ").append(it.cantidad).append(" (mínimo ").append(it.minimo).append(")\n");
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, sb.toString());
        startActivity(Intent.createChooser(i, "Enviar informe del almacén"));
    }

    // ---------- V239: Cuadre desde el 09/11 (albaranes - gastado en órdenes = teórico, contra el Almacén) ----------
    private static final String CUADRE_DESDE = "09/11/2026";

    private boolean ignorarEnCuadre(String nombre) {
        String n = nombre.toLowerCase(Locale.ROOT);
        return n.contains("etiqueta") || n.contains("roseta");
    }

    // V240: albaranes desde el 09/11 (número|fecha|recibido código:cantidad|devuelto código:cantidad)
    private static final String[] CUADRE_ALB = {
        "1925340|09/11/2026|00400711:1,00400713:1,00400714:1,00400717:1,00412537:4,00412547:1,00412967:5,00413012:5,00414936:1,00415959:2,00530151:1,00530152:1,00530153:1,00530154:1,00530170:2,00530171:1,00530172:1,00546040:5,00547876:25,00547877:9,50080103:1|",
        "1942435|10/11/2026|00530167:1|",
        "1949672|12/11/2026|00412232:1,00412233:1,00412537:1,00412967:5,00413012:2,00530170:2,00546034:1,00546040:1|",
        "1950510|12/11/2026|00414429:1|",
        "1961316|16/11/2026|00412967:7|",
        "1970372|18/11/2026|00400702:1,00400703:1,00400717:1|",
        "1970374|18/11/2026|00402751:1,00412232:2,00412547:1,00412967:5,00413012:1,00546047:4,00547877:9,88412547:1|",
        "1991920|25/11/2026|00400704:1,00400711:1,00400713:1,00400717:1,00412232:1,00412547:1,00412967:2,00413012:4,00415959:1,00530152:1,00530154:1,00530170:2,00546034:3,00546040:7,00546047:2,00547877:9|",
        "1991964|25/11/2026||00402751:1,00530167:1",
        "2005093|27/11/2026|00412967:8,00413012:2|",
    };
    private static final String[] CUADRE_NOMBRES = {
        "00400702=Master Fibra Invisible 1 RTF8231-Askey",
        "00400703=Conversor Fibra Invisible RTF8232 ( Slave )-Askey",
        "00400704=Roseta Fibra Invisible",
        "00400711=Módulo Base 1 Fibra 360 Movistar RTF6121",
        "00400713=Mód Extensor Fibra 360 Movistar RTF6122",
        "00400714=Enfrentador Solución FTTR Movistar",
        "00400717=Kit Fib Solución FTTR 60m (Transparente)",
        "00402751=TELEFONO DOMO3 AMPER",
        "00412232=CABLE HDMI PREMIUM",
        "00412233=MANDO BLUETOOTH MOVISTAR+",
        "00412537=DESCODIFICADOR UHD MOVISTAR+ H2",
        "00412547=DESCODIFICADOR UHD MOVISTAR+ H3",
        "00412967=Router Movistar WiFi7 Askey RTF8317VW-SX",
        "00413012=Router Smart WiFi 7 Askey RTF8316VW",
        "00414429=Antena AFR 5G",
        "00414936=Router AFR 5G MITRASTAR IGW -1121GX4X4- M v3",
        "00415959=Amplific.Smart WiFi7 Mitra HGW500IT4T4-M",
        "00530151=FTTH-ACOM.EXT.4.5 mm 1FO.POLIVAL. 30 m. c/etiq",
        "00530152=FTTH-ACOM.EXT. 4.5 mm 1FO.POLIVAL. 50 m. c/etiq",
        "00530153=FTTH-ACOM.EXT4.5 mm .1FO.POLIVAL. 80 m. c/etiq",
        "00530154=FTTH-ACOM.EXT.4.5 mm 1FO.POLIVAL. 150 m. c/etiq",
        "00530167=FTTH-ACOM.EXT.4.5 MM.1FO.SC/APC 150 m.",
        "00530170=FTTH-ACOM.INT.3.4 MM.1FO. SC/APC.30 m.",
        "00530171=FTTH-ACOM.INT.3.4 MM.1FO. SC/APC.50 m.",
        "00530172=FTTH-ACOM.INT.3.4 MM.1FO. SC/APC.80 m.",
        "00546034=FTTH-Latiguillo Monof.2m.+2conec.SCAPC",
        "00546040=FTTH-ROSETA DE FIBRA OPTICA",
        "00546047=FTTH-CORDON 2.4MM. 2M. SC/APC-SC/APC",
        "00547876=Etiquetas identificación acometidas f.o. Telefónica (100uds)",
        "00547877=ETIQ. DATAMATRIX ACOMETIDA GENERICA",
        "50080103=TARJETA SIM AF 3G",
        "88412547=DESCODIFICADOR UHD MOVISTAR+ H3 PaN",
        "99412878=Router Fibra Óptica Amper EG-663 usado",
        "99412886=ONT I240G-T (Alcatel-Lucent) desmontado",
        "99412897=ONT HG8240H (Huawei) desmontado",
        "99412920=Router Fibra Óptica HGW-2501GN-R2 usado",
        "99412928=HGU Equipo Integ. Fibra (ROUTER+ONT Askey) usado",
        "99412968=Equipo Integ. Fibra(ROUTER+ONT Askey) v2",
        "99412979=HGU Mitrastar GPT-2541GNAC"
    };

    private static String normNombre(String n) {
        return n == null ? "" : n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static boolean esCodigo8(String c) { return c != null && c.matches("\\d{8}"); }

    private void cuadreDesdeInicio() {
        try {
            final SimpleDateFormat sf = new SimpleDateFormat("dd/MM/yyyy", Locale.ROOT);
            final long desde = sf.parse(CUADRE_DESDE).getTime();
            // nombres -> código, y código -> nombre para mostrar
            java.util.HashMap<String, String> n2c = new java.util.HashMap<>(), c2n = new java.util.HashMap<>();
            for (String x : CUADRE_NOMBRES) { int i = x.indexOf('='); n2c.put(normNombre(x.substring(i + 1)), x.substring(0, i)); c2n.put(x.substring(0, i), x.substring(i + 1)); }
            for (String[] f : Albaran.CON_SERIE) { n2c.put(normNombre(f[1]), f[0]); c2n.put(f[0], f[1]); }
            for (String[] f : Albaran.SIN_SERIE) { n2c.put(normNombre(f[1]), f[0]); c2n.put(f[0], f[1]); }
            for (Almacen.Item it : almacen.lista()) if (esCodigo8(it.codigo)) { n2c.put(normNombre(it.nombre), it.codigo); c2n.put(it.codigo, it.nombre); }
            final java.util.TreeMap<String, int[]> t = new java.util.TreeMap<>(); // clave -> {recibido, gastado, devuelto, almacén}
            final java.util.HashMap<String, String> nom = new java.util.HashMap<>();
            final java.util.HashMap<String, java.util.LinkedHashMap<String, Integer>> uso = new java.util.HashMap<>(); // V241
            java.util.HashSet<String> ids = new java.util.HashSet<>();
            int albs = 0;
            for (String linea : CUADRE_ALB) {
                String[] z = linea.split("\\|", -1);
                ids.add(z[0]);
                if (sf.parse(z[1]).getTime() < desde) continue;
                albs++;
                for (int k = 2; k <= 3; k++) {
                    if (z[k].isEmpty()) continue;
                    for (String par : z[k].split(",")) {
                        String[] cq = par.split(":");
                        String nm = c2n.containsKey(cq[0]) ? c2n.get(cq[0]) : cq[0];
                        if (ignorarEnCuadre(nm)) continue;
                        t.computeIfAbsent(cq[0], kk -> new int[4])[k == 2 ? 0 : 2] += Integer.parseInt(cq[1]);
                        nom.put(cq[0], nm);
                    }
                }
            }
            // albaranes nuevos que cargues después (los que no están ya en la lista de arriba)
            File[] fs = new File(raiz, "Albaranes").listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".txt"));
            if (fs != null) for (File f : fs) {
                String id = datoDe(f, "ALBARAN").replaceAll("\\D", "");
                if (id.length() > 7) id = id.substring(id.length() - 7);
                if (id.isEmpty() || ids.contains(id)) continue;
                long fm;
                try { fm = sf.parse(datoDe(f, "FECHA")).getTime(); } catch (Throwable e) { continue; }
                if (fm < desde) continue;
                ids.add(id);
                albs++;
                String txt;
                try (InputStream in = new java.io.FileInputStream(f)) { txt = new String(leerTodo(in), "UTF-8").replace("\uFEFF", ""); }
                java.util.HashSet<String> vistos = new java.util.HashSet<>();
                for (String l : txt.split("\\r?\\n")) {
                    String[] q = l.trim().split(";");
                    for (int i = 0; i < q.length; i++) q[i] = q[i].trim();
                    if (q[0].equals("S") && q.length > 3) {
                        if (ignorarEnCuadre(q[2]) || !vistos.add(q[3].toUpperCase(Locale.ROOT).replace("-", "").replace(" ", ""))) continue;
                        t.computeIfAbsent(q[1], kk -> new int[4])[0]++;
                        nom.put(q[1], q[2]); n2c.put(normNombre(q[2]), q[1]);
                    } else if (q[0].equals("C") && q.length > 3) {
                        if (ignorarEnCuadre(q[2])) continue;
                        int c = 0; try { c = Integer.parseInt(q[3]); } catch (Throwable e) { }
                        t.computeIfAbsent(q[1], kk -> new int[4])[0] += c;
                        nom.put(q[1], q[2]); n2c.put(normNombre(q[2]), q[1]);
                    }
                }
            }
            File[] dirs = carpetasOrden();
            if (dirs != null) for (File d : dirs) {
                if (!d.isDirectory()) continue;
                for (String l : leerMaterial(d.getName())) {
                    String[] q = l.split(" \\| ");
                    if (q.length < 2) continue;
                    String nm = q[1].trim();
                    if (nm.startsWith("RETIRADO") || nm.startsWith("(no estaba") || ignorarEnCuadre(nm)) continue;
                    try { if (sf.parse(q[0].trim().substring(0, 10)).getTime() < desde) continue; } catch (Throwable e) { continue; }
                    String cod = (q.length > 3 && esCodigo8(q[3].trim())) ? q[3].trim() : n2c.get(normNombre(nm));
                    String clave = cod != null ? cod : "N:" + normNombre(nm);
                    t.computeIfAbsent(clave, kk -> new int[4])[1]++;
                    uso.computeIfAbsent(clave, kk -> new java.util.LinkedHashMap<>()).merge(d.getName(), 1, Integer::sum);
                    if (!nom.containsKey(clave)) nom.put(clave, c2n.containsKey(clave) ? c2n.get(clave) : nm);
                }
            }
            for (Almacen.Item it : almacen.lista()) {
                if (ignorarEnCuadre(it.nombre)) continue;
                String cod = esCodigo8(it.codigo) ? it.codigo : n2c.get(normNombre(it.nombre));
                String clave = cod != null ? cod : "N:" + normNombre(it.nombre);
                t.computeIfAbsent(clave, kk -> new int[4])[3] += it.cantidad;
                if (!nom.containsKey(clave)) nom.put(clave, it.nombre);
            }
            StringBuilder ok = new StringBuilder(), mal = new StringBuilder();
            int totTeo = 0, totAlm = 0;
            for (java.util.Map.Entry<String, int[]> e : t.entrySet()) {
                int[] v = e.getValue();
                int teo = v[0] - v[1] - v[2], dif = v[3] - teo;
                if (v[0] == 0 && v[1] == 0 && v[2] == 0 && v[3] == 0) continue;
                totTeo += teo; totAlm += v[3];
                String nm = nom.containsKey(e.getKey()) ? nom.get(e.getKey()) : e.getKey();
                String linea = nm + "\n   recibido " + v[0] + " − gastado " + v[1] + (v[2] > 0 ? " − devuelto " + v[2] : "") + " = " + teo + " · almacén " + v[3];
                if (dif == 0) ok.append("✔ ").append(linea).append("\n\n");
                else {
                    mal.append("⚠ ").append(linea).append(dif > 0 ? "\n   SOBRAN " + dif : "\n   FALTAN " + (-dif));
                    java.util.LinkedHashMap<String, Integer> us = uso.get(e.getKey());
                    if (us != null && !us.isEmpty()) {
                        StringBuilder ub = new StringBuilder();
                        int cuenta = 0;
                        for (java.util.Map.Entry<String, Integer> u : us.entrySet()) {
                            if (cuenta++ == 8) { ub.append(", …"); break; }
                            if (ub.length() > 0) ub.append(", ");
                            ub.append(u.getKey()).append(u.getValue() > 1 ? " ×" + u.getValue() : "");
                        }
                        mal.append("\n   Gastado en: ").append(ub);
                    }
                    mal.append("\n\n");
                }
            }
            final String msg = "Desde el " + CUADRE_DESDE + " · " + albs + " albaranes\n"
                + "Teórico: " + totTeo + " · En el almacén: " + totAlm + "\n(sin etiquetas ni rosetas)\n\n"
                + (mal.length() > 0 ? "NO CUADRAN:\n\n" + mal : "")
                + (ok.length() > 0 ? "CUADRAN:\n\n" + ok : "")
                + "Ojo: los equipos desmontados que aún no has devuelto no cuentan aquí.";
            new AlertDialog.Builder(this).setTitle(mal.length() == 0 ? "✔ Cuadra todo" : "Cuadre desde el 09/11")
                .setMessage(msg)
                .setPositiveButton("CERRAR", null)
                .setNeutralButton("ENVIAR", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, msg);
                    startActivity(Intent.createChooser(i, "Enviar cuadre"));
                }).show();
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Cuadre desde inicio", t); aviso("No se pudo hacer el cuadre"); }
    }

    // ---------- Cuadre con los albaranes ----------
    private void cuadreAlbaranes() {
        File dir = new File(raiz, "Albaranes");
        File[] fs = dir.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".txt"));
        if (fs == null || fs.length == 0) { aviso("No hay albaranes en la carpeta Albaranes"); return; }
        StringBuilder usado = new StringBuilder();
        File[] dirs = carpetasOrden();
        if (dirs != null) for (File d : dirs) if (d.isDirectory()) usado.append(android.text.TextUtils.join("\n", leerMaterial(d.getName()))).append("\n");
        String todo = usado.toString().toLowerCase(Locale.ROOT);
        int total = 0, bien = 0;
        StringBuilder falta = new StringBuilder();
        for (File f : fs) {
            try {
                String txt;
                try (InputStream in = new java.io.FileInputStream(f)) { txt = new String(leerTodo(in), "UTF-8").replace("\uFEFF", ""); }
                java.util.HashSet<String> usados = new java.util.HashSet<>();
                ArrayList<String[]> series = new ArrayList<>();
                for (String l : txt.split("\\r?\\n")) {
                    l = l.trim();
                    if (l.isEmpty() || l.startsWith("#")) continue;
                    String[] p = l.split(";");
                    for (int i = 0; i < p.length; i++) p[i] = p[i].trim();
                    if (p[0].equals("U") && p.length > 1) usados.add(p[1].toUpperCase(Locale.ROOT));
                    else if (p[0].equals("S") && p.length > 3) series.add(p);
                }
                java.util.HashSet<String> vistos = new java.util.HashSet<>();
                String todoLimpio = todo.replace("-", "").replace(" ", "");
                for (String[] p : series) {
                    String serie = p[3].toUpperCase(Locale.ROOT);
                    String serieLimpia = serie.replace("-", "").replace(" ", "");
                    if (!vistos.add(serieLimpia)) continue;
                    if (usados.contains(serie) || usados.contains(serieLimpia)) continue;
                    total++;
                    String cod8 = (p.length > 1 && p[1].length() >= 8) ? p[1].substring(0, 8).toLowerCase(Locale.ROOT)
                            : (serieLimpia.length() >= 8 ? serieLimpia.substring(0, 8).toLowerCase(Locale.ROOT) : "");
                    boolean ok = almacen.buscarPorRaw(serie) != null
                            || todoLimpio.contains(serieLimpia.toLowerCase(Locale.ROOT))
                            || (!cod8.isEmpty() && todoLimpio.contains(cod8));
                    if (ok) bien++;
                    else falta.append("• ").append(p[2]).append(" · ").append(serie).append("\n");
                }
            } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Cuadre", t); }
        }
        new AlertDialog.Builder(this).setTitle(falta.length() == 0 ? "✔ Todo cuadra" : "⚠ Hay equipos sin localizar")
            .setMessage("Equipos con serie de los albaranes: " + total + "\nLocalizados (en el almacén o usados en una orden): " + bien
                + (falta.length() == 0 ? "" : "\n\nNo aparecen en el almacén ni en ninguna orden:\n" + falta))
            .setPositiveButton("CERRAR", null).show();
    }

    // QUITAR-KULI
    private void quitarLineaMaterial(final String orden, final String linea) {
        boolean contada = !linea.contains("(no estaba");
        new AlertDialog.Builder(this).setTitle("\u00bfQuitar esta l\u00ednea?")
            .setMessage(linea + (contada ? "\n\nOjo: esta pieza se rest\u00f3 del almac\u00e9n y quitar la l\u00ednea NO la devuelve. Si hace falta, s\u00famala en Almac\u00e9n." : ""))
            .setPositiveButton("QUITAR", (d, w) -> {
                try {
                    File f = new File(new File(carpetaOrdenes, limpiar(orden)), "material.txt");
                    boolean quitada = false;
                    StringBuilder sb = new StringBuilder();
                    for (String l : leerMaterial(orden)) {
                        if (!quitada && l.equals(linea)) { quitada = true; continue; }
                        sb.append(l).append("\n");
                    }
                    try (FileOutputStream o = new FileOutputStream(f, false)) { o.write(sb.toString().getBytes("UTF-8")); }
                    ultNota = notaAuto(orden);
                    aviso("\u2713 L\u00ednea quitada");
                } catch (Exception e) { aviso("No se pudo quitar la l\u00ednea"); }
                mostrarOrden(orden);
            })
            .setNegativeButton("NO", null).show();
    }

    // ---------- Material usado en una orden ----------
    private void materialUsado(final String orden) {
        new AlertDialog.Builder(this).setTitle("Material usado en la orden " + orden)
            .setItems(new String[]{"📷 Escanear el código", "📋 Elegir del almacén", "🔌 Rosetas (sin tocar el almacén)"}, (d, i) -> {
                if (i == 0) gastarSeguido(orden);
                else if (i == 1) elegirDelAlmacen(orden);
                else rosetasSinAlmacen(orden);
            }).setNegativeButton("CANCELAR", null).show();
    }

    // V229: apunta rosetas en la orden sin descontarlas del almacén.
    private void rosetasSinAlmacen(final String orden) {
        final String[] cant = {"1 roseta", "2 rosetas", "3 rosetas", "4 rosetas"};
        new AlertDialog.Builder(this).setTitle("🔌 ¿Cuántas rosetas?")
            .setItems(cant, (d, i) -> {
                for (int k = 0; k <= i; k++) anotarMaterial(orden, "00546040", "Roseta");
                aviso("✓ " + (i + 1) + (i == 0 ? " roseta apuntada" : " rosetas apuntadas") + " (el almacén no cambia)");
                mostrarOrden(orden);
            }).setNegativeButton("CANCELAR", (d, w) -> mostrarOrden(orden)).show();
    }

    private void elegirDelAlmacen(final String orden) {
        final ArrayList<Almacen.Item> items = almacen.lista();
        if (items.isEmpty()) { aviso("El almacén está vacío"); return; }
        final ArrayList<Almacen.Item> filtrados = new ArrayList<>(items);
        final android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        final Runnable refrescar = () -> {
            ad.clear();
            for (Almacen.Item it : filtrados) ad.add(it.codigo + " - " + it.nombre + "  ×" + it.cantidad);
            ad.notifyDataSetChanged();
        };
        refrescar.run();
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int p = (int) (14 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p / 2, p, 0);
        android.widget.EditText buscador = new android.widget.EditText(this);
        buscador.setHint("Buscar código (ej. 713) o nombre...");
        buscador.setSingleLine(true);
        android.widget.ListView lv = new android.widget.ListView(this);
        lv.setAdapter(ad);
        box.addView(buscador);
        box.addView(lv);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("¿Qué material has usado?")
                .setView(box)
                .setNegativeButton("CANCELAR", null)
                .create();
        buscador.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                String q = s.toString().trim().toLowerCase();
                filtrados.clear();
                for (Almacen.Item it : items) {
                    if (q.isEmpty() || (it.codigo + " " + it.nombre).toLowerCase().contains(q)) filtrados.add(it);
                }
                refrescar.run();
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        lv.setOnItemClickListener((parent, view, pos, id) -> {
            dlg.dismiss();
            gastarCodigo(orden, filtrados.get(pos).codigo);
        });
        dlg.show();
    }

    // SEGUIDO-KULI
    private boolean yaApuntado(String orden, String codigo) {
        for (String l : leerMaterial(orden)) {
            String[] q = l.split(" \\| ");
            if (q.length >= 3 && q[2].trim().equalsIgnoreCase(codigo.trim())) return true;
        }
        return false;
    }

    private void gastarSeguido(final String orden) {
        escanear(raw0 -> {
            final String raw = raw0;
            if (yaApuntado(orden, raw)) {
                new AlertDialog.Builder(this).setTitle("Ya lo apuntaste")
                    .setMessage("El c\u00f3digo " + raw + " ya est\u00e1 en esta orden.\n\n\u00bfLo apunto otra vez?")
                    .setCancelable(false)
                    .setPositiveButton("OTRA VEZ", (d, w) -> gastarLectura(orden, raw))
                    .setNegativeButton("NO", (d, w) -> gastarSeguido(orden)).show();
                return;
            }
            gastarLectura(orden, raw);
        }, () -> mostrarOrden(orden));
    }

    private void gastarLectura(final String orden, final String raw) {
            if (Almacen.esEtiquetaLarga(raw)) {
                gastarCodigo(orden, Almacen.clave(raw), raw, true);
            } else if (Almacen.esSerie(raw)) {
                final String serie = raw.trim().toUpperCase(Locale.ROOT);
                Almacen.Item it = almacen.buscarPorRaw(serie);
                if (it != null) {
                    // FIFO: si hay otra unidad del mismo material más antigua, se avisa.
                    long mia = almacen.fechaDe(it, serie), masVieja = mia;
                    String serieVieja = null;
                    for (String r : it.raws) {
                        long f = almacen.fechaDe(it, r);
                        if (f < masVieja) { masVieja = f; serieVieja = r; }
                    }
                    long difDias = (mia - masVieja) / 86400000L;
                    if (serieVieja != null && difDias >= 1) {
                        final Almacen.Item itF = it;
                        final String vieja = serieVieja;
                        new AlertDialog.Builder(this).setTitle("⚠ Hay uno más antiguo")
                            .setMessage("Del mismo material (" + it.nombre + ") tienes uno con " + difDias
                                + " día(s) más de antigüedad:\n\nSerie " + vieja + "\n\nEs obligatorio instalar primero el más antiguo. ¿Usas este igualmente?")
                            .setCancelable(false)
                            .setPositiveButton("USAR ESTE", (d, w) -> gastarCodigo(orden, itF.codigo, serie, true))
                            .setNegativeButton("ESCANEAR OTRO", (d, w) -> gastarSeguido(orden)).show();
                    } else {
                        gastarCodigo(orden, it.codigo, serie, true);
                    }
                } else {
                    final String otraOrden = ordenDondeSeUso(serie, orden); // V228
                    new AlertDialog.Builder(this).setTitle(otraOrden != null ? "⚠ Ya se usó en otra orden" : "No estaba en el almacén")
                        .setMessage(otraOrden != null
                            ? "El equipo con serie " + serie + " ya se apuntó en la orden " + otraOrden + ".\n\n¿Lo apunto también en esta orden?"
                            : "La unidad con serie " + serie + " no estaba contada.\n\n¿La apunto igualmente como usada en esta orden?")
                        .setCancelable(false)
                        .setPositiveButton("APUNTAR", (d, w) -> { anotarMaterial(orden, serie, "(no estaba en el almacén)"); gastarSeguido(orden); })
                        .setNegativeButton("NO", (d, w) -> gastarSeguido(orden)).show();
                }
            } else {
                aviso("No reconozco ese código. Prueba con el de rayas.");
                gastarSeguido(orden);
            }
    }

    // V228: busca en las demás órdenes si ya se apuntó esa serie (devuelve el nombre de la orden o null).
    private String ordenDondeSeUso(String serie, String ordenActual) {
        try {
            String actual = limpiar(ordenActual);
            File[] dirs = carpetasOrden();
            if (dirs == null) return null;
            for (File d : dirs) {
                if (!d.isDirectory() || d.getName().equals(actual)) continue;
                for (String l : leerMaterial(d.getName())) {
                    String[] q = l.split(" \\| ");
                    if (q.length >= 3 && q[2].trim().equalsIgnoreCase(serie.trim())) return d.getName();
                }
            }
        } catch (Throwable ignorar) { }
        return null;
    }

    private void gastarCodigo(final String orden, final String codigo) { gastarCodigo(orden, codigo, null, false); }

    private void gastarCodigo(final String orden, final String clave, final String raw, final boolean seguir) {
        Almacen.Item it = almacen.buscar(clave);
        if (it == null) {
            new AlertDialog.Builder(this).setTitle("No está en el almacén")
                .setMessage("El código " + clave + " no estaba apuntado en el almacén.\n\n¿Lo apunto igualmente como usado en esta orden?")
                .setCancelable(false)
                .setPositiveButton("APUNTAR", (d, w) -> {
                    anotarMaterial(orden, clave, "(no estaba en el almacén)");
                    if (seguir) gastarSeguido(orden); else mostrarOrden(orden);
                })
                .setNegativeButton("NO", (d, w) -> { if (seguir) gastarSeguido(orden); else mostrarOrden(orden); }).show();
            return;
        }
        String nombre = it.nombre; int minAviso = it.minimo;
        int quedan = almacen.gastar(clave, raw);
        registrarPendienteReponer(orden, it.codigo, nombre, raw);
        pila("USA", orden, clave, nombre, raw == null ? "" : raw);
        apuntarGasto(clave, orden);
        anotarMaterial(orden, raw != null ? raw : clave, nombre, clave);
        final Runnable seguirR = () -> { if (seguir) gastarSeguido(orden); else mostrarOrden(orden); };
        Almacen.Item despues = almacen.buscar(clave);
        if (despues != null && minAviso > 0 && quedan <= minAviso) {
            new AlertDialog.Builder(this).setTitle(quedan == 0 ? "⚠ Se ha acabado" : "⚠ Queda poco")
                .setMessage(nombre + ": " + (quedan == 0 ? "ya no queda ninguno." : "quedan solo " + quedan + " (aviso a partir de " + minAviso + ")."))
                .setCancelable(false)
                .setPositiveButton("OK", (d, w) -> seguirR.run()).show();
        } else {
            avisoLargo("✓ " + nombre + "\nCódigo " + clave + (raw != null ? " · Serie " + raw : "") + "\nQuedan " + quedan);
            seguirR.run();
        }
    }

    private void anotarMaterial(String orden, String codigo, String nombre) { anotarMaterial(orden, codigo, nombre, null); }

    private void avisoLargo(String s) { android.widget.Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private void anotarMaterial(String orden, String codigo, String nombre, String codMaterial) {
        File dir = new File(carpetaOrdenes, limpiar(orden));
        dir.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(dir, "material.txt"), true)) {
            o.write((formatoLargo(System.currentTimeMillis()) + " | " + nombre + " | " + codigo + (codMaterial != null && !codMaterial.equals(codigo) ? " | " + codMaterial : "") + "\n").getBytes("UTF-8"));
        } catch (Exception e) { aviso("No se pudo apuntar el material"); }
        ultNota = notaAuto(orden);
    }

    // Nombres del material escaneado en la orden, para la casilla «Material» y la foto: «Router WiFi 7 ×2, Deco H2».
    private String notaAuto(String orden) {
        java.util.LinkedHashMap<String, Integer> m = new java.util.LinkedHashMap<>();
        for (String l : leerMaterial(orden)) {
            String[] p = l.split(" \\| ");
            if (p.length < 2) continue;
            String n = p[1].trim();
            if (n.startsWith("RETIRADO") || n.startsWith("(no estaba")) continue;
            Integer c = m.get(n);
            m.put(n, c == null ? 1 : c + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(e.getKey());
            if (e.getValue() > 1) sb.append(" ×").append(e.getValue());
        }
        return sb.toString();
    }

    private ArrayList<String> leerMaterial(String orden) {
        ArrayList<String> r = new ArrayList<>();
        File f = new File(new File(carpetaOrdenes, limpiar(orden)), "material.txt");
        if (!f.exists()) return r;
        try (InputStream in = new java.io.FileInputStream(f)) {
            String txt = new String(leerTodo(in), "UTF-8");
            for (String l : txt.split("\n")) if (!l.trim().isEmpty()) r.add(l.trim());
        } catch (Throwable ignorar) { }
        return r;
    }

    // ---------- Hacer o elegir foto ----------
    
    // V224: pide una ubicación nueva (espera hasta 8 s). Se llama desde un hilo, nunca desde la pantalla.
    @android.annotation.SuppressLint("MissingPermission")
    private android.location.Location ubicacionNueva(final android.location.LocationManager lm) {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null;
        final android.location.Location[] res = {null};
        final java.util.concurrent.CountDownLatch cierre = new java.util.concurrent.CountDownLatch(1);
        final android.location.LocationListener oyente = new android.location.LocationListener() {
            public void onLocationChanged(android.location.Location l) { res[0] = l; cierre.countDown(); }
            public void onStatusChanged(String p, int s, Bundle e) { }
            public void onProviderEnabled(String p) { }
            public void onProviderDisabled(String p) { }
        };
        try {
            runOnUiThread(() -> {
                try {
                    if (lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER))
                        lm.requestSingleUpdate(android.location.LocationManager.NETWORK_PROVIDER, oyente, android.os.Looper.getMainLooper());
                    if (lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER))
                        lm.requestSingleUpdate(android.location.LocationManager.GPS_PROVIDER, oyente, android.os.Looper.getMainLooper());
                } catch (Throwable t) { cierre.countDown(); }
            });
            cierre.await(8, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable ignorar) { }
        try { runOnUiThread(() -> { try { lm.removeUpdates(oyente); } catch (Throwable ignorar) { } }); } catch (Throwable ignorar) { }
        return res[0];
    }

    private String dirPantalla = ""; // V227
    private String obtenerDireccionGpsActual() {
        try {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                return "";
            }
            android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm == null) return "";
            android.location.Location loc = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
            if (loc == null) loc = lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER);
            if (loc == null) loc = ubicacionNueva(lm); // V224: si el móvil no tiene ninguna guardada, se pide una ahora
            if (loc == null) return "";
            android.location.Geocoder geo = new android.location.Geocoder(this, java.util.Locale.getDefault());
            String coord = "📍 " + String.format(java.util.Locale.US, "%.5f, %.5f", loc.getLatitude(), loc.getLongitude());
            try { // V226: si no hay servicio de direcciones, queda al menos la posición
                java.util.List<android.location.Address> dirs = geo.getFromLocation(loc.getLatitude(), loc.getLongitude(), 1);
                if (dirs != null && !dirs.isEmpty()) {
                    android.location.Address a = dirs.get(0);
                    String calle = a.getThoroughfare() != null ? a.getThoroughfare() : "";
                    String num = a.getSubThoroughfare() != null ? " " + a.getSubThoroughfare() : "";
                    String locName = a.getLocality() != null ? ", " + a.getLocality() : "";
                    String res = (calle + num + locName).trim();
                    if (res.isEmpty() && a.getMaxAddressLineIndex() >= 0 && a.getAddressLine(0) != null) res = a.getAddressLine(0).trim();
                    if (!res.isEmpty()) return "📍 " + res;
                }
            } catch (Throwable ignorar) { }
            return coord;
        } catch (Throwable ignored) {}
        return "";
    }

    // ---------- V238: última orden, fotos que faltan, averiados por devolver ----------
    private void guardarUltimaOrden(String orden) {
        try { getSharedPreferences("ordenes", MODE_PRIVATE).edit().putString("ultima_orden", orden.trim().toUpperCase(Locale.ROOT)).apply(); }
        catch (Throwable ignorar) { }
    }

    // Si la casilla del nº de orden está vacía, ofrece la última orden en vez de dar error.
    private void conUltimaOrden(final Consumer<String> seguir) {
        final String ult = getSharedPreferences("ordenes", MODE_PRIVATE).getString("ultima_orden", "");
        if (ult.isEmpty()) { aviso("Escribe primero el nº de orden"); return; }
        new AlertDialog.Builder(this).setTitle("¿Para qué orden es la foto?")
            .setMessage("La casilla del nº de orden está vacía.\n\nÚltima orden que usaste:\n" + ult)
            .setPositiveButton("USAR ESA", (d, w) -> seguir.accept(ult))
            .setNegativeButton("ESCRIBIR OTRA", null).show();
    }

    private int contarFotos(String orden) {
        File[] fs = new File(carpetaOrdenes, orden).listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg"));
        return fs == null ? 0 : fs.length;
    }

    // V245: busca en Descargas (en cualquier subcarpeta) carpetas WK... con fotos y las mete en la app. No borra nada.
    private void buscarCarpetasWk(File dir, int nivel, ArrayList<File> out) {
        if (dir == null || nivel > 5) return;
        File[] hijos = dir.listFiles();
        if (hijos == null) return;
        for (File h : hijos) {
            if (!h.isDirectory()) continue;
            if (h.getName().toUpperCase(Locale.ROOT).startsWith("WK") || h.getName().toUpperCase(Locale.ROOT).startsWith("WO")) out.add(h);
            else buscarCarpetasWk(h, nivel + 1, out);
        }
    }

    private void recuperarFotosDeDescargas() {
        if (!tienePermiso()) return;
        aviso("Buscando fotos en Descargas…");
        hilos.execute(() -> {
            int copiadas = 0, yaEstaban = 0, ordenes = 0, carpetasWk = 0, fotosVistas = 0;
            boolean sinAcceso = false;
            try {
                File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (dl.listFiles() == null) sinAcceso = true;
                ArrayList<File> carpetas = new ArrayList<>();
                buscarCarpetasWk(dl, 0, carpetas);
                for (File c : carpetas) {
                    carpetasWk++;
                    File[] fs = c.listFiles((x, n) -> n.toLowerCase(Locale.ROOT).endsWith(".jpg") || n.toLowerCase(Locale.ROOT).endsWith(".jpeg"));
                    if (fs == null || fs.length == 0) continue;
                    File destino = new File(carpetaOrdenes, limpiar(c.getName()));
                    boolean tocada = false;
                    for (File f : fs) {
                        fotosVistas++;
                        File d = new File(destino, f.getName());
                        if (d.exists() && d.length() == f.length()) { yaEstaban++; continue; }
                        if (d.exists()) d = new File(destino, "rec_" + f.getName());
                        try {
                            copiarArchivo(f, d);
                            d.setLastModified(f.lastModified());
                            guardarEspejo(d);
                            File rb = respaldoDe(d); if (!rb.exists()) copiarArchivo(d, rb);
                            copiadas++; tocada = true;
                        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Recuperar foto", t); }
                    }
                    if (tocada) { ordenes++; guardarConteoFotos(destino.getName()); }
                }
            } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Recuperar de Descargas", t); }
            final String msg;
            if (sinAcceso) msg = "No puedo leer la carpeta Descargas (falta permiso de acceso a todos los archivos)";
            else if (carpetasWk == 0) msg = "No he encontrado ninguna carpeta WK... dentro de Descargas";
            else if (copiadas == 0) msg = "Encontradas " + carpetasWk + " carpetas WK con " + fotosVistas + " fotos: " + yaEstaban + " ya estaban en la app, 0 nuevas";
            else msg = "↩ Recuperadas " + copiadas + (copiadas == 1 ? " foto" : " fotos") + " en " + ordenes + (ordenes == 1 ? " orden" : " órdenes") + ". En Descargas no se ha borrado nada.";
            final boolean huboCopias = copiadas > 0;
            runOnUiThread(() -> { avisoLargo(msg); if (huboCopias) { try { recreate(); } catch (Throwable ignorar) { } } });
        });
    }

    private void guardarConteoFotos(String orden) {
        try { getSharedPreferences("ordenes", MODE_PRIVATE).edit().putInt("fc_" + orden, contarFotos(orden)).apply(); }
        catch (Throwable ignorar) { }
    }

    // Compara las fotos de cada orden con las que había la última vez. Lo borrado con 🗑 no cuenta (se apunta al borrar).
    private void revisarFotosPerdidas() {
        try {
            final android.content.SharedPreferences sp = getSharedPreferences("ordenes", MODE_PRIVATE);
            final StringBuilder perdidas = new StringBuilder();
            int total = 0;
            android.content.SharedPreferences.Editor ed = sp.edit();
            for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                if (!e.getKey().startsWith("fc_") || !(e.getValue() instanceof Integer)) continue;
                String orden = e.getKey().substring(3);
                int antes = (Integer) e.getValue(), ahora = contarFotos(orden);
                if (ahora < antes) {
                    total += antes - ahora;
                    perdidas.append("• ").append(orden).append(": tenía ").append(antes).append(", ahora ").append(ahora).append("\n");
                }
                if (ahora != antes) ed.putInt(e.getKey(), ahora);
            }
            File[] dirs = carpetasOrden();
            if (dirs != null) for (File d : dirs)
                if (d.isDirectory() && !d.getName().startsWith(".") && !sp.contains("fc_" + d.getName()))
                    ed.putInt("fc_" + d.getName(), contarFotos(d.getName()));
            ed.apply();
            if (total > 0) {
                final String msg = perdidas.toString();
                final int tot = total;
                runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("⚠ Faltan " + tot + (tot == 1 ? " foto" : " fotos"))
                    .setMessage("Estas órdenes tenían más fotos la última vez:\n\n" + msg
                        + "\nMira la Papelera de la Galería, la carpeta «KULI Respaldo» o pulsa «Recuperar del NAS» → «Solo lo que falta».")
                    .setPositiveButton("OK", null).show());
            }
        } catch (Throwable t) { android.util.Log.e("KULI_ORDENES", "Revisando fotos", t); }
    }

    private long diasDesdeLinea(String l) {
        try {
            Date d = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).parse(l.substring(0, 16));
            return Math.max(0, (System.currentTimeMillis() - d.getTime()) / 86400000L);
        } catch (Throwable t) { return -1; }
    }

    // {cuántos averiados hay por devolver, días del más antiguo}
    private int[] infoAveriados() {
        int n = 0; long max = 0;
        try {
            File f = new File(raiz, "averiados_devolver.txt");
            if (f.exists()) for (String l : java.nio.file.Files.readAllLines(f.toPath())) {
                if (l.trim().isEmpty()) continue;
                n++;
                long d = diasDesdeLinea(l);
                if (d > max) max = d;
            }
        } catch (Throwable ignorar) { }
        return new int[]{n, (int) max};
    }

    private boolean datosValidos(String orden) {
        if (orden == null || orden.trim().isEmpty()) { aviso("Escribe primero el nº de orden"); return false; }
        if (!tienePermiso()) {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, PERMISO);
            return false;
        }
        return true;
    }

    private void pedirFoto(String orden, String nota) {
        if (orden == null || orden.trim().isEmpty()) { conUltimaOrden(o -> pedirFoto(o, nota)); return; } // V238
        guardarUltimaOrden(orden);
        if (!datosValidos(orden)) return;
        ordenPendiente = orden.trim();
        notaPendiente = nota == null ? "" : nota.trim();
        String nombre = "cam_" + System.currentTimeMillis() + ".jpg";
        File dir = new File(getCacheDir(), "tmp");
        dir.mkdirs();
        rutaTemporal = new File(dir, nombre).getAbsolutePath();
        Uri uri = Uri.parse("content://" + AUTORIDAD + "/tmp/" + nombre);
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
        i.setClipData(ClipData.newRawUri("foto", uri));
        i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (i.resolveActivity(getPackageManager()) == null) { aviso("No encuentro la cámara"); return; }
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, 301);
            aviso("Da permiso a la cámara y vuelve a pulsar");
            return;
        }
        startActivityForResult(i, PIDE_FOTO);
    }

    private void pedirGaleria(String orden, String nota) {
        if (orden == null || orden.trim().isEmpty()) { conUltimaOrden(o -> pedirGaleria(o, nota)); return; } // V238
        guardarUltimaOrden(orden);
        if (!datosValidos(orden)) return;
        ordenPendiente = orden.trim();
        notaPendiente = nota == null ? "" : nota.trim();
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        startActivityForResult(Intent.createChooser(i, "Elige la foto"), PIDE_GALERIA);
    }

    @Override protected void onActivityResult(int cod, int res, Intent datos) {
        super.onActivityResult(cod, res, datos);
        if (cod == PIDE_CLAVE) {
            pidiendoClave = false;
            if (res == RESULT_OK) { desbloqueado = true; ultimaPausa = System.currentTimeMillis(); }
            else finish();
            return;
        }
        if (cod == PIDE_ESCANER) {
            Consumer<String> l = escAlLeer;
            Runnable t = escAlTerminar;
            String raw = datos == null ? null : datos.getStringExtra("raw");
            if (res == RESULT_OK && raw != null && !raw.trim().isEmpty() && l != null) recibirLectura(raw.trim(), l);
            else if (res == RESULT_FIRST_USER && l != null) escanearGoogle(l, t);
            else if (res == 2 && l != null) escribirSerie(l, t); // V223
            else if (t != null) t.run();
            return;
        }
        if (cod == PIDE_PDF) {
            if (res == RESULT_OK && datos != null && datos.getData() != null) importarPdf(datos.getData());
            return;
        }
        if (res != RESULT_OK) return;
        if (cod == PIDE_FOTO && rutaTemporal != null) {
            final File tmp = new File(rutaTemporal);
            if (!tmp.exists() || tmp.length() == 0) { aviso("La cámara no devolvió la foto"); return; }
            guardar(null, tmp, false);
        } else if (cod == PIDE_GALERIA && datos != null && datos.getData() != null) {
            guardar(datos.getData(), null, true);
        }
    }

    private void guardar(final Uri uri, final File archivo, final boolean fechaDeLaFoto) {
        final String orden = ordenPendiente, nota0 = notaPendiente;
        aviso("Guardando…");
        hilos.execute(() -> {
            String nota = nota0;
            if (!fechaDeLaFoto) { // V226: la calle se añade siempre, aunque ya haya material escrito
                String dirGps = obtenerDireccionGpsActual();
            if (dirGps.isEmpty()) dirGps = dirPantalla; // V227
                if (!dirGps.isEmpty()) nota = nota.isEmpty() ? dirGps : nota + "\n" + dirGps;
            }
            String error = null;
            File salida = null;
            long fecha = System.currentTimeMillis();
            try {
                InputStream in = archivo != null ? new java.io.FileInputStream(archivo) : getContentResolver().openInputStream(uri);
                byte[] datos;
                try { datos = leerTodo(in); } finally { in.close(); }
                if (fechaDeLaFoto) fecha = fechaExif(datos, fecha);
                Bitmap original = decodificar(datos, LADO_MAX);
                if (original == null) throw new Exception("No se pudo leer la imagen");
                Bitmap sellada = estampar(original, orden, nota, fecha);
                File dir = new File(carpetaOrdenes, limpiar(orden));
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("No se pudo crear la carpeta");
                String base = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(fecha));
                salida = new File(dir, base + ".jpg");
                int n = 1;
                while (salida.exists()) salida = new File(dir, base + "_" + (n++) + ".jpg");
                try (FileOutputStream o = new FileOutputStream(salida)) { sellada.compress(Bitmap.CompressFormat.JPEG, 82, o); } // V247: calidad 82 (antes 92): fotos más ligeras, los códigos se leen igual
                MediaScannerConnection.scanFile(this, new String[]{salida.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
                try { copiarArchivo(salida, respaldoDe(salida)); } catch (Exception e) { android.util.Log.e("KULI_ORDENES", "Respaldo de la foto", e); }
                guardarEspejo(salida); // V234
                guardarConteoFotos(salida.getParentFile().getName()); // V238
            } catch (Throwable t) {
                error = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            } finally {
                if (archivo != null) archivo.delete();
            }
            if (error == null) subirYa(); // V234
            final String err = error;
            final long fFecha = fecha;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (err != null) { aviso("No se pudo guardar: " + err); return; }
                aviso("✓ Guardada en la orden " + limpiar(orden) + " · " + formatoLargo(fFecha));
                if (ordenAbierta != null) mostrarOrden(ordenAbierta); else mostrarInicio();
            });
        });
    }

    // ---------- Imagen ----------
    private Bitmap estampar(Bitmap src, String orden, String nota, long fecha) {
        Bitmap b = src.copy(Bitmap.Config.ARGB_8888, true);
        if (b == null) return src;
        Canvas c = new Canvas(b);
        float w = b.getWidth();
        float tam = Math.max(22f, w / 26f);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(Color.WHITE);
        t.setTextSize(tam);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        ArrayList<String> lineas = new ArrayList<>();
        lineas.add("ORDEN " + orden);
        lineas.add(formatoLargo(fecha));
        String[] dsel = leerDatos(orden);
        if (!dsel[1].isEmpty()) lineas.add(dsel[1]);
        if (nota != null && !nota.isEmpty()) for (String ln : nota.split("\n")) if (!ln.trim().isEmpty()) lineas.add(ln.trim()); // V226
        float alto = lineas.size() * tam * 1.25f + tam * 0.6f;
        Paint fondo = new Paint();
        fondo.setColor(Color.argb(175, 0, 0, 0));
        c.drawRect(0, b.getHeight() - alto, w, b.getHeight(), fondo);
        float y = b.getHeight() - alto + tam * 1.1f;
        for (String l : lineas) {
            c.drawText(ajustar(l, t, w - tam), tam * 0.5f, y, t);
            y += tam * 1.25f;
        }
        return b;
    }

    private String ajustar(String s, Paint p, float max) {
        while (s.length() > 1 && p.measureText(s) > max) s = s.substring(0, s.length() - 1);
        return s;
    }

    private Bitmap decodificarArchivo(File f, int maxLado) {
        try (InputStream in = new java.io.FileInputStream(f)) { return decodificar(leerTodo(in), maxLado); }
        catch (Throwable t) { return null; }
    }

    private Bitmap decodificar(byte[] datos, int maxLado) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(datos, 0, datos.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int s = 1;
        while (o.outWidth / (s * 2) >= maxLado || o.outHeight / (s * 2) >= maxLado) s *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = s;
        Bitmap b = BitmapFactory.decodeByteArray(datos, 0, datos.length, o);
        if (b == null) return null;
        int giro = 0;
        try {
            ExifInterface ex = new ExifInterface(new ByteArrayInputStream(datos));
            int or = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            if (or == 6) giro = 90; else if (or == 3) giro = 180; else if (or == 8) giro = 270;
        } catch (Exception ignorar) { }
        if (giro != 0) {
            Matrix m = new Matrix();
            m.postRotate(giro);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        }
        return b;
    }

    private long fechaExif(byte[] datos, long porDefecto) {
        try {
            ExifInterface ex = new ExifInterface(new ByteArrayInputStream(datos));
            String d = ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (d == null) d = ex.getAttribute(ExifInterface.TAG_DATETIME);
            if (d != null) {
                Date f = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(d);
                if (f != null) return f.getTime();
            }
        } catch (Exception ignorar) { }
        return porDefecto;
    }

    private byte[] leerTodo(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) != -1) o.write(buf, 0, n);
        return o.toByteArray();
    }

    // ---------- Fechas y nombres ----------
    private String limpiar(String orden) {
        String s = orden.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        return s.isEmpty() ? "SIN_NUMERO" : s;
    }

    // La fecha va en el nombre del archivo (yyyyMMdd_HHmmss)
    private long fechaDeArchivo(File f) {
        try {
            Date d = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(f.getName().substring(0, 15));
            if (d != null) return d.getTime();
        } catch (Exception ignorar) { }
        return f.lastModified();
    }

    private String formatoLargo(long ms) {
        return new SimpleDateFormat("dd/MM/yyyy  HH:mm:ss", new Locale("es", "ES")).format(new Date(ms));
    }

    private String formatoCorto(long ms) {
        return new SimpleDateFormat("dd/MM HH:mm", new Locale("es", "ES")).format(new Date(ms));
    }

    // ---------- Ayudas de pantalla ----------
    private TextView texto(String s, int sp, int color, boolean negrita) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (negrita) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private EditText campo(String pista, int tipo) {
        EditText e = new EditText(this);
        e.setHint(pista);
        e.setInputType(tipo);
        e.setSingleLine(true);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(GRIS);
        e.setBackgroundColor(TARJETA);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        return e;
    }

    private Button boton(String s, boolean principal) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(principal ? Color.rgb(20, 20, 20) : DORADO);
        b.setBackgroundColor(principal ? DORADO : TARJETA);
        return b;
    }

    private LinearLayout.LayoutParams margen(int w, int h, int arriba) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(arriba);
        return p;
    }

    private int dp(int n) { return (int) (n * getResources().getDisplayMetrics().density + 0.5f); }
    private void aviso(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
        if (s.startsWith("Esa ") || s.startsWith("Ese ") || s.startsWith("No ") || s.startsWith("Escanea")) pitar(false);
        else if (s.startsWith("➕") || s.startsWith("✓") || s.startsWith("↩") || s.startsWith("↶")) pitar(true);
    }
}
