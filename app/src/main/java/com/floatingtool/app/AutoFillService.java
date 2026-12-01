package com.floatingtool.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * যেকোনো অ্যাপের নাম্বার ঘরে ফাইল থেকে পরের নাম্বার বসায়,
 * তারপর বটের API থেকে ওই নাম্বারের OTP এনে OTP ঘরে বসায়।
 */
public class AutoFillService extends AccessibilityService {

    public static final String PREFS = "tool_prefs";
    public static final String KEY_ON = "autofill_on";
    public static final String KEY_PREFIX = "strip_prefix";
    public static final String KEY_IDX = "num_idx";
    private static final long POLL_MAX_MS = 3 * 60 * 1000L;
    private static final long FILL_WINDOW_MS = 60 * 1000L;
    // "Send code / Try again" বাটনে ক্লিক: মোট ৪ বার, প্রতিবার ৩ সেকেন্ড পর
    private static final int RESEND_CLICKS = 4;
    private static final long RESEND_GAP_MS = 3000L;
    private static final long RESEND_FIRST_WAIT_MS = 60 * 1000L; // বাটন আসার জন্য সর্বোচ্চ অপেক্ষা
    private static final long RESEND_NEXT_WAIT_MS = 30 * 1000L;  // পরের ক্লিকের জন্য সর্বোচ্চ অপেক্ষা

    private final Handler h = new Handler(Looper.getMainLooper());
    private final AtomicInteger session = new AtomicInteger(0);
    private volatile String pendingOtp = null;
    private long otpAtMs = 0;
    private boolean scheduled = false;
    private long lastFillMs = 0;
    private volatile boolean clicking = false; // রিসেন্ড ক্লিক চলার সময় নতুন নাম্বার বসানো বন্ধ

    private static final String[] PHONE_WORDS = {"phone", "mobile", "msisdn", "number", "ফোন", "মোবাইল", "নম্বর", "নাম্বার", "নাম্বর"};
    private static final String[] OTP_WORDS = {"otp", "code", "verif", "pin", "passcode", "sms", "কোড", "ওটিপি", "ভেরিফ"};
    private static final String[] RESEND_WORDS = {"try again", "send code", "resend", "send again", "send otp",
            "আবার", "পুনরায়", "কোড পাঠ", "রিসেন্ড"};
    private static final String[] NOT_PHONE_WORDS = {"card", "account", "nid", "password", "পাসওয়ার্ড", "কার্ড"};

    // ---------- নাম্বার ফাইল ----------
    public static ArrayList<String> loadNumbers(Context c) {
        ArrayList<String> list = new ArrayList<>();
        try (InputStream in = c.openFileInput("numbers.txt");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) list.add(line);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private SharedPreferences sp() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private synchronized String nextNumber() {
        ArrayList<String> list = loadNumbers(this);
        int idx = sp().getInt(KEY_IDX, 0);
        if (idx >= list.size()) return null;
        sp().edit().putInt(KEY_IDX, idx + 1).apply();
        return list.get(idx);
    }

    // ---------- ইভেন্ট ----------
    @Override
    public void onAccessibilityEvent(AccessibilityEvent ev) {
        if (ev == null) return;
        CharSequence pkg = ev.getPackageName();
        if (pkg == null) return;
        String p = pkg.toString();
        if (p.equals(getPackageName()) || p.equals("com.android.systemui")) return;
        if (!sp().getBoolean(KEY_ON, true)) return;
        if (!scheduled) {
            scheduled = true;
            h.postDelayed(() -> {
                scheduled = false;
                process();
            }, 80);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Toast.makeText(this, "✔ অ্যাক্সেসিবিলিটি চালু হয়েছে", Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Toast.makeText(this, "✖ অ্যাক্সেসিবিলিটি বন্ধ হয়েছে", Toast.LENGTH_SHORT).show();
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
    }

    private void process() {
        try {
            if (!sp().getBoolean(KEY_ON, true)) return;
            if (pendingOtp != null && System.currentTimeMillis() - otpAtMs > FILL_WINDOW_MS) {
                endSession();
                return;
            }
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            CharSequence rp = root.getPackageName();
            if (rp != null && rp.toString().equals(getPackageName())) return;

            if (pendingOtp != null) {
                if (fillOtp(root)) {
                    Toast.makeText(this, "OTP বসানো হয়েছে ✔", Toast.LENGTH_SHORT).show();
                    endSession();
                }
                return;
            }

            if (clicking) return;

            if (System.currentTimeMillis() - lastFillMs < 4000) return;
            // ফোকাসে না থাকলেও স্ক্রিনের খালি নাম্বার ঘর নিজেই খুঁজে নেবে
            AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (!(f != null && f.isEditable() && isEmptyField(f) && isPhoneField(f))) {
                f = null;
                List<AccessibilityNodeInfo> edits = new ArrayList<>();
                collectEditable(root, edits, 0);
                for (AccessibilityNodeInfo n : edits) {
                    if (isEmptyField(n) && isPhoneField(n)) {
                        f = n;
                        break;
                    }
                }
            }
            if (f != null) {
                fillNumber(f);
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- নাম্বার বসানো ----------
    private void fillNumber(AccessibilityNodeInfo f) {
        String n = nextNumber();
        if (n == null) {
            Toast.makeText(this, "ফাইলে আর নাম্বার নেই", Toast.LENGTH_LONG).show();
            return;
        }
        String full = n.replaceAll("[^0-9]", "");
        String show = full;
        String strip = sp().getString(KEY_PREFIX, "").replaceAll("[^0-9]", "");
        if (!strip.isEmpty() && show.startsWith(strip) && show.length() > strip.length()) {
            show = show.substring(strip.length());
        }
        if (setText(f, show, true)) {
            lastFillMs = System.currentTimeMillis();
            startSession(full);
        }
    }

    private void startSession(final String number) {
        final int id = session.incrementAndGet();
        pendingOtp = null;
        final String api = MainActivity.getSavedApi(this);
        if (api.isEmpty()) {
            Toast.makeText(this, "API সেভ করা নেই — অ্যাপে গিয়ে API সেভ করুন", Toast.LENGTH_LONG).show();
            return;
        }
        final long after = System.currentTimeMillis() / 1000 - 60;
        // আগে রিসেন্ড বাটনে ৪ বার ক্লিক, তারপর API থেকে OTP আনা
        clicking = true;
        h.postDelayed(() -> clickStep(id, number, api, after, 0,
                System.currentTimeMillis() + RESEND_FIRST_WAIT_MS), 500);
    }

    /** OTP ঘর স্ক্রিনে আছে কিনা (নাম্বার স্ক্রিনের "Send code" বাটনে ভুল ক্লিক এড়াতে) */
    private boolean hasOtpInput(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> edits = new ArrayList<>();
        collectEditable(root, edits, 0);
        int boxes = 0;
        for (AccessibilityNodeInfo n : edits) {
            if (maxLen(n) == 1) boxes++;
            else {
                String s = meta(n);
                int cls = n.getInputType() & InputType.TYPE_MASK_CLASS;
                int ml = maxLen(n);
                if (hasAny(s, OTP_WORDS)
                        || (cls == InputType.TYPE_CLASS_NUMBER && ml >= 4 && ml <= 8)) return true;
            }
        }
        return boxes >= 4 && boxes <= 8;
    }

    private AccessibilityNodeInfo findResendButton(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 30) return null;
        if (node.isVisibleToUser() && !node.isEditable()) {
            String t = ((node.getText() == null ? "" : node.getText().toString()) + " "
                    + (node.getContentDescription() == null ? "" : node.getContentDescription().toString()))
                    .toLowerCase();
            if (!t.trim().isEmpty() && hasAny(t, RESEND_WORDS)) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo r = findResendButton(node.getChild(i), depth + 1);
            if (r != null) return r;
        }
        return null;
    }

    /** নিজে বা সবচেয়ে কাছের ক্লিকযোগ্য অভিভাবকে ক্লিক করে */
    private boolean clickNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isEnabled() && cur.isClickable()
                    && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            cur = cur.getParent();
        }
        return false;
    }

    private void clickStep(final int id, final String number, final String api, final long after,
                           final int done, final long deadline) {
        if (session.get() != id) return;
        if (done >= RESEND_CLICKS) {
            clicking = false;
            beginPolling(id, number, api, after);
            return;
        }
        boolean clicked = false;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && hasOtpInput(root)) {
                AccessibilityNodeInfo btn = findResendButton(root, 0);
                if (btn != null && clickNode(btn)) clicked = true;
            }
        } catch (Exception ignored) {
        }
        if (clicked) {
            final int n = done + 1;
            Toast.makeText(this, "রিসেন্ড ক্লিক " + n + "/" + RESEND_CLICKS, Toast.LENGTH_SHORT).show();
            h.postDelayed(() -> clickStep(id, number, api, after, n,
                    System.currentTimeMillis() + RESEND_NEXT_WAIT_MS), RESEND_GAP_MS);
        } else if (System.currentTimeMillis() < deadline) {
            // বাটন এখনো আসেনি বা কাউন্টডাউনে বন্ধ — ১ সেকেন্ড পর আবার দেখবে
            h.postDelayed(() -> clickStep(id, number, api, after, done, deadline), 300);
        } else {
            // বাটন পাওয়া গেল না — বাকি ক্লিক বাদ দিয়ে সরাসরি OTP আনবে
            clicking = false;
            beginPolling(id, number, api, after);
        }
    }

    private void beginPolling(final int id, final String number, final String api, final long after) {
        new Thread(() -> {
            long end = System.currentTimeMillis() + POLL_MAX_MS;
            while (session.get() == id && System.currentTimeMillis() < end) {
                String otp = fetchOtp(api, number, after);
                if (otp != null) {
                    if (session.get() == id) {
                        final String o = otp;
                        h.post(() -> {
                            pendingOtp = o;
                            otpAtMs = System.currentTimeMillis();
                            retryTick();
                        });
                    }
                    return;
                }
                try {
                    Thread.sleep(1200);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }).start();
    }

    private void retryTick() {
        if (pendingOtp == null) return;
        process();
        if (pendingOtp != null) h.postDelayed(this::retryTick, 300);
    }

    private void endSession() {
        clicking = false;
        session.incrementAndGet();
        pendingOtp = null;
    }

    private String fetchOtp(String api, String number, long after) {
        HttpURLConnection c = null;
        try {
            String u = api + (api.contains("?") ? "&" : "?")
                    + "number=" + number + "&after=" + after + "&limit=1";
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setRequestMethod("GET");
            if (c.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && sb.length() < 20000) sb.append(line);
            br.close();
            JSONObject j = new JSONObject(sb.toString());
            if (!"success".equals(j.optString("status"))) return null;
            JSONArray arr = j.optJSONArray("otps");
            if (arr == null || arr.length() == 0) return null;
            String otp = arr.getJSONObject(0).optString("otp", "").replaceAll("[^0-9A-Za-z]", "");
            return otp.isEmpty() ? null : otp;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------- OTP বসানো ----------
    private boolean fillOtp(AccessibilityNodeInfo root) {
        String otp = pendingOtp;
        if (otp == null) return false;
        List<AccessibilityNodeInfo> edits = new ArrayList<>();
        collectEditable(root, edits, 0);
        if (edits.isEmpty()) return false;

        // আলাদা আলাদা ঘরে একটা একটা ডিজিট (৪–৮ ঘর)
        List<AccessibilityNodeInfo> boxes = new ArrayList<>();
        for (AccessibilityNodeInfo n : edits) if (maxLen(n) == 1) boxes.add(n);
        if (boxes.size() >= 4 && boxes.size() <= 8) {
            int cnt = Math.min(boxes.size(), otp.length());
            boolean any = false;
            for (int i = 0; i < cnt; i++) {
                any |= setText(boxes.get(i), otp.substring(i, i + 1), true);
            }
            return any;
        }

        AccessibilityNodeInfo target = null;
        for (AccessibilityNodeInfo n : edits) {
            if (isOtpField(n)) {
                target = n;
                break;
            }
        }
        if (target == null) {
            AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null && f.isEditable() && isEmptyField(f) && !isPhoneField(f)) target = f;
        }
        if (target == null) {
            // স্ক্রিনে একটাই খালি ঘর থাকলে সেটাই OTP ঘর
            AccessibilityNodeInfo only = null;
            int cnt = 0;
            for (AccessibilityNodeInfo n : edits) {
                if (isEmptyField(n) && !isPhoneField(n) && !n.isPassword()) {
                    only = n;
                    cnt++;
                }
            }
            if (cnt == 1) target = only;
        }
        if (target == null) return false;
        return setText(target, otp, true);
    }

    // ---------- সাহায্যকারী ----------
    private void collectEditable(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out, int depth) {
        if (node == null || depth > 30) return;
        if (node.isEditable() && node.isVisibleToUser()) out.add(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            collectEditable(node.getChild(i), out, depth + 1);
        }
    }

    /** ঘরে নিজেই ক্লিক+ফোকাস করে টেক্সট বসায়; না হলে ক্লিপবোর্ড পেস্ট দিয়ে চেষ্টা করে */
    private boolean setText(AccessibilityNodeInfo n, String text, boolean focusFirst) {
        if (focusFirst) {
            n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        }
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        if (n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) return true;
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("t", text));
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            return n.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        } catch (Exception e) {
            return false;
        }
    }

    private int maxLen(AccessibilityNodeInfo n) {
        return n.getMaxTextLength();
    }

    private boolean isEmptyField(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) return true;
        return Build.VERSION.SDK_INT >= 26 && n.isShowingHintText();
    }

    /** ঘরের হিন্ট/টেক্সট/আইডি/ডেসক্রিপশন একসাথে ছোট হাতের স্ট্রিং */
    private String meta(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        if (Build.VERSION.SDK_INT >= 26 && n.getHintText() != null) sb.append(n.getHintText()).append(' ');
        if (n.getText() != null && !(Build.VERSION.SDK_INT >= 26 && n.isShowingHintText())) sb.append(n.getText()).append(' ');
        if (n.getContentDescription() != null) sb.append(n.getContentDescription()).append(' ');
        if (n.getViewIdResourceName() != null) sb.append(n.getViewIdResourceName());
        return sb.toString().toLowerCase();
    }

    private boolean hasAny(String s, String[] words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    private boolean isPhoneField(AccessibilityNodeInfo n) {
        if (n.isPassword()) return false;
        String s = meta(n);
        if (hasAny(s, OTP_WORDS) || hasAny(s, NOT_PHONE_WORDS)) return false;
        int cls = n.getInputType() & InputType.TYPE_MASK_CLASS;
        if (cls == InputType.TYPE_CLASS_PHONE) return true;
        return hasAny(s, PHONE_WORDS);
    }

    private boolean isOtpField(AccessibilityNodeInfo n) {
        if (n.isPassword() && !hasAny(meta(n), OTP_WORDS)) return false;
        if (!isEmptyField(n)) return false;
        String s = meta(n);
        if (hasAny(s, OTP_WORDS)) return true;
        int cls = n.getInputType() & InputType.TYPE_MASK_CLASS;
        int ml = maxLen(n);
        return cls == InputType.TYPE_CLASS_NUMBER && ml >= 4 && ml <= 8;
    }
}
