package com.github.catvod.crawler;


import android.util.Log;

import com.github.tvbox.osc.base.App;

import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.AppExecutors;

import com.github.tvbox.osc.util.js.JsSpider;
import com.lzy.okgo.OkGo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

import dalvik.system.DexClassLoader;
import okhttp3.Response;

public class JsLoader {
    private static final ConcurrentHashMap<String, Spider> spiders = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Class<?>> classes = new ConcurrentHashMap<>();
    private static final ExecutorService CLOSE_QUEUE = AppExecutors.newSingle("spider-runtime-close");
    private static boolean suspended;
    private static String retainedSpiderKey = "";
    //当前的Js爬虫key
    private volatile String recentKey = "";

    public static synchronized void destroy() {
        retireExcept("");
        classes.clear();
    }

    public static synchronized void resume() {
        suspended = false;
        retainedSpiderKey = "";
    }
    public void clear() {
        destroy();
    }

    public static void stopAll() {
        for (Spider spider : spiders.values()) {
            try {
                spider.cancelByTag();
            } catch (RuntimeException error) {
                LOG.e(error);
            }
        }
    }

    /** Keeps the active source alive; all other QuickJS runtimes are closed exactly once. */
    public static synchronized void suspendExcept(String retainedKey) {
        suspended = true;
        retainedSpiderKey = retainedKey == null ? "" : retainedKey;
        retireExcept(retainedSpiderKey);
    }

    /** Caller holds the class lock also used by getSpider, so retired work cannot recreate a runtime. */
    private static void retireExcept(String retainedKey) {
        List<Spider> retired = new ArrayList<>();
        for (Map.Entry<String, Spider> entry : spiders.entrySet()) {
            if (entry.getKey().equals(retainedKey)) continue;
            Spider spider = entry.getValue();
            if (spiders.remove(entry.getKey(), spider)) {
                try {
                    spider.cancelByTag();
                } catch (RuntimeException error) {
                    LOG.e(error);
                }
                retired.add(spider);
            }
        }
        if (retired.isEmpty()) return;
        try {
            CLOSE_QUEUE.execute(() -> {
                for (Spider spider : retired) {
                    try {
                        spider.destroy();
                    } catch (RuntimeException error) {
                        LOG.e(error);
                    }
                }
            });
        } catch (RuntimeException rejected) {
            for (Spider spider : retired) {
                try { spider.cancelByTag(); } catch (RuntimeException ignored) { }
            }
        }
    }

    public static int activeRuntimeCount() {
        return spiders.size();
    }

    private boolean loadClassLoader(String jar, String key) {
        boolean success = false;
        Class<?> classInit = null;
        try {
            File cacheDir = new File(App.getInstance().getCacheDir().getAbsolutePath() + "/catvod_jsapi");
            if (!cacheDir.exists())
                cacheDir.mkdirs();
            DexClassLoader classLoader = new DexClassLoader(jar, cacheDir.getAbsolutePath(), null, App.getInstance().getClassLoader());
            int count = 0;
            do {
                try {
                    classInit = classLoader.loadClass("com.github.catvod.js.Method");
                    if (classInit != null) {
                        Log.i("JSLoader", "echo-自定义jsapi代码加载成功!");
                        success = true;
                        break;
                    }
                    Thread.sleep(200);
                } catch (Throwable th) {
                    th.printStackTrace();
                }
                count++;
            } while (count < 5);

            if (success) {
                classes.put(key, classInit);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return success;
    }

    private Class<?> loadJarInternal(String jar, String md5, String key) {
        if (classes.containsKey(key)){
            Log.i("JSLoader", "echo-loadJarInternal cached");
            return classes.get(key);
        }
        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/csp/" + key + ".jar");
        if (!md5.isEmpty()) {
            if (cache.exists() && MD5.getFileMd5(cache).equalsIgnoreCase(md5)) {
                loadClassLoader(cache.getAbsolutePath(), key);
                return classes.get(key);
            }
        }else {
            if (cache.exists() && !FileUtils.isWeekAgo(cache)) {
                if(loadClassLoader(cache.getAbsolutePath(), key)){
                    return classes.get(key);
                }
            }
        }
        try (Response response = OkGo.<File>get(jar).execute()) {
            if (!response.isSuccessful() || response.body() == null) return null;
            try (InputStream is = response.body().byteStream();
                 OutputStream os = new FileOutputStream(cache)) {
                byte[] buffer = new byte[2048];
                int length;
                while ((length = is.read(buffer)) > 0) {
                    os.write(buffer, 0, length);
                }
            }
            loadClassLoader(cache.getAbsolutePath(), key);
            return classes.get(key);
        } catch (Throwable e) {
            LOG.e(e);
        }
        return null;
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        synchronized (JsLoader.class) {
            if (suspended && !key.equals(retainedSpiderKey)) return new SpiderNull();
            return getSpiderLocked(key, api, ext, jar);
        }
    }

    private Spider getSpiderLocked(String key, String api, String ext, String jar) {
        if (spiders.containsKey(key)){
            Log.i("JSLoader", "echo-getSpider cached");
            return spiders.get(key);
        }
        Class<?> classLoader = null;
        if (!jar.isEmpty()) {
            String[] urls = jar.split(";md5;");
            String jarUrl = urls[0];
            String jarKey = MD5.string2MD5(jarUrl);
            String jarMd5 = urls.length > 1 ? urls[1].trim() : "";
            classLoader = loadJarInternal(jarUrl, jarMd5, jarKey);
        }
        recentKey = key;
        try {
            Log.i("JSLoader", "echo-getSpider load");
            Spider sp = new JsSpider(key, api, classLoader);
            sp.init(App.getInstance(), ext);
            spiders.put(key, sp);
            return sp;
        } catch (Throwable th) {
            LOG.i("echo-getSpider-error "+th.getMessage());
        }
        return new SpiderNull();
    }

    public Object[] proxyInvoke(Map<String, String> params) {
        return proxyInvoke(params, null);
    }

    public Object[] proxyInvoke(Map<String, String> params, String explicitKey) {
        try {
            Spider proxyFun = null;
            if (explicitKey != null && explicitKey.length() > 0) {
                proxyFun = spiders.get(explicitKey);
            }
            if (proxyFun == null && recentKey != null) {
                proxyFun = spiders.get(recentKey);
            }
            if (proxyFun != null) {
                return proxyFun.proxyLocal(params);
            }
        } catch (Throwable th) {
            LOG.e(th);
        }
        return null;
    }
}
