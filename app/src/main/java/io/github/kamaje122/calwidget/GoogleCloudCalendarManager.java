package io.github.kamaje122.calwidget;

import android.accounts.Account;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.ClearTokenRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Direct Google Calendar REST API v3 Engine (OAuth 2.0) — ~0.4s sub-second direct HTTPS cloud sync
 * that completely bypasses Android's background SyncAdapter / JobScheduler / Battery Saver delays.
 *
 * Supports TWO OAuth 2.0 modes:
 * 1. Native Android 1-Tap Authorization (`Identity.getAuthorizationClient`, zero Client ID paste needed;
 *    Google Play Services silently caches & refreshes tokens using package name + signing SHA-1).
 * 2. Desktop OAuth Client PKCE Loopback (`http://127.0.0.1:<port>/callback`, zero SHA-1 needed;
 *    stores & auto-refreshes OAuth 2.0 `refresh_token` directly via `oauth2.googleapis.com/token`).
 *
 * Zero-duplicate reconciliation:
 * Every direct `POST`/`PATCH`/`DELETE` to `googleapis.com/calendar/v3` immediately reconciles the local
 * `CalendarContract.Events` row with `CALLER_IS_SYNCADAPTER=true` (`_SYNC_ID = cloudEventId`, `DIRTY = 0`)
 * so Android's background SyncAdapter never re-uploads duplicates, while seamlessly preserving offline
 * fallback when there is no network connectivity.
 */
public final class GoogleCloudCalendarManager {

    public static final int REQUEST_CODE_GOOGLE_AUTH = 9421;

    public static final String URL_ENABLE_CALENDAR_API =
            "https://console.cloud.google.com/apis/library/calendar-json.googleapis.com";
    public static final String URL_GCP_CREDENTIALS =
            "https://console.cloud.google.com/apis/credentials";
    public static final String URL_GCP_CONSENT =
            "https://console.cloud.google.com/apis/credentials/consent";

    private static final String PREFS_NAME = "google_cloud_cal_prefs";
    private static final String KEY_GMS_EMAILS = "gms_authorized_emails";
    private static final String KEY_PKCE_EMAILS = "pkce_authorized_emails";
    private static final String KEY_DESKTOP_CLIENT_ID = "desktop_client_id";
    private static final String KEY_DESKTOP_CLIENT_SECRET = "desktop_client_secret";
    private static final String KEY_REFRESH_TOKEN_PREFIX = "refresh_tok_";
    private static final String KEY_ACCESS_TOKEN_PREFIX = "access_tok_";
    private static final String KEY_ACCESS_EXP_PREFIX = "access_exp_";
    private static final String KEY_LAST_CLOUD_SYNC_MS = "last_cloud_sync_ms";
    private static final String KEY_LAST_PULL_PREFIX = "last_pull_ms_";

    private static final String SCOPE_CALENDAR = "https://www.googleapis.com/auth/calendar";
    private static final String SCOPE_EMAIL = "email";
    private static final String CALENDAR_API_BASE = "https://www.googleapis.com/calendar/v3";
    private static final String OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String OAUTH_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String USERINFO_URL = "https://www.googleapis.com/oauth2/v3/userinfo";

    private static final ExecutorService CLOUD_EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Object FLUSH_LOCK = new Object();

    private static volatile AuthCallback sPendingGmsCallback = null;
    private static volatile String sPendingGmsHintEmail = "";
    private static volatile ServerSocket sActiveLoopbackServer = null;
    private static volatile long sLastAutoPullMs = 0L;

    public interface AuthCallback {
        void onAuthorized(String email, int calendarCount);
        void onError(String message, boolean needsGcpSetup);
    }

    public static final class FlushResult {
        public final boolean attemptedDirectApi;
        public final int uploadedOrUpdated;
        public final int deletedOnCloud;
        public final int remainingDirty;
        public final String lastError;

        FlushResult(boolean attemptedDirectApi, int uploadedOrUpdated, int deletedOnCloud,
                    int remainingDirty, String lastError) {
            this.attemptedDirectApi = attemptedDirectApi;
            this.uploadedOrUpdated = uploadedOrUpdated;
            this.deletedOnCloud = deletedOnCloud;
            this.remainingDirty = remainingDirty;
            this.lastError = lastError == null ? "" : lastError;
        }

        public int totalSynced() {
            return uploadedOrUpdated + deletedOnCloud;
        }
    }

    /** Answers in place of Google in tests. */
    interface Server {
        HttpResp answer(String token, String method, String path, String body) throws Exception;
    }

    static Server testServer;

    static final class HttpResp {
        final int code;
        final String body;
        final String errorMsg;

        HttpResp(int code, String body, String errorMsg) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.errorMsg = errorMsg == null ? "" : errorMsg;
        }
    }

    private GoogleCloudCalendarManager() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // =========================================================================
    // 1. Account & Connection State
    // =========================================================================

    public static Set<String> getConnectedEmails(Context context) {
        SharedPreferences sp = prefs(context);
        Set<String> out = new LinkedHashSet<>();
        Set<String> gms = sp.getStringSet(KEY_GMS_EMAILS, Collections.emptySet());
        if (gms != null) out.addAll(gms);
        Set<String> pkce = sp.getStringSet(KEY_PKCE_EMAILS, Collections.emptySet());
        if (pkce != null) out.addAll(pkce);
        return out;
    }

    public static boolean hasConnectedAccount(Context context) {
        return !getConnectedEmails(context).isEmpty();
    }

    public static boolean isAccountConnected(Context context, String email) {
        if (TextUtils.isEmpty(email)) return false;
        String target = email.trim().toLowerCase(Locale.ROOT);
        for (String e : getConnectedEmails(context)) {
            if (target.equals(e.trim().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    public static long getLastCloudSyncMillis(Context context) {
        return prefs(context).getLong(KEY_LAST_CLOUD_SYNC_MS, 0L);
    }

    public static String getDesktopClientId(Context context) {
        return prefs(context).getString(KEY_DESKTOP_CLIENT_ID, "").trim();
    }

    public static String getDesktopClientSecret(Context context) {
        return prefs(context).getString(KEY_DESKTOP_CLIENT_SECRET, "").trim();
    }

    /**
     * Accepts either a raw `client_id` or an entire Google Cloud `credentials.json` / `client_secret_*.json`
     * file content and extracts `client_id` + `client_secret` automatically.
     */
    public static boolean saveDesktopOAuthCredentials(Context context, String rawIdOrJson, String optionalSecret) {
        if (rawIdOrJson == null) return false;
        String trimmed = rawIdOrJson.trim();
        String clientId = "";
        String clientSecret = optionalSecret == null ? "" : optionalSecret.trim();

        if (trimmed.startsWith("{")) {
            try {
                JSONObject root = new JSONObject(trimmed);
                JSONObject inner = root.optJSONObject("installed");
                if (inner == null) inner = root.optJSONObject("web");
                if (inner == null) inner = root;
                clientId = inner.optString("client_id", "").trim();
                String sec = inner.optString("client_secret", "").trim();
                if (!sec.isEmpty()) clientSecret = sec;
            } catch (Exception e) {
                return false;
            }
        } else {
            clientId = trimmed;
        }

        if (clientId.isEmpty() || !clientId.contains(".apps.googleusercontent.com")) {
            return false;
        }
        prefs(context).edit()
                .putString(KEY_DESKTOP_CLIENT_ID, clientId)
                .putString(KEY_DESKTOP_CLIENT_SECRET, clientSecret)
                .apply();
        return true;
    }

    public static void disconnectAll(Context context) {
        final Context appCtx = context.getApplicationContext();
        Set<String> gmsEmails = new HashSet<>(prefs(appCtx).getStringSet(KEY_GMS_EMAILS, Collections.emptySet()));
        String savedDesktopId = getDesktopClientId(appCtx);
        String savedDesktopSec = getDesktopClientSecret(appCtx);
        prefs(appCtx).edit().clear()
                .putString(KEY_DESKTOP_CLIENT_ID, savedDesktopId)
                .putString(KEY_DESKTOP_CLIENT_SECRET, savedDesktopSec)
                .apply();

        CLOUD_EXEC.execute(() -> {
            for (String email : gmsEmails) {
                try {
                    com.google.android.gms.auth.api.identity.RevokeAccessRequest rev =
                            com.google.android.gms.auth.api.identity.RevokeAccessRequest.builder()
                                    .setAccount(new Account(email, "com.google"))
                                    .setScopes(Arrays.asList(new Scope(SCOPE_CALENDAR), new Scope(SCOPE_EMAIL)))
                                    .build();
                    Tasks.await(Identity.getAuthorizationClient(appCtx).revokeAccess(rev), 6, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** Discovers Google accounts currently present in Android's CalendarContract.Calendars table. */
    public static List<String> discoverDeviceGoogleCalendarEmails(Context context) {
        Set<String> emails = new LinkedHashSet<>();
        if (!CalendarDataRepository.hasReadPermission(context)) return new ArrayList<>();
        String[] proj = {
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE
        };
        try (Cursor c = context.getContentResolver().query(
                CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(0);
                    String type = c.getString(1);
                    if ("com.google".equals(type) && !TextUtils.isEmpty(name) && name.contains("@")) {
                        emails.add(name.trim());
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return new ArrayList<>(emails);
    }

    /** Reads the live SHA-1 signing certificate fingerprint of this installed APK (`AA:BB:CC:...`). */
    public static String getAppSigningSha1(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(
                    context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            SigningInfo si = pi.signingInfo;
            if (si != null) {
                Signature[] sigs = si.hasMultipleSigners()
                        ? si.getApkContentsSigners()
                        : si.getSigningCertificateHistory();
                if (sigs != null && sigs.length > 0) {
                    MessageDigest md = MessageDigest.getInstance("SHA-1");
                    byte[] digest = md.digest(sigs[0].toByteArray());
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < digest.length; i++) {
                        if (i > 0) sb.append(':');
                        sb.append(String.format(Locale.US, "%02X", digest[i] & 0xFF));
                    }
                    return sb.toString();
                }
            }
        } catch (Exception ignored) {
        }
        return "B3:F7:9F:D4:53:6C:BD:63:8F:E5:F8:7C:F5:EC:E4:D6:82:F1:93:22";
    }

    // =========================================================================
    // 2A. Mode 1: Native Android 1-Tap Authorization (Google Identity Services)
    // =========================================================================

    public static void startNativeGoogleAuthorize(
            Activity activity, String optionalAccountEmail, AuthCallback callback) {
        List<String> deviceEmails = discoverDeviceGoogleCalendarEmails(activity);
        if (TextUtils.isEmpty(optionalAccountEmail) && deviceEmails.size() > 1) {
            String[] arr = deviceEmails.toArray(new String[0]);
            new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                    .setTitle("選擇要啟用雲端直連的 Google 帳號")
                    .setItems(arr, (d, which) -> beginGmsAuthorizeInternal(activity, arr[which], callback))
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        String hintEmail = !TextUtils.isEmpty(optionalAccountEmail)
                ? optionalAccountEmail
                : (deviceEmails.size() == 1 ? deviceEmails.get(0) : "");
        beginGmsAuthorizeInternal(activity, hintEmail, callback);
    }

    private static void beginGmsAuthorizeInternal(
            Activity activity, String hintEmail, AuthCallback callback) {
        try {
            AuthorizationRequest.Builder b = AuthorizationRequest.builder()
                    .setRequestedScopes(Arrays.asList(new Scope(SCOPE_CALENDAR), new Scope(SCOPE_EMAIL)));
            if (!TextUtils.isEmpty(hintEmail)) {
                b.setAccount(new Account(hintEmail, "com.google"));
            }
            sPendingGmsCallback = callback;
            sPendingGmsHintEmail = hintEmail == null ? "" : hintEmail;

            Identity.getAuthorizationClient(activity)
                    .authorize(b.build())
                    .addOnSuccessListener(result -> {
                        if (result.hasResolution() && result.getPendingIntent() != null) {
                            PendingIntent pi = result.getPendingIntent();
                            try {
                                activity.startIntentSenderForResult(
                                        pi.getIntentSender(), REQUEST_CODE_GOOGLE_AUTH,
                                        null, 0, 0, 0, null);
                            } catch (IntentSender.SendIntentException e) {
                                sPendingGmsCallback = null;
                                postAuthError(callback, "無法開啟 Google 授權視窗：" + e.getMessage(), false);
                            }
                        } else {
                            sPendingGmsCallback = null;
                            completeGmsTokenVerificationAsync(
                                    activity.getApplicationContext(), result.getAccessToken(), hintEmail, callback);
                        }
                    })
                    .addOnFailureListener(e -> {
                        sPendingGmsCallback = null;
                        boolean gcpSetupNeeded = isGcpConfigurationException(e);
                        postAuthError(callback, explainGmsAuthException(activity, e), gcpSetupNeeded);
                    });
        } catch (Exception e) {
            sPendingGmsCallback = null;
            postAuthError(callback, "啟動 Google Play 授權失敗：" + e.getMessage(), true);
        }
    }

    /** Must be called from Activity.onActivityResult when requestCode == REQUEST_CODE_GOOGLE_AUTH. */
    public static boolean handleActivityResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_CODE_GOOGLE_AUTH) return false;
        AuthCallback cb = sPendingGmsCallback;
        String hintEmail = sPendingGmsHintEmail;
        sPendingGmsCallback = null;
        sPendingGmsHintEmail = "";

        if (data == null) {
            if (resultCode != Activity.RESULT_OK) {
                postAuthError(cb, "已取消 Google 帳號授權", false);
            }
            return true;
        }
        try {
            AuthorizationResult res = Identity.getAuthorizationClient(activity)
                    .getAuthorizationResultFromIntent(data);
            String token = res.getAccessToken();
            if (TextUtils.isEmpty(token)) {
                postAuthError(cb, "Google 未回傳存取權杖，請確認已勾選日曆權限", true);
            } else {
                completeGmsTokenVerificationAsync(activity.getApplicationContext(), token, hintEmail, cb);
            }
        } catch (ApiException e) {
            postAuthError(cb, explainGmsAuthException(activity, e), isGcpConfigurationException(e));
        } catch (Exception e) {
            postAuthError(cb, "解析 Google 授權結果失敗：" + e.getMessage(), false);
        }
        return true;
    }

    private static boolean isGcpConfigurationException(Exception e) {
        if (e instanceof ApiException) {
            int code = ((ApiException) e).getStatusCode();
            // 10 = DEVELOPER_ERROR (missing Android OAuth client package + SHA-1 or Consent Screen test user)
            return code == 10 || code == 16 || code == 12500;
        }
        String msg = e.getMessage() == null ? "" : e.getMessage();
        return msg.contains("10:") || msg.contains("DEVELOPER_ERROR") || msg.contains("28444");
    }

    private static String explainGmsAuthException(Context context, Exception e) {
        if (isGcpConfigurationException(e)) {
            return "Google 雲端尚未登記此 App 的 Android OAuth 憑證（錯誤碼 10）。\n"
                    + "請點「❓ 設定教學（一鍵複製 SHA-1）」在你的 Google Cloud Console 建立一組免費的 Android OAuth 用戶端，或改貼 Desktop OAuth JSON 即可立即連線！";
        }
        return "Google 授權失敗：" + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
    }

    private static void completeGmsTokenVerificationAsync(
            Context appCtx, String accessToken, String hintEmail, AuthCallback cb) {
        CLOUD_EXEC.execute(() -> {
            try {
                String email = fetchUserEmail(accessToken);
                if (email.isEmpty()) email = hintEmail == null ? "" : hintEmail.trim();

                HttpResp calListResp = executeApiHttp(accessToken, "GET", "/users/me/calendarList?maxResults=100", null);
                if (calListResp.code == 403 && calListResp.errorMsg.toLowerCase(Locale.ROOT).contains("not been used")) {
                    postAuthError(cb,
                            "已取得授權，但你的 Google Cloud 專案尚未啟用「Google Calendar API」！\n"
                                    + "請點設定教學中的「1. 啟用 Google Calendar API」按 Enable 後再試一次。",
                            true);
                    return;
                }
                if (calListResp.code != 200) {
                    postAuthError(cb, "驗證 Google Calendar API 失敗 (HTTP " + calListResp.code + ")："
                            + calListResp.errorMsg, calListResp.code == 403);
                    return;
                }

                JSONObject listJson = new JSONObject(calListResp.body);
                JSONArray items = listJson.optJSONArray("items");
                int calCount = items != null ? items.length() : 0;
                if (email.isEmpty() && items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.getJSONObject(i);
                        if (item.optBoolean("primary", false)) {
                            email = item.optString("id", "").trim();
                            break;
                        }
                    }
                }
                if (email.isEmpty()) email = "Google 帳號";

                SharedPreferences sp = prefs(appCtx);
                Set<String> gmsSet = new LinkedHashSet<>(sp.getStringSet(KEY_GMS_EMAILS, Collections.emptySet()));
                gmsSet.add(email);
                String normKey = normEmailKey(email);
                sp.edit()
                        .putStringSet(KEY_GMS_EMAILS, gmsSet)
                        .putString(KEY_ACCESS_TOKEN_PREFIX + normKey, accessToken)
                        .putLong(KEY_ACCESS_EXP_PREFIX + normKey, System.currentTimeMillis() + 50 * 60_000L)
                        .putLong(KEY_LAST_CLOUD_SYNC_MS, System.currentTimeMillis())
                        .apply();

                // Immediately flush any stuck local DIRTY=1 events and pull cloud changes!
                flushDirtyEventsBlocking(appCtx);
                pullRecentCloudChangesBlocking(appCtx, true);
                CalendarWidgetProvider.updateAll(appCtx);

                final String finalEmail = email;
                final int finalCount = calCount;
                if (cb != null) {
                    MAIN_HANDLER.post(() -> cb.onAuthorized(finalEmail, finalCount));
                }
            } catch (Exception ex) {
                postAuthError(cb, "驗證 Google Calendar 連線失敗：" + ex.getMessage(), false);
            }
        });
    }

    // =========================================================================
    // 2B. Mode 2: Desktop OAuth Client PKCE Loopback (127.0.0.1:<port>)
    // =========================================================================

    public static void startDesktopLoopbackPkceAuth(
            Activity activity, String rawClientIdOrJson, String optionalSecret, AuthCallback callback) {
        if (!saveDesktopOAuthCredentials(activity, rawClientIdOrJson, optionalSecret)) {
            postAuthError(callback,
                    "請貼上有效的 Desktop OAuth Client ID（結尾為 .apps.googleusercontent.com）或整份下載的 JSON 檔案內容",
                    false);
            return;
        }
        final Context appCtx = activity.getApplicationContext();
        final String clientId = getDesktopClientId(appCtx);
        final String clientSecret = getDesktopClientSecret(appCtx);
        final List<String> deviceEmails = discoverDeviceGoogleCalendarEmails(appCtx);
        final String loginHint = deviceEmails.size() == 1 ? deviceEmails.get(0) : "";

        closeQuietly(sActiveLoopbackServer);
        new Thread(() -> {
            ServerSocket server = null;
            try {
                server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                server.setSoTimeout(180_000); // 3 minutes to complete browser consent
                sActiveLoopbackServer = server;
                int port = server.getLocalPort();
                String redirectUri = "http://127.0.0.1:" + port + "/callback";

                String codeVerifier = generatePkceVerifier();
                String codeChallenge = computePkceChallenge(codeVerifier);

                String authUrl = OAUTH_AUTH_URL
                        + "?client_id=" + urlEnc(clientId)
                        + "&redirect_uri=" + urlEnc(redirectUri)
                        + "&response_type=code"
                        + "&scope=" + urlEnc(SCOPE_CALENDAR + " " + SCOPE_EMAIL)
                        + "&code_challenge=" + urlEnc(codeChallenge)
                        + "&code_challenge_method=S256"
                        + "&access_type=offline"
                        + "&prompt=consent"
                        + (loginHint.isEmpty() ? "" : ("&login_hint=" + urlEnc(loginHint)));

                MAIN_HANDLER.post(() -> {
                    try {
                        Intent browser = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
                        browser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        activity.startActivity(browser);
                    } catch (Exception e) {
                        postAuthError(callback, "無法開啟瀏覽器進行 Google 授權：" + e.getMessage(), false);
                    }
                });

                String authCode = "";
                String oauthErr = "";
                while (authCode.isEmpty() && oauthErr.isEmpty()) {
                    try (Socket sock = server.accept()) {
                        sock.setSoTimeout(10_000);
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                        String reqLine = reader.readLine();
                        if (reqLine == null || !reqLine.contains("/callback")) {
                            writeHttpHtmlResponse(sock.getOutputStream(), 404, "Not Found");
                            continue;
                        }
                        int qIdx = reqLine.indexOf('?');
                        int spIdx = reqLine.lastIndexOf(' ');
                        String query = (qIdx > 0 && spIdx > qIdx) ? reqLine.substring(qIdx + 1, spIdx) : "";
                        Map<String, String> params = parseQueryParams(query);
                        authCode = params.getOrDefault("code", "");
                        oauthErr = params.getOrDefault("error", "");

                        String returnIntentUri = "intent://oauthdone#Intent;scheme=kmcal;package="
                                + appCtx.getPackageName() + ";end";
                        String html = authCode.isEmpty()
                                ? "<html><meta charset='utf-8'><body style='font-family:sans-serif;padding:32px;text-align:center;'>"
                                + "<h2>❌ Google 授權未完成 (" + oauthErr + ")</h2><p>請返回 KM 行事曆重試。</p></body></html>"
                                : "<html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                                + "<body style='font-family:sans-serif;padding:32px;text-align:center;'>"
                                + "<h2>✅ Google Calendar 雲端直連授權成功！</h2>"
                                + "<p>已取得極速雲端寫入權限，請切回 <b>KM 行事曆</b>。</p>"
                                + "<p><a href=\"" + returnIntentUri + "\" style='display:inline-block;padding:12px 24px;"
                                + "background:#000;color:#fff;border-radius:20px;text-decoration:none;font-weight:bold;'>"
                                + "點此返回 KM 行事曆</a></p></body></html>";
                        writeHttpHtmlResponse(sock.getOutputStream(), 200, html);
                    }
                }
                closeQuietly(server);
                sActiveLoopbackServer = null;

                if (!oauthErr.isEmpty() || authCode.isEmpty()) {
                    postAuthError(callback, "Google 瀏覽器授權未通過：" + oauthErr, false);
                    return;
                }

                // Exchange authorization code for access_token + refresh_token
                String form = "client_id=" + urlEnc(clientId)
                        + (clientSecret.isEmpty() ? "" : ("&client_secret=" + urlEnc(clientSecret)))
                        + "&code=" + urlEnc(authCode)
                        + "&code_verifier=" + urlEnc(codeVerifier)
                        + "&grant_type=authorization_code"
                        + "&redirect_uri=" + urlEnc(redirectUri);

                HttpResp tokResp = executeFormPost(OAUTH_TOKEN_URL, form);
                if (tokResp.code != 200) {
                    postAuthError(callback, "換取 Google OAuth Token 失敗 (HTTP " + tokResp.code + ")："
                            + tokResp.errorMsg, false);
                    return;
                }
                JSONObject tokJson = new JSONObject(tokResp.body);
                String accessToken = tokJson.optString("access_token", "").trim();
                String refreshToken = tokJson.optString("refresh_token", "").trim();
                long expiresIn = Math.max(300L, tokJson.optLong("expires_in", 3599L));
                if (accessToken.isEmpty()) {
                    postAuthError(callback, "Google OAuth 回應缺少 access_token", false);
                    return;
                }

                String email = fetchUserEmail(accessToken);
                HttpResp calListResp = executeApiHttp(accessToken, "GET", "/users/me/calendarList?maxResults=100", null);
                if (calListResp.code != 200) {
                    postAuthError(callback, "讀取 Google Calendar API 失敗 (HTTP " + calListResp.code + ")："
                            + calListResp.errorMsg, calListResp.code == 403);
                    return;
                }
                JSONArray items = new JSONObject(calListResp.body).optJSONArray("items");
                int calCount = items != null ? items.length() : 0;
                if (email.isEmpty() && items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.getJSONObject(i);
                        if (it.optBoolean("primary", false)) {
                            email = it.optString("id", "").trim();
                            break;
                        }
                    }
                }
                if (email.isEmpty()) email = !loginHint.isEmpty() ? loginHint : "Google 帳號";

                SharedPreferences sp = prefs(appCtx);
                Set<String> pkceSet = new LinkedHashSet<>(sp.getStringSet(KEY_PKCE_EMAILS, Collections.emptySet()));
                pkceSet.add(email);
                String normKey = normEmailKey(email);
                SharedPreferences.Editor ed = sp.edit()
                        .putStringSet(KEY_PKCE_EMAILS, pkceSet)
                        .putString(KEY_ACCESS_TOKEN_PREFIX + normKey, accessToken)
                        .putLong(KEY_ACCESS_EXP_PREFIX + normKey, System.currentTimeMillis() + (expiresIn - 90L) * 1000L)
                        .putLong(KEY_LAST_CLOUD_SYNC_MS, System.currentTimeMillis());
                if (!refreshToken.isEmpty()) {
                    ed.putString(KEY_REFRESH_TOKEN_PREFIX + normKey, refreshToken);
                }
                ed.apply();

                flushDirtyEventsBlocking(appCtx);
                pullRecentCloudChangesBlocking(appCtx, true);
                CalendarWidgetProvider.updateAll(appCtx);

                final String finalEmail = email;
                final int finalCount = calCount;
                if (callback != null) {
                    MAIN_HANDLER.post(() -> callback.onAuthorized(finalEmail, finalCount));
                }
            } catch (Exception e) {
                postAuthError(callback, "本機瀏覽器授權逾時或中斷：" + e.getMessage(), false);
            } finally {
                closeQuietly(server);
                if (sActiveLoopbackServer == server) sActiveLoopbackServer = null;
            }
        }, "km-google-pkce-loopback").start();
    }

    // =========================================================================
    // 3. Silent Token Resolution & Auto-Refresh (GMS + Desktop Refresh Token)
    // =========================================================================

    /** Why the last token request came back empty. Never holds a token. */
    private static volatile String sTokenError = "";

    private static String obtainValidAccessTokenBlocking(
            Context context, String accountEmail, boolean forceInvalidateFirst) {
        Context appCtx = context.getApplicationContext();
        sTokenError = "";
        SharedPreferences sp = prefs(appCtx);
        String targetEmail = accountEmail == null ? "" : accountEmail.trim();
        if (targetEmail.isEmpty()) {
            Set<String> all = getConnectedEmails(appCtx);
            if (!all.isEmpty()) targetEmail = all.iterator().next();
        }
        if (targetEmail.isEmpty()) return "";

        String normKey = normEmailKey(targetEmail);
        String cachedAccess = sp.getString(KEY_ACCESS_TOKEN_PREFIX + normKey, "");
        long cachedExp = sp.getLong(KEY_ACCESS_EXP_PREFIX + normKey, 0L);

        if (forceInvalidateFirst && !cachedAccess.isEmpty()) {
            sp.edit().remove(KEY_ACCESS_TOKEN_PREFIX + normKey)
                    .remove(KEY_ACCESS_EXP_PREFIX + normKey)
                    .apply();
            try {
                Tasks.await(Identity.getAuthorizationClient(appCtx).clearToken(
                        ClearTokenRequest.builder().setToken(cachedAccess).build()), 5, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            cachedAccess = "";
        }

        if (!cachedAccess.isEmpty() && System.currentTimeMillis() < cachedExp) {
            return cachedAccess;
        }

        // 1. Try Desktop PKCE refresh_token if stored for this account
        String refreshToken = sp.getString(KEY_REFRESH_TOKEN_PREFIX + normKey, "");
        String clientId = getDesktopClientId(appCtx);
        String clientSecret = getDesktopClientSecret(appCtx);
        if (!refreshToken.isEmpty() && !clientId.isEmpty()) {
            try {
                String form = "client_id=" + urlEnc(clientId)
                        + (clientSecret.isEmpty() ? "" : ("&client_secret=" + urlEnc(clientSecret)))
                        + "&refresh_token=" + urlEnc(refreshToken)
                        + "&grant_type=refresh_token";
                HttpResp resp = executeFormPost(OAUTH_TOKEN_URL, form);
                if (resp.code == 200) {
                    JSONObject j = new JSONObject(resp.body);
                    String newTok = j.optString("access_token", "").trim();
                    long expIn = Math.max(300L, j.optLong("expires_in", 3599L));
                    if (!newTok.isEmpty()) {
                        sp.edit()
                                .putString(KEY_ACCESS_TOKEN_PREFIX + normKey, newTok)
                                .putLong(KEY_ACCESS_EXP_PREFIX + normKey,
                                        System.currentTimeMillis() + (expIn - 90L) * 1000L)
                                .apply();
                        return newTok;
                    }
                }
                sTokenError = "更新授權被拒 " + resp.code + " " + resp.errorMsg;
            } catch (Exception e) {
                sTokenError = "更新授權失敗 " + e.getClass().getSimpleName();
            }
        }

        // 2. Try silent GMS Identity.getAuthorizationClient(appCtx).authorize(...)
        Set<String> gmsSet = sp.getStringSet(KEY_GMS_EMAILS, Collections.emptySet());
        boolean inGms = false;
        if (gmsSet != null) {
            for (String g : gmsSet) {
                if (g.equalsIgnoreCase(targetEmail)) {
                    inGms = true;
                    break;
                }
            }
        }
        if (inGms) {
            try {
                AuthorizationRequest.Builder b = AuthorizationRequest.builder()
                        .setRequestedScopes(Arrays.asList(new Scope(SCOPE_CALENDAR), new Scope(SCOPE_EMAIL)));
                if (targetEmail.contains("@")) {
                    b.setAccount(new Account(targetEmail, "com.google"));
                }
                Task<AuthorizationResult> task = Identity.getAuthorizationClient(appCtx).authorize(b.build());
                AuthorizationResult res = Tasks.await(task, 10, TimeUnit.SECONDS);
                if (res != null && !res.hasResolution() && !TextUtils.isEmpty(res.getAccessToken())) {
                    String newTok = res.getAccessToken();
                    sp.edit()
                            .putString(KEY_ACCESS_TOKEN_PREFIX + normKey, newTok)
                            .putLong(KEY_ACCESS_EXP_PREFIX + normKey, System.currentTimeMillis() + 50 * 60_000L)
                            .apply();
                    return newTok;
                }
                sTokenError = "需要重新按一次「允許」授權";
            } catch (Exception e) {
                sTokenError = "向手機取得授權失敗 " + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " " + e.getMessage());
            }
        }
        return "";
    }

    // =========================================================================
    // 4. Direct ~0.4s Google Calendar REST API v3 Dirty-Queue Flusher
    // =========================================================================

    private static final class LocalCalendarBinding {
        final long localCalendarId;
        final String accountName;
        final String accountType;
        final String cloudCalendarId;
        final String displayName;
        final boolean isPrimary;
        /** The linked account that reaches this calendar, "" for none, null before {@link #reach} looked. */
        String via;
        /** Why it is not known whether a linked account may edit it. */
        String problem = "";

        LocalCalendarBinding(long localCalendarId, String accountName, String accountType,
                             String cloudCalendarId, String displayName, boolean isPrimary) {
            this.localCalendarId = localCalendarId;
            this.accountName = accountName;
            this.accountType = accountType;
            this.cloudCalendarId = cloudCalendarId;
            this.displayName = displayName;
            this.isPrimary = isPrimary;
        }
    }

    private static Map<Long, LocalCalendarBinding> loadGoogleCalendarBindings(Context context) {
        Map<Long, LocalCalendarBinding> map = new HashMap<>();
        if (!CalendarDataRepository.hasReadPermission(context)) return map;
        String[] proj = {
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.OWNER_ACCOUNT,
                CalendarContract.Calendars._SYNC_ID,
                CalendarContract.Calendars.NAME,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.IS_PRIMARY
        };
        try (Cursor c = context.getContentResolver().query(
                CalendarContract.Calendars.CONTENT_URI, proj,
                CalendarContract.Calendars.ACCOUNT_TYPE + " = ?",
                new String[]{"com.google"}, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String accName = nonNull(c.getString(1)).trim();
                    String accType = nonNull(c.getString(2)).trim();
                    String owner = nonNull(c.getString(3)).trim();
                    String syncId = nonNull(c.getString(4)).trim();
                    String name = nonNull(c.getString(5)).trim();
                    String disp = nonNull(c.getString(6)).trim();
                    boolean primary = !c.isNull(7) && c.getInt(7) != 0;

                    String cloudCalId = resolveCloudCalendarId(accName, owner, syncId, name, primary);
                    if (!accName.isEmpty() && !cloudCalId.isEmpty()) {
                        map.put(id, new LocalCalendarBinding(id, accName, accType, cloudCalId, disp, primary));
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return map;
    }

    /**
     * Whether a direct link reaches a calendar, which is then {@code bind.via}. The calendars of an account that is not
     * linked are left to the phone's own sync, because that also sends the reminders, which Google keeps per account.
     * Where it is off or did not manage, another linked account does it, if it may edit the calendar.
     */
    private static boolean reach(
            Context appCtx, LocalCalendarBinding bind, Map<String, String> tokenByEmail, boolean phoneDidNot) {
        if (bind.via != null) return !bind.via.isEmpty();
        bind.via = "";
        if (isAccountConnected(appCtx, bind.accountName)) {
            bind.via = bind.accountName;
        } else if (phoneDidNot || !CalendarSyncEngine.phoneSyncs(new Account(bind.accountName, bind.accountType))) {
            for (String email : getConnectedEmails(appCtx)) {
                if (!mayEdit(appCtx, email, bind, tokenByEmail)) continue;
                bind.via = email;
                break;
            }
        }
        return !bind.via.isEmpty();
    }

    /** When a linked account was asked about a calendar that is not its own; negative if it may not edit it. */
    static final Map<String, Long> MAY_EDIT = new ConcurrentHashMap<>();

    private static boolean mayEdit(
            Context appCtx, String email, LocalCalendarBinding bind, Map<String, String> tokenByEmail) {
        String key = normEmailKey(email) + " " + bind.cloudCalendarId;
        long now = System.currentTimeMillis();
        Long asked = MAY_EDIT.get(key);
        if (asked != null && now - Math.abs(asked) < 3600_000L) return asked > 0L;
        HttpResp r = executeApiWith401Retry(appCtx, email, tokenByEmail, "GET",
                "/users/me/calendarList/" + urlEncPath(bind.cloudCalendarId), null);
        boolean may = false;
        try {
            String role = r.code == 200 ? new JSONObject(r.body).optString("accessRole") : "";
            may = role.equals("owner") || role.equals("writer");
        } catch (JSONException ignored) {
        }
        if (r.code == 200 || r.code == 403 || r.code == 404) {
            MAY_EDIT.put(key, may ? now : -now);
        } else {
            bind.problem = "HTTP " + r.code + ": " + (sTokenError.isEmpty() ? r.errorMsg : sTokenError);
        }
        return may;
    }

    /** The reminders to upload; null when they are not the ones of the account that uploads. */
    private static List<int[]> remindersFor(ContentResolver cr, long eventId, LocalCalendarBinding bind) {
        return bind.via.equals(bind.accountName) ? loadLocalReminders(cr, eventId) : null;
    }

    private static String resolveCloudCalendarId(
            String accName, String owner, String syncId, String name, boolean isPrimary) {
        if (!syncId.isEmpty() && syncId.contains("@") && !syncId.startsWith("http")) {
            return syncId;
        }
        if (!owner.isEmpty() && owner.contains("@")) {
            return owner;
        }
        if (!name.isEmpty() && name.contains("@") && !name.startsWith("http")) {
            return name;
        }
        if (isPrimary && !accName.isEmpty()) {
            return accName;
        }
        return !owner.isEmpty() ? owner : accName;
    }

    /**
     * Flushes all local `DIRTY = 1` rows belonging to connected Google accounts directly to
     * `https://www.googleapis.com/calendar/v3` over HTTPS, and immediately clears `DIRTY = 0` +
     * stamps `_SYNC_ID` via `CALLER_IS_SYNCADAPTER=true` so zero duplicates are ever uploaded.
     */
    public static FlushResult flushDirtyEventsBlocking(Context context) {
        return flushDirtyEventsBlocking(context, false);
    }

    /** @param phoneDidNot the phone's own sync had its chance with the accounts that are not linked */
    static FlushResult flushDirtyEventsBlocking(Context context, boolean phoneDidNot) {
        Context appCtx = context.getApplicationContext();
        if (!hasConnectedAccount(appCtx)
                || !CalendarDataRepository.hasReadPermission(appCtx)
                || !CalendarDataRepository.hasWritePermission(appCtx)) {
            return new FlushResult(false, 0, 0, -1, "");
        }

        synchronized (FLUSH_LOCK) {
            Map<Long, LocalCalendarBinding> bindings = loadGoogleCalendarBindings(appCtx);
            if (bindings.isEmpty()) return new FlushResult(false, 0, 0, 0, "");

            ContentResolver cr = appCtx.getContentResolver();
            String[] proj = {
                    CalendarContract.Events._ID,
                    CalendarContract.Events.CALENDAR_ID,
                    CalendarContract.Events._SYNC_ID,
                    CalendarContract.Events.DELETED,
                    CalendarContract.Events.STATUS,
                    CalendarContract.Events.TITLE,
                    CalendarContract.Events.EVENT_LOCATION,
                    CalendarContract.Events.DESCRIPTION,
                    CalendarContract.Events.ALL_DAY,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.DTEND,
                    CalendarContract.Events.DURATION,
                    CalendarContract.Events.EVENT_TIMEZONE,
                    CalendarContract.Events.RRULE,
                    CalendarContract.Events.RDATE,
                    CalendarContract.Events.EXDATE,
                    CalendarContract.Events.EVENT_COLOR_KEY,
                    CalendarContract.Events.ORIGINAL_ID,
                    CalendarContract.Events.ORIGINAL_SYNC_ID,
                    CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
                    CalendarContract.Events.ORIGINAL_ALL_DAY
            };

            List<long[]> dirtyIds = new ArrayList<>();
            try (Cursor c = cr.query(CalendarContract.Events.CONTENT_URI,
                    new String[]{CalendarContract.Events._ID, CalendarContract.Events.CALENDAR_ID},
                    CalendarContract.Events.DIRTY + " = 1", null,
                    CalendarContract.Events._ID + " ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        dirtyIds.add(new long[]{c.getLong(0), c.getLong(1)});
                    }
                }
            } catch (RuntimeException ignored) {
            }

            if (dirtyIds.isEmpty()) {
                return new FlushResult(true, 0, 0, 0, "");
            }

            boolean anyAttempted = false;
            int upCount = 0;
            int delCount = 0;
            String lastErr = "";
            Map<String, String> tokenByEmail = new HashMap<>();

            for (long[] pair : dirtyIds) {
                long localId = pair[0];
                LocalCalendarBinding bind = bindings.get(pair[1]);
                if (bind == null) continue;
                if (!reach(appCtx, bind, tokenByEmail, phoneDidNot)) {
                    if (!bind.problem.isEmpty()) lastErr = bind.problem;
                    continue;
                }

                String token = tokenByEmail.get(bind.via);
                if (token == null) {
                    token = obtainValidAccessTokenBlocking(appCtx, bind.via, false);
                    tokenByEmail.put(bind.via, token);
                }
                if (token.isEmpty()) {
                    lastErr = "HTTP 401: " + (sTokenError.isEmpty()
                            ? "尚未取得有效的 Google OAuth 權杖" : sTokenError);
                    continue;
                }

                Uri rowUri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, localId);
                try (Cursor rc = cr.query(rowUri, proj,
                        CalendarContract.Events.DIRTY + " = 1", null, null)) {
                    if (rc == null || !rc.moveToFirst()) continue;

                    // Re-resolve binding in case CALENDAR_ID changed
                    long currentCalId = rc.getLong(1);
                    LocalCalendarBinding activeBind = bindings.getOrDefault(currentCalId, bind);
                    if (activeBind == null || !reach(appCtx, activeBind, tokenByEmail, phoneDidNot)) continue;

                    anyAttempted = true;
                    String syncId = nonNull(rc.getString(2)).trim();
                    boolean deleted = !rc.isNull(3) && rc.getInt(3) != 0;
                    int status = rc.isNull(4) ? CalendarContract.Events.STATUS_CONFIRMED : rc.getInt(4);
                    boolean canceled = status == CalendarContract.Events.STATUS_CANCELED;
                    String title = nonNull(rc.getString(5));
                    String location = nonNull(rc.getString(6));
                    String description = nonNull(rc.getString(7));
                    boolean allDay = !rc.isNull(8) && rc.getInt(8) != 0;
                    long dtStart = rc.isNull(9) ? 0L : rc.getLong(9);
                    long dtEnd = rc.isNull(10) ? 0L : rc.getLong(10);
                    String duration = nonNull(rc.getString(11)).trim();
                    String timezone = nonNull(rc.getString(12)).trim();
                    String rrule = nonNull(rc.getString(13)).trim();
                    String rdate = nonNull(rc.getString(14)).trim();
                    String exdate = nonNull(rc.getString(15)).trim();
                    String colorKey = nonNull(rc.getString(16)).trim();
                    long origId = parseLongSafe(rc.getString(17));
                    String origSyncId = nonNull(rc.getString(18)).trim();
                    long origInstTime = rc.isNull(19) ? 0L : rc.getLong(19);
                    boolean origAllDay = !rc.isNull(20) && rc.getInt(20) != 0;

                    boolean isException = origInstTime > 0L || !origSyncId.isEmpty() || origId > 0L;
                    String encCalId = urlEncPath(activeBind.cloudCalendarId);

                    // Case A: Non-exception deletion
                    if (!isException && (deleted || canceled)) {
                        if (syncId.isEmpty()) {
                            hardDeleteAsSyncAdapter(cr, rowUri, activeBind);
                            delCount++;
                            continue;
                        }
                        HttpResp delResp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                "DELETE", "/calendars/" + encCalId + "/events/" + urlEncPath(syncId), null);
                        if (delResp.code == 200 || delResp.code == 204
                                || delResp.code == 404 || delResp.code == 410) {
                            hardDeleteAsSyncAdapter(cr, rowUri, activeBind);
                            delCount++;
                        } else {
                            lastErr = "HTTP " + delResp.code + ": " + delResp.errorMsg;
                        }
                        continue;
                    }

                    // Case B: Single-instance exception of a recurring series (edit OR single-occurrence cancel)
                    if (isException) {
                        String masterSyncId = origSyncId;
                        if (masterSyncId.isEmpty() && origId > 0L) {
                            masterSyncId = lookupEventSyncId(cr, origId);
                        }
                        String instanceCloudId = !syncId.isEmpty()
                                ? syncId
                                : buildGoogleInstanceId(masterSyncId, origInstTime, origAllDay);
                        if (instanceCloudId.isEmpty()) {
                            lastErr = "這個重複活動本身還沒有 Google 編號";
                            continue;
                        }

                        if (deleted || canceled) {
                            String cancelJson = new JSONObject().put("status", "cancelled").toString();
                            HttpResp exDel = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                    "PATCH", "/calendars/" + encCalId + "/events/" + urlEncPath(instanceCloudId),
                                    cancelJson);
                            if (exDel.code == 404 && !masterSyncId.isEmpty() && origInstTime > 0L) {
                                String resolvedInst = findInstanceIdFromCloud(
                                        appCtx, activeBind, tokenByEmail, masterSyncId, origInstTime);
                                if (!resolvedInst.isEmpty()) {
                                    instanceCloudId = resolvedInst;
                                    exDel = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                            "PATCH", "/calendars/" + encCalId + "/events/" + urlEncPath(instanceCloudId),
                                            cancelJson);
                                }
                            }
                            if (exDel.code == 200 || exDel.code == 204 || exDel.code == 410) {
                                if (deleted) {
                                    hardDeleteAsSyncAdapter(cr, rowUri, activeBind);
                                } else {
                                    markCleanAsSyncAdapter(cr, rowUri, activeBind, instanceCloudId);
                                }
                                delCount++;
                            } else {
                                lastErr = "HTTP " + exDel.code + ": " + exDel.errorMsg;
                            }
                        } else {
                            List<int[]> rems = remindersFor(cr, localId, activeBind);
                            JSONObject patchBody = buildGoogleEventPayload(
                                    title, location, description, allDay, dtStart, dtEnd, duration,
                                    timezone, "", "", "", colorKey, rems, true);
                            patchBody.put("status", "confirmed");
                            HttpResp exUp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                    "PATCH", "/calendars/" + encCalId + "/events/" + urlEncPath(instanceCloudId),
                                    patchBody.toString());
                            if (exUp.code == 404 && !masterSyncId.isEmpty() && origInstTime > 0L) {
                                String resolvedInst = findInstanceIdFromCloud(
                                        appCtx, activeBind, tokenByEmail, masterSyncId, origInstTime);
                                if (!resolvedInst.isEmpty()) {
                                    instanceCloudId = resolvedInst;
                                    exUp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                            "PATCH", "/calendars/" + encCalId + "/events/" + urlEncPath(instanceCloudId),
                                            patchBody.toString());
                                }
                            }
                            if (exUp.code == 200) {
                                String retId = new JSONObject(exUp.body).optString("id", instanceCloudId);
                                markCleanAsSyncAdapter(cr, rowUri, activeBind, retId);
                                upCount++;
                            } else {
                                lastErr = "HTTP " + exUp.code + ": " + exUp.errorMsg;
                            }
                        }
                        continue;
                    }

                    // Case C: Brand-new single event or newly split recurring series (`syncId` is empty)
                    List<int[]> rems = remindersFor(cr, localId, activeBind);
                    if (syncId.isEmpty()) {
                        JSONObject postBody = buildGoogleEventPayload(
                                title, location, description, allDay, dtStart, dtEnd, duration,
                                timezone, rrule, rdate, exdate, colorKey, rems, false);
                        JSONObject copyOf = EventCopy.waiting(appCtx, localId);
                        String options = copyOf == null ? "" : addWhatTheOriginalHas(
                                appCtx, cr, bindings, tokenByEmail, localId, copyOf, postBody);
                        HttpResp createResp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                "POST", "/calendars/" + encCalId + "/events" + options, postBody.toString());
                        if ((createResp.code == 400 || createResp.code == 403)
                                && (postBody.has("conferenceData") || postBody.has("attachments"))) {
                            // Not every video call and file may be used in another event; the event itself may.
                            postBody.remove("conferenceData");
                            postBody.remove("attachments");
                            createResp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                    "POST", "/calendars/" + encCalId + "/events" + options, postBody.toString());
                        }
                        if (createResp.code == 200 || createResp.code == 201) {
                            EventCopy.uploaded(appCtx, localId);
                            String cloudId = new JSONObject(createResp.body).optString("id", "").trim();
                            if (!cloudId.isEmpty()) {
                                markCleanAsSyncAdapter(cr, rowUri, activeBind, cloudId);
                                upCount++;
                            }
                        } else {
                            lastErr = "HTTP " + createResp.code + ": " + createResp.errorMsg;
                        }
                        continue;
                    }

                    // Case D: Update existing event or recurring master series (`!syncId.isEmpty()`)
                    JSONObject patchBody = buildGoogleEventPayload(
                            title, location, description, allDay, dtStart, dtEnd, duration,
                            timezone, rrule, rdate, exdate, colorKey, rems, true);
                    HttpResp updResp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                            "PATCH", "/calendars/" + encCalId + "/events/" + urlEncPath(syncId),
                            patchBody.toString());

                    if (updResp.code == 404) {
                        // Event was moved to a different calendar or deleted remotely: create in target calendar
                        JSONObject postBody = buildGoogleEventPayload(
                                title, location, description, allDay, dtStart, dtEnd, duration,
                                timezone, rrule, rdate, exdate, colorKey, rems, false);
                        HttpResp createResp = executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                "POST", "/calendars/" + encCalId + "/events", postBody.toString());
                        if (createResp.code == 200 || createResp.code == 201) {
                            String newCloudId = new JSONObject(createResp.body).optString("id", "").trim();
                            // Best-effort cleanup of old syncId from sibling calendars of the same account
                            for (LocalCalendarBinding sib : bindings.values()) {
                                if (sib.localCalendarId != activeBind.localCalendarId
                                        && sib.accountName.equalsIgnoreCase(activeBind.accountName)) {
                                    executeApiWith401Retry(appCtx, activeBind.via, tokenByEmail,
                                            "DELETE", "/calendars/" + urlEncPath(sib.cloudCalendarId)
                                                    + "/events/" + urlEncPath(syncId), null);
                                }
                            }
                            if (!newCloudId.isEmpty()) {
                                markCleanAsSyncAdapter(cr, rowUri, activeBind, newCloudId);
                                upCount++;
                            }
                        } else {
                            lastErr = "HTTP " + createResp.code + ": " + createResp.errorMsg;
                        }
                    } else if (updResp.code == 200) {
                        markCleanAsSyncAdapter(cr, rowUri, activeBind, syncId);
                        upCount++;
                    } else {
                        lastErr = "HTTP " + updResp.code + ": " + updResp.errorMsg;
                    }
                } catch (Exception e) {
                    lastErr = e.getMessage() != null ? e.getMessage() : "API error";
                }
            }

            if (upCount > 0 || delCount > 0) {
                prefs(appCtx).edit().putLong(KEY_LAST_CLOUD_SYNC_MS, System.currentTimeMillis()).apply();
            }

            int remDirty = 0;
            try (Cursor dc = cr.query(CalendarContract.Events.CONTENT_URI,
                    new String[]{CalendarContract.Events._ID},
                    CalendarContract.Events.DIRTY + " = 1", null, null)) {
                if (dc != null) remDirty = dc.getCount();
            } catch (RuntimeException ignored) {
            }
            return new FlushResult(anyAttempted, upCount, delCount, remDirty, lastErr);
        }
    }

    // =========================================================================
    // 5. Direct Incremental Cloud Pull (Google Cloud -> Local CalendarContract)
    // =========================================================================

    public static void pullRecentCloudChangesAsync(Context context, boolean forceNow) {
        final Context appCtx = context.getApplicationContext();
        if (!hasConnectedAccount(appCtx)) return;
        long now = System.currentTimeMillis();
        if (!forceNow && (now - sLastAutoPullMs) < 18_000L) return;
        sLastAutoPullMs = now;
        CLOUD_EXEC.execute(() -> {
            flushDirtyEventsBlocking(appCtx);
            int changed = pullRecentCloudChangesBlocking(appCtx, forceNow);
            if (changed > 0) {
                CalendarWidgetProvider.updateAll(appCtx);
                EventReminderManager.scheduleAsync(appCtx);
                CalendarSyncEngine.notifyExternalCloudPullApplied();
            }
        });
    }

    public static int pullRecentCloudChangesBlocking(Context context, boolean forceNow) {
        Context appCtx = context.getApplicationContext();
        if (!hasConnectedAccount(appCtx)
                || !CalendarDataRepository.hasReadPermission(appCtx)
                || !CalendarDataRepository.hasWritePermission(appCtx)) {
            return 0;
        }

        Map<Long, LocalCalendarBinding> bindings = loadGoogleCalendarBindings(appCtx);
        if (bindings.isEmpty()) return 0;

        ContentResolver cr = appCtx.getContentResolver();
        SharedPreferences sp = prefs(appCtx);
        Map<String, String> tokenByEmail = new HashMap<>();
        Set<String> hidden = AppPrefs.getAppHiddenCalendars(appCtx);
        int applied = 0;

        for (LocalCalendarBinding bind : bindings.values()) {
            if (!forceNow && hidden.contains("sys:" + bind.localCalendarId)) continue;
            if (!reach(appCtx, bind, tokenByEmail, false)) continue;

            String pullKey = KEY_LAST_PULL_PREFIX + bind.localCalendarId;
            long prevPullMs = sp.getLong(pullKey, 0L);
            // First pull looks back 24h of cloud updates; subsequent pulls look back from prevPullMs - 2 min overlap
            long sinceMs = prevPullMs > 0L
                    ? Math.max(0L, prevPullMs - 120_000L)
                    : (System.currentTimeMillis() - 24 * 3600_000L);
            String updatedMin = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(sinceMs));

            String path = "/calendars/" + urlEncPath(bind.cloudCalendarId)
                    + "/events?updatedMin=" + urlEnc(updatedMin)
                    + "&showDeleted=true&singleEvents=false&maxResults=150";
            long pullStartedMs = System.currentTimeMillis();
            HttpResp resp = executeApiWith401Retry(appCtx, bind.via, tokenByEmail, "GET", path, null);
            if (resp.code != 200) continue;

            try {
                JSONArray items = new JSONObject(resp.body).optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item != null && applyCloudEventToLocal(appCtx, cr, bind, item)) {
                            applied++;
                        }
                    }
                }
                sp.edit()
                        .putLong(pullKey, pullStartedMs)
                        .putLong(KEY_LAST_CLOUD_SYNC_MS, System.currentTimeMillis())
                        .apply();
            } catch (Exception ignored) {
            }
        }
        return applied;
    }

    /** Address of the video call attached to a Google event, or "". */
    private static String meetingLinkOf(JSONObject item) {
        String meet = item.optString("hangoutLink", "").trim();
        if (!meet.isEmpty()) return meet;
        JSONObject conference = item.optJSONObject("conferenceData");
        JSONArray entries = conference == null ? null : conference.optJSONArray("entryPoints");
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry != null && "video".equals(entry.optString("entryPointType"))) return entry.optString("uri", "");
        }
        return "";
    }

    /**
     * Looks up the video call of an event, which the phone's calendar storage does not hold.
     * Only reads, and only when the account is connected directly.
     */
    static void fetchMeetingLinkAsync(
            Context context, CalendarDataRepository.SystemEventMeta meta, java.util.function.Consumer<String> onFound) {
        Context appCtx = context.getApplicationContext();
        if (meta == null || TextUtils.isEmpty(meta.syncId) || !isAccountConnected(appCtx, meta.accountName)) return;
        CLOUD_EXEC.execute(() -> {
            LocalCalendarBinding bind = loadGoogleCalendarBindings(appCtx).get(meta.calendarId);
            if (bind == null) return;
            HttpResp r = executeApiWith401Retry(appCtx, bind.accountName, new HashMap<>(), "GET", "/calendars/"
                    + urlEncPath(bind.cloudCalendarId) + "/events/" + urlEncPath(meta.syncId), null);
            if (r.code != 200) return;
            try {
                String url = meetingLinkOf(new JSONObject(r.body));
                MeetingLinks.remember(appCtx, meta.eventId, url);
                if (!url.isEmpty()) MAIN_HANDLER.post(() -> onFound.accept(url));
            } catch (JSONException ignored) {
            }
        });
    }

    /**
     * Google sends an event again for minutes after it changed. Writing what is there already would make every
     * screen and widget load again for nothing.
     */
    private static boolean alreadyHas(ContentResolver cr, Uri event, ContentValues values) {
        String[] columns = values.keySet().toArray(new String[0]);
        try (Cursor c = cr.query(event, columns, null, null, null)) {
            if (c == null || !c.moveToFirst()) return false;
            for (int i = 0; i < columns.length; i++) {
                String now = c.isNull(i) ? "" : c.getString(i);
                String wanted = values.get(columns[i]) == null ? "" : values.getAsString(columns[i]);
                if (!now.equals(wanted)) return false;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean applyCloudEventToLocal(
            Context context, ContentResolver cr, LocalCalendarBinding bind, JSONObject item) {
        String cloudId = item.optString("id", "").trim();
        if (cloudId.isEmpty()) return false;

        String status = item.optString("status", "confirmed");
        String recurringMasterId = item.optString("recurringEventId", "").trim();

        // Check existing local row by (CALENDAR_ID, _SYNC_ID)
        long existingId = -1L;
        boolean localIsDirty = false;
        try (Cursor c = cr.query(CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID, CalendarContract.Events.DIRTY},
                CalendarContract.Events.CALENDAR_ID + " = ? AND " + CalendarContract.Events._SYNC_ID + " = ?",
                new String[]{String.valueOf(bind.localCalendarId), cloudId}, null)) {
            if (c != null && c.moveToFirst()) {
                existingId = c.getLong(0);
                localIsDirty = !c.isNull(1) && c.getInt(1) != 0;
            }
        } catch (RuntimeException ignored) {
        }

        // Never overwrite an unsynced local edit!
        if (localIsDirty) return false;

        if ("cancelled".equalsIgnoreCase(status)) {
            if (existingId > 0L && recurringMasterId.isEmpty()) {
                Uri u = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingId);
                return cr.delete(asSyncAdapter(u, bind.accountName, bind.accountType), null, null) > 0;
            }
            if (!recurringMasterId.isEmpty()) {
                if (existingId > 0L) {
                    ContentValues cv = new ContentValues();
                    cv.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED);
                    cv.put(CalendarContract.Events.DIRTY, 0);
                    Uri u = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingId);
                    if (alreadyHas(cr, u, cv)) return false;
                    return cr.update(asSyncAdapter(u, bind.accountName, bind.accountType), cv, null, null) > 0;
                }
            }
            return false;
        }

        JSONObject startObj = item.optJSONObject("start");
        JSONObject endObj = item.optJSONObject("end");
        if (startObj == null || endObj == null) return false;

        ContentValues cv = new ContentValues();
        cv.put(CalendarContract.Events.CALENDAR_ID, bind.localCalendarId);
        cv.put(CalendarContract.Events._SYNC_ID, cloudId);
        cv.put(CalendarContract.Events.DIRTY, 0);
        cv.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CONFIRMED);
        cv.put(CalendarContract.Events.TITLE, item.optString("summary", ""));
        cv.put(CalendarContract.Events.EVENT_LOCATION, item.optString("location", ""));
        cv.put(CalendarContract.Events.DESCRIPTION, item.optString("description", ""));

        String startDateStr = startObj.optString("date", "").trim();
        String endDateStr = endObj.optString("date", "").trim();
        boolean allDay = !startDateStr.isEmpty();

        JSONArray recArr = item.optJSONArray("recurrence");
        String rrule = "";
        if (recArr != null) {
            for (int i = 0; i < recArr.length(); i++) {
                String line = recArr.optString(i, "").trim();
                if (line.toUpperCase(Locale.ROOT).startsWith("RRULE:")) {
                    rrule = line.substring(6).trim();
                }
            }
        }

        if (allDay) {
            LocalDate sd = LocalDate.parse(startDateStr);
            LocalDate edExclusive = !endDateStr.isEmpty() ? LocalDate.parse(endDateStr) : sd.plusDays(1);
            long startUtc = sd.toEpochDay() * 86_400_000L;
            long endUtc = Math.max(sd.plusDays(1).toEpochDay(), edExclusive.toEpochDay()) * 86_400_000L;
            cv.put(CalendarContract.Events.ALL_DAY, 1);
            cv.put(CalendarContract.Events.DTSTART, startUtc);
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC");
            if (!rrule.isEmpty()) {
                long days = Math.max(1L, (endUtc - startUtc) / 86_400_000L);
                cv.putNull(CalendarContract.Events.DTEND);
                cv.put(CalendarContract.Events.DURATION, "P" + days + "D");
                cv.put(CalendarContract.Events.RRULE, rrule);
            } else {
                cv.put(CalendarContract.Events.DTEND, endUtc);
                cv.putNull(CalendarContract.Events.DURATION);
            }
        } else {
            String startDtStr = startObj.optString("dateTime", "").trim();
            String endDtStr = endObj.optString("dateTime", "").trim();
            if (startDtStr.isEmpty()) return false;
            long startMs = OffsetDateTime.parse(startDtStr).toInstant().toEpochMilli();
            long endMs = !endDtStr.isEmpty()
                    ? OffsetDateTime.parse(endDtStr).toInstant().toEpochMilli()
                    : (startMs + 3_600_000L);
            String tz = startObj.optString("timeZone", TimeZone.getDefault().getID());
            cv.put(CalendarContract.Events.ALL_DAY, 0);
            cv.put(CalendarContract.Events.DTSTART, startMs);
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, tz);
            if (!rrule.isEmpty()) {
                long durSec = Math.max(60L, (endMs - startMs) / 1000L);
                cv.putNull(CalendarContract.Events.DTEND);
                cv.put(CalendarContract.Events.DURATION, "P" + durSec + "S");
                cv.put(CalendarContract.Events.RRULE, rrule);
            } else {
                cv.put(CalendarContract.Events.DTEND, endMs);
                cv.putNull(CalendarContract.Events.DURATION);
            }
        }

        String colorId = item.optString("colorId", "").trim();
        if (!colorId.isEmpty()) {
            cv.put(CalendarContract.Events.EVENT_COLOR_KEY, colorId);
        } else if (existingId > 0L) {
            cv.putNull(CalendarContract.Events.EVENT_COLOR_KEY);
            cv.putNull(CalendarContract.Events.EVENT_COLOR);
        }

        if (!recurringMasterId.isEmpty()) {
            cv.put(CalendarContract.Events.ORIGINAL_SYNC_ID, recurringMasterId);
            long masterLocalId = findLocalEventBySyncId(cr, bind.localCalendarId, recurringMasterId);
            if (masterLocalId > 0L) {
                cv.put(CalendarContract.Events.ORIGINAL_ID, masterLocalId);
            }
            JSONObject origStart = item.optJSONObject("originalStartTime");
            if (origStart != null) {
                String od = origStart.optString("date", "").trim();
                String odt = origStart.optString("dateTime", "").trim();
                if (!od.isEmpty()) {
                    cv.put(CalendarContract.Events.ORIGINAL_ALL_DAY, 1);
                    cv.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, LocalDate.parse(od).toEpochDay() * 86_400_000L);
                } else if (!odt.isEmpty()) {
                    cv.put(CalendarContract.Events.ORIGINAL_ALL_DAY, 0);
                    cv.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
                            OffsetDateTime.parse(odt).toInstant().toEpochMilli());
                }
            }
        }

        try {
            if (existingId > 0L) {
                MeetingLinks.remember(context, existingId, meetingLinkOf(item));
                Uri u = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, existingId);
                if (alreadyHas(cr, u, cv)) return false;
                return cr.update(asSyncAdapter(u, bind.accountName, bind.accountType), cv, null, null) > 0;
            } else {
                Uri res = cr.insert(asSyncAdapter(
                        CalendarContract.Events.CONTENT_URI, bind.accountName, bind.accountType), cv);
                if (res != null) MeetingLinks.remember(context, ContentUris.parseId(res), meetingLinkOf(item));
                return res != null;
            }
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    // =========================================================================
    // 6. Guided Setup Dialog (1-Tap Copy Package Name & SHA-1 + Console Links)
    // =========================================================================

    public static void showSetupGuideDialog(Activity activity, AppTheme.Palette palette) {
        String pkg = activity.getPackageName();
        String sha1 = getAppSigningSha1(activity);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(activity, 18);
        root.setPadding(p, dp(activity, 14), p, dp(activity, 10));
        root.setBackgroundColor(palette.cardElevated);
        scroll.addView(root);

        TextView title = new TextView(activity);
        title.setText("⚡ Google Calendar 官方雲端 API 直連教學");
        title.setTextSize(17f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(palette.textPrimary);
        root.addView(title);

        TextView intro = new TextView(activity);
        intro.setText("設定一次（完全免費，約 2 分鐘），之後新增／修改／刪除／拖曳行程皆由 KM 行事曆直接透過 HTTPS 寫入 Google 雲端（約 0.4 秒完成，完全不受手機省電模式與背景排程影響）：");
        intro.setTextSize(13f);
        intro.setTextColor(palette.textSecondary);
        intro.setLineSpacing(dp(activity, 2), 1f);
        intro.setPadding(0, dp(activity, 6), 0, dp(activity, 10));
        root.addView(intro);

        addStepBox(activity, root, palette,
                "步驟 1：啟用 Google Calendar API",
                "點擊下方按鈕開啟 Google Cloud Console（若尚無專案請點 Create Project 建立一個），然後按「啟用 (Enable)」。",
                "🌐 開啟 Google Calendar API 啟用頁 ↗",
                () -> openExternalUrl(activity, URL_ENABLE_CALENDAR_API));

        addStepBox(activity, root, palette,
                "步驟 2：在 OAuth 同意畫面加入你的 Gmail",
                "到「OAuth 同意畫面 / Audience」選擇 External（測試中 Testing 即可，不需送審），在「Test users（測試使用者）」加入你自己的 Gmail 信箱。",
                "🌐 開啟 OAuth 同意畫面／測試使用者 ↗",
                () -> openExternalUrl(activity, URL_GCP_CONSENT));

        addStepBox(activity, root, palette,
                "步驟 3：建立 Android OAuth 用戶端（推薦一鍵免貼碼）",
                "到「憑證 (Credentials) → 建立憑證 → OAuth 用戶端 ID」：\n"
                        + "• 應用程式類型選「Android」\n"
                        + "• 套件名稱：" + pkg + "\n"
                        + "• SHA-1 憑證指紋：\n" + sha1 + "\n"
                        + "儲存後回到本頁點「⚡ 一鍵連結手機 Google 帳號」即可！（或者也可改建「電腦版應用程式 Desktop」並把下載的 JSON 貼到下方備援欄位）",
                "🌐 開啟 Google Cloud 憑證建立頁 ↗",
                () -> openExternalUrl(activity, URL_GCP_CREDENTIALS));

        LinearLayout copyRow = new LinearLayout(activity);
        copyRow.setOrientation(LinearLayout.HORIZONTAL);
        copyRow.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        TextView cpPkg = makeActionChip(activity, palette, "📋 複製套件名稱", false, () -> {
            copyToClipboard(activity, "Package Name", pkg);
            Toast.makeText(activity, "✅ 已複製套件名稱：" + pkg, Toast.LENGTH_SHORT).show();
        });
        TextView cpSha = makeActionChip(activity, palette, "📋 複製 SHA-1 指紋", true, () -> {
            copyToClipboard(activity, "SHA-1", sha1);
            Toast.makeText(activity, "✅ 已複製 SHA-1 指紋", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMarginEnd(dp(activity, 6));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        copyRow.addView(cpPkg, lp1);
        copyRow.addView(cpSha, lp2);
        root.addView(copyRow);

        new AlertDialog.Builder(activity, AppTheme.dialogTheme(palette))
                .setView(scroll)
                .setPositiveButton("我知道了", null)
                .show();
    }

    private static void addStepBox(
            Activity activity, LinearLayout parent, AppTheme.Palette palette,
            String stepTitle, String body, String btnLabel, Runnable onBtnClick) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.bgCell);
        bg.setCornerRadius(dp(activity, 12));
        bg.setStroke(Math.max(1, dp(activity, 1)), palette.divider);
        box.setBackground(bg);

        TextView t = new TextView(activity);
        t.setText(stepTitle);
        t.setTextSize(13.8f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(palette.textPrimary);
        box.addView(t);

        TextView b = new TextView(activity);
        b.setText(body);
        b.setTextSize(12.3f);
        b.setTextColor(palette.textSecondary);
        b.setLineSpacing(dp(activity, 2), 1f);
        b.setPadding(0, dp(activity, 4), 0, dp(activity, 8));
        box.addView(b);

        box.addView(makeActionChip(activity, palette, btnLabel, false, onBtnClick));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(activity, 8);
        parent.addView(box, lp);
    }

    private static TextView makeActionChip(
            Context ctx, AppTheme.Palette palette, String text, boolean primary, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 16));
        bg.setColor(primary ? palette.todayFill : palette.chipBg);
        tv.setBackground(bg);
        tv.setTextColor(primary ? palette.todayText : palette.textPrimary);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static void copyToClipboard(Context ctx, String label, String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
        }
    }

    private static void openExternalUrl(Context ctx, String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    // =========================================================================
    // 7. Payload Formatting, SyncAdapter Helpers & HTTP Transport
    // =========================================================================

    private static JSONObject buildGoogleEventPayload(
            String title,
            String location,
            String description,
            boolean allDay,
            long dtStart,
            long dtEnd,
            String durationStr,
            String eventTimezone,
            String rrule,
            String rdate,
            String exdate,
            String colorKey,
            List<int[]> reminders,
            boolean isPatch) throws Exception {

        JSONObject obj = new JSONObject();
        obj.put("summary", title == null ? "" : title);
        obj.put("location", location == null ? "" : location);
        obj.put("description", description == null ? "" : description);

        String tz = !TextUtils.isEmpty(eventTimezone) && !"UTC".equalsIgnoreCase(eventTimezone)
                ? eventTimezone
                : TimeZone.getDefault().getID();
        ZoneId zone;
        try {
            zone = ZoneId.of(tz);
        } catch (Exception e) {
            zone = ZoneId.systemDefault();
            tz = zone.getId();
        }

        JSONObject startObj = new JSONObject();
        JSONObject endObj = new JSONObject();
        if (allDay) {
            LocalDate startDate = Instant.ofEpochMilli(dtStart).atZone(ZoneOffset.UTC).toLocalDate();
            LocalDate endDateExclusive;
            if (dtEnd > dtStart) {
                endDateExclusive = Instant.ofEpochMilli(dtEnd).atZone(ZoneOffset.UTC).toLocalDate();
            } else {
                long days = parseDurationDays(durationStr);
                endDateExclusive = startDate.plusDays(Math.max(1L, days));
            }
            if (!endDateExclusive.isAfter(startDate)) {
                endDateExclusive = startDate.plusDays(1);
            }
            startObj.put("date", startDate.toString());
            endObj.put("date", endDateExclusive.toString());
            if (isPatch) {
                startObj.put("dateTime", JSONObject.NULL);
                endObj.put("dateTime", JSONObject.NULL);
            }
        } else {
            long effectiveEnd = dtEnd > dtStart
                    ? dtEnd
                    : (dtStart + (parseDurationMillis(durationStr) > 0L
                    ? parseDurationMillis(durationStr) : 900_000L));
            ZonedDateTime sZdt = Instant.ofEpochMilli(dtStart).atZone(zone);
            ZonedDateTime eZdt = Instant.ofEpochMilli(effectiveEnd).atZone(zone);
            DateTimeFormatter fmt = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
            startObj.put("dateTime", fmt.format(sZdt));
            startObj.put("timeZone", tz);
            endObj.put("dateTime", fmt.format(eZdt));
            endObj.put("timeZone", tz);
            if (isPatch) {
                startObj.put("date", JSONObject.NULL);
                endObj.put("date", JSONObject.NULL);
            }
        }
        obj.put("start", startObj);
        obj.put("end", endObj);

        if (!rrule.isEmpty() || !rdate.isEmpty() || !exdate.isEmpty()) {
            JSONArray rec = new JSONArray();
            if (!rrule.isEmpty()) {
                rec.put(rrule.toUpperCase(Locale.ROOT).startsWith("RRULE:") ? rrule : ("RRULE:" + rrule));
            }
            if (!rdate.isEmpty()) {
                rec.put(rdate.toUpperCase(Locale.ROOT).startsWith("RDATE") ? rdate : ("RDATE:" + rdate));
            }
            if (!exdate.isEmpty()) {
                rec.put(exdate.toUpperCase(Locale.ROOT).startsWith("EXDATE") ? exdate : ("EXDATE:" + exdate));
            }
            obj.put("recurrence", rec);
        }

        if (!colorKey.isEmpty()) {
            obj.put("colorId", colorKey);
        } else if (isPatch) {
            obj.put("colorId", JSONObject.NULL);
        }

        if (reminders != null) {
            JSONObject remObj = new JSONObject();
            remObj.put("useDefault", false);
            JSONArray overrides = new JSONArray();
            Set<String> seen = new HashSet<>();
            for (int[] r : reminders) {
                if (overrides.length() >= 5) break;
                int mins = Math.max(0, Math.min(40320, r[0]));
                String method = (r[1] == CalendarContract.Reminders.METHOD_EMAIL) ? "email" : "popup";
                if (seen.add(method + ":" + mins)) {
                    overrides.put(new JSONObject().put("method", method).put("minutes", mins));
                }
            }
            remObj.put("overrides", overrides);
            obj.put("reminders", remObj);
        }

        return obj;
    }

    /**
     * Completes the upload of a copied event with what {@link #buildGoogleEventPayload} leaves out.
     *
     * @return the options for the request
     */
    private static String addWhatTheOriginalHas(
            Context appCtx, ContentResolver cr, Map<Long, LocalCalendarBinding> bindings,
            Map<String, String> tokenByEmail, long localId, JSONObject copyOf, JSONObject body) throws JSONException {
        try (Cursor c = cr.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, localId), new String[]{
                CalendarContract.Events.AVAILABILITY, CalendarContract.Events.ACCESS_LEVEL,
                CalendarContract.Events.STATUS, CalendarContract.Events.GUESTS_CAN_MODIFY,
                CalendarContract.Events.GUESTS_CAN_INVITE_OTHERS,
                CalendarContract.Events.GUESTS_CAN_SEE_GUESTS}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                if (c.getInt(0) == CalendarContract.Events.AVAILABILITY_FREE) body.put("transparency", "transparent");
                int access = c.getInt(1);
                if (access == CalendarContract.Events.ACCESS_PRIVATE) body.put("visibility", "private");
                if (access == CalendarContract.Events.ACCESS_PUBLIC) body.put("visibility", "public");
                if (access == CalendarContract.Events.ACCESS_CONFIDENTIAL) body.put("visibility", "confidential");
                if (!c.isNull(2) && c.getInt(2) == CalendarContract.Events.STATUS_TENTATIVE) {
                    body.put("status", "tentative");
                }
                if (!c.isNull(3)) body.put("guestsCanModify", c.getInt(3) != 0);
                if (!c.isNull(4)) body.put("guestsCanInviteOthers", c.getInt(4) != 0);
                if (!c.isNull(5)) body.put("guestsCanSeeOtherGuests", c.getInt(5) != 0);
            }
        }
        JSONArray guests = new JSONArray();
        try (Cursor c = cr.query(CalendarContract.Attendees.CONTENT_URI, new String[]{
                        CalendarContract.Attendees.ATTENDEE_EMAIL, CalendarContract.Attendees.ATTENDEE_NAME,
                        CalendarContract.Attendees.ATTENDEE_TYPE, CalendarContract.Attendees.ATTENDEE_STATUS},
                CalendarContract.Attendees.EVENT_ID + " = ?", new String[]{String.valueOf(localId)}, null)) {
            while (c != null && c.moveToNext()) {
                JSONObject guest = new JSONObject().put("email", c.getString(0));
                if (!nonNull(c.getString(1)).isEmpty()) guest.put("displayName", c.getString(1));
                if (c.getInt(2) == CalendarContract.Attendees.TYPE_OPTIONAL) guest.put("optional", true);
                if (c.getInt(2) == CalendarContract.Attendees.TYPE_RESOURCE) guest.put("resource", true);
                if (c.getInt(3) == CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED) {
                    guest.put("responseStatus", "accepted");
                }
                guests.put(guest);
            }
        }
        if (guests.length() > 0) body.put("attendees", guests);

        LocalCalendarBinding from = bindings.get(copyOf.optLong("calendar"));
        if (from != null) {
            HttpResp r = executeApiWith401Retry(appCtx, from.accountName, tokenByEmail, "GET", "/calendars/"
                    + urlEncPath(from.cloudCalendarId) + "/events/" + urlEncPath(copyOf.optString("event")), null);
            JSONObject original = r.code == 200 ? new JSONObject(r.body) : new JSONObject();
            for (String part : new String[]{"conferenceData", "attachments"}) {
                if (original.has(part)) body.put(part, original.get(part));
            }
        }
        return "?conferenceDataVersion=1&supportsAttachments=true&sendUpdates="
                + (copyOf.optBoolean("invite") ? "all" : "none");
    }

    private static List<int[]> loadLocalReminders(ContentResolver cr, long eventId) {
        List<int[]> out = new ArrayList<>();
        try (Cursor c = cr.query(CalendarContract.Reminders.CONTENT_URI,
                new String[]{CalendarContract.Reminders.MINUTES, CalendarContract.Reminders.METHOD},
                CalendarContract.Reminders.EVENT_ID + " = ?",
                new String[]{String.valueOf(eventId)}, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    int min = c.isNull(0) ? 10 : c.getInt(0);
                    int method = c.isNull(1) ? CalendarContract.Reminders.METHOD_ALERT : c.getInt(1);
                    if (min >= 0) out.add(new int[]{min, method});
                }
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private static String lookupEventSyncId(ContentResolver cr, long localEventId) {
        Uri u = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, localEventId);
        try (Cursor c = cr.query(u, new String[]{CalendarContract.Events._SYNC_ID}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return nonNull(c.getString(0)).trim();
            }
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    private static long findLocalEventBySyncId(ContentResolver cr, long localCalId, String syncId) {
        try (Cursor c = cr.query(CalendarContract.Events.CONTENT_URI,
                new String[]{CalendarContract.Events._ID},
                CalendarContract.Events.CALENDAR_ID + " = ? AND " + CalendarContract.Events._SYNC_ID + " = ?",
                new String[]{String.valueOf(localCalId), syncId}, null)) {
            if (c != null && c.moveToFirst()) return c.getLong(0);
        } catch (RuntimeException ignored) {
        }
        return -1L;
    }

    private static String buildGoogleInstanceId(String masterSyncId, long origInstanceTimeMs, boolean origAllDay) {
        if (TextUtils.isEmpty(masterSyncId) || origInstanceTimeMs <= 0L) return "";
        String baseId = masterSyncId;
        int underscore = baseId.lastIndexOf('_');
        if (underscore > 0 && baseId.length() - underscore >= 9) {
            String tail = baseId.substring(underscore + 1);
            if (Character.isDigit(tail.charAt(0))) {
                baseId = baseId.substring(0, underscore);
            }
        }
        if (origAllDay) {
            String ymd = Instant.ofEpochMilli(origInstanceTimeMs)
                    .atZone(ZoneOffset.UTC)
                    .toLocalDate()
                    .format(DateTimeFormatter.BASIC_ISO_DATE);
            return baseId + "_" + ymd;
        }
        String utcStamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US)
                .withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(origInstanceTimeMs));
        return baseId + "_" + utcStamp;
    }

    private static String findInstanceIdFromCloud(
            Context appCtx,
            LocalCalendarBinding bind,
            Map<String, String> tokenByEmail,
            String masterSyncId,
            long origInstanceTimeMs) {
        String minIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(origInstanceTimeMs - 90_000L));
        String maxIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(origInstanceTimeMs + 90_000L));
        String path = "/calendars/" + urlEncPath(bind.cloudCalendarId)
                + "/events/" + urlEncPath(masterSyncId)
                + "/instances?timeMin=" + urlEnc(minIso)
                + "&timeMax=" + urlEnc(maxIso)
                + "&showDeleted=true";
        HttpResp r = executeApiWith401Retry(appCtx, bind.via, tokenByEmail, "GET", path, null);
        if (r.code == 200) {
            try {
                JSONArray items = new JSONObject(r.body).optJSONArray("items");
                if (items != null && items.length() > 0) {
                    return items.getJSONObject(0).optString("id", "").trim();
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private static Uri asSyncAdapter(Uri uri, String accountName, String accountType) {
        return uri.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, accountName)
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, accountType)
                .build();
    }

    private static void markCleanAsSyncAdapter(
            ContentResolver cr, Uri rowUri, LocalCalendarBinding bind, String cloudEventId) {
        ContentValues cv = new ContentValues();
        if (!TextUtils.isEmpty(cloudEventId)) {
            cv.put(CalendarContract.Events._SYNC_ID, cloudEventId);
        }
        cv.put(CalendarContract.Events.DIRTY, 0);
        cr.update(asSyncAdapter(rowUri, bind.accountName, bind.accountType), cv, null, null);
    }

    private static void hardDeleteAsSyncAdapter(
            ContentResolver cr, Uri rowUri, LocalCalendarBinding bind) {
        cr.delete(asSyncAdapter(rowUri, bind.accountName, bind.accountType), null, null);
    }

    private static HttpResp executeApiWith401Retry(
            Context appCtx,
            String accountEmail,
            Map<String, String> tokenByEmail,
            String method,
            String path,
            String jsonBody) {
        String tok = tokenByEmail.get(accountEmail);
        if (TextUtils.isEmpty(tok)) {
            tok = obtainValidAccessTokenBlocking(appCtx, accountEmail, false);
            tokenByEmail.put(accountEmail, tok);
        }
        if (TextUtils.isEmpty(tok)) {
            return new HttpResp(401, "", "尚未取得有效的 Google OAuth 權杖");
        }
        HttpResp r = executeApiHttp(tok, method, path, jsonBody);
        if (r.code == 401) {
            String fresh = obtainValidAccessTokenBlocking(appCtx, accountEmail, true);
            tokenByEmail.put(accountEmail, fresh);
            if (!TextUtils.isEmpty(fresh)) {
                r = executeApiHttp(fresh, method, path, jsonBody);
            }
        }
        return r;
    }

    private static HttpResp executeApiHttp(String bearerToken, String method, String path, String jsonBody) {
        HttpURLConnection conn = null;
        try {
            if (testServer != null) return testServer.answer(bearerToken, method, path, jsonBody);
            conn = (HttpURLConnection) new URL(CALENDAR_API_BASE + path).openConnection();
            boolean isPatch = "PATCH".equalsIgnoreCase(method);
            conn.setRequestMethod(isPatch ? "POST" : method);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            conn.setRequestProperty("Accept", "application/json");
            if (isPatch) {
                conn.setRequestProperty("X-HTTP-Method-Override", "PATCH");
            }
            if (jsonBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.getOutputStream().write(payload);
            }
            return readHttpResponse(conn);
        } catch (Exception e) {
            return new HttpResp(-1, "", e.getMessage() != null ? e.getMessage() : "網路連線異常");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static HttpResp executeFormPost(String url, String formBody) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(12_000);
            conn.setReadTimeout(15_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            conn.getOutputStream().write(formBody.getBytes(StandardCharsets.UTF_8));
            return readHttpResponse(conn);
        } catch (Exception e) {
            return new HttpResp(-1, "", e.getMessage() != null ? e.getMessage() : "網路連線異常");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String fetchUserEmail(String accessToken) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(USERINFO_URL).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(10_000);
            conn.setRequestProperty("Authorization", "Bearer " + accessToken);
            HttpResp r = readHttpResponse(conn);
            if (r.code == 200) {
                return new JSONObject(r.body).optString("email", "").trim();
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    private static HttpResp readHttpResponse(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String body = "";
        if (stream != null) {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            body = sb.toString();
        }
        String err = "";
        if (code >= 400 && !body.isEmpty()) {
            try {
                JSONObject j = new JSONObject(body);
                if (j.has("error_description")) {
                    err = j.optString("error_description");
                } else if (j.optJSONObject("error") != null) {
                    err = j.getJSONObject("error").optString("message", body);
                } else {
                    err = j.optString("error", body);
                }
            } catch (Exception ignored) {
                err = body;
            }
        }
        return new HttpResp(code, body, err);
    }

    private static void writeHttpHtmlResponse(OutputStream out, int status, String html) {
        try {
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error") + "\r\n"
                    + "Content-Type: text/html; charset=UTF-8\r\n"
                    + "Content-Length: " + bytes.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
            out.flush();
        } catch (Exception ignored) {
        }
    }

    private static Map<String, String> parseQueryParams(String query) {
        Map<String, String> map = new HashMap<>();
        if (TextUtils.isEmpty(query)) return map;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                    String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                    map.put(k, v);
                } catch (Exception ignored) {
                }
            }
        }
        return map;
    }

    private static String generatePkceVerifier() {
        byte[] rnd = new byte[48];
        new SecureRandom().nextBytes(rnd);
        return Base64.encodeToString(rnd, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static String computePkceChallenge(String verifier) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static long parseDurationDays(String dur) {
        if (TextUtils.isEmpty(dur)) return 1L;
        String u = dur.trim().toUpperCase(Locale.ROOT);
        try {
            if (u.startsWith("P") && u.endsWith("D")) {
                return Math.max(1L, Long.parseLong(u.substring(1, u.length() - 1)));
            }
            if (u.startsWith("P") && u.endsWith("W")) {
                return Math.max(1L, Long.parseLong(u.substring(1, u.length() - 1)) * 7L);
            }
        } catch (NumberFormatException ignored) {
        }
        return 1L;
    }

    private static long parseDurationMillis(String dur) {
        if (TextUtils.isEmpty(dur)) return 3_600_000L;
        String u = dur.trim().toUpperCase(Locale.ROOT);
        try {
            if (u.startsWith("P") && u.endsWith("S") && !u.contains("T")) {
                return Math.max(60_000L, Long.parseLong(u.substring(1, u.length() - 1)) * 1000L);
            }
            return java.time.Duration.parse(u.startsWith("P") && !u.contains("T") && u.endsWith("S")
                    ? ("PT" + u.substring(1)) : u).toMillis();
        } catch (Exception ignored) {
            return 3_600_000L;
        }
    }

    private static long parseLongSafe(String s) {
        if (TextUtils.isEmpty(s)) return -1L;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static String urlEnc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    private static String urlEncPath(String s) {
        return urlEnc(s).replace("+", "%20");
    }

    private static String normEmailKey(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static void closeQuietly(ServerSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void postAuthError(AuthCallback cb, String msg, boolean needsGcpSetup) {
        if (cb != null) {
            MAIN_HANDLER.post(() -> cb.onError(msg, needsGcpSetup));
        }
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
