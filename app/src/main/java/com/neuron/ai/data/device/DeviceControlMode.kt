package com.neuron.ai.data.device

enum class DeviceControlMode(val id: String, val label: String) {
    ADB("adb", "ADB"),
    SHIZUKU("shizuku", "Shizuku"),
    ROOT("root", "Root");

    companion object {
        fun fromId(raw: String?): DeviceControlMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: ADB
    }
}
