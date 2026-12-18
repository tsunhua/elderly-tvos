package com.elderlytv

import android.app.Application
import com.elderlytv.data.BiliApi
import com.elderlytv.data.ConfigStore
import com.elderlytv.data.DduanApi
import com.elderlytv.data.TlsCompat
import com.elderlytv.server.RemoteBus
import com.elderlytv.server.RemoteEvent
import com.elderlytv.server.RemoteServer
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class App : Application() {

    lateinit var httpClient: OkHttpClient
        private set
    lateinit var configStore: ConfigStore
        private set
    lateinit var biliApi: BiliApi
        private set
    lateinit var dduanApi: DduanApi
        private set
    lateinit var remoteServer: RemoteServer
        private set

    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    override fun onCreate() {
        super.onCreate()
        instance = this

        httpClient = TlsCompat.apply(
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
        ).build()

        configStore = ConfigStore(this, httpClient)
        biliApi = BiliApi()
        dduanApi = DduanApi(configStore)
        remoteServer = RemoteServer(this, configStore, biliApi)
        remoteServer.start()

        // Periodic auto-refresh of live channels (on boot if stale, then every 12 hours)
        scheduler.scheduleWithFixedDelay({
            try {
                if (configStore.isRefreshStale()) {
                    configStore.refreshRemoteChannels()
                    RemoteBus.post(RemoteEvent.ConfigUpdated)
                }
            } catch (_: Exception) {
            }
        }, 3, 60 * 60 * 12, TimeUnit.SECONDS)

        // Periodic backup-domain health check for DduanYs (on boot, then every 6 hours)
        scheduler.scheduleWithFixedDelay({
            try {
                if (dduanApi.isDomainCheckStale()) {
                    dduanApi.refreshDomains()
                    RemoteBus.post(RemoteEvent.ConfigUpdated)
                }
            } catch (_: Exception) {
            }
        }, 2, 60 * 60 * 6, TimeUnit.SECONDS)
    }

    override fun onTerminate() {
        scheduler.shutdownNow()
        remoteServer.stop()
        super.onTerminate()
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
