package com.neuron.ai.ui.study

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.neuron.ai.core.study.QuizSpec
import kotlinx.coroutines.delay
import java.util.Locale

/** Optional CompositionLocal to persist quiz attempts into Room from chat messages. */
val LocalQuizSaveResult = compositionLocalOf<(QuizSpec, Double) -> Unit> { { _, _ -> } }

/** Optional CompositionLocal to jump to full Quiz Arena screen from chat cards. */
val LocalOpenQuizArena = compositionLocalOf<() -> Unit> { {} }

/**
 * Interactive Quiz & Mock Test card (#14) rendered inside chat and inside
 * [QuizArenaScreen]. Supports timed mock mode, negative marking, instant or
 * submit-time feedback, rationale explanation, and retry.
 */
@Composable
fun InteractiveQuizCard(
    spec: QuizSpec,
    modifier: Modifier = Modifier,
    onAttemptCompleted: (QuizSpec, Double) -> Unit = LocalQuizSaveResult.current,
    onOpenArena: (() -> Unit)? = LocalOpenQuizArena.current
) {
    val total = spec.questions.size
    if (total == 0) return

    var currentIndex by remember(spec) { mutableIntStateOf(0) }
    val selectedAnswers = remember(spec) { mutableStateMapOf<Int, Int>() }
    var submitted by remember(spec) { mutableStateOf(false) }
    var instantCheck by remember(spec) { mutableStateOf(false) }
    var timerEnabled by remember(spec) { mutableStateOf(false) }
    var negativeMarkingOn by remember(spec) { mutableStateOf(spec.negativeMarking > 0.0) }
    var secondsLeft by remember(spec, timerEnabled) {
        mutableIntStateOf(spec.timeLimitMinutes * 60)
    }

    fun finishQuiz() {
        if (submitted) return
        submitted = true
        timerEnabled = false
        val summary = spec.scoreAttempt(selectedAnswers, negativeMarkingOn)
        onAttemptCompleted(spec, summary.percentage)
    }

    LaunchedEffect(timerEnabled, submitted, spec) {
        while (timerEnabled && !submitted && secondsLeft > 0) {
            delay(1000)
            secondsLeft -= 1
        }
        if (timerEnabled && !submitted && secondsLeft <= 0) {
            finishQuiz()
        }
    }

    val currentQ = spec.questions[currentIndex.coerceIn(0, total - 1)]
    val picked = selectedAnswers[currentIndex]
    val showAnswerForCurrent = submitted || (instantCheck && picked != null)
    val summary = if (submitted) spec.scoreAttempt(selectedAnswers, negativeMarkingOn) else null

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        tonalElevation = 1.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Outlined.Quiz,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(19.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = spec.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${spec.topic} · $total Qs" +
                            if (spec.negativeMarking > 0.0 && negativeMarkingOn) " · -${spec.negativeMarking}" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Timer pill
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = if (timerEnabled && secondsLeft <= 30)
                        MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .clickable(enabled = !submitted) { timerEnabled = !timerEnabled }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Timer,
                            contentDescription = "Toggle timer",
                            tint = if (timerEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        val mins = secondsLeft / 60
                        val secs = secondsLeft % 60
                        Text(
                            text = if (timerEnabled) String.format(Locale.US, "%02d:%02d", mins, secs) else "${spec.timeLimitMinutes}m",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
            }

            // Progress bar + quick mode chips
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (selectedAnswers.size.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
            )

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = instantCheck,
                    onClick = { if (!submitted) instantCheck = !instantCheck },
                    label = { Text("Instant Check", style = MaterialTheme.typography.labelSmall) }
                )
                if (spec.negativeMarking > 0.0) {
                    FilterChip(
                        selected = negativeMarkingOn,
                        onClick = { if (!submitted) negativeMarkingOn = !negativeMarkingOn },
                        label = { Text("-${spec.negativeMarking} Penalty", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            if (summary != null) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.EmojiEvents,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = String.format(Locale.US, "Score: %.0f%% (%.2f / %d)", summary.percentage, summary.scorePoints, summary.totalQuestions),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "${summary.correctCount} correct · ${summary.wrongCount} wrong · ${summary.skippedCount} skipped",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Question counter + prompt
            Text(
                text = "Question ${currentIndex + 1} of $total",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = currentQ.prompt,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )

            Spacer(Modifier.height(10.dp))

            // Options
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                currentQ.options.forEachIndexed { idx, optText ->
                    val isSelected = picked == idx
                    val isCorrect = idx == currentQ.correctIndex
                    val borderColor = when {
                        showAnswerForCurrent && isCorrect -> Color(0xFF10B981)
                        showAnswerForCurrent && isSelected && !isCorrect -> MaterialTheme.colorScheme.error
                        isSelected -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                    }
                    val bgColor = when {
                        showAnswerForCurrent && isCorrect -> Color(0xFF10B981).copy(alpha = 0.12f)
                        showAnswerForCurrent && isSelected && !isCorrect -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                        isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    }
                    val letter = ('A' + idx).toString()

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = bgColor,
                        border = BorderStroke(1.dp, borderColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !submitted && !(instantCheck && picked != null)) {
                                selectedAnswers[currentIndex] = idx
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(borderColor.copy(alpha = 0.2f))
                            ) {
                                Text(
                                    text = letter,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                            Text(
                                text = optText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            if (showAnswerForCurrent && isCorrect) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = "Correct",
                                    tint = Color(0xFF10B981),
                                    modifier = Modifier.size(18.dp)
                                )
                            } else if (showAnswerForCurrent && isSelected && !isCorrect) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Incorrect",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (showAnswerForCurrent && currentQ.explanation.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = currentQ.explanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Navigation & submit bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = { if (currentIndex > 0) currentIndex-- },
                    enabled = currentIndex > 0
                ) {
                    Text("Prev")
                }
                if (currentIndex < total - 1) {
                    FilledTonalButton(onClick = { currentIndex++ }) {
                        Text("Next")
                    }
                } else if (!submitted) {
                    Button(
                        onClick = { finishQuiz() },
                        enabled = selectedAnswers.isNotEmpty()
                    ) {
                        Text("Submit Quiz")
                    }
                } else {
                    OutlinedButton(onClick = {
                        selectedAnswers.clear()
                        submitted = false
                        currentIndex = 0
                        secondsLeft = spec.timeLimitMinutes * 60
                    }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Retry")
                    }
                }
                Spacer(Modifier.weight(1f))
                if (onOpenArena != null) {
                    TextButton(onClick = onOpenArena) {
                        Text("Arena")
                    }
                }
            }
        }
    }
}
