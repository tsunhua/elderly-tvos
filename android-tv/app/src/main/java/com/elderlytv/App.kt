package com.elderlytv

import android.app.Application
import com.elderlytv.data.BiliApi
import com.elderlytv.data.ConfigStore
import com.elderlytv.server.RemoteServer
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class App : Application() {

    lateinit var httpClient: OkHttpClient
        private set
    lateinit var configStore: ConfigStore
        private set
    lateinit var biliApi: BiliApi
        private set
    lateinit var remoteServer: RemoteServer
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        httpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        configStore = ConfigStore(this, httpClient)
        biliApi = BiliApi()
        remoteServer = RemoteServer(this, configStore, biliApi)
        remoteServer.start()
    }

    override fun onTerminate() {
        remoteServer.stop()
        super.onTerminate()
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
