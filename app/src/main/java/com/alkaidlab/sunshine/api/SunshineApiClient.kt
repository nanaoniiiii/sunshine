package com.alkaidlab.sunshine.api

import com.alkaidlab.sunshine.i18n.tr

import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object SunshineApiClient {
    private const val BASE_URL = "http://127.0.0.1:47990"

    internal val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // This is the app's own loopback control plane, never an Internet request.
            .proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host != "127.0.0.1") throw java.io.IOException(tr("管理接口只允许本机访问", "The management API is available only on this device."))
                val authorization = LocalApiAccess.authorization(request.url.port)
                    ?: throw java.io.IOException(tr("本机管理服务尚未就绪", "The local management service is not ready."))
                chain.proceed(request.newBuilder().header("Authorization", authorization).build())
            }
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            })
            .build()
    }

    val service: SunshineApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(SunshineApiService::class.java)
    }
}
