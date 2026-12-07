package com.neuron.ai.core.agent

import kotlinx.serialization.Serializable

@Serializable
data class SwarmWorkerState(
    val workerId: String,
    val role: String,
    val instruction: String = "",
    /** running | done | failed */
    val status: String = "running",
    val summary: String = "",
    val elapsedMs: Long = 0L
)

@Serializable
data class SwarmProgressPayload(
    val teamId: String,
    val objective: String,
    val workers: List<SwarmWorkerState>
)
