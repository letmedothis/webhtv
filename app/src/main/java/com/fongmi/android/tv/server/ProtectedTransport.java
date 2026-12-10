package com.fongmi.android.tv.server;

import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/** TLS with platform certificate and hostname validation for sensitive device requests. */
public final class ProtectedTransport {

    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    private ProtectedTransport() {}

    public static OkHttpClient client(long timeoutMs) {
        return CLIENT.newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
    }

    public static boolean isHttps(String value) {
        if (value == null) return false;
        HttpUrl url = HttpUrl.parse(value);
        return url != null && url.isHttps() && url.username().isEmpty() && url.password().isEmpty();
    }
}
