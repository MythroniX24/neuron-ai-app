package com.neuron.ai.data.agent

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether any Neuron-AI activity is currently visible in the foreground.
 * Used to promote active agent runs cleanly and post AI-crafted completion
 * notifications when a task finishes while the app is minimized.
 */
object AppLifecycleTracker : Application.ActivityLifecycleCallbacks {

    private val startedCount = AtomicInteger(0)
    private val _isInForeground = MutableStateFlow(true)
    val isInForeground: StateFlow<Boolean> = _isInForeground.asStateFlow()

    fun install(application: Application) {
        application.registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        if (startedCount.incrementAndGet() > 0) {
            _isInForeground.value = true
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (startedCount.decrementAndGet().coerceAtLeast(0) == 0) {
            _isInForeground.value = false
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
