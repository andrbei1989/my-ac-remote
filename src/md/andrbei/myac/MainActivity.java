package md.andrbei.myac;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.hardware.ConsumerIrManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final String PAGE = "file:///android_asset/index.html";
    private WebView web;
    private Store store;
    private Engine engine;
    // Все обращения к блоку идут по очереди
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(this);
        engine = new Engine(new Phone(), Cloud.BASE);
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setSaveFormData(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return true; // наружу страница не ходит
            }
        });
        web.addJavascriptInterface(new Bridge(), "Phone");
        setContentView(web);
        web.loadUrl(PAGE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        web.evaluateJavascript("window.wake&&wake(true)", null);
    }

    @Override
    protected void onPause() {
        web.evaluateJavascript("window.wake&&wake(false)", null);
        web.onPause();
        // Освобождаем блок для других телефонов
        worker.execute(() -> engine.close());
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        web.destroy();
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        web.evaluateJavascript("window.back?back():false", r -> {
            if (!"true".equals(r)) moveTaskToBack(true);
        });
    }

    private final class Bridge {
        @JavascriptInterface
        public void call(int id, String action, String json) {
            if (worker.isShutdown()) return;
            worker.execute(() -> {
                JSONObject out = new JSONObject();
                try {
                    try {
                        out.put("data", run(action, new JSONObject(json)));
                    } catch (Cloud.CloudError e) {
                        out.put("error", e.code == 1307 ? "offline" : "cloud").put("code", e.code).put("text", e.getMessage());
                    } catch (IOException e) {
                        out.put("error", "net").put("text", String.valueOf(e.getMessage()));
                    } catch (RuntimeException e) {
                        out.put("error", "bad").put("text", e.toString());
                    }
                } catch (JSONException e) {
                    return;
                }
                String js = "reply(" + id + "," + JSONObject.quote(out.toString()) + ")";
                runOnUiThread(() -> {
                    if (!isDestroyed()) web.evaluateJavascript(js, null);
                });
            });
        }
    }

    private Object run(String action, JSONObject a) throws IOException, JSONException {
        switch (action) {
            case "start":
                return new JSONObject().put("ready", engine.ready()).put("ir", ir() != null)
                        .put("ui", new JSONObject(store.get("ui", "{}")));
            case "ui":
                store.put("ui", a.toString());
                store.put("beep", a.optBoolean("beep") ? "1" : "0");
                return true;
            case "login":
                return engine.login(a.getString("account").trim(), a.getString("password"));
            case "choose":
                engine.choose(a.getString("id"), a.getString("name"));
                return true;
            case "poll":
                return engine.poll();
            case "set":
                return engine.set(a);
            case "display":
                ConsumerIrManager m = ir();
                if (m == null) throw new IOException("нет ИК-порта");
                m.transmit(38000, Ir.pattern(a.optInt("way", 1)));
                return true;
            case "logout":
                engine.logout();
                store.clear();
                return true;
            default:
                throw new IllegalArgumentException(action);
        }
    }

    private ConsumerIrManager ir() {
        ConsumerIrManager m = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
        return m != null && m.hasIrEmitter() ? m : null;
    }

    private Network wifiNetwork() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return n;
        }
        return null;
    }

    private final class Phone implements Engine.Env {
        public boolean wifi() {
            return wifiNetwork() != null;
        }

        public Lan.Binder binder() {
            Network n = wifiNetwork();
            return new Lan.Binder() {
                public void bind(Socket s) throws IOException {
                    if (n != null) n.bindSocket(s);
                }

                public void bind(DatagramSocket s) throws IOException {
                    if (n != null) n.bindSocket(s);
                }
            };
        }

        public JSONObject secret() {
            return store.secret();
        }

        public void saveSecret(JSONObject o) throws IOException {
            store.saveSecret(o);
        }

        public String get(String k, String def) {
            return store.get(k, def);
        }

        public void put(String k, String v) {
            store.put(k, v);
        }
    }
}
