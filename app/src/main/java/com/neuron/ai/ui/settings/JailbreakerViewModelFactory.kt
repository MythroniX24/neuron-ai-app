package com.neuron.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.neuron.ai.di.AppContainer

class JailbreakerViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(JailbreakerViewModel::class.java)) {
            "Unknown ViewModel: $modelClass"
        }
        return JailbreakerViewModel(
            settings = container.settingsRepository,
            jailbreakService = container.jailbreakService,
            dispatchers = container.dispatchers
        ) as T
    }
}
