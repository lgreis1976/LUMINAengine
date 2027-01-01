package com.xgimi.dynamicremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * OLED Pure-Black (#000000) Home-Cinema Companion App for LUMINAengine v2.0.
 *
 *  - Persistent Top Header: Brand wordmark, BLE link health, HDR/DTM/MON_OUT badges,
 *    tactile Haptic ENGINE & BYPASS A/B controls, and 4 live optical mini-meters.
 *  - Auto Native (0-Clip) & Auto+ (Dynamic Pop) optical solver A/B toggle.
 *  - Tab 1 (Cinema): Iris F-Stops, Auto / Auto+ mode, Shadow Detail, Subtitle Mask, FFTB & OSD.
 *  - Tab 2 (Telemetria): Live laser bar, 256-pt 12-bit LUT curve + Knee 90%->78%, contrast & diode currents.
 *  - Tab 3 (Calibração): Per-Iris numeric colorimeter entry, diode curve, and Low-Laser RGB Trim sliders.
 */
public final class RemoteMainActivity extends Activity implements BleRemoteClient.Listener {

    private static final int REQ_BLE_PERMS = 4101;
    private static final int REQ_ENABLE_BT = 4102;

    // LUMINAengine Prism Palette (OLED Black + Laser Cyan #22D3EE + Ice Blue #3B82F6 + Laser Crimson #FF2E63)
    private static final int COL_OLED_BLACK = Color.parseColor("#000000");
    private static final int COL_CARD = Color.parseColor("#070A10");
    private static final int COL_ELEVATED = Color.parseColor("#0E1420");
    private static final int COL_BORDER = Color.parseColor("#1A2333");
    private static final int COL_CYAN = Color.parseColor("#22D3EE");
    private static final int COL_CYAN_BG = Color.parseColor("#1822D3EE");
    private static final int COL_GREEN = Color.parseColor("#2DD4BF");
    private static final int COL_GREEN_BG = Color.parseColor("#1A2DD4BF");
    private static final int COL_AMBER = Color.parseColor("#FBBF24");
    private static final int COL_AMBER_BG = Color.parseColor("#22FBBF24");
    private static final int COL_RED = Color.parseColor("#FF2E63");
    private static final int COL_RED_BG = Color.parseColor("#1AFF2E63");
    private static final int COL_TEXT = Color.parseColor("#F1F5F9");
    private static final int COL_MUTED = Color.parseColor("#94A3B8");

    private BleRemoteClient bleClient;
    private Vibrator vibrator;
    private RemoteProtocol.ProjectorState state = new RemoteProtocol.ProjectorState();
    private boolean trackingTrimSlider = false;
    private AlertDialog activeCalDialog;
    private boolean isEnglish;

    // Top Persistent Header Views
    private Button btnLang;
    private View connDot;
    private TextView tvConnStatus;
    private TextView tvSigBadge;
    private TextView tvTapBadge;
    private Button btnEngine;
    private Button btnBypass;
    private TextView tvMiniLblLaser;
    private TextView tvMiniLblNits;
    private TextView tvMiniLblCr;
    private TextView tvMiniLblTemp;
    private TextView tvMiniLaser;
    private TextView tvMiniNits;
    private TextView tvMiniCr;
    private TextView tvMiniTemp;
    private TextView tvAlertBanner;

    // Tab Navigation
    private final Button[] tabBtns = new Button[3];
    private final View[] tabContainers = new View[3];

    // Tab 1: Cinema Views
    private TextView tvSecIris;
    private TextView tvIrisSummary;
    private TextView tvSecEngineMode;
    private TextView tvModeSummary;
    private TextView tvSecShadow;
    private TextView tvSecToe;
    private TextView tvSecSubMask;
    private TextView tvSecFftb;
    private TextView tvSubFftbSens;
    private TextView tvSubFftbFade;
    private TextView tvSecOsd;
    private final Button[] irisBtns = new Button[6];
    private final Button[] modeBtns = new Button[2];
    private final Button[] shadowBtns = new Button[4];
    private final Button[] toeBtns = new Button[RemoteProtocol.SIM_TOE_STOPS.length];
    private final Button[] subMaskBtns = new Button[RemoteProtocol.SUBTITLE_STOPS.length];
    private Button btnFftbToggle;
    private final Button[] fftbSensBtns = new Button[4];
    private final Button[] fftbFadeBtns = new Button[4];
    private Button btnProjHud;
    private Button btnProjPanel;

    // Tab 2: Telemetry & 12-bit LUT Graph Views
    private TextView tvSecTeleLaser;
    private TextView tvTeleLaser;
    private View laserFillBar;
    private TextView tvTeleFloor;
    private TextView tvTeleFftb;
    private TextView tvTeleCeil;
    private TextView tvSecTeleLut;
    private TextView tvTeleLutHdr;
    private LutCurveView lutCurveView;
    private TextView tvTeleLutSamples;
    private TextView tvSubSeqOut;
    private TextView tvTeleOptOut;
    private TextView tvTeleSeqCr;
    private TextView tvSubIntraAnsi;
    private TextView tvTeleScatter;
    private TextView tvTeleIntraCr;
    private TextView tvSecTeleVss;
    private TextView tvTeleScene;
    private TextView tvTeleCrop;
    private TextView tvTeleCurrents;
    private TextView tvTeleHal;

    // Tab 3: Colorimeter Calibration Views
    private TextView tvSecCalSlot;
    private TextView tvSecCalMeas;
    private TextView tvLblCalScreen;
    private TextView tvLblCalDist;
    private TextView tvSubCalDist;
    private Button btnResetIris;
    private TextView tvSecCalCurve;
    private Button btnResetTrim;
    private final Button[] calIrisBtns = new Button[6];
    private Button btnValNits;
    private Button btnValCr;
    private Button btnValAnsi;
    private Button btnValScreen;
    private Button btnValDist;
    private TextView tvScreenFovSub;
    private final Button[] curveBtns = new Button[3];
    private TextView tvTrimBlend;
    private SeekBar sbTrimR;
    private SeekBar sbTrimG;
    private SeekBar sbTrimB;
    private TextView tvTrimR;
    private TextView tvTrimG;
    private TextView tvTrimB;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        isEnglish = "en".equals(getSharedPreferences("lumina_remote_prefs", MODE_PRIVATE).getString("lang", "pt"));
        bleClient = new BleRemoteClient(this, this);

        setContentView(buildRootUi());
        applyLanguageTexts();
        selectTab(0);
        renderState(15);
    }

    @Override
    protected void onStart() {
        super.onStart();
        ensureBleReadyAndConnect();
    }

    @Override
    protected void onStop() {
        bleClient.setActive(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        dismissActiveCalDialog();
        super.onDestroy();
    }

    private void dismissActiveCalDialog() {
        if (activeCalDialog != null) {
            try {
                if (activeCalDialog.isShowing()) {
                    activeCalDialog.dismiss();
                }
            } catch (Throwable ignored) {}
            activeCalDialog = null;
        }
    }

    private void ensureBleReadyAndConnect() {
        if (!hasRequiredBlePermissions()) {
            requestBlePermissions();
            return;
        }
        if (!bleClient.isBluetoothEnabled()) {
            onConnectionStateChanged(BleRemoteClient.STATE_DISCONNECTED,
                    "Bluetooth desligado — Toca para ativar", 0);
            return;
        }
        bleClient.setActive(true);
    }

    private boolean hasRequiredBlePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestBlePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            requestPermissions(new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
            }, REQ_BLE_PERMS);
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION
            }, REQ_BLE_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BLE_PERMS) {
            if (hasRequiredBlePermissions()) {
                ensureBleReadyAndConnect();
            } else {
                onConnectionStateChanged(BleRemoteClient.STATE_DISCONNECTED,
                        "Permissão Bluetooth necessária — Toca aqui", 0);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT) {
            ensureBleReadyAndConnect();
        }
    }

    @Override
    public void onConnectionStateChanged(int connState, String statusText, int rssiOrLatencyMs) {
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        if (connState == BleRemoteClient.STATE_READY) {
            dotBg.setColor(COL_GREEN);
            tvConnStatus.setText(String.format(Locale.US, "%s • %dms", statusText,
                    Math.max(4, rssiOrLatencyMs)));
            tvConnStatus.setTextColor(COL_TEXT);
        } else if (connState == BleRemoteClient.STATE_SCANNING
                || connState == BleRemoteClient.STATE_CONNECTING) {
            dotBg.setColor(COL_AMBER);
            tvConnStatus.setText(statusText);
            tvConnStatus.setTextColor(COL_AMBER);
        } else {
            dotBg.setColor(COL_RED);
            tvConnStatus.setText(statusText);
            tvConnStatus.setTextColor(COL_RED);
        }
        connDot.setBackground(dotBg);
    }

    @Override
    public void onProjectorStateUpdated(RemoteProtocol.ProjectorState next, int linkLatencyMs) {
        this.state = next;
        if (bleClient.getConnectionState() == BleRemoteClient.STATE_READY) {
            tvConnStatus.setText(String.format(Locale.US, "BLE • Titan Noir • %dms",
                    Math.max(4, linkLatencyMs)));
        }
        renderState(linkLatencyMs);
    }

    // --- UI Construction ---

    private View buildRootUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COL_OLED_BLACK);

        // 1. Persistent Top Header
        LinearLayout topCard = new LinearLayout(this);
        topCard.setOrientation(LinearLayout.VERTICAL);
        topCard.setBackgroundColor(COL_CARD);
        topCard.setPadding(dp(14), dp(10), dp(14), dp(10));

        // Brand row
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(0, 0, 0, dp(7));

        TextView brandTitle = new TextView(this);
        brandTitle.setText("LUMINAremote");
        brandTitle.setTextColor(COL_TEXT);
        brandTitle.setTextSize(17f);
        brandTitle.setTypeface(Typeface.DEFAULT_BOLD);
        brandRow.addView(brandTitle);

        TextView brandVer = new TextView(this);
        brandVer.setText("  v2.1.1");
        brandVer.setTextColor(COL_CYAN);
        brandVer.setTextSize(12.5f);
        brandVer.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        brandRow.addView(brandVer, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnLang = makeFlatButton("EN ⇄ PT", v -> {
            hapticShort();
            isEnglish = !isEnglish;
            getSharedPreferences("lumina_remote_prefs", MODE_PRIVATE)
                    .edit().putString("lang", isEnglish ? "en" : "pt").apply();
            applyLanguageTexts();
            renderState(15);
        });
        btnLang.setTextSize(11f);
        btnLang.setTextColor(COL_CYAN);
        btnLang.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        btnLang.setBackground(roundedBox(COL_ELEVATED, COL_CYAN, 9));
        brandRow.addView(btnLang, new LinearLayout.LayoutParams(dp(74), dp(26)));

        topCard.addView(brandRow);

        // Row 1: BLE Connection Pill + Signal Badges
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout connPill = new LinearLayout(this);
        connPill.setOrientation(LinearLayout.HORIZONTAL);
        connPill.setGravity(Gravity.CENTER_VERTICAL);
        connPill.setPadding(dp(8), dp(5), dp(10), dp(5));
        connPill.setBackground(roundedBox(COL_ELEVATED, COL_BORDER, 14));
        connPill.setOnClickListener(v -> {
            hapticShort();
            if (!hasRequiredBlePermissions()) {
                requestBlePermissions();
            } else if (!bleClient.isBluetoothEnabled()) {
                try {
                    startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
                } catch (Throwable ignored) {
                    Toast.makeText(this, "Ativa o Bluetooth nas Definições", Toast.LENGTH_SHORT).show();
                }
            } else {
                bleClient.forceRescan();
            }
        });

        connDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.rightMargin = dp(7);
        connPill.addView(connDot, dotLp);

        tvConnStatus = new TextView(this);
        tvConnStatus.setTextSize(12f);
        tvConnStatus.setTypeface(Typeface.DEFAULT_BOLD);
        tvConnStatus.setText("A iniciar BLE...");
        tvConnStatus.setTextColor(COL_MUTED);
        connPill.addView(tvConnStatus);

        statusRow.addView(connPill, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvSigBadge = makeBadge("SDR", COL_ELEVATED, COL_CYAN);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = dp(6);
        statusRow.addView(tvSigBadge, sbLp);

        tvTapBadge = makeBadge("MON_OUT", COL_OLED_BLACK, COL_MUTED);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tbLp.leftMargin = dp(5);
        statusRow.addView(tvTapBadge, tbLp);

        topCard.addView(statusRow);

        // Row 2: Tactile Master ENGINE & BYPASS A/B Buttons
        LinearLayout masterRow = new LinearLayout(this);
        masterRow.setOrientation(LinearLayout.HORIZONTAL);
        masterRow.setPadding(0, dp(9), 0, dp(9));

        btnEngine = makeFlatButton("ENGINE: OFF", v -> {
            boolean next = !state.enabled;
            state.enabled = next;
            if (next) hapticFirm(); else hapticDouble();
            sendCmd(RemoteProtocol.CMD_SET_ENABLED, next ? 1 : 0, 0, 0, false);
            renderState(15);
        });
        btnEngine.setTextSize(13.5f);
        btnEngine.setTypeface(Typeface.DEFAULT_BOLD);

        btnBypass = makeFlatButton("BYPASS A/B: OFF", v -> {
            boolean next = !state.bypassActive;
            state.bypassActive = next;
            if (next) hapticDouble(); else hapticFirm();
            sendCmd(RemoteProtocol.CMD_SET_BYPASS, next ? 1 : 0, 1, 0, false);
            renderState(15);
        });
        btnBypass.setTextSize(13.5f);
        btnBypass.setTypeface(Typeface.DEFAULT_BOLD);

        LinearLayout.LayoutParams mLeftLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        mLeftLp.rightMargin = dp(5);
        LinearLayout.LayoutParams mRightLp = new LinearLayout.LayoutParams(0, dp(46), 1.15f);
        mRightLp.leftMargin = dp(5);
        masterRow.addView(btnEngine, mLeftLp);
        masterRow.addView(btnBypass, mRightLp);
        topCard.addView(masterRow);

        // LUMINAengine Logo centered directly below ENGINE ON / BYPASS A/B
        LinearLayout logoBand = new LinearLayout(this);
        logoBand.setOrientation(LinearLayout.VERTICAL);
        logoBand.setGravity(Gravity.CENTER);
        logoBand.setPadding(0, dp(2), 0, dp(4));
        logoBand.setBackground(roundedBox(COL_OLED_BLACK, COL_BORDER, 12));
        ImageView ivHeaderLogo = new ImageView(this);
        ivHeaderLogo.setImageResource(R.drawable.lumina_logo);
        ivHeaderLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logoBand.addView(ivHeaderLogo, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(96)));
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lbLp.bottomMargin = dp(8);
        topCard.addView(logoBand, lbLp);

        // Row 3: 4 Mini Optical Meters
        LinearLayout miniRow = new LinearLayout(this);
        miniRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] ml0 = new TextView[1], ml1 = new TextView[1], ml2 = new TextView[1], ml3 = new TextView[1];
        tvMiniLaser = addMiniMeter(miniRow, "Laser", "--", 0, ml0);
        tvMiniNits = addMiniMeter(miniRow, "Pico", "--", dp(5), ml1);
        tvMiniCr = addMiniMeter(miniRow, "Contraste", "--", dp(5), ml2);
        tvMiniTemp = addMiniMeter(miniRow, "Temp", "--", dp(5), ml3);
        tvMiniLblLaser = ml0[0];
        tvMiniLblNits = ml1[0];
        tvMiniLblCr = ml2[0];
        tvMiniLblTemp = ml3[0];
        topCard.addView(miniRow);

        root.addView(topCard);
        root.addView(divider());

        // 2. 3-Tab Strip
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(COL_CARD);
        String[] tabTitles = { "1. Cinema", "2. Telemetria", "3. Calibração" };
        for (int i = 0; i < 3; i++) {
            final int tabIdx = i;
            Button b = makeFlatButton(tabTitles[i], v -> {
                hapticShort();
                selectTab(tabIdx);
            });
            b.setTextSize(13f);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            tabBtns[i] = b;
            tabBar.addView(b, new LinearLayout.LayoutParams(0, dp(42), 1f));
        }
        root.addView(tabBar);
        root.addView(divider());

        // 3. Scrollable Tab Body
        ScrollView bodyScroll = new ScrollView(this);
        bodyScroll.setFillViewport(true);
        LinearLayout bodyWrap = new LinearLayout(this);
        bodyWrap.setOrientation(LinearLayout.VERTICAL);

        tvAlertBanner = new TextView(this);
        tvAlertBanner.setTextColor(Color.parseColor("#FECACA"));
        tvAlertBanner.setTextSize(12f);
        tvAlertBanner.setTypeface(Typeface.DEFAULT_BOLD);
        tvAlertBanner.setPadding(dp(12), dp(9), dp(12), dp(9));
        tvAlertBanner.setBackground(roundedBox(Color.parseColor("#2A0F14"), COL_RED, 12));
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        abLp.setMargins(dp(12), dp(10), dp(12), 0);
        tvAlertBanner.setVisibility(View.GONE);
        bodyWrap.addView(tvAlertBanner, abLp);

        tabContainers[0] = buildCinemaTab();
        tabContainers[1] = buildTelemetryTab();
        tabContainers[2] = buildCalibrationTab();
        for (View tc : tabContainers) {
            bodyWrap.addView(tc);
        }
        bodyScroll.addView(bodyWrap);
        root.addView(bodyScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private View buildCinemaTab() {
        LinearLayout col = makeTabContainer();

        // Card 1: Physical Iris F-Stop Grid
        LinearLayout irisCard = makeCard();
        LinearLayout irisHdr = makeHeaderRow("Íris Física (Manual)");
        tvSecIris = (TextView) irisHdr.getChildAt(0);
        tvIrisSummary = makeRightMonoLabel();
        irisHdr.addView(tvIrisSummary);
        irisCard.addView(irisHdr);

        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setPadding(0, dp(6), 0, 0);
            for (int c = 0; c < 3; c++) {
                final int slot = row * 3 + c;
                Button b = makeFlatButton(RemoteProtocol.IRIS_LABELS[slot], v -> {
                    hapticShort();
                    state.irisMode = slot;
                    sendCmd(RemoteProtocol.CMD_SET_IRIS_MODE, slot, 0, 0, false);
                    renderState(15);
                });
                irisBtns[slot] = b;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
                if (c > 0) lp.leftMargin = dp(6);
                r.addView(b, lp);
            }
            irisCard.addView(r);
        }
        col.addView(irisCard, cardLp());

        // Card 1B: Auto Native (0-Clip) vs Auto+ (Dynamic Pop) A/B Selector
        LinearLayout modeCard = makeCard();
        LinearLayout modeHdr = makeHeaderRow("Modo Ótico Auto (A/B Teste)");
        tvSecEngineMode = (TextView) modeHdr.getChildAt(0);
        tvModeSummary = makeRightMonoLabel();
        modeHdr.addView(tvModeSummary);
        modeCard.addView(modeHdr);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setPadding(0, dp(6), 0, 0);
        String[] autoLabels = { "Auto Native (0-Clip)", "Auto+ (Dynamic Pop)" };
        for (int i = 0; i < 2; i++) {
            final int modeVal = (i == 0)
                    ? RemoteProtocol.ENGINE_MODE_AUTO_NATIVE
                    : RemoteProtocol.ENGINE_MODE_AUTO_PLUS;
            Button b = makeFlatButton(autoLabels[i], v -> {
                hapticShort();
                state.engineMode = modeVal;
                sendCmd(RemoteProtocol.CMD_SET_ENGINE_MODE, modeVal, 0, 0, false);
                renderState(15);
            });
            b.setTextSize(12f);
            modeBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            if (i > 0) lp.leftMargin = dp(6);
            modeRow.addView(b, lp);
        }
        modeCard.addView(modeRow);
        col.addView(modeCard, cardLp());

        // Card 2: Shadow Detail, Dark-Toe Pull & Subtitle Mask (256-pt LUT stays always ON)
        LinearLayout lutCard = makeCard();
        tvSecShadow = makeSectionLabel("Shadow Detail (Separação de Sombra)");
        lutCard.addView(tvSecShadow);
        LinearLayout shRow = new LinearLayout(this);
        shRow.setOrientation(LinearLayout.HORIZONTAL);
        shRow.setPadding(0, dp(5), 0, dp(10));
        for (int i = 0; i < 4; i++) {
            final int shVal = i;
            Button b = makeFlatButton(RemoteProtocol.SHADOW_LABELS[i], v -> {
                hapticShort();
                state.shadowExpansion = shVal;
                sendCmd(RemoteProtocol.CMD_SET_SHADOW, shVal, 0, 0, false);
                renderState(15);
            });
            shadowBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) lp.leftMargin = dp(5);
            shRow.addView(b, lp);
        }
        lutCard.addView(shRow);

        tvSecToe = makeSectionLabel("Dark-Toe Pull (Contraste Simultâneo)");
        lutCard.addView(tvSecToe);
        LinearLayout toeRow = new LinearLayout(this);
        toeRow.setOrientation(LinearLayout.HORIZONTAL);
        toeRow.setPadding(0, dp(5), 0, dp(10));
        for (int i = 0; i < RemoteProtocol.SIM_TOE_STOPS.length; i++) {
            final int toe = RemoteProtocol.SIM_TOE_STOPS[i];
            Button b = makeFlatButton(toe + "%", v -> {
                hapticShort();
                state.simContrastToePct = toe;
                sendCmd(RemoteProtocol.CMD_SET_SIM_TOE, toe, 0, 0, false);
                renderState(15);
            });
            b.setTextSize(11f);
            toeBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            if (i > 0) lp.leftMargin = dp(3);
            toeRow.addView(b, lp);
        }
        lutCard.addView(toeRow);

        tvSecSubMask = makeSectionLabel("Máscara Inferior de Legendas");
        lutCard.addView(tvSecSubMask);
        LinearLayout smRow = new LinearLayout(this);
        smRow.setOrientation(LinearLayout.HORIZONTAL);
        smRow.setPadding(0, dp(5), 0, 0);
        for (int i = 0; i < RemoteProtocol.SUBTITLE_STOPS.length; i++) {
            final int pct = RemoteProtocol.SUBTITLE_STOPS[i];
            Button b = makeFlatButton(pct + "%", v -> {
                hapticShort();
                state.subtitleMaskPct = pct;
                sendCmd(RemoteProtocol.CMD_SET_SUBTITLE_MASK, pct, 0, 0, false);
                renderState(15);
            });
            subMaskBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) lp.leftMargin = dp(4);
            smRow.addView(b, lp);
        }
        lutCard.addView(smRow);
        col.addView(lutCard, cardLp());

        // Card 4: FFTB Total Blackout
        LinearLayout fftbCard = makeCard();
        LinearLayout fftbHdr = makeHeaderRow("FFTB Total Blackout (0.0000 nits)");
        tvSecFftb = (TextView) fftbHdr.getChildAt(0);
        btnFftbToggle = makeFlatButton("ON", v -> {
            hapticShort();
            state.fftbEnabled = !state.fftbEnabled;
            sendCmd(RemoteProtocol.CMD_SET_FFTB_ENABLED, state.fftbEnabled ? 1 : 0, 0, 0, false);
            renderState(15);
        });
        fftbHdr.addView(btnFftbToggle, new LinearLayout.LayoutParams(dp(78), dp(36)));
        fftbCard.addView(fftbHdr);

        tvSubFftbSens = makeSubLabel("Sensibilidade de Preto");
        fftbCard.addView(tvSubFftbSens);
        LinearLayout fsRow = new LinearLayout(this);
        fsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int sens = i;
            Button b = makeFlatButton(RemoteProtocol.FFTB_SENS_LABELS[i], v -> {
                hapticShort();
                state.fftbSensitivity = sens;
                sendCmd(RemoteProtocol.CMD_SET_FFTB_SENS, sens, 0, 0, false);
                renderState(15);
            });
            b.setTextSize(11.5f);
            fftbSensBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) lp.leftMargin = dp(4);
            fsRow.addView(b, lp);
        }
        fftbCard.addView(fsRow);

        tvSubFftbFade = makeSubLabel("Velocidade de Transição (Fade)");
        fftbCard.addView(tvSubFftbFade);
        LinearLayout ffRow = new LinearLayout(this);
        ffRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 4; i++) {
            final int fade = i;
            Button b = makeFlatButton(RemoteProtocol.FFTB_FADE_LABELS[i], v -> {
                hapticShort();
                state.fftbFadeMode = fade;
                sendCmd(RemoteProtocol.CMD_SET_FFTB_FADE, fade, 0, 0, false);
                renderState(15);
            });
            fftbFadeBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) lp.leftMargin = dp(4);
            ffRow.addView(b, lp);
        }
        fftbCard.addView(ffRow);
        col.addView(fftbCard, cardLp());

        // Card 5: Projector On-Screen Overlays
        LinearLayout osdCard = makeCard();
        tvSecOsd = makeSectionLabel("Overlays no Ecrã do Projetor");
        osdCard.addView(tvSecOsd);
        LinearLayout osdRow = new LinearLayout(this);
        osdRow.setOrientation(LinearLayout.HORIZONTAL);
        osdRow.setPadding(0, dp(6), 0, 0);

        btnProjHud = makeFlatButton("HUD na Tela: OFF", v -> {
            hapticShort();
            state.hudEnabled = !state.hudEnabled;
            sendCmd(RemoteProtocol.CMD_SET_HUD_ENABLED, state.hudEnabled ? 1 : 0, 0, 0, false);
            renderState(15);
        });
        btnProjPanel = makeFlatButton("Quick-Tune Tela", v -> {
            hapticShort();
            sendCmd(RemoteProtocol.CMD_TOGGLE_PROJ_PANEL, 0, 0, 0, false);
        });
        LinearLayout.LayoutParams o1 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        o1.rightMargin = dp(5);
        LinearLayout.LayoutParams o2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        o2.leftMargin = dp(5);
        osdRow.addView(btnProjHud, o1);
        osdRow.addView(btnProjPanel, o2);
        osdCard.addView(osdRow);
        col.addView(osdCard, cardLp());

        return col;
    }

    private View buildTelemetryTab() {
        LinearLayout col = makeTabContainer();

        // Card 1: Visual Laser Power Bar
        LinearLayout laserCard = makeCard();
        LinearLayout lHdr = makeHeaderRow("Potência Laser em RAM");
        tvSecTeleLaser = (TextView) lHdr.getChildAt(0);
        tvTeleLaser = makeRightMonoLabel();
        tvTeleLaser.setTextColor(COL_CYAN);
        lHdr.addView(tvTeleLaser);
        laserCard.addView(lHdr);

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(roundedBox(COL_OLED_BLACK, COL_BORDER, 8));
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14));
        trackLp.topMargin = dp(8);
        trackLp.bottomMargin = dp(6);

        laserFillBar = new View(this);
        laserFillBar.setBackground(roundedBox(COL_CYAN, COL_CYAN, 8));
        track.addView(laserFillBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.5f));
        View spacer = new View(this);
        track.addView(spacer, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.5f));
        laserCard.addView(track, trackLp);

        LinearLayout lFoot = new LinearLayout(this);
        lFoot.setOrientation(LinearLayout.HORIZONTAL);
        tvTeleFloor = makeMonoSubText();
        tvTeleFftb = makeMonoSubText();
        tvTeleFftb.setGravity(Gravity.CENTER_HORIZONTAL);
        tvTeleCeil = makeMonoSubText();
        tvTeleCeil.setGravity(Gravity.END);
        lFoot.addView(tvTeleFloor, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lFoot.addView(tvTeleFftb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lFoot.addView(tvTeleCeil, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        laserCard.addView(lFoot);
        col.addView(laserCard, cardLp());

        // Card 2: Real-Time 256-pt 12-bit LUT Curve Graph
        LinearLayout graphCard = makeCard();
        LinearLayout gHdr = makeHeaderRow("Curva Hardware 256-pt LUT");
        tvSecTeleLut = (TextView) gHdr.getChildAt(0);
        tvTeleLutHdr = makeRightMonoLabel();
        gHdr.addView(tvTeleLutHdr);
        graphCard.addView(gHdr);

        lutCurveView = new LutCurveView(this);
        lutCurveView.setBackground(roundedBox(COL_OLED_BLACK, COL_BORDER, 10));
        LinearLayout.LayoutParams gvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(175));
        gvLp.topMargin = dp(8);
        gvLp.bottomMargin = dp(6);
        graphCard.addView(lutCurveView, gvLp);

        tvTeleLutSamples = makeMonoSubText();
        tvTeleLutSamples.setGravity(Gravity.CENTER_HORIZONTAL);
        graphCard.addView(tvTeleLutSamples);
        col.addView(graphCard, cardLp());

        // Card 3: Optical Nits & Dynamic Contrast Dual Box
        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout seqBox = makeCard();
        tvSubSeqOut = makeSubLabel("Saída Ótica & Preto Seq.");
        seqBox.addView(tvSubSeqOut);
        tvTeleOptOut = makeMonoValueText();
        seqBox.addView(tvTeleOptOut);
        tvTeleSeqCr = makeMonoSubText();
        tvTeleSeqCr.setTextColor(COL_GREEN);
        seqBox.addView(tvTeleSeqCr);

        LinearLayout ansiBox = makeCard();
        tvSubIntraAnsi = makeSubLabel("Intra-Cena (c/ ANSI)");
        ansiBox.addView(tvSubIntraAnsi);
        tvTeleScatter = makeMonoValueText();
        ansiBox.addView(tvTeleScatter);
        tvTeleIntraCr = makeMonoSubText();
        tvTeleIntraCr.setTextColor(COL_CYAN);
        ansiBox.addView(tvTeleIntraCr);

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = dp(5);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b2.leftMargin = dp(5);
        optRow.addView(seqBox, b1);
        optRow.addView(ansiBox, b2);
        col.addView(optRow, cardLp());

        // Card 4: Scene Analysis & Diode Currents
        LinearLayout hwCard = makeCard();
        tvSecTeleVss = makeSectionLabel("Análise de Cena (VSS) & Díodos Laser");
        hwCard.addView(tvSecTeleVss);
        tvTeleScene = makeMonoValueText();
        tvTeleScene.setPadding(0, dp(6), 0, dp(3));
        hwCard.addView(tvTeleScene);

        tvTeleCrop = makeMonoSubText();
        tvTeleCrop.setPadding(0, 0, 0, dp(6));
        hwCard.addView(tvTeleCrop);

        hwCard.addView(divider());

        tvTeleCurrents = makeMonoValueText();
        tvTeleCurrents.setPadding(0, dp(6), 0, dp(3));
        hwCard.addView(tvTeleCurrents);

        tvTeleHal = makeMonoSubText();
        hwCard.addView(tvTeleHal);
        col.addView(hwCard, cardLp());

        return col;
    }

    private View buildCalibrationTab() {
        LinearLayout col = makeTabContainer();

        // Card 1: Quick Iris Slot Selector
        LinearLayout slotCard = makeCard();
        tvSecCalSlot = makeSectionLabel("Selecionar F-Stop a Calibrar (Memória Independente)");
        slotCard.addView(tvSecCalSlot);
        for (int row = 0; row < 2; row++) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setPadding(0, dp(6), 0, 0);
            for (int c = 0; c < 3; c++) {
                final int slot = row * 3 + c;
                Button b = makeFlatButton(RemoteProtocol.IRIS_LABELS[slot], v -> {
                    hapticShort();
                    state.irisMode = slot;
                    sendCmd(RemoteProtocol.CMD_SET_IRIS_MODE, slot, 0, 0, false);
                    renderState(15);
                });
                calIrisBtns[slot] = b;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
                if (c > 0) lp.leftMargin = dp(6);
                r.addView(b, lp);
            }
            slotCard.addView(r);
        }
        col.addView(slotCard, cardLp());

        // Card 2: Direct Numeric Entry + Fine Steppers
        LinearLayout calCard = makeCard();
        tvSecCalMeas = makeSectionLabel("Medições do Colorímetro (Toca no valor p/ teclado)");
        calCard.addView(tvSecCalMeas);

        btnValNits = addNumericCalRow(calCard,
                "Measured Peak White", "50 .. 600 nits (100% IRE)",
                -5, +5,
                delta -> sendIrisCal(state.measuredPeakNits + delta, state.nativeContrastRatio, state.ansiContrastRatio),
                () -> promptNumericDialog("Measured Peak White (nits)",
                        "Introduz os nits medidos a 100% branco (50..600):",
                        state.measuredPeakNits, 50, 600,
                        val -> sendIrisCal(val, state.nativeContrastRatio, state.ansiContrastRatio)));

        calCard.addView(dividerWithMargin());

        btnValCr = addNumericCalRow(calCard,
                "Native On/Off Contrast", "1000 .. 20000 : 1",
                -250, +250,
                delta -> sendIrisCal(state.measuredPeakNits, state.nativeContrastRatio + delta, state.ansiContrastRatio),
                () -> promptNumericDialog("Native On/Off Contrast (:1)",
                        "Introduz o rácio On/Off nativo medido (1000..20000):",
                        state.nativeContrastRatio, 1000, 20000,
                        val -> sendIrisCal(state.measuredPeakNits, val, state.ansiContrastRatio)));

        calCard.addView(dividerWithMargin());

        btnValAnsi = addNumericCalRow(calCard,
                "ANSI Contrast", "Checkerboard 150 .. 1500 : 1",
                -25, +25,
                delta -> sendIrisCal(state.measuredPeakNits, state.nativeContrastRatio, state.ansiContrastRatio + delta),
                () -> promptNumericDialog("ANSI Checkerboard Contrast (:1)",
                        "Introduz o contraste ANSI medido (150..1500):",
                        state.ansiContrastRatio, 150, 1500,
                        val -> sendIrisCal(state.measuredPeakNits, state.nativeContrastRatio, val)));

        calCard.addView(dividerWithMargin());

        TextView[] scrTitleRef = new TextView[1];
        TextView[] scrSubRef = new TextView[1];
        btnValScreen = addNumericCalRow(calCard,
                "Tamanho da Tela (16:9)", "40 .. 250\"",
                -5, +5,
                delta -> sendRoomGeom(state.screenInches + delta, state.viewingDistanceCm),
                () -> promptNumericDialog(
                        isEnglish ? "Screen Size (inches)" : "Tamanho da Tela (polegadas)",
                        isEnglish ? "Enter 16:9 diagonal in inches (40..250):" : "Introduz a diagonal 16:9 em polegadas (40..250):",
                        state.screenInches, 40, 250,
                        val -> sendRoomGeom(val, state.viewingDistanceCm)),
                scrTitleRef, scrSubRef);
        tvLblCalScreen = scrTitleRef[0];
        tvScreenFovSub = scrSubRef[0];

        calCard.addView(dividerWithMargin());

        TextView[] dstTitleRef = new TextView[1];
        TextView[] dstSubRef = new TextView[1];
        btnValDist = addNumericCalRow(calCard,
                "Distância de Visionamento", "100 .. 1000 cm (ex: 420 = 4.20 m)",
                -10, +10,
                delta -> sendRoomGeom(state.screenInches, state.viewingDistanceCm + delta),
                () -> promptNumericDialog(
                        isEnglish ? "Viewing Distance (cm)" : "Distância de Visionamento (cm)",
                        isEnglish ? "Enter distance in centimeters (100..1000):" : "Introduz a distância em centímetros (100..1000):",
                        state.viewingDistanceCm, 100, 1000,
                        val -> sendRoomGeom(state.screenInches, val)),
                dstTitleRef, dstSubRef);
        tvLblCalDist = dstTitleRef[0];
        tvSubCalDist = dstSubRef[0];

        btnResetIris = makeFlatButton("Repor este F-Stop para Valores de Fábrica", v -> {
            hapticFirm();
            sendCmd(RemoteProtocol.CMD_RESET_IRIS_SLOT, 0, 0, 0, false);
        });
        LinearLayout.LayoutParams rstLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        rstLp.topMargin = dp(12);
        calCard.addView(btnResetIris, rstLp);
        col.addView(calCard, cardLp());

        // Card 3: Diode Curve & Low-Laser RGB Trim
        LinearLayout trimCard = makeCard();
        tvSecCalCurve = makeSectionLabel("Curva Eletro-Ótica dos Díodos (< 18% Laser)");
        trimCard.addView(tvSecCalCurve);
        LinearLayout cvRow = new LinearLayout(this);
        cvRow.setOrientation(LinearLayout.HORIZONTAL);
        cvRow.setPadding(0, dp(6), 0, dp(12));
        for (int i = 0; i < 3; i++) {
            final int cv = i;
            Button b = makeFlatButton(RemoteProtocol.LASER_CURVE_LABELS[i], v -> {
                hapticShort();
                state.laserCurveMode = cv;
                sendCmd(RemoteProtocol.CMD_SET_LASER_CURVE, cv, 0, 0, false);
                renderState(15);
            });
            curveBtns[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) lp.leftMargin = dp(5);
            cvRow.addView(b, lp);
        }
        trimCard.addView(cvRow);

        trimCard.addView(divider());

        LinearLayout trimHdr = makeHeaderRow("Low-Laser RGB Trim (< 250/1000)");
        trimHdr.setPadding(0, dp(10), 0, dp(4));
        tvTrimBlend = makeRightMonoLabel();
        trimHdr.addView(tvTrimBlend);
        trimCard.addView(trimHdr);

        TextView[] rOut = new TextView[1];
        sbTrimR = addRgbTrimSlider(trimCard, "R", COL_RED, rOut);
        tvTrimR = rOut[0];

        TextView[] gOut = new TextView[1];
        sbTrimG = addRgbTrimSlider(trimCard, "G", COL_GREEN, gOut);
        tvTrimG = gOut[0];

        TextView[] bOut = new TextView[1];
        sbTrimB = addRgbTrimSlider(trimCard, "B", COL_CYAN, bOut);
        tvTrimB = bOut[0];

        btnResetTrim = makeFlatButton("Reset RGB Trim (0% / 0% / 0%)", v -> {
            hapticShort();
            state.trimRedPct = 0;
            state.trimGreenPct = 0;
            state.trimBluePct = 0;
            sendCmd(RemoteProtocol.CMD_SET_RGB_TRIM, 0, 0, 0, false);
            renderState(15);
        });
        LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        rtLp.topMargin = dp(10);
        trimCard.addView(btnResetTrim, rtLp);

        col.addView(trimCard, cardLp());
        return col;
    }

    private void applyLanguageTexts() {
        if (btnLang != null) btnLang.setText(isEnglish ? "PT ⇄ EN" : "EN ⇄ PT");
        if (tabBtns[0] != null) tabBtns[0].setText("1. Cinema");
        if (tabBtns[1] != null) tabBtns[1].setText(isEnglish ? "2. Telemetry" : "2. Telemetria");
        if (tabBtns[2] != null) tabBtns[2].setText(isEnglish ? "3. Calibration" : "3. Calibração");
        if (tvMiniLblLaser != null) tvMiniLblLaser.setText("Laser");
        if (tvMiniLblNits != null) tvMiniLblNits.setText(isEnglish ? "Peak" : "Pico");
        if (tvMiniLblCr != null) tvMiniLblCr.setText(isEnglish ? "Contrast" : "Contraste");
        if (tvMiniLblTemp != null) tvMiniLblTemp.setText("Temp");
        if (tvSecIris != null) tvSecIris.setText(isEnglish ? "Physical Iris (Manual)" : "Íris Física (Manual)");
        if (tvSecEngineMode != null) tvSecEngineMode.setText(isEnglish ? "Auto Optical Mode (A/B Test)" : "Modo Ótico Auto (A/B Teste)");
        if (tvSecShadow != null) tvSecShadow.setText(isEnglish ? "Shadow Detail (Shadow Separation)" : "Shadow Detail (Separação de Sombra)");
        if (tvSecToe != null) tvSecToe.setText(isEnglish ? "Dark-Toe Pull (Simultaneous Contrast)" : "Dark-Toe Pull (Contraste Simultâneo)");
        if (tvSecSubMask != null) tvSecSubMask.setText(isEnglish ? "Bottom Subtitle Mask" : "Máscara Inferior de Legendas");
        if (tvSecFftb != null) tvSecFftb.setText("FFTB Total Blackout (0.0000 nits)");
        if (tvSubFftbSens != null) tvSubFftbSens.setText(isEnglish ? "Black Sensitivity" : "Sensibilidade de Preto");
        if (tvSubFftbFade != null) tvSubFftbFade.setText(isEnglish ? "Transition Speed (Fade)" : "Velocidade de Transição (Fade)");
        if (tvSecOsd != null) tvSecOsd.setText(isEnglish ? "Projector On-Screen Overlays" : "Overlays no Ecrã do Projetor");
        if (btnProjPanel != null) btnProjPanel.setText(isEnglish ? "Quick-Tune OSD" : "Quick-Tune Tela");
        if (tvSecTeleLaser != null) tvSecTeleLaser.setText(isEnglish ? "RAM Laser Power" : "Potência Laser em RAM");
        if (tvSecTeleLut != null) tvSecTeleLut.setText(isEnglish ? "256-pt Hardware LUT Curve" : "Curva Hardware 256-pt LUT");
        if (tvSubSeqOut != null) tvSubSeqOut.setText(isEnglish ? "Optical Out & Seq. Black" : "Saída Ótica & Preto Seq.");
        if (tvSubIntraAnsi != null) tvSubIntraAnsi.setText(isEnglish ? "Intra-Scene (w/ ANSI)" : "Intra-Cena (c/ ANSI)");
        if (tvSecTeleVss != null) tvSecTeleVss.setText(isEnglish ? "Scene Analysis (VSS) & Laser Diodes" : "Análise de Cena (VSS) & Díodos Laser");
        if (tvSecCalSlot != null) tvSecCalSlot.setText(isEnglish ? "Select F-Stop to Calibrate (Per-Slot Memory)" : "Selecionar F-Stop a Calibrar (Memória Independente)");
        if (tvSecCalMeas != null) tvSecCalMeas.setText(isEnglish ? "Colorimeter Measurements (Tap value to edit)" : "Medições do Colorímetro (Toca no valor p/ teclado)");
        if (tvLblCalScreen != null) tvLblCalScreen.setText(isEnglish ? "Screen Size (16:9)" : "Tamanho da Tela (16:9)");
        if (tvLblCalDist != null) tvLblCalDist.setText(isEnglish ? "Viewing Distance" : "Distância de Visionamento");
        if (tvSubCalDist != null) tvSubCalDist.setText(isEnglish ? "100 .. 1000 cm (e.g. 420 = 4.20 m)" : "100 .. 1000 cm (ex: 420 = 4.20 m)");
        if (btnResetIris != null) btnResetIris.setText(isEnglish ? "Reset This F-Stop to Factory Defaults" : "Repor este F-Stop para Valores de Fábrica");
        if (tvSecCalCurve != null) tvSecCalCurve.setText(isEnglish ? "Diode Electro-Optical Curve (< 18% Laser)" : "Curva Eletro-Ótica dos Díodos (< 18% Laser)");
    }

    // --- State Rendering ---

    private void renderState(int latencyMs) {
        String sigLabel = state.hdrFormatLabel();
        if (state.isHdr) {
            String dtm = state.hdrDyTone > 0 ? " • DTM ON" : (state.hdrDyTone == 0 ? " • DTM OFF" : "");
            tvSigBadge.setText(sigLabel + dtm);
            tvSigBadge.setTextColor(COL_AMBER);
        } else {
            tvSigBadge.setText("SDR");
            tvSigBadge.setTextColor(COL_CYAN);
        }
        tvTapBadge.setText(state.serviceRunning
                ? (state.vssOpen ? (state.vssIsMonOut ? "MON_OUT" : "MAIN") : "VSS WAIT")
                : "IDLE");

        StringBuilder alerts = new StringBuilder();
        if (state.tempUltraHigh) {
            alerts.append(isEnglish
                    ? "Projector system temperature is very high!"
                    : "Temperatura do projetor muito elevada!");
        }
        if (state.isDolbyVision) {
            if (alerts.length() > 0) alerts.append("\n");
            alerts.append(isEnglish
                    ? "Dolby Vision active (proprietary 3D-LUT pipeline)."
                    : "Dolby Vision ativo (pipeline 3D-LUT próprio).");
        }
        if (alerts.length() > 0) {
            tvAlertBanner.setText(alerts.toString());
            tvAlertBanner.setVisibility(View.VISIBLE);
        } else {
            tvAlertBanner.setVisibility(View.GONE);
        }

        styleButton(btnEngine,
                state.enabled ? "ENGINE: ON" : "ENGINE: OFF",
                state.enabled ? COL_GREEN_BG : COL_RED_BG,
                state.enabled ? COL_GREEN : COL_RED,
                state.enabled ? COL_GREEN : COL_RED);

        styleButton(btnBypass,
                state.bypassActive ? "BYPASS: ORIGINAL" : (isEnglish ? "BYPASS A/B: ACTIVE" : "BYPASS A/B: ATIVO"),
                state.bypassActive ? COL_AMBER_BG : COL_ELEVATED,
                state.bypassActive ? COL_AMBER : COL_BORDER,
                state.bypassActive ? COL_AMBER : COL_TEXT);

        int safeCeil = Math.max(100, state.ceilingLaser);
        double wEff = state.measuredPeakNits * (safeCeil / 1000.0);
        double optRatio = state.laserBlanked ? 0.0 : Math.max(0.003, Math.min(1.0, state.targetOpticalRatio));
        double estPeakNits = state.laserBlanked ? 0.0 : (wEff * optRatio);
        double seqBlackNits = state.laserBlanked ? 0.0
                : ((wEff / Math.max(1.0, state.nativeContrastRatio)) * optRatio);
        double seqCr = state.laserBlanked ? Double.POSITIVE_INFINITY
                : (state.nativeContrastRatio / optRatio);
        double realIntraBlack = state.laserBlanked ? 0.0 : (seqBlackNits + state.intraSceneScatterNits);
        double intraCr = (state.laserBlanked || realIntraBlack <= 1e-7)
                ? Double.POSITIVE_INFINITY : (wEff / realIntraBlack);

        tvMiniLaser.setText(state.laserBlanked ? "OFF (0)"
                : String.format(Locale.US, "%d/%d", state.appliedLaser, safeCeil));
        tvMiniNits.setText(String.format(Locale.US, "%.1f n", estPeakNits));
        tvMiniCr.setText(state.laserBlanked ? "∞ : 1"
                : (seqCr >= 10000.0
                    ? String.format(Locale.US, "%.1fk:1", seqCr / 1000.0)
                    : String.format(Locale.US, "%.0f:1", seqCr)));
        tvMiniTemp.setText(state.systemTempC >= 0f
                ? String.format(Locale.US, "%.0f°C", state.systemTempC)
                : "--");
        tvMiniTemp.setTextColor(state.tempUltraHigh ? COL_RED : (state.systemTempC >= 60f ? COL_AMBER : COL_TEXT));

        // Tab 1: Cinema
        tvIrisSummary.setText(String.format(Locale.US, "%dn • %d:1 • %d ANSI",
                state.measuredPeakNits, state.nativeContrastRatio, state.ansiContrastRatio));

        if (tvModeSummary != null) {
            if (state.engineMode == RemoteProtocol.ENGINE_MODE_AUTO_NATIVE) {
                tvModeSummary.setText("0-Clip");
            } else if (state.engineMode == RemoteProtocol.ENGINE_MODE_AUTO_PLUS) {
                tvModeSummary.setText("Dynamic Pop");
            } else {
                tvModeSummary.setText("Manual (" + state.engineMode + ")");
            }
        }
        if (modeBtns[0] != null) styleChoiceChip(modeBtns[0], state.engineMode == RemoteProtocol.ENGINE_MODE_AUTO_NATIVE);
        if (modeBtns[1] != null) styleChoiceChip(modeBtns[1], state.engineMode == RemoteProtocol.ENGINE_MODE_AUTO_PLUS);

        for (int i = 0; i < 6; i++) {
            styleChoiceChip(irisBtns[i], i == state.irisMode);
            styleChoiceChip(calIrisBtns[i], i == state.irisMode);
        }
        for (int i = 0; i < 4; i++) {
            styleChoiceChip(shadowBtns[i], i == state.shadowExpansion);
            styleChoiceChip(fftbSensBtns[i], i == state.fftbSensitivity);
            styleChoiceChip(fftbFadeBtns[i], i == state.fftbFadeMode);
        }
        for (int i = 0; i < RemoteProtocol.SIM_TOE_STOPS.length; i++) {
            styleChoiceChip(toeBtns[i], RemoteProtocol.SIM_TOE_STOPS[i] == state.simContrastToePct);
        }
        for (int i = 0; i < RemoteProtocol.SUBTITLE_STOPS.length; i++) {
            styleChoiceChip(subMaskBtns[i], RemoteProtocol.SUBTITLE_STOPS[i] == state.subtitleMaskPct);
        }
        styleToggleChip(btnFftbToggle, state.fftbEnabled);
        styleButton(btnProjHud, (isEnglish ? "Screen HUD: " : "HUD na Tela: ") + (state.hudEnabled ? "ON" : "OFF"),
                state.hudEnabled ? COL_CYAN_BG : COL_ELEVATED,
                state.hudEnabled ? COL_CYAN : COL_BORDER,
                state.hudEnabled ? COL_CYAN : COL_MUTED);

        // Tab 2: Telemetry & Live LUT Curve
        tvTeleLaser.setText(state.laserBlanked
                ? "BLANKED (0.0000 nits)"
                : String.format(Locale.US, "%d / %d (L=%.3f)%s",
                    state.appliedLaser, safeCeil, state.targetOpticalRatio,
                    state.fastCutActive ? " [CUT]" : ""));

        float fillFrac = state.laserBlanked ? 0f
                : Math.max(0.01f, Math.min(1f, (float) state.appliedLaser / (float) safeCeil));
        LinearLayout parentTrack = (LinearLayout) laserFillBar.getParent();
        if (parentTrack != null && parentTrack.getChildCount() == 2) {
            LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) laserFillBar.getLayoutParams();
            LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) parentTrack.getChildAt(1).getLayoutParams();
            if (Math.abs(flp.weight - fillFrac) > 0.005f) {
                flp.weight = fillFrac;
                slp.weight = 1f - fillFrac;
                parentTrack.requestLayout();
            }
        }
        tvTeleFloor.setText("Floor: " + state.effectiveFloorLaser);
        tvTeleFftb.setText("FFTB: " + state.fftbLabel());
        tvTeleCeil.setText((isEnglish ? "Ceiling: " : "Teto: ") + safeCeil);

        tvTeleLutHdr.setText(String.format(Locale.US, "%.2fx/%.1fx • Knee %.0f%%",
                state.linearGain, state.effectiveMaxGain, state.effectiveKnee * 100.0));
        lutCurveView.updateCurve(state.lutCurve17, state.effectiveKnee,
                state.trimRedPct, state.trimGreenPct, state.trimBluePct, state.appliedLaser);
        tvTeleLutSamples.setText(String.format(Locale.US,
                "[0]=%d   [16]=%d   [64]=%d   [128]=%d   [255]=%d",
                state.lutCurve17[0], state.lutCurve17[1], state.lutCurve17[4],
                state.lutCurve17[8], state.lutCurve17[16]));

        tvTeleOptOut.setText(String.format(Locale.US, "%.1f n  /  %.4f n", estPeakNits, seqBlackNits));
        tvTeleSeqCr.setText(state.laserBlanked ? "Seq: ∞ : 1 (FFTB)"
                : String.format(Locale.US, "Seq: %,.0f : 1", seqCr));
        tvTeleScatter.setText(String.format(Locale.US, "Scatter: +%.4f n", state.intraSceneScatterNits));
        tvTeleIntraCr.setText(Double.isInfinite(intraCr) ? "Real: ∞ : 1"
                : String.format(Locale.US, "Real: %,.0f : 1", intraCr));

        tvTeleScene.setText(String.format(Locale.US,
                "APL: %.2f%%   P90: %.1f%%   P99.5: %.1f%%",
                state.linearAplPct, state.p90Pct, state.p995Pct));
        tvTeleCrop.setText(String.format(Locale.US,
                "MaxRGB: %d   Crop: %s   Loop: %.1f ms",
                state.maxRgb, state.aspectCropLabel(), state.loopLatencyMs));
        String tempStr = state.systemTempC >= 0f
                ? String.format(Locale.US, "%.1f°C", state.systemTempC) : "--";
        tvTeleCurrents.setText(state.hwCurrentR >= 0
                ? String.format(Locale.US,
                    (isEnglish ? "HW Diodes: R=%d G=%d B=%d  •  Temp: %s" : "Díodos HW: R=%d G=%d B=%d  •  Temp: %s"),
                    state.hwCurrentR, state.hwCurrentG, state.hwCurrentB, tempStr)
                : ((isEnglish ? "HW Diodes: --  •  Temp: " : "Díodos HW: --  •  Temp: ") + tempStr));
        tvTeleHal.setText(String.format(Locale.US,
                "Lens:%s  DM:%s  LUT:%s  VSS:%s  HK:%s  PM:%d",
                state.lensDispMode == 2 ? "5seg" : "3seg",
                state.halDisplayReady ? "OK" : "--",
                state.halLutReady ? "OK" : "--",
                state.vssOpen ? "OK" : "--",
                state.hotkeyConnected ? "OK" : "OFF",
                state.pictureMode));

        // Tab 3: Calibration
        btnValNits.setText(state.measuredPeakNits + " nits");
        btnValCr.setText(state.nativeContrastRatio + " : 1");
        btnValAnsi.setText(state.ansiContrastRatio + " : 1");
        btnValScreen.setText(state.screenInches + "\"");
        btnValDist.setText(String.format(Locale.US, "%.2f m", state.viewingDistanceCm / 100.0));
        if (tvScreenFovSub != null) {
            tvScreenFovSub.setText(String.format(Locale.US, "40 .. 250\" (FOV: %.0f deg²)", state.screenAreaDeg2()));
        }
        for (int i = 0; i < 3; i++) {
            styleChoiceChip(curveBtns[i], i == state.laserCurveMode);
        }

        int blendPct = (int) Math.round(RemoteProtocol.lowLaserTrimBlend(state.appliedLaser) * 100.0);
        tvTrimBlend.setText(String.format(Locale.US,
                isEnglish ? "Current blend: %d%%" : "Blend atual: %d%%", blendPct));
        if (!trackingTrimSlider) {
            sbTrimR.setProgress(state.trimRedPct + 20);
            sbTrimG.setProgress(state.trimGreenPct + 20);
            sbTrimB.setProgress(state.trimBluePct + 20);
            tvTrimR.setText(String.format(Locale.US, "%+d%%", state.trimRedPct));
            tvTrimG.setText(String.format(Locale.US, "%+d%%", state.trimGreenPct));
            tvTrimB.setText(String.format(Locale.US, "%+d%%", state.trimBluePct));
        }
    }

    private void selectTab(int idx) {
        for (int i = 0; i < 3; i++) {
            tabContainers[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            boolean sel = (i == idx);
            tabBtns[i].setBackground(roundedBox(sel ? COL_CYAN_BG : COL_CARD,
                    sel ? COL_CYAN : COL_CARD, 0));
            tabBtns[i].setTextColor(sel ? COL_CYAN : COL_MUTED);
        }
    }

    private interface IntConsumer {
        void accept(int val);
    }

    private void sendIrisCal(int nits, int cr, int ansi) {
        hapticShort();
        int cNits = Math.max(50, Math.min(600, nits));
        int cCr = Math.max(1000, Math.min(20000, cr));
        int cAnsi = Math.max(150, Math.min(1500, Math.min(cCr - 100, ansi)));
        state.measuredPeakNits = cNits;
        state.nativeContrastRatio = cCr;
        state.ansiContrastRatio = cAnsi;
        sendCmd(RemoteProtocol.CMD_SET_IRIS_CAL, cNits, cCr, cAnsi, false);
        renderState(15);
    }

    private void sendRoomGeom(int inches, int distCm) {
        hapticShort();
        int cIn = Math.max(40, Math.min(250, inches));
        int cDist = Math.max(100, Math.min(1000, distCm));
        state.screenInches = cIn;
        state.viewingDistanceCm = cDist;
        sendCmd(RemoteProtocol.CMD_SET_ROOM_GEOM, cIn, cDist, 0, false);
        renderState(15);
    }

    private void promptNumericDialog(
            String title,
            String subtitle,
            int currentVal,
            final int minVal,
            final int maxVal,
            final IntConsumer onApply
    ) {
        hapticShort();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(6));

        TextView msg = new TextView(this);
        msg.setText(subtitle);
        msg.setTextColor(COL_MUTED);
        msg.setTextSize(13f);
        box.addView(msg);

        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(5) });
        input.setText(String.valueOf(currentVal));
        input.setSelection(input.getText().length());
        input.setTextColor(COL_TEXT);
        input.setTextSize(18f);
        input.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        input.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(input);

        dismissActiveCalDialog();
        AlertDialog dlg = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(title + " [" + state.irisLabel() + "]")
                .setView(box)
                .setNegativeButton(isEnglish ? "Cancel" : "Cancelar", null)
                .setPositiveButton(isEnglish ? "Apply" : "Aplicar", (d, w) -> {
                    String rawText = input.getText() != null ? input.getText().toString().trim() : "";
                    try {
                        int parsed = Integer.parseInt(rawText);
                        int clamped = Math.max(minVal, Math.min(maxVal, parsed));
                        onApply.accept(clamped);
                    } catch (NumberFormatException nfe) {
                        Toast.makeText(this,
                                (isEnglish ? "Invalid value (" : "Valor inválido (") + minVal + ".." + maxVal + ")",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .create();
        dlg.setOnDismissListener(d -> {
            if (activeCalDialog == d) {
                activeCalDialog = null;
            }
        });
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        activeCalDialog = dlg;
        dlg.show();
    }

    private Button addNumericCalRow(
            LinearLayout parent,
            String title,
            String rangeHint,
            final int negStep,
            final int posStep,
            final IntConsumer onStep,
            final Runnable onTapValue
    ) {
        return addNumericCalRow(parent, title, rangeHint, negStep, posStep, onStep, onTapValue, null, null);
    }

    private Button addNumericCalRow(
            LinearLayout parent,
            String title,
            String rangeHint,
            final int negStep,
            final int posStep,
            final IntConsumer onStep,
            final Runnable onTapValue,
            TextView[] outTitleRef,
            TextView[] outSubRef
    ) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(2));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(COL_TEXT);
        t1.setTextSize(13f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        if (outTitleRef != null && outTitleRef.length > 0) {
            outTitleRef[0] = t1;
        }
        TextView t2 = new TextView(this);
        t2.setText(rangeHint);
        t2.setTextColor(COL_MUTED);
        t2.setTextSize(11f);
        if (outSubRef != null && outSubRef.length > 0) {
            outSubRef[0] = t2;
        }
        labels.addView(t1);
        labels.addView(t2);
        row.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button bMinus = makeFlatButton(String.valueOf(negStep), v -> onStep.accept(negStep));
        bMinus.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);

        Button bVal = makeFlatButton("--", v -> onTapValue.run());
        bVal.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        styleButton(bVal, "--", COL_CYAN_BG, COL_CYAN, COL_CYAN);

        Button bPlus = makeFlatButton("+" + posStep, v -> onStep.accept(posStep));
        bPlus.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);

        LinearLayout.LayoutParams lpM = new LinearLayout.LayoutParams(dp(46), dp(38));
        LinearLayout.LayoutParams lpV = new LinearLayout.LayoutParams(dp(84), dp(38));
        lpV.leftMargin = dp(4);
        lpV.rightMargin = dp(4);
        LinearLayout.LayoutParams lpP = new LinearLayout.LayoutParams(dp(46), dp(38));

        row.addView(bMinus, lpM);
        row.addView(bVal, lpV);
        row.addView(bPlus, lpP);
        parent.addView(row);
        return bVal;
    }

    private SeekBar addRgbTrimSlider(LinearLayout parent, String chLabel, int chColor, TextView[] outValRef) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, 0);

        TextView lbl = new TextView(this);
        lbl.setText(chLabel);
        lbl.setTextColor(chColor);
        lbl.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        lbl.setTextSize(13.5f);
        row.addView(lbl, new LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.WRAP_CONTENT));

        SeekBar sb = new SeekBar(this);
        sb.setMax(40);
        sb.setProgress(20);

        final TextView valTv = new TextView(this);
        valTv.setText("+0%");
        valTv.setTextColor(COL_TEXT);
        valTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        valTv.setTextSize(12.5f);
        valTv.setGravity(Gravity.END);
        outValRef[0] = valTv;

        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || sbTrimR == null || sbTrimG == null || sbTrimB == null) return;
                int pct = progress - 20;
                valTv.setText(String.format(Locale.US, "%+d%%", pct));
                int r = sbTrimR.getProgress() - 20;
                int g = sbTrimG.getProgress() - 20;
                int b = sbTrimB.getProgress() - 20;
                state.trimRedPct = r;
                state.trimGreenPct = g;
                state.trimBluePct = b;
                sendCmd(RemoteProtocol.CMD_SET_RGB_TRIM, r, g, b, true);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) { trackingTrimSlider = true; }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                trackingTrimSlider = false;
                sendCmd(RemoteProtocol.CMD_SET_RGB_TRIM,
                        sbTrimR.getProgress() - 20,
                        sbTrimG.getProgress() - 20,
                        sbTrimB.getProgress() - 20,
                        false);
            }
        });

        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(valTv, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row);
        return sb;
    }

    private void sendCmd(int cmdId, int v1, int v2, int v3, boolean coalescable) {
        bleClient.sendCommand(cmdId, v1, v2, v3, coalescable);
    }

    private void hapticShort() {
        vibratePattern(new long[]{ 0, 16 }, -1);
    }

    private void hapticFirm() {
        vibratePattern(new long[]{ 0, 42 }, -1);
    }

    private void hapticDouble() {
        vibratePattern(new long[]{ 0, 24, 55, 28 }, -1);
    }

    private void vibratePattern(long[] pattern, int repeat) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, repeat));
            } else {
                vibrator.vibrate(pattern, repeat);
            }
        } catch (Throwable ignored) {}
    }

    private LinearLayout makeTabContainer() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(12), dp(12), dp(24));
        return col;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(13), dp(11), dp(13), dp(12));
        card.setBackground(roundedBox(COL_CARD, COL_BORDER, 14));
        return card;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        return lp;
    }

    private LinearLayout makeHeaderRow(String title) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = makeSectionLabel(title);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_TEXT);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView makeSubLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COL_MUTED);
        tv.setTextSize(11.5f);
        tv.setPadding(0, dp(8), 0, dp(4));
        return tv;
    }

    private TextView makeRightMonoLabel() {
        TextView tv = new TextView(this);
        tv.setTextColor(COL_MUTED);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        return tv;
    }

    private TextView makeMonoValueText() {
        TextView tv = new TextView(this);
        tv.setTextColor(COL_TEXT);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        return tv;
    }

    private TextView makeMonoSubText() {
        TextView tv = new TextView(this);
        tv.setTextColor(COL_MUTED);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        return tv;
    }

    private TextView makeBadge(String text, int bgCol, int textCol) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(textCol);
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        tv.setBackground(roundedBox(bgCol, COL_BORDER, 8));
        return tv;
    }

    private TextView addMiniMeter(LinearLayout row, String label, String initVal, int leftMargin, TextView[] outLblRef) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(4), dp(5), dp(4), dp(5));
        box.setBackground(roundedBox(COL_OLED_BLACK, COL_BORDER, 10));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(COL_MUTED);
        l.setTextSize(10.5f);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        if (outLblRef != null && outLblRef.length > 0) {
            outLblRef[0] = l;
        }

        TextView v = new TextView(this);
        v.setText(initVal);
        v.setTextColor(COL_TEXT);
        v.setTextSize(12f);
        v.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        v.setGravity(Gravity.CENTER_HORIZONTAL);

        box.addView(l);
        box.addView(v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = leftMargin;
        row.addView(box, lp);
        return v;
    }

    private Button makeFlatButton(String label, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(12f);
        b.setTextColor(COL_TEXT);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(6), dp(2), dp(6), dp(2));
        if (Build.VERSION.SDK_INT >= 21) {
            b.setStateListAnimator(null);
        }
        b.setBackground(roundedBox(COL_ELEVATED, COL_BORDER, 10));
        b.setOnClickListener(onClick);
        return b;
    }

    private void styleChoiceChip(Button b, boolean active) {
        if (b == null) return;
        b.setBackground(roundedBox(active ? COL_CYAN_BG : COL_ELEVATED,
                active ? COL_CYAN : COL_BORDER, 10));
        b.setTextColor(active ? COL_CYAN : COL_TEXT);
        b.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void styleToggleChip(Button b, boolean on) {
        if (b == null) return;
        b.setText(on ? "ON" : "OFF");
        b.setBackground(roundedBox(on ? COL_CYAN_BG : COL_ELEVATED,
                on ? COL_CYAN : COL_BORDER, 10));
        b.setTextColor(on ? COL_CYAN : COL_MUTED);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    }

    private void styleButton(Button b, String text, int bg, int stroke, int textCol) {
        if (b == null) return;
        b.setText(text);
        b.setBackground(roundedBox(bg, stroke, 12));
        b.setTextColor(textCol);
    }

    private GradientDrawable roundedBox(int fillCol, int strokeCol, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillCol);
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(dp(1), strokeCol);
        return gd;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(COL_BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private View dividerWithMargin() {
        View v = new View(this);
        v.setBackgroundColor(COL_BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}