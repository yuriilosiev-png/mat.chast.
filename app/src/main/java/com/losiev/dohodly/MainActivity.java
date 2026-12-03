package com.losiev.dohodly;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.webkit.WebViewAssetLoader;

import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dohodly — оболочка над WebView. Приложение работает офлайн, интернет нужен только для рекламы:
 *  - index.html лежит внутри APK и отдаётся через WebViewAssetLoader (https://appassets.androidplatform.net/assets/…);
 *  - любая навигация внутри WebView наружу блокируется, ссылки открывает мост openUrl;
 *  - реклама AdMob: баннер внизу + редкая полноэкранная; окно согласия (UMP) для ЕС/UK/Швейцарии;
 *  - данные лежат в localStorage WebView (память телефона) и попадают в автокопию Android;
 *  - мост MatChastNative: сохранение резервной копии в файл и цвет системных панелей.
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final String START_URL = "https://" + HOST + "/assets/index.html";
    private static final int REQ_PICK = 1;
    private static final int REQ_SAVE = 2;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private String pendingText;

    // --- реклама ---
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean adsStarted = new AtomicBoolean(false);
    private FrameLayout adBox;
    private AdView banner;
    private InterstitialAd interstitial;
    private ConsentInformation consent;
    private int incomeCount = 0;
    private long lastInterstitial = 0;
    private static final int INTER_EVERY = 4;                 // каждая 4-я записанная сумма
    private static final long INTER_COOLDOWN_MS = 5 * 60 * 1000L;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web = new WebView(this);
        web.setBackgroundColor(0xFF050B24);

        // Корень: WebView сверху, баннер снизу. Рамка баннера скрыта, пока реклама не загрузилась.
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF050B24);
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        adBox = new FrameLayout(this);
        adBox.setVisibility(View.GONE);
        root.addView(adBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        setupInsets(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // внутри приложения открывается только наш адрес, всё остальное блокируется
                Uri u = request.getUrl();
                return !(HOST.equals(u.getHost()) && "https".equals(u.getScheme()));
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), REQ_PICK);
                } catch (Exception e) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                    return false;
                }
                return true;
            }
        });

        web.addJavascriptInterface(new Bridge(), "MatChastNative");
        initAds();

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START_URL);
    }

    private class Bridge {
        /** Сохранить текстовый файл (резервная копия): открывается системный выбор места сохранения. */
        @JavascriptInterface
        public void saveFile(final String name, final String text) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        pendingText = text;
                        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("application/json");
                        i.putExtra(Intent.EXTRA_TITLE, name);
                        startActivityForResult(i, REQ_SAVE);
                    } catch (Exception e) {
                        pendingText = null;
                        Toast.makeText(MainActivity.this, "Не удалось открыть выбор файла", Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        /** Цвет системных панелей. Фон у нас тёмный, поэтому значки панелей всегда светлые. */
        @JavascriptInterface
        public void setBars(final String top, final String bottom) {
            // оставлено для совместимости: панели рисуются под тёмный фон приложения
        }

        /** Вызывается после каждой записанной суммы: иногда показываем полноэкранную рекламу. */
        @JavascriptInterface
        public void onIncomeSaved() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    incomeCount++;
                    long now = System.currentTimeMillis();
                    if (interstitial != null && incomeCount % INTER_EVERY == 0 && now - lastInterstitial > INTER_COOLDOWN_MS) {
                        lastInterstitial = now;
                        final InterstitialAd ad = interstitial;
                        interstitial = null;
                        ad.setFullScreenContentCallback(new FullScreenContentCallback() {
                            @Override
                            public void onAdDismissedFullScreenContent() {
                                loadInterstitial();
                            }

                            @Override
                            public void onAdFailedToShowFullScreenContent(com.google.android.gms.ads.AdError e) {
                                loadInterstitial();
                            }
                        });
                        ad.show(MainActivity.this);
                    }
                }
            });
        }

        /** Нужно ли показывать в настройках пункт «Настройки рекламы и согласия» (требование UMP). */
        @JavascriptInterface
        public boolean privacyOptionsRequired() {
            return consent != null && consent.getPrivacyOptionsRequirementStatus()
                    == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED;
        }

        @JavascriptInterface
        public void showPrivacyOptions() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        UserMessagingPlatform.showPrivacyOptionsForm(MainActivity.this, new com.google.android.ump.ConsentForm.OnConsentFormDismissedListener() {
                            @Override
                            public void onConsentFormDismissed(com.google.android.ump.FormError error) {
                                if (consent != null && consent.canRequestAds()) startAds();
                            }
                        });
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        /** Открыть https-ссылку (политика конфиденциальности) во внешнем браузере. */
        @JavascriptInterface
        public void openUrl(final String url) {
            if (url == null || !url.startsWith("https://")) return;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public String privacyUrl() {
            return BuildConfig.PRIVACY_URL;
        }
    }

    // ---------------- системные панели ----------------
    @SuppressWarnings("deprecation")
    private void setupInsets(final View root) {
        getWindow().setStatusBarColor(0xFF050B24);
        getWindow().setNavigationBarColor(0xFF050B24);
        androidx.core.view.WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), root);
        c.setAppearanceLightStatusBars(false);
        c.setAppearanceLightNavigationBars(false);
        // С API 35 приложение рисуется под системными панелями всегда; на 30–34 включаем то же самое,
        // на старых версиях система сама отступает от панелей и сжимает окно под клавиатуру.
        if (Build.VERSION.SDK_INT >= 30) {
            WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
            ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
                Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                return WindowInsetsCompat.CONSUMED;
            });
        }
    }

    // ---------------- реклама ----------------
    private void initAds() {
        try {
            consent = UserMessagingPlatform.getConsentInformation(this);
            ConsentRequestParameters params = new ConsentRequestParameters.Builder().build();
            consent.requestConsentInfoUpdate(this, params,
                    () -> UserMessagingPlatform.loadAndShowConsentFormIfRequired(this, formError -> {
                        if (consent.canRequestAds()) startAds();
                    }),
                    requestError -> {
                        if (consent.canRequestAds()) startAds();
                    });
            // согласие, полученное в прошлых запусках, позволяет начать сразу
            if (consent.canRequestAds()) startAds();
        } catch (Throwable ignored) {
            // реклама не должна ронять приложение
        }
    }

    private void startAds() {
        if (!adsStarted.compareAndSet(false, true)) return;
        try {
            MobileAds.initialize(this, status -> { });
            ui.post(new Runnable() {
                @Override
                public void run() {
                    loadBanner();
                    loadInterstitial();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private AdSize adaptiveSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int widthDp = (int) (dm.widthPixels / dm.density);
        return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this, widthDp);
    }

    private void loadBanner() {
        try {
            if (banner != null) {
                adBox.removeView(banner);
                banner.destroy();
            }
            banner = new AdView(this);
            banner.setAdUnitId(BuildConfig.BANNER_ID);
            banner.setAdSize(adaptiveSize());
            banner.setAdListener(new AdListener() {
                @Override
                public void onAdLoaded() {
                    adBox.setVisibility(View.VISIBLE);
                }

                @Override
                public void onAdFailedToLoad(LoadAdError e) {
                    adBox.setVisibility(View.GONE);
                    // нет сети или нет показов: пробуем снова через минуту
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) loadBanner();
                        }
                    }, 60000);
                }
            });
            adBox.addView(banner);
            banner.loadAd(new AdRequest.Builder().build());
        } catch (Throwable ignored) {
        }
    }

    private void loadInterstitial() {
        try {
            InterstitialAd.load(this, BuildConfig.INTER_ID, new AdRequest.Builder().build(), new InterstitialAdLoadCallback() {
                @Override
                public void onAdLoaded(InterstitialAd ad) {
                    interstitial = ad;
                }

                @Override
                public void onAdFailedToLoad(LoadAdError e) {
                    interstitial = null;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK) {
            // колбэк нужно вызвать всегда, даже при отмене, иначе поле выбора файла зависнет
            if (fileCallback != null) {
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                fileCallback = null;
            }
        } else if (requestCode == REQ_SAVE) {
            String text = pendingText;
            pendingText = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && text != null) {
                try (OutputStream os = getContentResolver().openOutputStream(data.getData(), "wt")) {
                    if (os == null) throw new java.io.IOException("no stream");
                    os.write(text.getBytes(StandardCharsets.UTF_8));
                    Toast.makeText(this, "Копия сохранена", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Не удалось сохранить файл", Toast.LENGTH_LONG).show();
                }
            }
        }
    }

    @Override
    protected void onPause() {
        if (banner != null) banner.pause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (banner != null) banner.resume();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    protected void onDestroy() {
        if (banner != null) banner.destroy();
        if (web != null) {
            web.removeJavascriptInterface("MatChastNative");
            web.destroy();
        }
        super.onDestroy();
    }
}
