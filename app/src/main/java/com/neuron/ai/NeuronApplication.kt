package com.neuron.ai

import android.app.Application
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

    val container: AppContainer by lazy { AppContainer(this) }

    override fun newImageLoader(): ImageLoader {
        return NeuronImageLoader.get(this)
    }

    override fun onCreate() {
        super.onCreate()
        runCatching {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
        }
        com.neuron.ai.data.agent.AppLifecycleTracker.install(this)
        // Crash capture comes FIRST: every line after it can die and still
        // leave behind the reason (see CrashRecorder).
        CrashRecorder.install(this)
        // The native signal handler needs libneuron_llama, and loading that
        // library is not instant — arm it off the main thread instead of
        // stalling startup. Nothing native runs before a model load, which is
        // always seconds later.
        Thread({ CrashRecorder.armNativeHandler(this) }, "neuron-crash-arm").apply {
            isDaemon = true
            start()
        }
    }
}
