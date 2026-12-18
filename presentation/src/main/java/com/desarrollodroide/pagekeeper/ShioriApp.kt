package com.desarrollodroide.pagekeeper

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.StrictMode
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.desarrollodroide.data.di.dataModule
import com.desarrollodroide.data.di.databaseModule
import com.desarrollodroide.data.helpers.CrashHandler
import com.desarrollodroide.network.di.networkingModule
import com.desarrollodroide.pagekeeper.di.appModule
import com.desarrollodroide.pagekeeper.di.presenterModule
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class ShioriApplication : Application(), SingletonImageLoader.Factory {

    // Resolved lazily on first image load instead of eagerly constructing OkHttp and DiskCache
    // on the main thread during Application.onCreate().
    private val imageLoader: ImageLoader by inject()

    override fun onCreate() {
        super.onCreate()
        setStrictModePolicy()

        startKoin {
            androidContext(this@ShioriApplication)
            modules(
                listOf(
                    networkingModule(),
                    appModule(),
                    presenterModule(),
                    dataModule(),
                    databaseModule()
                )
            )
        }

        val crashHandler: CrashHandler by inject()
        crashHandler.initialize()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoader

    private fun isDebuggable(): Boolean =
        0 != applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE

    private fun setStrictModePolicy() {
        if (isDebuggable()) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build(),
            )
        }
    }
}

