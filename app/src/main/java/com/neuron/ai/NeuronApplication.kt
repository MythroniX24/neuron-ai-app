package com.neuron.ai

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.neuron.ai.core.error.CrashRecorder
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronImageLoader

/**
 * Application entry point. Owns the dependency container so every layer
 * receives the same instances for the lifetime of the process.
 */
class NeuronApplication : Application(), ImageLoaderFactory {

    @Volatile
    private var containerInitialized = false
    val container: AppContainer by lazy {
        AppContainer(this).also { containerInitialized = true }
    }

    override fun newImageLoader(): ImageLoader {
        val baseClient = if (containerInitialized) container.sharedOkHttpClient else null
        return NeuronImageLoader.get(this, baseClient)
    }

    override fun onCreate() {
        super.onCreate()
        com.neuron.ai.data.agent.AppLifecycleTracker.install(this)
        // Crash capture comes FIRST: every line after it can die and still
        // leave behind the reason (see CrashRecorder).
        CrashRecorder.install(this)
        // Arm native crash handler and initialize PDFBox resource tables off
        // the main thread so cold launch renders Frame 1 without blocking on I/O.
        Thread({
            CrashRecorder.armNativeHandler(this)
            runCatching {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
            }
        }, "neuron-startup-bg").apply {
            isDaemon = true
            start()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        NeuronImageLoader.trimMemory(this, level)
        if (containerInitialized) {
            container.trimMemory(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        NeuronImageLoader.trimMemory(this, ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        if (containerInitialized) {
            container.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        }
    }
}
