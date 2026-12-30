package com.ordena.movil;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView salida;

    @Override
    protected void onCreate(Bundle estado) {
        super.onCreate(estado);
        LinearLayout caja = new LinearLayout(this);
        caja.setOrientation(LinearLayout.VERTICAL);
        caja.setPadding(40, 80, 40, 40);

        boton(caja, "1. Dar permiso", this::pedirPermiso);
        boton(caja, "2. Ver que se va a mover", this::vistaPrevia);
        boton(caja, "3. Organizar", this::confirmar);
        boton(caja, "Deshacer", this::deshacer);

        salida = new TextView(this);
        salida.setTextSize(15);
        salida.setText("Ordena los archivos sueltos de Descargas y de la memoria principal.\n"
                + "No toca la camara, WhatsApp ni otras carpetas.");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(salida);
        caja.addView(scroll);
        setContentView(caja);
    }

    private void boton(LinearLayout caja, String texto, Runnable accion) {
        Button b = new Button(this);
        b.setText(texto);
        b.setOnClickListener(v -> accion.run());
        caja.addView(b);
    }

    private boolean hayPermiso() {
        if (Environment.isExternalStorageManager()) return true;
        salida.setText("Primero pulsa '1. Dar permiso'.");
        return false;
    }

    private void pedirPermiso() {
        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName())));
    }

    private static String categoria(String nombre) {
        String ext = nombre.substring(nombre.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        switch (ext) {
            case "jpg": case "jpeg": case "png": case "gif": case "webp": case "heic":
                return "Fotos";
            case "mp4": case "mkv": case "mov": case "avi": case "3gp": case "webm":
                return "Videos";
            case "mp3": case "m4a": case "wav": case "flac": case "ogg": case "opus": case "aac":
                return "Musica";
            case "pdf":
                return "PDF";
            case "doc": case "docx": case "xls": case "xlsx": case "ppt": case "pptx":
            case "txt": case "odt": case "csv": case "epub":
                return "Documentos";
            case "zip": case "rar": case "7z":
                return "Comprimidos";
            case "apk":
                return "APK";
            default:
                return null;
        }
    }

    /** Cada elemento es {origen, destino}. Solo archivos sueltos, sin entrar en subcarpetas. */
    private List<File[]> planear() {
        File raiz = Environment.getExternalStorageDirectory();
        File descargas = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File base = new File(raiz, "Organizado");
        List<File[]> plan = new ArrayList<>();
        List<String> reservados = new ArrayList<>();
        for (File carpeta : new File[]{descargas, raiz}) {
            File[] archivos = carpeta.listFiles();
            if (archivos == null) continue;
            for (File f : archivos) {
                if (!f.isFile() || f.getName().startsWith(".")) continue;
                String cat = categoria(f.getName());
                if (cat == null) continue;
                File destino = libre(new File(base, cat), f.getName(), reservados);
                reservados.add(destino.getAbsolutePath().toLowerCase(Locale.ROOT));
                plan.add(new File[]{f, destino});
            }
        }
        return plan;
    }

    /** Nunca pisa un archivo existente: anade (1), (2)... */
    private static File libre(File carpeta, String nombre, List<String> reservados) {
        File f = new File(carpeta, nombre);
        int punto = nombre.lastIndexOf('.');
        String base = punto > 0 ? nombre.substring(0, punto) : nombre;
        String ext = punto > 0 ? nombre.substring(punto) : "";
        for (int i = 1; f.exists()
                || reservados.contains(f.getAbsolutePath().toLowerCase(Locale.ROOT)); i++) {
            f = new File(carpeta, base + " (" + i + ")" + ext);
        }
        return f;
    }

    private void vistaPrevia() {
        if (!hayPermiso()) return;
        List<File[]> plan = planear();
        StringBuilder s = new StringBuilder(plan.size() + " archivos para mover:\n\n");
        for (File[] p : plan) {
            s.append(p[0].getName()).append("  ->  ").append(p[1].getParentFile().getName()).append('\n');
        }
        salida.setText(s);
    }

    private void confirmar() {
        if (!hayPermiso()) return;
        int n = planear().size();
        new AlertDialog.Builder(this)
                .setMessage("Mover " + n + " archivos a la carpeta Organizado?")
                .setPositiveButton("Mover", (d, w) -> organizar())
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private File registro() {
        return new File(getFilesDir(), "movimientos.txt");
    }

    private void organizar() {
        int bien = 0, mal = 0;
        // El registro se acumula para poder deshacer varias tandas.
        try (FileWriter log = new FileWriter(registro(), true)) {
            for (File[] p : planear()) {
                p[1].getParentFile().mkdirs();
                // Se apunta antes de mover, por si la app se cierra a medias.
                log.write(p[0].getAbsolutePath() + "\t" + p[1].getAbsolutePath() + "\n");
                log.flush();
                if (p[0].renameTo(p[1])) {
                    bien++;
                    avisarGaleria(p[0], p[1]);
                } else {
                    mal++;
                }
            }
        } catch (IOException e) {
            salida.setText("Error: " + e.getMessage());
            return;
        }
        salida.setText("Movidos: " + bien + "\nNo se pudieron mover: " + mal);
    }

    private void deshacer() {
        if (!hayPermiso()) return;
        List<String> lineas = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(registro()))) {
            String l;
            while ((l = r.readLine()) != null) lineas.add(l);
        } catch (IOException e) {
            salida.setText("No hay nada que deshacer.");
            return;
        }
        int bien = 0;
        List<String> pendientes = new ArrayList<>();
        for (int i = lineas.size() - 1; i >= 0; i--) {
            String[] p = lineas.get(i).split("\t");
            if (p.length != 2) continue;
            File original = new File(p[0]);
            File actual = new File(p[1]);
            if (!actual.exists()) continue;
            if (!original.exists() && actual.renameTo(original)) {
                bien++;
                avisarGaleria(original, actual);
            } else {
                pendientes.add(0, lineas.get(i));
            }
        }
        try (FileWriter log = new FileWriter(registro(), false)) {
            for (String l : pendientes) log.write(l + "\n");
        } catch (IOException e) {
            salida.setText("Error: " + e.getMessage());
            return;
        }
        salida.setText("Devueltos a su sitio: " + bien + "\nPendientes: " + pendientes.size());
    }

    private void avisarGaleria(File a, File b) {
        MediaScannerConnection.scanFile(this,
                new String[]{a.getAbsolutePath(), b.getAbsolutePath()}, null, null);
    }
}
