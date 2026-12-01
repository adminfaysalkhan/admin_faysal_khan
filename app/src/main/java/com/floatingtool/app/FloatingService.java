package com.floatingtool.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;

public class FloatingService extends Service {

    private static final String CHANNEL_ID = "floating_channel";
    private static final int NOTIF_ID = 101;

    private WindowManager wm;
    private ImageView icon;
    private WindowManager.LayoutParams lp;
    private int sizePx;

    // ---- পপ-আপ প্যানেল ----
    private static final String PREFS = "tool_prefs";
    private FrameLayout panel;
    private EditText etPassword, etUrl;
    private TextView tvCount;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        showIcon();
        return START_STICKY;
    }

    // অ্যাপ রিসেন্ট থেকে কেটে দিলেও সার্ভিস চলতে থাকবে
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "টুলস", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }

        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification n = b.setContentTitle("ফ্লোটিং টুল চালু আছে")
                .setContentText("বন্ধ করতে অ্যাপ খুলে সুইচ অফ করুন")
                .setSmallIcon(R.drawable.ic_star)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void showIcon() {
        if (icon != null) return;

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        float d = getResources().getDisplayMetrics().density;
        sizePx = (int) (60 * d);

        icon = new ImageView(this);
        icon.setBackgroundResource(R.drawable.bg_float_icon);
        icon.setImageResource(R.drawable.ic_star);
        int pad = (int) (14 * d);
        icon.setPadding(pad, pad, pad, pad);

        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        lp = new WindowManager.LayoutParams(
                sizePx, sizePx, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        lp.x = dm.widthPixels - sizePx - (int) (12 * d);
        lp.y = (int) (240 * d);

        icon.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float touchX, touchY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                DisplayMetrics m = getResources().getDisplayMetrics();
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        touchX = e.getRawX();
                        touchY = e.getRawY();
                        moved = false;
                        v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(100).start();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - touchX) > 10 * m.density
                                || Math.abs(e.getRawY() - touchY) > 10 * m.density) moved = true;
                        int nx = startX + (int) (e.getRawX() - touchX);
                        int ny = startY + (int) (e.getRawY() - touchY);
                        lp.x = Math.max(0, Math.min(nx, m.widthPixels - sizePx));
                        lp.y = Math.max(0, Math.min(ny, m.heightPixels - sizePx));
                        wm.updateViewLayout(v, lp);
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
                        if (!moved) openPanel();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
                        return true;
                }
                return false;
            }
        });

        wm.addView(icon, lp);

        // পপ-আপ অ্যানিমেশন
        icon.setScaleX(0f);
        icon.setScaleY(0f);
        icon.animate().scaleX(1f).scaleY(1f).setDuration(450)
                .setInterpolator(new OvershootInterpolator(2.2f)).start();
    }

    @Override
    public void onDestroy() {
        closePanel();
        if (icon != null && wm != null) {
            try {
                wm.removeView(icon);
            } catch (Exception ignored) {
            }
            icon = null;
        }
        super.onDestroy();
    }

    // =====================================================================
    //                         পপ-আপ প্যানেল
    // =====================================================================

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private class PanelRoot extends FrameLayout {
        PanelRoot(Context c) {
            super(c);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getAction() == KeyEvent.ACTION_UP) {
                closePanel();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
    }

    private EditText field(String hint, int inputType) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(0xAAFFFFFF);
        et.setTextColor(Color.WHITE);
        et.setTextSize(15);
        et.setInputType(inputType);
        et.setSingleLine(true);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x33FFFFFF);
        g.setCornerRadius(dp(12));
        g.setStroke(dp(1), 0x66FFFFFF);
        et.setBackground(g);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
        return et;
    }

    private TextView label(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13);
        tv.setPadding(dp(4), dp(14), 0, dp(6));
        return tv;
    }

    private void openPanel() {
        if (panel != null) return;
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);

        panel = new PanelRoot(this);
        panel.setBackgroundColor(0x99000000);
        panel.setOnClickListener(v -> closePanel());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(false);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        svLp.gravity = Gravity.CENTER;
        svLp.leftMargin = dp(18);
        svLp.rightMargin = dp(18);
        sv.setLayoutParams(svLp);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF6A11CB, 0xFFDD2476, 0xFFFF512F});
        bg.setCornerRadius(dp(22));
        card.setBackground(bg);
        card.setPadding(dp(18), dp(16), dp(18), dp(18));
        card.setOnClickListener(v -> { /* বাইরের ক্লিকে বন্ধ হওয়া আটকাতে */ });

        TextView title = new TextView(this);
        title.setText("✨ ফ্লোটিং টুল");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        card.addView(title);

        // ১) পাসওয়ার্ড
        card.addView(label("🔑 পাসওয়ার্ড"));
        etPassword = field("পাসওয়ার্ড দিন",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        etPassword.setText(sp.getString("password", ""));
        card.addView(etPassword);

        // ২) নাম্বারের অবস্থা (আপলোড এখন অ্যাপের ভিতর থেকে হয়)
        card.addView(label("📄 নাম্বার ফাইল"));
        tvCount = new TextView(this);
        tvCount.setTextColor(Color.WHITE);
        tvCount.setTextSize(14);
        tvCount.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable cg = new GradientDrawable();
        cg.setColor(0x33000000);
        cg.setCornerRadius(dp(12));
        tvCount.setBackground(cg);
        card.addView(tvCount);
        showCounts();

        Button btnOpen = new Button(this);
        btnOpen.setText("📂 নাম্বার আপলোড করতে অ্যাপ খুলুন");
        btnOpen.setTextColor(Color.WHITE);
        btnOpen.setTextSize(13);
        btnOpen.setAllCaps(false);
        btnOpen.setBackgroundResource(R.drawable.bg_button_ghost);
        btnOpen.setOnClickListener(v -> {
            Intent oi = new Intent(this, MainActivity.class);
            oi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(oi);
            closePanel();
        });
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        oLp.topMargin = dp(8);
        card.addView(btnOpen, oLp);

        // ৩) গুগল শিট এডিট URL
        card.addView(label("🔗 গুগল শিটের এডিট URL"));
        etUrl = field("https://docs.google.com/spreadsheets/d/.../edit",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etUrl.setText(sp.getString("sheet_url", ""));
        card.addView(etUrl);

        // ৪) সেভ বাটন
        Button btnSave = new Button(this);
        btnSave.setText("💾 সেভ");
        btnSave.setTextColor(Color.WHITE);
        btnSave.setTextSize(16);
        btnSave.setAllCaps(false);
        btnSave.setBackgroundResource(R.drawable.bg_button);
        btnSave.setOnClickListener(v -> savePanel());
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(50));
        sLp.topMargin = dp(20);
        card.addView(btnSave, sLp);

        sv.addView(card);
        panel.addView(sv);

        WindowManager.LayoutParams plp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                0,
                PixelFormat.TRANSLUCENT);
        plp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        wm.addView(panel, plp);

        panel.setScaleX(0.85f);
        panel.setScaleY(0.85f);
        panel.setAlpha(0f);
        panel.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).start();
        panel.requestFocus();
    }

    private void closePanel() {
        if (panel != null && wm != null) {
            try {
                wm.removeView(panel);
            } catch (Exception ignored) {
            }
        }
        panel = null;
    }

    private void showCounts() {
        int total = AutoFillService.loadNumbers(this).size();
        int used = Math.min(total, getSharedPreferences(PREFS, MODE_PRIVATE)
                .getInt(AutoFillService.KEY_IDX, 0));
        tvCount.setText(total == 0
                ? "কোনো নাম্বার আপলোড করা নেই"
                : "মোট: " + total + "   •   ব্যবহার: " + used + "   •   বাকি: " + (total - used));
    }

    private void savePanel() {
        String url = etUrl.getText().toString().trim();
        if (!url.isEmpty() && !url.startsWith("https://docs.google.com/spreadsheets/")) {
            Toast.makeText(this, "সঠিক গুগল শিটের URL দিন", Toast.LENGTH_LONG).show();
            return;
        }
        SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        ed.putString("password", etPassword.getText().toString());
        ed.putString("sheet_url", url);

        ed.apply();
        Toast.makeText(this, "সেভ হয়েছে ✔", Toast.LENGTH_SHORT).show();
        closePanel();
    }
}
