package org.tailremote.android;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

public final class MainActivity extends Activity {
    static final int BG = 0xff09090b;
    static final int SURFACE = 0xff141417;
    static final int LINE = 0xff27272a;
    static final int INK = 0xfff4f4f5;
    static final int FAINT = 0xffa1a1aa;
    static final int BLUE = 0xff3b82f6;
    static final int BLUE_LIGHT = 0xff93c5fd;
    static final int QR_IMAGE = 110;
    static final int CAMERA_PERMISSION = 111;
    static final int UPLOAD = 120;
    static final int DOWNLOAD = 121;

    private SharedPreferences prefs;
    private JSONArray devices = new JSONArray();
    private Viewer viewer;
    private QrScanner scanner;
    private boolean scannerOpen;
    private LinearLayout homeColumn;
    private LinearLayout deviceList;
    private String filter = "";

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        prefs = getSharedPreferences("tailremote", MODE_PRIVATE);
        try { devices = new JSONArray(prefs.getString("devices", "[]")); }
        catch (JSONException ignored) { devices = new JSONArray(); }
        JSONObject loaded = Core.devices(devices, "list", "", "");
        devices = loaded.optJSONArray("value");
        if (devices == null) devices = new JSONArray();
        home();
        acceptShare(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        acceptShare(intent);
    }

    private void acceptShare(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        CharSequence value = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        // Avoid retaining a pairing link in this activity's saved launch intent.
        intent.removeExtra(Intent.EXTRA_TEXT);
        if (value == null || value.length() > 4096) return;
        if (viewer != null || scannerOpen) home();
        connectDialog(value.toString());
    }

    int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    GradientDrawable box(int fill, int stroke, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) shape.setStroke(dp(1), stroke);
        return shape;
    }

    TextView label(CharSequence text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(true);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    Button button(CharSequence text, boolean primary) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(14);
        btn.setTextColor(primary ? 0xff071322 : INK);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(13), 0, dp(13), 0);
        btn.setMinimumHeight(dp(48));
        btn.setMinWidth(dp(48));
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                box(primary ? BLUE_LIGHT : SURFACE, primary ? Color.TRANSPARENT : LINE, 10), null));
        return btn;
    }

    Button icon(String icon, int description) {
        Button view = button(icon, false);
        view.setTextSize(21);
        view.setPadding(0, 0, 0, 0);
        view.setContentDescription(getString(description));
        return view;
    }

    ImageButton toolbarIcon(int image, int description) {
        ImageButton view = new ImageButton(this);
        view.setImageResource(image);
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setContentDescription(getString(description));
        view.setTooltipText(getString(description));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), box(SURFACE, LINE, 10), null));
        return view;
    }

    boolean mouseDockVisible() { return prefs.getBoolean("mouse_dock_visible", true); }

    void setMouseDockVisible(boolean visible) { prefs.edit().putBoolean("mouse_dock_visible", visible).apply(); }

    void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        parent.addView(child, lp);
    }

    void gap(LinearLayout parent, int size) { parent.addView(new View(this), dp(size), 1); }

    void mount(View content) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();
    }

    EditText entry(int hint, boolean address) {
        EditText text = new EditText(this);
        text.setTextColor(INK);
        text.setHintTextColor(FAINT);
        text.setHint(hint);
        text.setTextSize(15);
        text.setSingleLine(true);
        text.setSaveEnabled(false);
        text.setPadding(dp(13), dp(10), dp(13), dp(10));
        text.setMinHeight(dp(49));
        text.setBackground(box(BG, 0xff3f3f46, 10));
        if (address) {
            text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            text.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            text.setFilters(new InputFilter[] { new InputFilter.LengthFilter(4096) });
        }
        return text;
    }

    void home() {
        if (viewer != null) {
            viewer.close();
            viewer = null;
        }
        stopScanner();
        scannerOpen = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_SECURE);
        immersive(false);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        homeColumn = column();
        homeColumn.setPadding(dp(20), dp(14), dp(20), dp(24));
        FrameLayout centered = new FrameLayout(this);
        centered.addView(homeColumn, new FrameLayout.LayoutParams(homeWidth(), -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        scroll.addView(centered, new ScrollView.LayoutParams(-1, -2));

        LinearLayout header = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        header.addView(logo, dp(42), dp(42));
        gap(header, 10);
        header.addView(label("TailRemote", 23, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = icon("⋯", R.string.settings);
        settings.setOnClickListener(v -> settings());
        header.addView(settings, dp(48), dp(48));
        add(homeColumn, header, 0);

        LinearLayout card = column();
        card.setBackground(box(SURFACE, LINE, 17));
        card.setPadding(dp(17), dp(18), dp(17), dp(17));
        add(card, label(getString(R.string.hero), 24, INK, true), 0);
        add(card, label(getString(R.string.hero_body), 14, FAINT, false), 6);
        Button connect = button(getText(R.string.connect), true);
        connect.setOnClickListener(v -> connectDialog(""));
        add(card, connect, 17);
        Button scan = button(getText(R.string.scan), false);
        scan.setOnClickListener(v -> scannerScreen());
        add(card, scan, 8);
        add(homeColumn, card, 20);

        add(homeColumn, label(getString(R.string.devices), 20, INK, true), 24);
        if (devices.length() > 1) {
            EditText search = entry(R.string.search, false);
            search.setText(filter);
            search.addTextChangedListener(new TextWatcher() {
                @Override public void afterTextChanged(Editable text) { filter = text.toString(); renderDevices(); }
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            });
            add(homeColumn, search, 9);
        } else {
            filter = "";
        }
        deviceList = column();
        add(homeColumn, deviceList, 10);
        renderDevices();
        scroll.setFocusableInTouchMode(true);
        scroll.requestFocus();
        mount(scroll);
    }

    private int homeWidth() {
        return getResources().getConfiguration().screenWidthDp > 580 ? dp(560) : -1;
    }

    private void renderDevices() {
        deviceList.removeAllViews();
        String query = filter.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < devices.length(); i++) {
            JSONObject device = devices.optJSONObject(i);
            String name = device.optString("name");
            String origin = device.optString("origin");
            if (!query.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(query)
                    && !origin.toLowerCase(Locale.ROOT).contains(query)) continue;
            boolean direct = origin.startsWith("http://");
            LinearLayout tile = row();
            tile.setBackground(box(SURFACE, LINE, 13));
            tile.setPadding(dp(11), dp(7), dp(7), dp(7));

            TextView mark = label(device.optBoolean("favorite") ? "★" : "▣", 18, BLUE_LIGHT, true);
            mark.setGravity(Gravity.CENTER);
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            mark.setBackground(box(0xff19283e, Color.TRANSPARENT, 9));
            tile.addView(mark, dp(38), dp(38));
            gap(tile, 10);
            LinearLayout details = column();
            TextView title = label(name, 16, INK, true);
            title.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
            add(details, title, 0);
            TextView address = label(origin.substring(origin.indexOf("://") + 3), 13, FAINT, false);
            address.setTextDirection(View.TEXT_DIRECTION_LTR);
            add(details, address, 0);
            add(details, label(getString(direct ? R.string.direct : R.string.https), 11, direct ? 0xfffbbf77 : BLUE_LIGHT, true), 2);
            tile.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
            Button menu = icon("⋯", R.string.device_menu);
            menu.setContentDescription(getString(R.string.device_menu) + " · " + name);
            menu.setOnClickListener(v -> deviceMenu(menu, device));
            tile.addView(menu, dp(48), dp(48));
            tile.setFocusable(true);
            tile.setOnClickListener(v -> {
                JSONObject parsed = Core.endpoint(origin).optJSONObject("value");
                if (parsed != null) confirmConnect(parsed, true, name);
            });
            add(deviceList, tile, deviceList.getChildCount() == 0 ? 0 : 7);
        }
        if (deviceList.getChildCount() == 0) {
            LinearLayout empty = column();
            empty.setBackground(box(BG, LINE, 13));
            empty.setPadding(dp(16), dp(16), dp(16), dp(16));
            add(empty, label(getString(query.isEmpty() ? R.string.empty : R.string.no_results), 15, INK, true), 0);
            if (query.isEmpty()) add(empty, label(getString(R.string.empty_body), 14, FAINT, false), 4);
            add(deviceList, empty, 0);
        }
    }

    private void deviceMenu(View anchor, JSONObject item) {
        String origin = item.optString("origin");
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, 1, 0, item.optBoolean("favorite") ? R.string.unfavorite : R.string.favorite);
        popup.getMenu().add(0, 2, 1, R.string.rename);
        popup.getMenu().add(0, 3, 2, R.string.forget);
        popup.setOnMenuItemClickListener(selected -> {
            switch (selected.getItemId()) {
                case 1 -> { if (updateDevices("favorite", origin, "")) renderDevices(); }
                case 2 -> rename(item);
                case 3 -> { if (updateDevices("remove", origin, "")) home(); }
                default -> { return false; }
            }
            return true;
        });
        popup.show();
    }

    private void rename(JSONObject item) {
        EditText name = entry(R.string.name, false);
        name.setText(item.optString("name"));
        name.setSelectAllOnFocus(true);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.rename)
                .setView(dialogBody(name)).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> {
            if (updateDevices("rename", item.optString("origin"), name.getText().toString())) {
                dialog.dismiss();
                renderDevices();
            }
        }));
        showKeyboardDialog(dialog, name);
    }

    private boolean updateDevices(String action, String origin, String name) {
        JSONObject result = Core.devices(devices, action, origin, name);
        JSONArray updated = result.optJSONArray("value");
        if (updated == null) {
            toast(error(result.optString("error")));
            return false;
        }
        devices = updated;
        prefs.edit().putString("devices", devices.toString()).apply();
        return true;
    }

    private LinearLayout dialogBody(View first) {
        LinearLayout body = column();
        body.setPadding(dp(22), dp(12), dp(22), 0);
        add(body, first, 0);
        return body;
    }

    private void showKeyboardDialog(AlertDialog dialog, EditText text) {
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        text.requestFocus();
        dialog.show();
    }

    private void connectDialog(String prefill) {
        EditText address = entry(R.string.address, true);
        address.setText(prefill);
        address.setSelection(address.length());
        CheckBox save = new CheckBox(this);
        save.setText(R.string.remember);
        save.setChecked(true);
        LinearLayout body = dialogBody(address);
        add(body, save, 8);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.connect).setView(body)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.connect, null).create();
        Runnable connect = () -> {
            JSONObject result = Core.endpoint(address.getText().toString());
            JSONObject ep = result.optJSONObject("value");
            if (ep == null) {
                address.setError(getString(error(result.optString("error"))));
                return;
            }
            dialog.dismiss();
            confirmConnect(ep, save.isChecked(), ep.optString("label"));
        };
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b -> connect.run()));
        address.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            connect.run();
            return true;
        });
        if (prefill.isEmpty()) showKeyboardDialog(dialog, address);
        else dialog.show();
    }

    private void confirmConnect(JSONObject ep, boolean remember, String label) {
        if (!ep.optBoolean("direct")) {
            open(ep, remember, label);
            return;
        }
        new AlertDialog.Builder(this).setTitle(R.string.direct_title)
                .setMessage(getString(R.string.direct_body, ep.optString("address")))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.connect_anyway, (d, w) -> open(ep, remember, label)).show();
    }

    private void open(JSONObject ep, boolean remember, String label) {
        stopScanner();
        scannerOpen = false;
        if (remember) updateDevices("remember", ep.optString("origin"), label);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        viewer = new Viewer(this, ep, label);
        viewer.show();
    }

    void immersive(boolean enabled) {
        if (Build.VERSION.SDK_INT >= 30) {
            var controller = getWindow().getDecorView().getWindowInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (enabled) controller.hide(WindowInsets.Type.systemBars());
                else controller.show(WindowInsets.Type.systemBars());
            }
        } else {
            int layout = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            int hide = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            getWindow().getDecorView().setSystemUiVisibility(enabled ? layout | hide : 0);
        }
    }

    private void settings() {
        new AlertDialog.Builder(this).setTitle(R.string.settings).setMessage(R.string.version)
                .setNegativeButton(android.R.string.ok, null)
                .setNeutralButton(R.string.clear_logins, (d, w) -> new AlertDialog.Builder(this)
                        .setTitle(R.string.clear_logins).setMessage(R.string.clear_logins_body)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, (confirm, which) -> {
                            WebStorage.getInstance().deleteAllData();
                            CookieManager.getInstance().removeAllCookies(ignored -> {
                                CookieManager.getInstance().flush();
                                toast(R.string.cleared);
                            });
                        }).show()).show();
    }

    private void scannerScreen() {
        scannerOpen = true;
        LinearLayout screen = column();
        screen.setPadding(dp(20), dp(14), dp(20), dp(16));
        LinearLayout header = row();
        Button back = icon("‹", R.string.cancel);
        back.setOnClickListener(v -> home());
        header.addView(back, dp(48), dp(48));
        gap(header, 11);
        header.addView(label(getString(R.string.scan), 23, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        add(screen, header, 0);
        add(screen, label(getString(R.string.qr_hint), 15, FAINT, false), 10);
        scanner = new QrScanner(this, this::scanned);
        LinearLayout.LayoutParams previewLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        previewLayout.topMargin = dp(13);
        screen.addView(scanner, previewLayout);
        Button choose = button(getString(R.string.choose_image), true);
        choose.setOnClickListener(v -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
            try { startActivityForResult(picker, QR_IMAGE); }
            catch (RuntimeException e) { toast(R.string.qr_error); }
        });
        add(screen, choose, 13);
        mount(screen);
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanner.resume();
        else requestPermissions(new String[] { Manifest.permission.CAMERA }, CAMERA_PERMISSION);
    }

    private void stopScanner() {
        if (scanner != null) {
            scanner.shutdown();
            scanner = null;
        }
    }

    private void scanned(JSONObject endpoint) {
        if (!scannerOpen) return;
        if (endpoint == null) {
            toast(R.string.qr_error);
            return;
        }
        home();
        connectDialog(endpoint.optString("url"));
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != CAMERA_PERMISSION || scanner == null) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) scanner.resume();
        else toast(R.string.camera_denied);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == QR_IMAGE && result == RESULT_OK && data != null && scanner != null) {
            Uri uri = data.getData();
            if (uri != null && "content".equals(uri.getScheme())) scanner.decodeImage(uri);
        } else if (viewer != null) {
            viewer.activityResult(request, result, data);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (scanner != null && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanner.resume();
        if (viewer != null) viewer.resume();
    }

    @Override protected void onPause() {
        if (scanner != null) scanner.pause();
        if (viewer != null) viewer.pause();
        super.onPause();
    }

    @Override protected void onStop() {
        super.onStop();
        if (viewer != null && !viewer.waitingForPicker()) home();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (scanner != null) scanner.rotate();
        if (viewer == null && !scannerOpen && homeColumn != null) {
            var lp = homeColumn.getLayoutParams();
            lp.width = homeWidth();
            homeColumn.setLayoutParams(lp);
        }
    }

    @Override public void onBackPressed() {
        if (viewer != null && viewer.handleBack()) return;
        if (viewer != null || scannerOpen) home();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        stopScanner();
        if (viewer != null) viewer.close();
        super.onDestroy();
    }

    private int error(String error) {
        return switch (error) {
            case "address" -> R.string.bad_address;
            case "private" -> R.string.bad_private;
            case "link" -> R.string.bad_link;
            case "name" -> R.string.bad_name;
            case "limit" -> R.string.device_limit;
            default -> R.string.generic_error;
        };
    }

    void toast(int message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
