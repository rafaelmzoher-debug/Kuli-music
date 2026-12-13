package com.kuli.fotos;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.protocol.commons.EnumWithValue;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2Dialect;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.EnumSet;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

// Motor de copia: busca fotos y vídeos del móvil que aún no están en el NAS y los copia ordenados.
final class CopiaFotos {
    static final String CARPETA = "FOTOS KULI";
    static final String IP_DEFECTO = "192.168.1.46";

    static final class Item {
        Uri uri; String nombre; long tam; long fecha; String origen; String clave; boolean video;
    }
    interface Progreso { void alAvanzar(int hechas, int total, String nombre); }
    static final class Resultado {
        int copiadas, omitidas, fallos;
        boolean abortado;
        int personas, animales, dudosas, descartadas;
        String ultimoError = "";
    }
    private interface Tarea<T> { T ejecutar(DiskShare disco) throws Exception; }

    static String ip(Context c) {
        String ip = c.getSharedPreferences("fotos", Context.MODE_PRIVATE).getString("nas_ip", IP_DEFECTO);
        return (ip == null || ip.trim().isEmpty()) ? IP_DEFECTO : ip.trim();
    }

    // ---- Qué falta por copiar (solo mira el móvil, no el NAS) ----
    static ArrayList<Item> pendientes(Context c) {
        SharedPreferences sp = c.getSharedPreferences("fotos", Context.MODE_PRIVATE);
        Set<String> vistas = sp.getStringSet("copiadas", new HashSet<String>());
        ArrayList<Item> r = new ArrayList<>();
        consultar(c, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, vistas, r, false);
        consultar(c, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, vistas, r, false);
        Collections.sort(r, (a, b) -> Long.compare(b.fecha, a.fecha));
        return r;
    }

    // Todas las fotos y vídeos del móvil (copiados o no)
    static ArrayList<Item> todas(Context c) {
        ArrayList<Item> r = new ArrayList<>();
        consultar(c, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, new HashSet<String>(), r, false);
        consultar(c, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, new HashSet<String>(), r, false);
        return r;
    }

    static void olvidar(Context c) {
        c.getSharedPreferences("fotos", Context.MODE_PRIVATE).edit().remove("copiadas").apply();
    }

    private static void consultar(Context ctx, Uri base, boolean video, Set<String> vistas, List<Item> salida, boolean soloCopiadas) {
        String[] cols = {"_id", "_display_name", "_size", "date_added", "_data", "datetaken"};
        try (Cursor c = ctx.getContentResolver().query(base, cols, null, null, null)) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String nombre = c.getString(1);
                long tam = c.getLong(2);
                long anadida = c.getLong(3) * 1000L;
                String ruta = c.getString(4) == null ? "" : c.getString(4);
                long tomada = c.getLong(5);
                if (nombre == null || tam <= 0) continue;
                String rl = ruta.toLowerCase(Locale.ROOT);
                boolean incWa = ctx.getSharedPreferences("fotos", Context.MODE_PRIVATE).getBoolean("inc_wa", false);
                    if (!incWa && (rl.contains("/whatsapp/") || rl.contains("/telegram/") || rl.contains("/messenger/") || rl.contains("/instagram/") || rl.contains("/download/"))) continue;
                    if (rl.contains("/.trashed") || rl.contains("/.thumbnails") || rl.contains("/.pending")
                    || nombre.startsWith(".")) continue;
                String clave = (video ? "v" : "i") + id + ":" + tam;
                if (vistas.contains(clave) != soloCopiadas) continue;
                Item it = new Item();
                it.uri = android.content.ContentUris.withAppendedId(base, id);
                it.nombre = nombre; it.tam = tam; it.video = video; it.clave = clave;
                it.fecha = tomada > 0 ? tomada : anadida;
                it.origen = origenDe(rl);
                salida.add(it);
            }
        } catch (Exception e) { android.util.Log.e("KULI_FOTOS", "Consulta", e); }
    }

    private static String origenDe(String ruta) {
        if (ruta.contains("whatsapp")) return "WhatsApp";
        if (ruta.contains("telegram")) return "Telegram";
        if (ruta.contains("screenshot") || ruta.contains("captura")) return "Capturas";
        if (ruta.contains("/dcim/camera") || ruta.contains("/camera")) return "Camara";
        if (ruta.contains("instagram")) return "Instagram";
        if (ruta.contains("/download")) return "Descargas";
        return "Otras";
    }

    static void guardar(Context c, List<String> nuevas) {
        if (nuevas.isEmpty()) return;
        SharedPreferences sp = c.getSharedPreferences("fotos", Context.MODE_PRIVATE);
        HashSet<String> todas = new HashSet<>(sp.getStringSet("copiadas", new HashSet<String>()));
        todas.addAll(nuevas);
        sp.edit().putStringSet("copiadas", todas).apply();
    }

    // ---- Copia ----
    static Resultado copiar(final Context ctx, final Progreso p, final AtomicBoolean cancelar) throws Throwable {
        final ArrayList<Item> lista = pendientes(ctx);
        final Resultado r = new Resultado();
        if (lista.isEmpty()) return r;
        return conNas(ctx, disco -> hacer(ctx, disco, lista, p, cancelar, r));
    }

    private static Resultado hacer(Context ctx, DiskShare disco, ArrayList<Item> lista, Progreso p,
                                   AtomicBoolean cancelar, Resultado r) throws Exception {
        r.copiadas = 0; r.omitidas = 0; r.fallos = 0; r.abortado = false;
        HashSet<String> creadas = new HashSet<>();
        ArrayList<String> nuevas = new ArrayList<>();
        if (!disco.folderExists(CARPETA)) disco.mkdir(CARPETA);
        int seguidos = 0;
        try {
            for (int i = 0; i < lista.size(); i++) {
                if (cancelar != null && cancelar.get()) break;
                Item it = lista.get(i);
                if (p != null) p.alAvanzar(i, lista.size(), it.nombre);
                int tipo = clasificarPersonaOAnimal(ctx, it);
                if (tipo == 0) {
                    r.descartadas++;
                    nuevas.add(it.clave);
                    if (nuevas.size() >= 20) { guardar(ctx, nuevas); nuevas.clear(); }
                    continue;
                }
                final String carpeta = tipo == 3 ? CARPETA + "\\Dudosas" : CARPETA;
                try {
                    final boolean[] yaEstaba = new boolean[]{false};
                    conNas(ctx, d -> {
                        asegurar(d, creadas, CARPETA);
                        asegurar(d, creadas, carpeta);
                        yaEstaba[0] = subir(ctx, d, it, carpeta);
                        return null;
                    });
                    if (yaEstaba[0]) {
                        r.omitidas++;
                    } else {
                        r.copiadas++;
                        if (tipo == 1) r.personas++; else if (tipo == 2) r.animales++; else r.dudosas++;
                    }
                    nuevas.add(it.clave);
                    seguidos = 0;
            } catch (Throwable t) {
                Exception e = (t instanceof Exception) ? (Exception) t : new Exception(t);
                    r.fallos++;
                    r.ultimoError = e.getClass().getSimpleName() + ": " + e.getMessage();
                    android.util.Log.e("KULI_FOTOS", "Fallo con " + it.nombre, e);
                    if (++seguidos >= 3) { r.abortado = true; break; }
                }
                if (nuevas.size() >= 20) { guardar(ctx, nuevas); nuevas.clear(); }
            }
        } finally {
            guardar(ctx, nuevas);
        }
        if (p != null) p.alAvanzar(lista.size(), lista.size(), "");
        return r;
    }


    // ---- Subir sin repetidas: nombre = fecha y hora; se compara el contenido ----
    // Devuelve true si esa misma foto ya estaba en el NAS.
    private static boolean subir(Context ctx, DiskShare d, Item it, String carpeta) throws Exception {
        SharedPreferences sp = ctx.getSharedPreferences("fotos", Context.MODE_PRIVATE);
        String huella;
        try (InputStream in = ctx.getContentResolver().openInputStream(it.uri)) {
            huella = huella(in);
        }
        String conocida = sp.getString("h_" + huella, null);
        if (conocida != null && mismoTam(d, conocida, it.tam)) {
            sp.edit().putString("r_" + it.clave, conocida).apply();
            return true;
        }
        // Si ya se copió con la ordenación antigua (carpetas por día), no se duplica
        for (String vieja : new String[]{destinoDe(it), dirPorDia(it) + "\\Mascotas\\" + it.nombre}) {
            if (mismoTam(d, vieja, it.tam) && huella.equals(huellaNas(d, vieja))) {
                anotar(sp, it, huella, vieja);
                return true;
            }
        }
        int punto = it.nombre.lastIndexOf('.');
        String ext = punto >= 0 ? it.nombre.substring(punto).toLowerCase(Locale.ROOT) : (it.video ? ".mp4" : ".jpg");
        String base = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new java.util.Date(it.fecha));
        String destino = carpeta + "\\" + base + ext;
        for (int n = 2; d.fileExists(destino); n++) {
            if (mismoTam(d, destino, it.tam) && huella.equals(huellaNas(d, destino))) {
                anotar(sp, it, huella, destino);
                return true;
            }
            destino = carpeta + "\\" + base + "_" + n + ext;
        }
        try {
            if (copiarUno(ctx, d, it.uri, destino) <= 0) throw new java.io.IOException("archivo vacío");
        } catch (Exception e) {
            try { d.rm(destino); } catch (Exception ignorar) { }
            throw e;
        }
        anotar(sp, it, huella, destino);
        return false;
    }

    private static void anotar(SharedPreferences sp, Item it, String huella, String ruta) {
        sp.edit().putString("h_" + huella, ruta).putString("r_" + it.clave, ruta).apply();
    }

    private static boolean mismoTam(DiskShare d, String ruta, long tam) {
        try {
            return d.fileExists(ruta) && d.getFileInformation(ruta).getStandardInformation().getEndOfFile() == tam;
        } catch (Exception e) { return false; }
    }

    private static String huella(InputStream in) throws Exception {
        if (in == null) throw new java.io.IOException("No se puede leer el archivo");
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        byte[] buf = new byte[131072];
        int n;
        while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        return new java.math.BigInteger(1, md.digest()).toString(16);
    }

    private static String huellaNas(DiskShare d, String ruta) throws Exception {
        try (File f = d.openFile(ruta, EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE));
             InputStream in = f.getInputStream()) {
            return huella(in);
        }
    }

    // ---- Rutas en el NAS ----
    private static String dirAnio(Item it) {
        Calendar cal = new GregorianCalendar();
        cal.setTimeInMillis(it.fecha);
        return CARPETA + "\\" + String.format(Locale.US, "%04d", cal.get(Calendar.YEAR));
    }
    private static String dirMes(Item it) {
        Calendar cal = new GregorianCalendar();
        cal.setTimeInMillis(it.fecha);
        return dirAnio(it) + "\\" + String.format(Locale.US, "%02d", cal.get(Calendar.MONTH) + 1);
    }
    private static String dirOrigen(Item it) { return dirMes(it) + "\\" + it.origen; }
    private static String destinoDe(Item it) { return dirPorDia(it) + "\\" + it.nombre; }

    // ---- Qué hay en el NAS ----
    private static long[] contarDir(DiskShare disco, String ruta) {
        long[] t = new long[2];
        try {
            for (FileIdBothDirectoryInformation f : disco.list(ruta)) {
                String n = f.getFileName();
                if (n.equals(".") || n.equals("..")) continue;
                if (EnumWithValue.EnumUtils.isSet(f.getFileAttributes(), FileAttributes.FILE_ATTRIBUTE_DIRECTORY)) {
                    long[] r = contarDir(disco, ruta + "\\" + n);
                    t[0] += r[0]; t[1] += r[1];
                } else { t[0]++; t[1] += f.getEndOfFile(); }
            }
        } catch (Exception e) { android.util.Log.e("KULI_FOTOS", "Listando " + ruta, e); }
        return t;
    }

    static String resumenNas(final Context ctx) throws Throwable {
        return conNas(ctx, disco -> {
            StringBuilder sb = new StringBuilder("NAS: " + ip(ctx) + "\nCarpeta: Public / " + CARPETA + "\n\n");
            if (!disco.folderExists(CARPETA)) return sb.append("La carpeta NO existe en el NAS.").toString();
            long[] todo = contarDir(disco, CARPETA);
            long archivos = todo[0], bytes = todo[1];
            sb.append("\nTotal: ").append(archivos).append(" archivos (")
              .append(String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)).append(")");
            return sb.toString();
        });
    }

    // ---- Liberar espacio: solo lo que está comprobado en el NAS y tiene más de 'dias' días ----
    static final class Borrables {
        final ArrayList<Item> items = new ArrayList<>();
        long bytes;
        int fotos, videos;
    }

    static Borrables verificadas(final Context ctx, final int dias) throws Throwable {
        SharedPreferences sp = ctx.getSharedPreferences("fotos", Context.MODE_PRIVATE);
        Set<String> vistas = sp.getStringSet("copiadas", new HashSet<String>());
        final ArrayList<Item> todas = new ArrayList<>();
        consultar(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, vistas, todas, true);
        consultar(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, vistas, todas, true);
        final long limite = System.currentTimeMillis() - dias * 24L * 60 * 60 * 1000;
        final ArrayList<Item> viejas = new ArrayList<>();
        for (Item it : todas) if (it.fecha < limite) viejas.add(it);
        final Borrables b = new Borrables();
        if (viejas.isEmpty()) return b;
        return conNas(ctx, disco -> {
            for (Item it : viejas) {
                try {
                    String d = ctx.getSharedPreferences("fotos", Context.MODE_PRIVATE)
                        .getString("r_" + it.clave, destinoDe(it));
                    if (disco.fileExists(d)
                        && disco.getFileInformation(d).getStandardInformation().getEndOfFile() == it.tam) {
                        b.items.add(it); b.bytes += it.tam;
                        if (it.video) b.videos++; else b.fotos++;
                    }
                } catch (Exception e) { android.util.Log.e("KULI_FOTOS", "Comprobando " + it.nombre, e); }
            }
            return b;
        });
    }

    // Devuelve {borradas, fallidas}
    static int[] borrar(Context ctx, List<Item> items) {
        int ok = 0, mal = 0;
        for (Item it : items) {
            try {
                if (ctx.getContentResolver().delete(it.uri, null, null) > 0) ok++; else mal++;
            } catch (Exception e) { mal++; android.util.Log.e("KULI_FOTOS", "Borrando " + it.nombre, e); }
        }
        return new int[]{ok, mal};
    }

    private static void asegurar(DiskShare disco, Set<String> creadas, String ruta) {
        if (creadas.add(ruta) && !disco.folderExists(ruta)) disco.mkdir(ruta);
    }

    private static long copiarUno(Context ctx, DiskShare disco, Uri uri, String ruta) throws Exception {
        long total = 0;
        try (InputStream origen = ctx.getContentResolver().openInputStream(uri)) {
            if (origen == null) throw new java.io.IOException("No se puede leer el archivo");
            try (File destino = disco.openFile(ruta,
                    EnumSet.of(AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE));
                 OutputStream salida = destino.getOutputStream()) {
                byte[] buffer = new byte[131072];
                int leidos;
                while ((leidos = origen.read(buffer)) != -1) {
                    salida.write(buffer, 0, leidos);
                    total += leidos;
                }
                salida.flush();
            }
        }
        return total;
    }

    // Conecta con el NAS probando invitado/anónimo y dos versiones de SMB.
    private static <T> T conNas(Context ctx, Tarea<T> tarea) throws Throwable {
        SmbConfig[] configs = {
            SmbConfig.createDefaultConfig(),
            SmbConfig.builder().withDialects(SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2)
                .withSigningRequired(false).build()
        };
        AuthenticationContext[] cuentas = { AuthenticationContext.guest(), AuthenticationContext.anonymous() };
        Throwable ultimo = null;
        for (SmbConfig cfg : configs) {
            for (AuthenticationContext cuenta : cuentas) {
                try (SMBClient cliente = new SMBClient(cfg);
                     Connection conexion = cliente.connect(ip(ctx))) {
                    Session sesion = conexion.authenticate(cuenta);
                    try (DiskShare disco = (DiskShare) sesion.connectShare("Public")) {
                        return tarea.ejecutar(disco);
                    }
                } catch (Throwable e) {
                    ultimo = e;
                    android.util.Log.e("KULI_FOTOS", "Intento fallido", e);
                }
            }
        }
        throw ultimo != null ? ultimo : new java.io.IOException("Sin conexión con el NAS");
    }

    private static String dirPorDia(Item it) {
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
        long ms = it.fecha > 100000000000L ? it.fecha : it.fecha * 1000L;
        if (ms <= 0) ms = System.currentTimeMillis();
        return CARPETA + "\\" + sdf.format(new java.util.Date(ms));
    }

    private static boolean tienePersonas(Context ctx, android.net.Uri uri) {
        try {
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (java.io.InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                android.graphics.BitmapFactory.decodeStream(is, null, opts);
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return false;
            int scale = 1;
            while (opts.outWidth / scale > 800 || opts.outHeight / scale > 800) scale *= 2;
            android.graphics.BitmapFactory.Options o2 = new android.graphics.BitmapFactory.Options();
            o2.inSampleSize = scale;
            o2.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            android.graphics.Bitmap bmp = null;
            try (java.io.InputStream is2 = ctx.getContentResolver().openInputStream(uri)) {
                bmp = android.graphics.BitmapFactory.decodeStream(is2, null, o2);
            }
            if (bmp == null) return false;
            if ((bmp.getWidth() & 1) == 1) {
                android.graphics.Bitmap even = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth() - 1, bmp.getHeight());
                bmp.recycle();
                bmp = even;
            }
            android.media.FaceDetector fd = new android.media.FaceDetector(bmp.getWidth(), bmp.getHeight(), 3);
            android.media.FaceDetector.Face[] caras = new android.media.FaceDetector.Face[3];
            int n = fd.findFaces(bmp, caras);
            bmp.recycle();
            return n > 0;
        } catch (Throwable t) {
            return false;
        }
    }


    // Devuelve: 0 = nada, 1 = persona, 2 = animal, 3 = dudosa
    static int clasificarPersonaOAnimal(Context ctx, Item it) {
        String s = ((it.nombre != null ? it.nombre : "") + " " + (it.origen != null ? it.origen : "")).toLowerCase(java.util.Locale.US);
        if (s.contains("screenshot") || s.contains("captura") || s.contains("screen_")) {
            return 0;
        }
        if (it.video) {
            android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
            try {
                mmr.setDataSource(ctx, it.uri);
                String durStr = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
                long durUs = (durStr != null ? Long.parseLong(durStr) : 2000L) * 1000L;
                long[] tiempos = new long[]{ durUs / 6, durUs / 2, (durUs * 5) / 6 };
                int res = 0;
                int vistos = 0;
                for (long tUs : tiempos) {
                    android.graphics.Bitmap frame = mmr.getFrameAtTime(tUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (frame != null) {
                        int c = clasificarBitmap(frame);
                        frame.recycle();
                        if (c == 1) return 1;
                        vistos++;
                        if (c == 2) res = 2;
                        else if (c == 3 && res == 0) res = 3;
                    }
                }
                return vistos == 0 ? 3 : res;
            } catch (Throwable e) {
                android.util.Log.e("KULI_FOTOS", "Error video: " + e.getMessage());
                return 3;
            } finally {
                try { mmr.release(); } catch (Throwable ignored) {}
            }
        }
        try {
            if (tienePersonas(ctx, it.uri)) return 1;
        } catch (Throwable ignored) {}
        try {
            com.google.mlkit.vision.common.InputImage img = com.google.mlkit.vision.common.InputImage.fromFilePath(ctx, it.uri);
            return clasificarInputImage(img);
        } catch (Throwable e) {
            android.util.Log.e("KULI_FOTOS", "Error MLKit: " + e.getMessage());
            return 3;
        }
    }

    // V1.9: un solo detector y un solo etiquetador para toda la revisión (crear uno por foto agotaba la memoria)
    private static com.google.mlkit.vision.face.FaceDetector detCaras;
    private static com.google.mlkit.vision.label.ImageLabeler etiqueta;

    private static synchronized com.google.mlkit.vision.face.FaceDetector detectorCaras() {
        if (detCaras == null) detCaras = com.google.mlkit.vision.face.FaceDetection.getClient(
            new com.google.mlkit.vision.face.FaceDetectorOptions.Builder()
                .setPerformanceMode(com.google.mlkit.vision.face.FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setMinFaceSize(0.03f)
                .build());
        return detCaras;
    }

    private static synchronized com.google.mlkit.vision.label.ImageLabeler etiquetador() {
        if (etiqueta == null) etiqueta = com.google.mlkit.vision.label.ImageLabeling.getClient(
            new com.google.mlkit.vision.label.defaults.ImageLabelerOptions.Builder()
                .setConfidenceThreshold(0.50f)
                .build());
        return etiqueta;
    }

    private static int clasificarBitmap(android.graphics.Bitmap bmp) {
        try {
            com.google.mlkit.vision.common.InputImage img = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0);
            return clasificarInputImage(img);
        } catch (Throwable t) {
            return 3;
        }
    }

    private static int clasificarInputImage(com.google.mlkit.vision.common.InputImage img) throws Exception {
        try {
            com.google.mlkit.vision.face.FaceDetector fd = detectorCaras();
            java.util.List<com.google.mlkit.vision.face.Face> faces =
                com.google.android.gms.tasks.Tasks.await(fd.process(img), 8, java.util.concurrent.TimeUnit.SECONDS);
            if (faces != null && !faces.isEmpty()) {
                return 1;
            }
        } catch (Throwable ignored) {}

        com.google.mlkit.vision.label.ImageLabeler labeler = etiquetador();
        java.util.List<com.google.mlkit.vision.label.ImageLabel> labels =
            com.google.android.gms.tasks.Tasks.await(labeler.process(img), 8, java.util.concurrent.TimeUnit.SECONDS);
        boolean persona = false, animal = false, duda = false;
        java.util.List<String> gente = java.util.Arrays.asList("person", "selfie", "baby", "child", "crowd", "smile", "team");
        java.util.List<String> indicios = java.util.Arrays.asList("hand", "hair", "skin", "eyelash", "mouth", "beard", "dude", "lady");
        java.util.List<String> bichos = java.util.Arrays.asList("dog", "cat", "bird", "horse", "pet", "puppy", "kitten", "rabbit", "hamster", "turtle");
        for (com.google.mlkit.vision.label.ImageLabel l : labels) {
            String t = l.getText().toLowerCase(java.util.Locale.US);
            float conf = l.getConfidence();
            if (gente.contains(t)) { if (conf >= 0.70f) persona = true; else duda = true; }
            if (bichos.contains(t)) { if (conf >= 0.75f) animal = true; else duda = true; }
            if (indicios.contains(t)) duda = true;
        }
        if (persona) return 1;
        if (animal) return 2;
        return duda ? 3 : 0;
    }

    private static boolean esFotoRealDeCamara(Context ctx, Item it) {
        String s = ((it.nombre != null ? it.nombre : "") + " " + " " + (it.origen != null ? it.origen : "")).toLowerCase(java.util.Locale.US);
        // Bloquear 100% capturas de pantalla, chats y descargas
        if (s.contains("screenshot") || s.contains("captura") || s.contains("screen_") || s.contains("whatsapp") || s.contains("telegram") || s.contains("download") || s.contains("messenger") || s.contains("instagram")) {
            return false;
        }
        // Aceptar si viene de DCIM/Camera o tiene fabricante/modelo de camara en EXIF (personas, animales y paisajes reales del movil)
        if (s.contains("/dcim/camera") || s.contains("camara") || s.contains("camera")) {
            return true;
        }
        try (java.io.InputStream is = ctx.getContentResolver().openInputStream(it.uri)) {
            if (is == null) return false;
            android.media.ExifInterface exif = new android.media.ExifInterface(is);
            String make = exif.getAttribute(android.media.ExifInterface.TAG_MAKE);
            String model = exif.getAttribute(android.media.ExifInterface.TAG_MODEL);
            return (make != null && !make.trim().isEmpty()) || (model != null && !model.trim().isEmpty());
        } catch (Throwable t) {
            return false;
        }
    }

}
