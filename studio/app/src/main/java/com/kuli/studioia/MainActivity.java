package com.kuli.studioia;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {

    // Colors & Theme
    private static final int COLOR_BG = Color.parseColor("#0E0E14");
    private static final int COLOR_CARD = Color.parseColor("#1A1A26");
    private static final int COLOR_INPUT = Color.parseColor("#242438");
    private static final int COLOR_PURPLE = Color.parseColor("#7C4DFF");
    private static final int COLOR_GOLD = Color.parseColor("#FFD700");
    private static final int COLOR_TEXT = Color.parseColor("#FFFFFF");
    private static final int COLOR_TEXT_SEC = Color.parseColor("#9E9EAF");

    private SharedPreferences prefs;
    private TextToSpeech tts;
    private boolean ttsInitialized = false;

    // Root Containers
    private LinearLayout mainRootLayout;
    private FrameLayout contentFrame;
    private LinearLayout bottomNavLayout;

    // Tabs
    private View dashboardView, proyectosView, vocesView, musicaView, ajustesView;
    private int currentTab = 0; // 0: Dashboard, 1: Proyectos, 2: Voces, 3: Musica, 4: Ajustes

    // Active Project in Editor
    private JSONObject activeProject;
    private Map<Integer, Bitmap> sceneBitmaps = new HashMap<>();
    private int currentPickingSceneIndex = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
        prefs = getSharedPreferences("kuli_prefs", MODE_PRIVATE);
        tts = new TextToSpeech(this, this);

        mainRootLayout = new LinearLayout(this);
        mainRootLayout.setOrientation(LinearLayout.VERTICAL);
        mainRootLayout.setBackgroundColor(COLOR_BG);
        mainRootLayout.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Content Frame
        contentFrame = new FrameLayout(this);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f);
        contentFrame.setLayoutParams(contentParams);
        mainRootLayout.addView(contentFrame);

        // Bottom Navigation
        setupBottomNav();
        mainRootLayout.addView(bottomNavLayout);

        setContentView(mainRootLayout);

        // Build views
        dashboardView = buildDashboardView();
        proyectosView = buildProyectosView();
        vocesView = buildVocesView();
        musicaView = buildMusicaView();
        ajustesView = buildAjustesView();

        switchTab(0);
            } catch (Throwable ex) {
            android.widget.TextView tv = new android.widget.TextView(this);
            tv.setTextColor(0xFFFFFFFF);
            tv.setBackgroundColor(0xFF111118);
            tv.setPadding(40,80,40,40);
            tv.setText("Error: " + android.util.Log.getStackTraceString(ex));
            setContentView(tv);
        }
}

    private void switchTab(int tabIndex) {
        currentTab = tabIndex;
        contentFrame.removeAllViews();
        switch (tabIndex) {
            case 0:
                refreshDashboard();
                contentFrame.addView(dashboardView);
                break;
            case 1:
                refreshProyectos();
                contentFrame.addView(proyectosView);
                break;
            case 2:
                contentFrame.addView(vocesView);
                break;
            case 3:
                contentFrame.addView(musicaView);
                break;
            case 4:
                contentFrame.addView(ajustesView);
                break;
        }
        updateBottomNavSelection();
    }

    private GradientDrawable createRoundedDrawable(int bgColor, int radiusDp, int strokeColor, int strokeWidthDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(bgColor);
        float radius = radiusDp * getResources().getDisplayMetrics().density;
        drawable.setCornerRadius(radius);
        if (strokeWidthDp > 0) {
            int strokePx = (int) (strokeWidthDp * getResources().getDisplayMetrics().density);
            drawable.setStroke(strokePx, strokeColor);
        }
        return drawable;
    }

    private void setupBottomNav() {
        bottomNavLayout = new LinearLayout(this);
        bottomNavLayout.setOrientation(LinearLayout.HORIZONTAL);
        bottomNavLayout.setBackground(createRoundedDrawable(COLOR_CARD, 0, COLOR_PURPLE, 1));
        bottomNavLayout.setPadding(0, 12, 0, 12);
        LinearLayout.LayoutParams navParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bottomNavLayout.setLayoutParams(navParams);

        String[] tabNames = {"Dashboard", "Proyectos", "Voces", "Música", "Ajustes"};
        String[] tabIcons = {"📊", "📁", "🎙️", "🎵", "⚙️"};

        for (int i = 0; i < 5; i++) {
            final int index = i;
            LinearLayout tabLayout = new LinearLayout(this);
            tabLayout.setOrientation(LinearLayout.VERTICAL);
            tabLayout.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
            tabLayout.setLayoutParams(tabParams);

            TextView iconTv = new TextView(this);
            iconTv.setText(tabIcons[i]);
            iconTv.setTextSize(20);
            iconTv.setGravity(Gravity.CENTER);
            tabLayout.addView(iconTv);

            TextView labelTv = new TextView(this);
            labelTv.setText(tabNames[i]);
            labelTv.setTextSize(11);
            labelTv.setGravity(Gravity.CENTER);
            labelTv.setTextColor(i == 0 ? COLOR_PURPLE : COLOR_TEXT_SEC);
            labelTv.setTag("nav_label_" + i);
            tabLayout.addView(labelTv);

            tabLayout.setOnClickListener(v -> switchTab(index));
            bottomNavLayout.addView(tabLayout);
        }
    }

    private void updateBottomNavSelection() {
        for (int i = 0; i < 5; i++) {
            TextView label = bottomNavLayout.findViewWithTag("nav_label_" + i);
            if (label != null) {
                label.setTextColor(i == currentTab ? COLOR_PURPLE : COLOR_TEXT_SEC);
            }
        }
    }

    // ==================== DASHBOARD TAB ====================
    private TextView greetingTv;
    private LinearLayout recentProjectsContainer;

    private View buildDashboardView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 40);
        scrollView.addView(root);

        // Header Title & Greeting
        TextView titleTv = new TextView(this);
        titleTv.setText("Kuli Studio IA 🎬");
        titleTv.setTextSize(24);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        root.addView(titleTv);

        greetingTv = new TextView(this);
        updateGreetingText();
        greetingTv.setTextSize(15);
        greetingTv.setTextColor(COLOR_TEXT_SEC);
        LinearLayout.LayoutParams greetParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        greetParams.setMargins(0, 4, 0, 20);
        greetingTv.setLayoutParams(greetParams);
        root.addView(greetingTv);

        // 4 Stats Cards Grid (2x2)
        LinearLayout statsGrid = new LinearLayout(this);
        statsGrid.setOrientation(LinearLayout.VERTICAL);
        root.addView(statsGrid);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row1.addView(createStatCard("Proyectos Pro", "12", COLOR_PURPLE, "⚡ Activo"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        row1.addView(createStatCard("Videos IA HD", "48", COLOR_GOLD, "🔥 Popular"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        statsGrid.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams row2Params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row2Params.setMargins(0, 12, 0, 0);
        row2.setLayoutParams(row2Params);

        row2.addView(createStatCard("Horas Render", "124h", Color.parseColor("#00E676"), "🚀 Rápido"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        row2.addView(createStatCard("Créditos IA", "950", Color.parseColor("#FF4081"), "💎 VIP"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        statsGrid.addView(row2);

        // Quick Creator Section Header
        TextView creatorHeader = new TextView(this);
        creatorHeader.setText("Creación Rápida con IA 🧠");
        creatorHeader.setTextSize(18);
        creatorHeader.setTypeface(null, Typeface.BOLD);
        creatorHeader.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams chParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chParams.setMargins(0, 28, 0, 12);
        creatorHeader.setLayoutParams(chParams);
        root.addView(creatorHeader);

        // 4 Creator Cards
        LinearLayout creatorRow1 = new LinearLayout(this);
        creatorRow1.setOrientation(LinearLayout.HORIZONTAL);
        creatorRow1.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        creatorRow1.addView(createCreatorCard("Desde Guión", "📝", "Escribe o pega texto", () -> openCreationWizard("Guión")), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        creatorRow1.addView(createCreatorCard("Desde Idea", "💡", "Genera prompt IA", () -> openCreationWizard("Idea")), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        root.addView(creatorRow1);

        LinearLayout creatorRow2 = new LinearLayout(this);
        creatorRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cr2Params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cr2Params.setMargins(0, 12, 0, 0);
        creatorRow2.setLayoutParams(cr2Params);

        creatorRow2.addView(createCreatorCard("Desde URL", "🔗", "Extrae de web/artículo", () -> openCreationWizard("URL")), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        creatorRow2.addView(createCreatorCard("Desde Audio", "🎙️", "Voz a video automático", () -> openCreationWizard("Audio")), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        root.addView(creatorRow2);

        // Recent Projects Section Header
        TextView recentHeader = new TextView(this);
        recentHeader.setText("Proyectos Recientes 📁");
        recentHeader.setTextSize(18);
        recentHeader.setTypeface(null, Typeface.BOLD);
        recentHeader.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams rhParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rhParams.setMargins(0, 28, 0, 12);
        recentHeader.setLayoutParams(rhParams);
        root.addView(recentHeader);

        recentProjectsContainer = new LinearLayout(this);
        recentProjectsContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(recentProjectsContainer);

        return scrollView;
    }

    private void updateGreetingText() {
        if (greetingTv != null) {
            String name = prefs.getString("creator_name", "Creador");
            greetingTv.setText("¡Hola, " + name + "! 🎬 Listo para crear videos virales.");
        }
    }

    private View createStatCard(String title, String value, int accentColor, String badgeText) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(createRoundedDrawable(COLOR_CARD, 12, accentColor, 1));
        card.setPadding(16, 14, 16, 14);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(6, 6, 6, 6);
        card.setLayoutParams(params);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextSize(12);
        titleTv.setTextColor(COLOR_TEXT_SEC);
        titleTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        header.addView(titleTv);

        TextView badge = new TextView(this);
        badge.setText(badgeText);
        badge.setTextSize(9);
        badge.setTextColor(accentColor);
        badge.setBackground(createRoundedDrawable(COLOR_INPUT, 4, accentColor, 1));
        badge.setPadding(6, 2, 6, 2);
        header.addView(badge);
        card.addView(header);

        TextView valTv = new TextView(this);
        valTv.setText(value);
        valTv.setTextSize(22);
        valTv.setTypeface(null, Typeface.BOLD);
        valTv.setTextColor(accentColor);
        LinearLayout.LayoutParams vParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vParams.setMargins(0, 4, 0, 0);
        valTv.setLayoutParams(vParams);
        card.addView(valTv);

        return card;
    }

    private View createCreatorCard(String title, String emoji, String subtitle, Runnable onClick) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(createRoundedDrawable(COLOR_CARD, 12, COLOR_PURPLE, 1));
        card.setPadding(16, 16, 16, 16);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(6, 6, 6, 6);
        card.setLayoutParams(params);
        card.setClickable(true);
        card.setOnClickListener(v -> onClick.run());

        TextView emojiTv = new TextView(this);
        emojiTv.setText(emoji);
        emojiTv.setTextSize(24);
        card.addView(emojiTv);

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextSize(15);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams tParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tParams.setMargins(0, 6, 0, 2);
        titleTv.setLayoutParams(tParams);
        card.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText(subtitle);
        subTv.setTextSize(11);
        subTv.setTextColor(COLOR_TEXT_SEC);
        card.addView(subTv);

        return card;
    }

    private void refreshDashboard() {
        updateGreetingText();
        if (recentProjectsContainer == null) return;
        recentProjectsContainer.removeAllViews();

        try {
            String projectsJsonStr = prefs.getString("projects_list", "[]");
            JSONArray array = new JSONArray(projectsJsonStr);
            if (array.length() == 0) {
                TextView emptyTv = new TextView(this);
                emptyTv.setText("No hay proyectos recientes. ¡Crea el primero arriba!");
                emptyTv.setTextColor(COLOR_TEXT_SEC);
                emptyTv.setTextSize(13);
                recentProjectsContainer.addView(emptyTv);
                return;
            }

            int limit = Math.min(array.length(), 3);
            for (int i = array.length() - 1; i >= Math.max(0, array.length() - limit); i--) {
                JSONObject proj = array.getJSONObject(i);
                String name = proj.optString("name", "Proyecto sin título");
                String format = proj.optString("format", "9:16");
                String style = proj.optString("style", "Cinematic");

                LinearLayout itemCard = new LinearLayout(this);
                itemCard.setOrientation(LinearLayout.HORIZONTAL);
                itemCard.setBackground(createRoundedDrawable(COLOR_CARD, 10, COLOR_PURPLE, 1));
                itemCard.setPadding(16, 14, 16, 14);
                LinearLayout.LayoutParams icParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                icParams.setMargins(0, 0, 0, 10);
                itemCard.setLayoutParams(icParams);
                itemCard.setClickable(true);
                itemCard.setOnClickListener(v -> openStudioEditor(proj));

                LinearLayout infoLayout = new LinearLayout(this);
                infoLayout.setOrientation(LinearLayout.VERTICAL);
                infoLayout.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

                TextView nameTv = new TextView(this);
                nameTv.setText(name);
                nameTv.setTextSize(15);
                nameTv.setTypeface(null, Typeface.BOLD);
                nameTv.setTextColor(COLOR_TEXT);
                infoLayout.addView(nameTv);

                TextView metaTv = new TextView(this);
                metaTv.setText("Formato: " + format + " • Estilo: " + style);
                metaTv.setTextSize(12);
                metaTv.setTextColor(COLOR_TEXT_SEC);
                infoLayout.addView(metaTv);

                itemCard.addView(infoLayout);

                TextView arrowTv = new TextView(this);
                arrowTv.setText("▶");
                arrowTv.setTextSize(16);
                arrowTv.setTextColor(COLOR_GOLD);
                arrowTv.setGravity(Gravity.CENTER);
                itemCard.addView(arrowTv);

                recentProjectsContainer.addView(itemCard);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // ==================== CREATION ASSISTANT WIZARD ====================
    private void openCreationWizard(String mode) {
        final AlertDialog.Builder builder = new AlertDialog.Builder(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);
        root.setBackgroundColor(COLOR_BG);

        TextView titleTv = new TextView(this);
        titleTv.setText("Asistente IA: " + mode);
        titleTv.setTextSize(18);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        root.addView(titleTv);

        TextView promptLabel = new TextView(this);
        promptLabel.setText(mode.equals("Guión") ? "Escribe o pega tu guión inicial:" :
                mode.equals("Idea") ? "¿Cuál es tu idea o temática para el video?" :
                mode.equals("URL") ? "Ingresa la URL del artículo o web:" : "Describe tu archivo de audio/podcast:");
        promptLabel.setTextColor(COLOR_TEXT);
        promptLabel.setTextSize(13);
        LinearLayout.LayoutParams plParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plParams.setMargins(0, 16, 0, 6);
        promptLabel.setLayoutParams(plParams);
        root.addView(promptLabel);

        final EditText inputEt = new EditText(this);
        inputEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
        inputEt.setTextColor(COLOR_TEXT);
        inputEt.setHintTextColor(COLOR_TEXT_SEC);
        inputEt.setHint("Ej: El misterio del espacio profundo en 2026...");
        inputEt.setPadding(16, 16, 16, 16);
        inputEt.setMinLines(3);
        root.addView(inputEt);

        // Format selection
        TextView formatLabel = new TextView(this);
        formatLabel.setText("Formato de video:");
        formatLabel.setTextColor(COLOR_TEXT);
        formatLabel.setTextSize(13);
        LinearLayout.LayoutParams flParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flParams.setMargins(0, 16, 0, 6);
        formatLabel.setLayoutParams(flParams);
        root.addView(formatLabel);

        LinearLayout formatRow = new LinearLayout(this);
        formatRow.setOrientation(LinearLayout.HORIZONTAL);
        final Button btn916 = new Button(this);
        btn916.setText("9:16 (Vertical / Reels)");
        btn916.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        btn916.setTextColor(COLOR_TEXT);
        final Button btn169 = new Button(this);
        btn169.setText("16:9 (Horizontal / YT)");
        btn169.setBackground(createRoundedDrawable(COLOR_CARD, 8, COLOR_TEXT_SEC, 1));
        btn169.setTextColor(COLOR_TEXT_SEC);

        final boolean[] isVertical = {true};
        btn916.setOnClickListener(v -> {
            isVertical[0] = true;
            btn916.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
            btn916.setTextColor(COLOR_TEXT);
            btn169.setBackground(createRoundedDrawable(COLOR_CARD, 8, COLOR_TEXT_SEC, 1));
            btn169.setTextColor(COLOR_TEXT_SEC);
        });
        btn169.setOnClickListener(v -> {
            isVertical[0] = false;
            btn169.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
            btn169.setTextColor(COLOR_TEXT);
            btn916.setBackground(createRoundedDrawable(COLOR_CARD, 8, COLOR_TEXT_SEC, 1));
            btn916.setTextColor(COLOR_TEXT_SEC);
        });

        formatRow.addView(btn916, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        formatRow.addView(btn169, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        root.addView(formatRow);

        // Style selection
        TextView styleLabel = new TextView(this);
        styleLabel.setText("Estilo Visual:");
        styleLabel.setTextColor(COLOR_TEXT);
        styleLabel.setTextSize(13);
        LinearLayout.LayoutParams slParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slParams.setMargins(0, 16, 0, 6);
        styleLabel.setLayoutParams(slParams);
        root.addView(styleLabel);

        final EditText styleEt = new EditText(this);
        styleEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
        styleEt.setTextColor(COLOR_TEXT);
        styleEt.setText("Cinematic, Cyberpunk Neon, 8K Resolution");
        styleEt.setPadding(16, 12, 16, 12);
        root.addView(styleEt);

        builder.setView(root);
        builder.setPositiveButton("Crear y Abrir Estudio 🎬", (dialog, which) -> {
            String textContent = inputEt.getText().toString().trim();
            if (textContent.isEmpty()) {
                textContent = "Proyecto creado desde " + mode;
            }
            String formatStr = isVertical[0] ? "9:16" : "16:9";
            String styleStr = styleEt.getText().toString().trim();

            createNewProjectAndOpen(mode + " - " + (textContent.length() > 15 ? textContent.substring(0, 15) + "..." : textContent),
                    textContent, formatStr, styleStr);
        });
        builder.setNegativeButton("Cancelar", null);
        builder.show();
    }

    private void createNewProjectAndOpen(String title, String initialContent, String format, String style) {
        try {
            JSONObject proj = new JSONObject();
            proj.put("id", System.currentTimeMillis());
            proj.put("name", title);
            proj.put("content", initialContent);
            proj.put("format", format);
            proj.put("style", style);
            
            JSONArray initialScenes = new JSONArray();
            initialScenes.put("Escena 1: " + initialContent);
            proj.put("scenes", initialScenes);

            String listStr = prefs.getString("projects_list", "[]");
            JSONArray array = new JSONArray(listStr);
            array.put(proj);
            prefs.edit().putString("projects_list", array.toString()).apply();

            sceneBitmaps.clear();
            openStudioEditor(proj);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // ==================== PROYECTOS TAB ====================
    private LinearLayout proyectosListContainer;

    private View buildProyectosView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 40);
        scrollView.addView(root);

        TextView titleTv = new TextView(this);
        titleTv.setText("Mis Proyectos 📁");
        titleTv.setTextSize(24);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        root.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText("Gestiona y edita todos tus videos generados por IA");
        subTv.setTextSize(14);
        subTv.setTextColor(COLOR_TEXT_SEC);
        LinearLayout.LayoutParams sParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sParams.setMargins(0, 4, 0, 20);
        subTv.setLayoutParams(sParams);
        root.addView(subTv);

        Button newProjBtn = new Button(this);
        newProjBtn.setText("+ Nuevo Proyecto 🚀");
        newProjBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        newProjBtn.setTextColor(COLOR_TEXT);
        newProjBtn.setOnClickListener(v -> openCreationWizard("Proyecto Libre"));
        root.addView(newProjBtn);

        proyectosListContainer = new LinearLayout(this);
        proyectosListContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams plParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plParams.setMargins(0, 20, 0, 0);
        proyectosListContainer.setLayoutParams(plParams);
        root.addView(proyectosListContainer);

        return scrollView;
    }

    private void refreshProyectos() {
        if (proyectosListContainer == null) return;
        proyectosListContainer.removeAllViews();

        try {
            String listStr = prefs.getString("projects_list", "[]");
            JSONArray array = new JSONArray(listStr);
            if (array.length() == 0) {
                TextView emptyTv = new TextView(this);
                emptyTv.setText("No hay proyectos guardados.");
                emptyTv.setTextColor(COLOR_TEXT_SEC);
                emptyTv.setTextSize(14);
                proyectosListContainer.addView(emptyTv);
                return;
            }

            for (int i = array.length() - 1; i >= 0; i--) {
                final JSONObject proj = array.getJSONObject(i);
                String name = proj.optString("name", "Sin nombre");
                String format = proj.optString("format", "9:16");
                String style = proj.optString("style", "Cinematic");

                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(createRoundedDrawable(COLOR_CARD, 12, COLOR_PURPLE, 1));
                card.setPadding(16, 16, 16, 16);
                LinearLayout.LayoutParams cParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cParams.setMargins(0, 0, 0, 14);
                card.setLayoutParams(cParams);

                LinearLayout headerRow = new LinearLayout(this);
                headerRow.setOrientation(LinearLayout.HORIZONTAL);

                TextView nameTv = new TextView(this);
                nameTv.setText(name);
                nameTv.setTextSize(16);
                nameTv.setTypeface(null, Typeface.BOLD);
                nameTv.setTextColor(COLOR_TEXT);
                nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                headerRow.addView(nameTv);

                TextView badgeTv = new TextView(this);
                badgeTv.setText("🎬 HD");
                badgeTv.setTextSize(10);
                badgeTv.setTextColor(COLOR_GOLD);
                badgeTv.setBackground(createRoundedDrawable(COLOR_INPUT, 4, COLOR_GOLD, 1));
                badgeTv.setPadding(8, 2, 8, 2);
                headerRow.addView(badgeTv);
                card.addView(headerRow);

                TextView metaTv = new TextView(this);
                metaTv.setText("Formato: " + format + " | Estilo: " + style);
                metaTv.setTextSize(12);
                metaTv.setTextColor(COLOR_TEXT_SEC);
                LinearLayout.LayoutParams mParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mParams.setMargins(0, 4, 0, 12);
                metaTv.setLayoutParams(mParams);
                card.addView(metaTv);

                LinearLayout btnRow = new LinearLayout(this);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);

                Button editBtn = new Button(this);
                editBtn.setText("Abrir Estudio 🎬");
                editBtn.setTextSize(12);
                editBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 6, 0, 0));
                editBtn.setTextColor(COLOR_TEXT);
                editBtn.setOnClickListener(v -> {
                    sceneBitmaps.clear();
                    openStudioEditor(proj);
                });

                Button deleteBtn = new Button(this);
                deleteBtn.setText("Eliminar 🗑️");
                deleteBtn.setTextSize(12);
                deleteBtn.setBackground(createRoundedDrawable(COLOR_INPUT, 6, Color.parseColor("#FF5252"), 1));
                deleteBtn.setTextColor(Color.parseColor("#FF5252"));
                deleteBtn.setOnClickListener(v -> deleteProject(proj.optLong("id")));

                btnRow.addView(editBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                btnRow.addView(deleteBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                card.addView(btnRow);

                proyectosListContainer.addView(card);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void deleteProject(long id) {
        try {
            String listStr = prefs.getString("projects_list", "[]");
            JSONArray array = new JSONArray(listStr);
            JSONArray newArray = new JSONArray();
            for (int i = 0; i < array.length(); i++) {
                JSONObject p = array.getJSONObject(i);
                if (p.optLong("id") != id) {
                    newArray.put(p);
                }
            }
            prefs.edit().putString("projects_list", newArray.toString()).apply();
            refreshProyectos();
            Toast.makeText(this, "Proyecto eliminado", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // ==================== VOCES TAB ====================
    private EditText voiceTextEt;

    private View buildVocesView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 40);
        scrollView.addView(root);

        TextView titleTv = new TextView(this);
        titleTv.setText("Voces e IA Neuronal 🎙️");
        titleTv.setTextSize(24);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        root.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText("Prueba voces neuronales TextToSpeech en español con IA");
        subTv.setTextSize(14);
        subTv.setTextColor(COLOR_TEXT_SEC);
        LinearLayout.LayoutParams sParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sParams.setMargins(0, 4, 0, 20);
        subTv.setLayoutParams(sParams);
        root.addView(subTv);

        voiceTextEt = new EditText(this);
        voiceTextEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
        voiceTextEt.setTextColor(COLOR_TEXT);
        voiceTextEt.setHint("Escribe algo para probar la voz neuronal de Kuli Studio...");
        voiceTextEt.setHintTextColor(COLOR_TEXT_SEC);
        voiceTextEt.setPadding(16, 16, 16, 16);
        voiceTextEt.setMinLines(4);
        root.addView(voiceTextEt);

        Button speakBtn = new Button(this);
        speakBtn.setText("🔊 Probar Voz con IA");
        speakBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        speakBtn.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams sbParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbParams.setMargins(0, 16, 0, 0);
        speakBtn.setLayoutParams(sbParams);
        speakBtn.setOnClickListener(v -> {
            String txt = voiceTextEt.getText().toString().trim();
            if (txt.isEmpty()) txt = "Bienvenidos a Kuli Studio IA, el estudio definitivo de creación.";
            speakText(txt);
        });
        root.addView(speakBtn);

        return scrollView;
    }

    private void speakText(String text) {
        if (ttsInitialized && tts != null) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, null);
            Toast.makeText(this, "Reproduciendo voz...", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "Motor de voz inicializándose...", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            int result = tts.setLanguage(new Locale("es", "ES"));
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                ttsInitialized = true;
            }
        }
    }

    // ==================== MUSICA TAB ====================
    private View buildMusicaView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 40);
        scrollView.addView(root);

        TextView titleTv = new TextView(this);
        titleTv.setText("Música y Soundtracks 🎵");
        titleTv.setTextSize(24);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        root.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText("Selecciona bandas sonoras adaptadas a tu video");
        subTv.setTextSize(14);
        subTv.setTextColor(COLOR_TEXT_SEC);
        LinearLayout.LayoutParams sParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sParams.setMargins(0, 4, 0, 20);
        subTv.setLayoutParams(sParams);
        root.addView(subTv);

        String[] tracks = {
                "Cinematic Epic Trailer (Orquestal)",
                "Cyberpunk Synthwave 2077 (Electrónica)",
                "Lo-Fi Chill Beats (Relajante)",
                "Tech Corporate Ambient (Inspirador)",
                "Dark Mystery Suspense (Tension)"
        };

        for (String track : tracks) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setBackground(createRoundedDrawable(COLOR_CARD, 10, COLOR_PURPLE, 1));
            card.setPadding(16, 16, 16, 16);
            LinearLayout.LayoutParams cParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cParams.setMargins(0, 0, 0, 12);
            card.setLayoutParams(cParams);

            TextView trackTv = new TextView(this);
            trackTv.setText(track);
            trackTv.setTextColor(COLOR_TEXT);
            trackTv.setTextSize(14);
            trackTv.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
            card.addView(trackTv);

            Button useBtn = new Button(this);
            useBtn.setText("Usar 🎵");
            useBtn.setTextSize(11);
            useBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 6, 0, 0));
            useBtn.setTextColor(COLOR_TEXT);
            useBtn.setOnClickListener(v -> Toast.makeText(this, "Soundtrack seleccionado: " + track, Toast.LENGTH_SHORT).show());
            card.addView(useBtn);

            root.addView(card);
        }

        return scrollView;
    }

    // ==================== AJUSTES TAB ====================
    private EditText nameEt, apiKeyEt;

    private View buildAjustesView() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 40);
        scrollView.addView(root);

        TextView titleTv = new TextView(this);
        titleTv.setText("Ajustes de Kuli Studio ⚙️");
        titleTv.setTextSize(24);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        root.addView(titleTv);

        TextView subTv = new TextView(this);
        subTv.setText("Configura tu perfil de creador y credenciales de IA");
        subTv.setTextSize(14);
        subTv.setTextColor(COLOR_TEXT_SEC);
        LinearLayout.LayoutParams sParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sParams.setMargins(0, 4, 0, 20);
        subTv.setLayoutParams(sParams);
        root.addView(subTv);

        TextView nameLbl = new TextView(this);
        nameLbl.setText("Nombre del Creador:");
        nameLbl.setTextColor(COLOR_TEXT);
        nameLbl.setTextSize(13);
        root.addView(nameLbl);

        nameEt = new EditText(this);
        nameEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
        nameEt.setTextColor(COLOR_TEXT);
        nameEt.setHint("Tu nombre");
        nameEt.setText(prefs.getString("creator_name", "Creador"));
        nameEt.setPadding(16, 14, 16, 14);
        LinearLayout.LayoutParams nParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nParams.setMargins(0, 6, 0, 16);
        nameEt.setLayoutParams(nParams);
        root.addView(nameEt);

        TextView keyLbl = new TextView(this);
        keyLbl.setText("API Key de Gemini (Google AI Studio):");
        keyLbl.setTextColor(COLOR_TEXT);
        keyLbl.setTextSize(13);
        root.addView(keyLbl);

        apiKeyEt = new EditText(this);
        apiKeyEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
        apiKeyEt.setTextColor(COLOR_TEXT);
        apiKeyEt.setHint("AIzaSy...");
        apiKeyEt.setText(prefs.getString("gemini_api_key", ""));
        apiKeyEt.setPadding(16, 14, 16, 14);
        LinearLayout.LayoutParams kParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        kParams.setMargins(0, 6, 0, 20);
        apiKeyEt.setLayoutParams(kParams);
        root.addView(apiKeyEt);

        Button saveBtn = new Button(this);
        saveBtn.setText("Guardar Ajustes 💾");
        saveBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        saveBtn.setTextColor(COLOR_TEXT);
        saveBtn.setOnClickListener(v -> {
            prefs.edit()
                    .putString("creator_name", nameEt.getText().toString().trim())
                    .putString("gemini_api_key", apiKeyEt.getText().toString().trim())
                    .apply();
            Toast.makeText(this, "¡Ajustes guardados correctamente!", Toast.LENGTH_SHORT).show();
            updateGreetingText();
        });
        root.addView(saveBtn);

        return scrollView;
    }

    // ==================== ESTUDIO EDITOR ====================
    private JSONObject currentEditingProject;
    private EditText scriptEditorEt;
    private LinearLayout scenesContainer;

    private void openStudioEditor(JSONObject project) {
        currentEditingProject = project;
        contentFrame.removeAllViews();

        ScrollView scrollView = new ScrollView(this);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(20, 20, 20, 40);
        scrollView.addView(root);

        // Top bar in editor
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button backBtn = new Button(this);
        backBtn.setText("← Volver");
        backBtn.setTextSize(12);
        backBtn.setBackground(createRoundedDrawable(COLOR_CARD, 6, COLOR_TEXT_SEC, 1));
        backBtn.setTextColor(COLOR_TEXT);
        backBtn.setOnClickListener(v -> switchTab(1));
        topBar.addView(backBtn);

        TextView titleTv = new TextView(this);
        titleTv.setText("Estudio Editor 🎬");
        titleTv.setTextSize(18);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_GOLD);
        titleTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        titleTv.setLayoutParams(tParams);
        topBar.addView(titleTv);

        Button saveProjBtn = new Button(this);
        saveProjBtn.setText("Guardar");
        saveProjBtn.setTextSize(12);
        saveProjBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 6, 0, 0));
        saveProjBtn.setTextColor(COLOR_TEXT);
        saveProjBtn.setOnClickListener(v -> saveCurrentProjectData());
        topBar.addView(saveProjBtn);

        root.addView(topBar);

        // Project Title
        TextView projNameTv = new TextView(this);
        projNameTv.setText(project.optString("name", "Proyecto"));
        projNameTv.setTextSize(16);
        projNameTv.setTypeface(null, Typeface.BOLD);
        projNameTv.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams pnParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pnParams.setMargins(0, 12, 0, 16);
        projNameTv.setLayoutParams(pnParams);
        root.addView(projNameTv);

        // --- SECTION 1: GUION ---
        TextView guionHeader = new TextView(this);
        guionHeader.setText("1. Guión (API Gemini o Local)");
        guionHeader.setTextColor(COLOR_GOLD);
        guionHeader.setTypeface(null, Typeface.BOLD);
        root.addView(guionHeader);

        scriptEditorEt = new EditText(this);
        scriptEditorEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
        scriptEditorEt.setTextColor(COLOR_TEXT);
        scriptEditorEt.setText(project.optString("content", ""));
        scriptEditorEt.setPadding(14, 14, 14, 14);
        scriptEditorEt.setMinLines(4);
        LinearLayout.LayoutParams seParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        seParams.setMargins(0, 6, 0, 10);
        scriptEditorEt.setLayoutParams(seParams);
        root.addView(scriptEditorEt);

        Button geminiGenBtn = new Button(this);
        geminiGenBtn.setText("✨ Mejorar / Generar Guión con Gemini API");
        geminiGenBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        geminiGenBtn.setTextColor(COLOR_TEXT);
        geminiGenBtn.setOnClickListener(v -> callGeminiApiForScript());
        root.addView(geminiGenBtn);

        // --- SECTION 2: ESCENAS, FOTOS & POLLINATIONS.AI ---
        TextView scenesHeader = new TextView(this);
        scenesHeader.setText("2. Escenas, Fotos de Galería e IA");
        scenesHeader.setTextColor(COLOR_GOLD);
        scenesHeader.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams shParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shParams.setMargins(0, 24, 0, 8);
        scenesHeader.setLayoutParams(shParams);
        root.addView(scenesHeader);

        // Scene Action Row: AI Generator & Add Scene with Photo
        LinearLayout sceneActionRow = new LinearLayout(this);
        sceneActionRow.setOrientation(LinearLayout.HORIZONTAL);

        Button addSceneAiBtn = new Button(this);
        addSceneAiBtn.setText("✨ Generar con IA");
        addSceneAiBtn.setTextSize(12);
        addSceneAiBtn.setBackground(createRoundedDrawable(COLOR_CARD, 8, COLOR_PURPLE, 1));
        addSceneAiBtn.setTextColor(COLOR_TEXT);
        addSceneAiBtn.setOnClickListener(v -> generateScenesAndImages());

        Button addScenePhotoBtn = new Button(this);
        addScenePhotoBtn.setText("+ Añadir Escena con Foto 🖼️");
        addScenePhotoBtn.setTextSize(12);
        addScenePhotoBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        addScenePhotoBtn.setTextColor(COLOR_TEXT);
        addScenePhotoBtn.setOnClickListener(v -> {
            try {
                JSONArray scenes = currentEditingProject.optJSONArray("scenes");
                if (scenes == null) scenes = new JSONArray();
                int newIdx = scenes.length();
                scenes.put("Escena " + (newIdx + 1) + ": Nueva escena con foto personalizada");
                currentEditingProject.put("scenes", scenes);
                renderScenesInEditor();

                currentPickingSceneIndex = newIdx;
                Intent intent = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                startActivityForResult(intent, 2000 + newIdx);
            } catch (Exception e) {
                e.printStackTrace();
            }
        });

        sceneActionRow.addView(addSceneAiBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        sceneActionRow.addView(addScenePhotoBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        root.addView(sceneActionRow);

        scenesContainer = new LinearLayout(this);
        scenesContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams scParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scParams.setMargins(0, 12, 0, 0);
        scenesContainer.setLayoutParams(scParams);
        root.addView(scenesContainer);

        // Load existing scenes if any
        renderScenesInEditor();

        // --- SECTION 3: VOZ & RENDER MP4 ---
        TextView extraHeader = new TextView(this);
        extraHeader.setText("3. Voz TTS, Subtítulos y Exportación MP4 Real");
        extraHeader.setTextColor(COLOR_GOLD);
        extraHeader.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams ehParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ehParams.setMargins(0, 24, 0, 8);
        extraHeader.setLayoutParams(ehParams);
        root.addView(extraHeader);

        Button speakScriptBtn = new Button(this);
        speakScriptBtn.setText("🎙️ Leer Guión completo con Voz TTS");
        speakScriptBtn.setBackground(createRoundedDrawable(COLOR_CARD, 8, COLOR_PURPLE, 1));
        speakScriptBtn.setTextColor(COLOR_TEXT);
        speakScriptBtn.setOnClickListener(v -> speakText(scriptEditorEt.getText().toString()));
        root.addView(speakScriptBtn);

        Button exportVideoBtn = new Button(this);
        exportVideoBtn.setText("🚀 Renderizar Video MP4 Real (MediaCodec)");
        exportVideoBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        exportVideoBtn.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams evParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        evParams.setMargins(0, 12, 0, 0);
        exportVideoBtn.setLayoutParams(evParams);
        exportVideoBtn.setOnClickListener(v -> exportFinalVideoMp4());
        root.addView(exportVideoBtn);

        contentFrame.addView(scrollView);
    }

    private void saveCurrentProjectData() {
        try {
            if (currentEditingProject == null) return;
            currentEditingProject.put("content", scriptEditorEt.getText().toString());

            String listStr = prefs.getString("projects_list", "[]");
            JSONArray array = new JSONArray(listStr);
            JSONArray newArray = new JSONArray();
            long id = currentEditingProject.optLong("id");
            for (int i = 0; i < array.length(); i++) {
                JSONObject p = array.getJSONObject(i);
                if (p.optLong("id") == id) {
                    newArray.put(currentEditingProject);
                } else {
                    newArray.put(p);
                }
            }
            prefs.edit().putString("projects_list", newArray.toString()).apply();
            Toast.makeText(this, "Proyecto guardado", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void callGeminiApiForScript() {
        String apiKey = prefs.getString("gemini_api_key", "");
        if (apiKey.isEmpty()) {
            String current = scriptEditorEt.getText().toString();
            String improved = current + "\n\n[IA Gemini - Respaldo Local]: Escena amplificada con narrativa cinematográfica de alta retención, efectos visuales dinámicos y llamada a la acción impactante.";
            scriptEditorEt.setText(improved);
            Toast.makeText(this, "Guión mejorado con IA Local (Sin API Key configurada)", Toast.LENGTH_LONG).show();
            return;
        }

        final ProgressDialog pd = ProgressDialog.show(this, "Generando con Gemini", "Contactando con Google AI Studio...", true);
        final String prompt = scriptEditorEt.getText().toString();

        new AsyncTask<Void, Void, String>() {
            @Override
            protected String doInBackground(Void... voids) {
                try {
                    URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-flash:generateContent?key=" + apiKey);
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setDoOutput(true);

                    JSONObject body = new JSONObject();
                    JSONArray contents = new JSONArray();
                    JSONObject part = new JSONObject();
                    part.put("text", "Mejora y expande este guión para video corto de alta retención: " + prompt);
                    contents.put(new JSONObject().put("parts", new JSONArray().put(part)));
                    body.put("contents", contents);

                    OutputStream os = conn.getOutputStream();
                    os.write(body.toString().getBytes("UTF-8"));
                    os.close();

                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();

                    JSONObject resp = new JSONObject(sb.toString());
                    return resp.getJSONArray("candidates")
                            .getJSONObject(0)
                            .getJSONObject("content")
                            .getJSONArray("parts")
                            .getJSONObject(0)
                            .getString("text");
                } catch (Exception e) {
                    e.printStackTrace();
                    return null;
                }
            }

            @Override
            protected void onPostExecute(String result) {
                pd.dismiss();
                if (result != null && !result.isEmpty()) {
                    scriptEditorEt.setText(result);
                    Toast.makeText(MainActivity.this, "¡Guión generado con Gemini API!", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "Error al conectar con Gemini. Verifique su API Key.", Toast.LENGTH_LONG).show();
                }
            }
        }.execute();
    }

    private void generateScenesAndImages() {
        try {
            JSONArray scenes = new JSONArray();
            scenes.put("Escena 1: Introducción impactante con plano cinematográfico, " + currentEditingProject.optString("style"));
            scenes.put("Escena 2: Desarrollo de la trama principal con iluminación dramática y detalles 8K");
            scenes.put("Escena 3: Clímax visual y cierre épico con llamada a la acción");
            currentEditingProject.put("scenes", scenes);
            sceneBitmaps.clear();
            renderScenesInEditor();
            Toast.makeText(this, "¡Escenas visuales generadas!", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void renderScenesInEditor() {
        if (scenesContainer == null || currentEditingProject == null) return;
        scenesContainer.removeAllViews();

        try {
            JSONArray scenes = currentEditingProject.optJSONArray("scenes");
            if (scenes == null) return;

            String style = currentEditingProject.optString("style", "Cinematic");

            for (int i = 0; i < scenes.length(); i++) {
                final int sceneIndex = i;
                final String sceneText = scenes.getString(i);

                LinearLayout sceneCard = new LinearLayout(this);
                sceneCard.setOrientation(LinearLayout.VERTICAL);
                sceneCard.setBackground(createRoundedDrawable(COLOR_CARD, 12, COLOR_PURPLE, 2));
                sceneCard.setPadding(16, 16, 16, 16);
                LinearLayout.LayoutParams scParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                scParams.setMargins(0, 0, 0, 16);
                sceneCard.setLayoutParams(scParams);

                // Header row with title and badge
                LinearLayout headerRow = new LinearLayout(this);
                headerRow.setOrientation(LinearLayout.HORIZONTAL);
                headerRow.setGravity(Gravity.CENTER_VERTICAL);

                TextView sceneNumTv = new TextView(this);
                sceneNumTv.setText("🎬 Escena " + (i + 1));
                sceneNumTv.setTextSize(15);
                sceneNumTv.setTypeface(null, Typeface.BOLD);
                sceneNumTv.setTextColor(COLOR_GOLD);
                sceneNumTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                headerRow.addView(sceneNumTv);

                boolean hasCustom = sceneBitmaps.containsKey(sceneIndex);
                TextView badgeTv = new TextView(this);
                badgeTv.setText(hasCustom ? "🖼️ Foto Personalizada" : "✨ IA Pollinations");
                badgeTv.setTextSize(10);
                badgeTv.setTextColor(hasCustom ? COLOR_PURPLE : Color.parseColor("#00E676"));
                badgeTv.setBackground(createRoundedDrawable(COLOR_INPUT, 6, hasCustom ? COLOR_PURPLE : Color.parseColor("#00E676"), 1));
                badgeTv.setPadding(8, 2, 8, 2);
                headerRow.addView(badgeTv);
                sceneCard.addView(headerRow);

                // EditText for scene text
                final EditText sceneEt = new EditText(this);
                sceneEt.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
                sceneEt.setTextColor(COLOR_TEXT);
                sceneEt.setText(sceneText);
                sceneEt.setTextSize(13);
                sceneEt.setPadding(12, 12, 12, 12);
                LinearLayout.LayoutParams seParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                seParams.setMargins(0, 10, 0, 10);
                sceneEt.setLayoutParams(seParams);
                sceneCard.addView(sceneEt);

                // Live subtitle preview box
                LinearLayout previewBox = new LinearLayout(this);
                previewBox.setOrientation(LinearLayout.VERTICAL);
                previewBox.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_GOLD, 1));
                previewBox.setPadding(10, 8, 10, 8);
                LinearLayout.LayoutParams pbParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pbParams.setMargins(0, 0, 0, 10);
                previewBox.setLayoutParams(pbParams);

                TextView previewLabel = new TextView(this);
                previewLabel.setText("💬 Vista previa de subtítulo en vivo:");
                previewLabel.setTextSize(10);
                previewLabel.setTextColor(COLOR_TEXT_SEC);
                previewBox.addView(previewLabel);

                final TextView previewTv = new TextView(this);
                previewTv.setText(sceneText);
                previewTv.setTextSize(12);
                previewTv.setTypeface(null, Typeface.BOLD);
                previewTv.setTextColor(COLOR_TEXT);
                previewBox.addView(previewTv);
                sceneCard.addView(previewBox);

                // TextWatcher for live preview update
                sceneEt.addTextChangedListener(new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        previewTv.setText(s.toString());
                        try {
                            JSONArray scs = currentEditingProject.optJSONArray("scenes");
                            if (scs != null && sceneIndex < scs.length()) {
                                scs.put(sceneIndex, s.toString());
                            }
                        } catch (Exception e) {}
                    }
                    @Override
                    public void afterTextChanged(android.text.Editable s) {}
                });

                // ImageView for photo preview
                final ImageView imgView = new ImageView(this);
                LinearLayout.LayoutParams imgParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 350);
                imgParams.setMargins(0, 0, 0, 10);
                imgView.setLayoutParams(imgParams);
                imgView.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_PURPLE, 1));
                imgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                sceneCard.addView(imgView);

                if (hasCustom) {
                    imgView.setImageBitmap(sceneBitmaps.get(sceneIndex));
                } else {
                    String promptQuery = URLEncoder.encode(sceneText + ", " + style, "UTF-8");
                    String imageUrl = "https://image.pollinations.ai/prompt/" + promptQuery + "?width=720&height=1280&nologo=true";

                    new AsyncTask<Void, Void, Bitmap>() {
                        @Override
                        protected Bitmap doInBackground(Void... voids) {
                            try {
                                URL url = new URL(imageUrl);
                                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                                conn.setDoInput(true);
                                conn.connect();
                                return BitmapFactory.decodeStream(conn.getInputStream());
                            } catch (Exception e) {
                                e.printStackTrace();
                                return null;
                            }
                        }

                        @Override
                        protected void onPostExecute(Bitmap bitmap) {
                            if (bitmap != null && !sceneBitmaps.containsKey(sceneIndex)) {
                                imgView.setImageBitmap(bitmap);
                            }
                        }
                    }.execute();
                }

                // Button row: Subir Foto & Eliminar Escena
                LinearLayout sceneBtnRow = new LinearLayout(this);
                sceneBtnRow.setOrientation(LinearLayout.HORIZONTAL);

                Button uploadPhotoBtn = new Button(this);
                uploadPhotoBtn.setText("📁 Subir Foto");
                uploadPhotoBtn.setTextSize(12);
                uploadPhotoBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 6, 0, 0));
                uploadPhotoBtn.setTextColor(COLOR_TEXT);
                uploadPhotoBtn.setOnClickListener(v -> {
                    currentPickingSceneIndex = sceneIndex;
                    Intent intent = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                    startActivityForResult(intent, 2000 + sceneIndex);
                });

                Button deleteSceneBtn = new Button(this);
                deleteSceneBtn.setText("Eliminar 🗑️");
                deleteSceneBtn.setTextSize(12);
                deleteSceneBtn.setBackground(createRoundedDrawable(COLOR_INPUT, 6, Color.parseColor("#FF5252"), 1));
                deleteSceneBtn.setTextColor(Color.parseColor("#FF5252"));
                deleteSceneBtn.setOnClickListener(v -> {
                    try {
                        JSONArray scs = currentEditingProject.optJSONArray("scenes");
                        JSONArray newScs = new JSONArray();
                        for (int k = 0; k < scs.length(); k++) {
                            if (k != sceneIndex) newScs.put(scs.getString(k));
                        }
                        currentEditingProject.put("scenes", newScs);
                        sceneBitmaps.remove(sceneIndex);
                        renderScenesInEditor();
                        Toast.makeText(this, "Escena eliminada", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                });

                sceneBtnRow.addView(uploadPhotoBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                sceneBtnRow.addView(deleteSceneBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
                sceneCard.addView(sceneBtnRow);

                scenesContainer.addView(sceneCard);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode >= 2000 && requestCode < 3000 && resultCode == RESULT_OK && data != null) {
            int sceneIndex = requestCode - 2000;
            Uri imageUri = data.getData();
            if (imageUri != null) {
                try {
                    Bitmap bitmap = MediaStore.Images.Media.getBitmap(getContentResolver(), imageUri);
                    if (bitmap != null) {
                        sceneBitmaps.put(sceneIndex, bitmap);
                        renderScenesInEditor();
                        Toast.makeText(this, "¡Foto cargada en Escena " + (sceneIndex + 1) + "!", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                    Toast.makeText(this, "Error al cargar la foto de la galería", Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    // ==================== REAL MP4 VIDEO RENDERER (MediaCodec & MediaMuxer) ====================
    private void exportFinalVideoMp4() {
        if (currentEditingProject == null) return;
        final ProgressDialog progressDialog = new ProgressDialog(this);
        progressDialog.setTitle("Renderizando Video MP4 🎬");
        progressDialog.setMessage("Codificando fotogramas H.264 / AVC...");
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setIndeterminate(false);
        progressDialog.setMax(100);
        progressDialog.setCancelable(false);
        progressDialog.show();

        new AsyncTask<Void, Integer, String>() {
            @Override
            protected String doInBackground(Void... voids) {
                try {
                    String formatStr = currentEditingProject.optString("format", "9:16");
                    boolean isVertical = formatStr.equals("9:16");
                    int width = isVertical ? 720 : 1280;
                    int height = isVertical ? 1280 : 720;

                    File downloadDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "KuliStudioIA");
                    if (!downloadDir.exists()) {
                        downloadDir.mkdirs();
                    }
                    File outputFile = new File(downloadDir, "KuliVideo_" + System.currentTimeMillis() + ".mp4");
                    String outputPath = outputFile.getAbsolutePath();

                    MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
                    format.setInteger(MediaFormat.KEY_BIT_RATE, 2000000);
                    format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
                    format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);

                    MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    codec.start();

                    MediaMuxer muxer = new MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                    int trackIndex = -1;
                    boolean muxerStarted = false;

                    JSONArray scenes = currentEditingProject.optJSONArray("scenes");
                    int totalScenes = scenes != null ? scenes.length() : 1;
                    int fps = 30;
                    int secondsPerScene = 3;
                    int framesPerScene = fps * secondsPerScene;
                    int totalFrames = totalScenes * framesPerScene;

                    int frameCount = 0;
                    MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

                    for (int s = 0; s < totalScenes; s++) {
                        JSONObject sceneObj = scenes != null ? scenes.optJSONObject(s) : null;
                        String sceneText = scenes != null ? scenes.optString(s) : "Escena " + (s + 1);
                        Bitmap sceneBitmap = sceneBitmaps.get(s);
                        if (sceneBitmap == null) {
                            sceneBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                            sceneBitmap.eraseColor(COLOR_CARD);
                        }

                        for (int f = 0; f < framesPerScene; f++) {
                            float progressRatio = (float) f / framesPerScene;
                            float scale = 1.0f + (0.15f * progressRatio); // Smooth zoom effect

                            Bitmap frameBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                            Canvas canvas = new Canvas(frameBitmap);
                            canvas.drawColor(COLOR_BG);

                            // Draw zoomed bitmap
                            Matrix matrix = new Matrix();
                            float bitmapW = sceneBitmap.getWidth();
                            float bitmapH = sceneBitmap.getHeight();
                            float scaleX = (float) width / bitmapW;
                            float scaleY = (float) height / bitmapH;
                            float baseScale = Math.max(scaleX, scaleY);
                            matrix.postScale(baseScale * scale, baseScale * scale);
                            matrix.postTranslate((width - bitmapW * baseScale * scale) / 2, (height - bitmapH * baseScale * scale) / 2);
                            canvas.drawBitmap(sceneBitmap, matrix, new Paint(Paint.FILTER_BITMAP_FLAG));

                            // Draw stylized subtitle box & text
                            Paint boxPaint = new Paint();
                            boxPaint.setColor(Color.parseColor("#CC0E0E14"));
                            boxPaint.setStyle(Paint.Style.FILL);
                            float boxHeight = 180;
                            canvas.drawRoundRect(new android.graphics.RectF(40, height - boxHeight - 60, width - 40, height - 60), 24, 24, boxPaint);

                            Paint borderPaint = new Paint();
                            borderPaint.setColor(COLOR_PURPLE);
                            borderPaint.setStyle(Paint.Style.STROKE);
                            borderPaint.setStrokeWidth(3);
                            canvas.drawRoundRect(new android.graphics.RectF(40, height - boxHeight - 60, width - 40, height - 60), 24, 24, borderPaint);

                            Paint textPaint = new Paint();
                            textPaint.setColor(Color.WHITE);
                            textPaint.setTextSize(32);
                            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                            textPaint.setAntiAlias(true);

                            String displayText = sceneText.length() > 55 ? sceneText.substring(0, 52) + "..." : sceneText;
                            canvas.drawText(displayText, 70, height - boxHeight + 25, textPaint);

                            // Convert to YUV420
                            byte[] yuvData = convertBitmapToYUV420(frameBitmap, width, height);

                            // Feed input buffer
                            boolean feedDone = false;
                            while (!feedDone) {
                                int inputBufferIndex = codec.dequeueInputBuffer(10000);
                                if (inputBufferIndex >= 0) {
                                    ByteBuffer inputBuffer = codec.getInputBuffer(inputBufferIndex);
                                    if (inputBuffer != null) {
                                        inputBuffer.clear();
                                        inputBuffer.put(yuvData);
                                        long presentationTimeUs = (long) frameCount * 1000000L / fps;
                                        codec.queueInputBuffer(inputBufferIndex, 0, yuvData.length, presentationTimeUs, 0);
                                    }
                                    feedDone = true;
                                }
                            }

                            // Drain output buffer
                            while (true) {
                                int outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 0);
                                if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                                    break;
                                } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                    MediaFormat newFormat = codec.getOutputFormat();
                                    trackIndex = muxer.addTrack(newFormat);
                                    muxer.start();
                                    muxerStarted = true;
                                } else if (outputBufferIndex >= 0) {
                                    ByteBuffer encodedData = codec.getOutputBuffer(outputBufferIndex);
                                    if (encodedData != null && muxerStarted) {
                                        if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                            bufferInfo.size = 0;
                                        }
                                        if (bufferInfo.size != 0) {
                                            encodedData.position(bufferInfo.offset);
                                            encodedData.limit(bufferInfo.offset + bufferInfo.size);
                                            muxer.writeSampleData(trackIndex, encodedData, bufferInfo);
                                        }
                                        codec.releaseOutputBuffer(outputBufferIndex, false);
                                    }
                                    if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                        break;
                                    }
                                }
                            }

                            frameCount++;
                            publishProgress((frameCount * 100) / totalFrames);
                        }
                    }

                    // Signal EOS
                    boolean eosDone = false;
                    while (!eosDone) {
                        int inputBufferIndex = codec.dequeueInputBuffer(10000);
                        if (inputBufferIndex >= 0) {
                            codec.queueInputBuffer(inputBufferIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            eosDone = true;
                        }
                    }

                    // Drain remaining
                    while (true) {
                        int outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10000);
                        if (outputBufferIndex >= 0) {
                            ByteBuffer encodedData = codec.getOutputBuffer(outputBufferIndex);
                            if (encodedData != null && muxerStarted) {
                                if (bufferInfo.size != 0) {
                                    encodedData.position(bufferInfo.offset);
                                    encodedData.limit(bufferInfo.offset + bufferInfo.size);
                                    muxer.writeSampleData(trackIndex, encodedData, bufferInfo);
                                }
                                codec.releaseOutputBuffer(outputBufferIndex, false);
                            }
                            if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                break;
                            }
                        } else if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                            try { Thread.sleep(10); } catch (Exception e) {}
                        }
                    }

                    codec.stop();
                    codec.release();
                    if (muxerStarted) {
                        muxer.stop();
                        muxer.release();
                    }

                    return outputPath;
                } catch (Exception e) {
                    e.printStackTrace();
                    return null;
                }
            }

            @Override
            protected void onProgressUpdate(Integer... values) {
                progressDialog.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(String outputPath) {
                progressDialog.dismiss();
                if (outputPath != null) {
                    showVideoPlayerDialog(outputPath);
                } else {
                    Toast.makeText(MainActivity.this, "Error al renderizar el video MP4", Toast.LENGTH_LONG).show();
                }
            }
        }.execute();
    }

    private byte[] convertBitmapToYUV420(Bitmap bitmap, int width, int height) {
        int numPixels = width * height;
        int[] argb = new int[numPixels];
        bitmap.getPixels(argb, 0, width, 0, 0, width, height);

        byte[] yuv = new byte[numPixels * 3 / 2];
        int yIndex = 0;
        int uIndex = numPixels;
        int vIndex = numPixels + numPixels / 4;

        int r, g, b, y, u, v;
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int col = argb[j * width + i];
                r = (col >> 16) & 0xFF;
                g = (col >> 8) & 0xFF;
                b = col & 0xFF;

                y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;

                yuv[yIndex++] = (byte) Math.max(0, Math.min(255, y));
                if (j % 2 == 0 && i % 2 == 0) {
                    if (uIndex < yuv.length) yuv[uIndex++] = (byte) Math.max(0, Math.min(255, u));
                    if (vIndex < yuv.length) yuv[vIndex++] = (byte) Math.max(0, Math.min(255, v));
                }
            }
        }
        return yuv;
    }

    private void showVideoPlayerDialog(String outputPath) {
        AlertDialog.Builder dialogBuilder = new AlertDialog.Builder(this);
        LinearLayout dialogLayout = new LinearLayout(this);
        dialogLayout.setOrientation(LinearLayout.VERTICAL);
        dialogLayout.setPadding(24, 24, 24, 24);
        dialogLayout.setBackgroundColor(COLOR_BG);

        TextView dialogTitle = new TextView(this);
        dialogTitle.setText("¡Video MP4 Renderizado con Éxito! 🎬");
        dialogTitle.setTextSize(18);
        dialogTitle.setTypeface(null, Typeface.BOLD);
        dialogTitle.setTextColor(COLOR_GOLD);
        dialogLayout.addView(dialogTitle);

        File videoFile = new File(outputPath);
        TextView pathTv = new TextView(this);
        pathTv.setText("Guardado en:\n/sdcard/Download/KuliStudioIA/" + videoFile.getName());
        pathTv.setTextSize(12);
        pathTv.setTextColor(COLOR_TEXT_SEC);
        LinearLayout.LayoutParams pParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pParams.setMargins(0, 6, 0, 16);
        pathTv.setLayoutParams(pParams);
        dialogLayout.addView(pathTv);

        // VideoView container card
        LinearLayout videoCard = new LinearLayout(this);
        videoCard.setOrientation(LinearLayout.VERTICAL);
        videoCard.setBackground(createRoundedDrawable(COLOR_CARD, 12, COLOR_PURPLE, 2));
        videoCard.setPadding(12, 12, 12, 12);
        LinearLayout.LayoutParams vcParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 700);
        vcParams.setMargins(0, 0, 0, 16);
        videoCard.setLayoutParams(vcParams);

        VideoView videoView = new VideoView(this);
        videoView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        videoView.setVideoPath(outputPath);
        videoView.setMediaController(new MediaController(this));
        videoCard.addView(videoView);
        dialogLayout.addView(videoCard);

        // Button row: Share & Close
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button shareBtn = new Button(this);
        shareBtn.setText("📤 Compartir MP4");
        shareBtn.setBackground(createRoundedDrawable(COLOR_PURPLE, 8, 0, 0));
        shareBtn.setTextColor(COLOR_TEXT);
        shareBtn.setOnClickListener(v -> {
            Intent shareIntent = new Intent(Intent.ACTION_SEND);
            shareIntent.setType("video/mp4");
            shareIntent.putExtra(Intent.EXTRA_STREAM, Uri.fromFile(videoFile));
            shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(shareIntent, "Compartir video MP4"));
        });

        Button closeBtn = new Button(this);
        closeBtn.setText("Cerrar");
        closeBtn.setBackground(createRoundedDrawable(COLOR_INPUT, 8, COLOR_TEXT_SEC, 1));
        closeBtn.setTextColor(COLOR_TEXT);

        AlertDialog dialog = dialogBuilder.setView(dialogLayout).create();
        closeBtn.setOnClickListener(v -> dialog.dismiss());

        btnRow.addView(shareBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        btnRow.addView(closeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        dialogLayout.addView(btnRow);

        dialog.show();
        videoView.start();
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }
}
