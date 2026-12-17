package com.fongmi.android.tv.api.loader;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.chaquo.Loader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class PyLoader {

    private final ConcurrentHashMap<String, Spider> spiders;
    private final Loader loader;
    private volatile String recent;

    public PyLoader() {
        spiders = new ConcurrentHashMap<>();
        loader = new Loader();
    }

    public void clear() {
        spiders.values().forEach(Spider::destroy);
        spiders.clear();
        recent = null;
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    /** Same contract as JsLoader: failures are logged, released, and not cached. */
    public Spider getSpider(String key, String api, String ext) {
        Spider cached = spiders.get(key);
        if (cached != null) return cached;
        synchronized (spiders) {
            cached = spiders.get(key);
            if (cached != null) return cached;
            Spider created = createSpider(key, api, ext);
            if (!(created instanceof SpiderNull)) spiders.put(key, created);
            return created;
        }
    }

    private Spider createSpider(String key, String api, String ext) {
        Spider spider = null;
        try {
            spider = loader.spider(api);
            spider.siteKey = key;
            spider.init(App.get(), normalizeExt(ext));
            return spider;
        } catch (Throwable e) {
            e.printStackTrace();
            if (spider != null) try {
                spider.destroy();
            } catch (Throwable ignored) {
            }
            return new SpiderNull();
        }
    }

    private String normalizeExt(String ext) {
        String value = TextUtils.isEmpty(ext) ? "" : ext.trim();
        // Many live Python spiders treat ext as an option object and call .get().
        // TV-style configs commonly express an empty extension as [], which would
        // otherwise deserialize to a list and crash those spiders during init.
        return "[]".equals(value) ? "{}" : ext;
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        if (recent == null) return null;
        Spider spider = spiders.get(recent);
        return spider != null ? spider.proxy(params) : null;
    }
}
