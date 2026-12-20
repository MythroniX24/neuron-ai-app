package com.neuron.ai.data.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.neuron.ai.NeuronApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles inline pairing code submissions and cancel taps from [AdbPairingNotifier].
 */
class AdbPairingReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val manager = (context.applicationContext as? NeuronApplication)?.container?.deviceControlManager
            ?: return

        when (intent.action) {
            AdbPairingNotifier.ACTION_CANCEL -> {
                manager.stopPairingPrompt()
            }
            AdbPairingNotifier.ACTION_SUBMIT_CODE -> {
                val input = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(AdbPairingNotifier.KEY_PAIRING_CODE)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (input.isEmpty()) {
                    manager.refreshPairingPrompt("Please enter the 6-digit pairing code.")
                    return
                }
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        manager.pairFromNotificationInput(input)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
