package com.neuron.ai.ui.study

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.study.Flashcard
import com.neuron.ai.core.study.FlashcardDeck
import com.neuron.ai.core.study.ReviewRating
import com.neuron.ai.core.study.SpacedRepetition
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.EmptyState
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudyDecksScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val repo = container.flashcardRepository
    val decks by repo.decks.collectAsStateWithLifecycle(initialValue = emptyList())

    var activeDeck by remember { mutableStateOf<FlashcardDeck?>(null) }
    var sessionCards by remember { mutableStateOf<List<Flashcard>>(emptyList()) }
    var cardIndex by remember { mutableIntStateOf(0) }
    var flipped by remember { mutableStateOf(false) }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = activeDeck?.title ?: "Study Flashcards",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (activeDeck != null) {
                                activeDeck = null
                                sessionCards = emptyList()
                            } else {
                                onBack()
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        }
    ) { padding ->
        val studyingDeck = activeDeck
        if (studyingDeck != null) {
            val currentCard = sessionCards.getOrNull(cardIndex)
            if (currentCard == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(Spacing.xl)
                        .screenContentEntrance(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    EmptyState(
                        title = "Session Complete",
                        description = "All selected cards have been reviewed using SM-2 intervals."
                    )
                    Spacer(Modifier.height(Spacing.md))
                    FilledTonalButton(onClick = {
                        activeDeck = null
                        sessionCards = emptyList()
                    }) {
                        Text("Back to Decks")
                    }
                }
            } else {
                val rotation by animateFloatAsState(
                    targetValue = if (flipped) 180f else 0f,
                    animationSpec = tween(280),
                    label = "studyFlip"
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(Spacing.lg)
                        .screenContentEntrance(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.lg)
                ) {
                    Text(
                        text = "Card ${cardIndex + 1} of ${sessionCards.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .graphicsLayer {
                                rotationY = rotation
                                cameraDistance = 12f * density
                            }
                            .clip(RoundedCornerShape(Radius.lg))
                            .clickable { flipped = !flipped },
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(Spacing.xl)
                                .graphicsLayer {
                                    if (rotation > 90f) rotationY = 180f
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(Spacing.md)
                            ) {
                                Text(
                                    text = if (rotation > 90f) "ANSWER" else "TAP TO REVEAL",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = if (rotation > 90f) currentCard.back else currentCard.front,
                                    style = MaterialTheme.typography.headlineSmall,
                                    textAlign = TextAlign.Center
                                )
                                if (rotation <= 90f && !currentCard.hint.isNullOrBlank()) {
                                    Text(
                                        text = "Hint: ${currentCard.hint}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ReviewRating.entries.forEach { rating ->
                            val preview = SpacedRepetition.nextIntervalPreview(currentCard, rating)
                            val tint = when (rating) {
                                ReviewRating.AGAIN -> MaterialTheme.colorScheme.error
                                ReviewRating.HARD -> Color(0xFFF59E0B)
                                ReviewRating.GOOD -> Color(0xFF10B981)
                                ReviewRating.EASY -> Color(0xFF3B82F6)
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        repo.reviewCard(currentCard.id, rating)
                                        flipped = false
                                        cardIndex++
                                    }
                                },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = tint),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 4.dp)
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(rating.label, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    Text(preview, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        } else if (decks.isEmpty()) {
            EmptyState(
                title = "No Study Decks Yet",
                description = "Ask Neuron to turn any topic, PDF, or YouTube video into flashcards.",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(Spacing.xl)
                    .screenContentEntrance()
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .screenContentEntrance(),
                contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                items(decks, key = { it.id }) { deck ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Row(
                            modifier = Modifier.padding(Spacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(Color(0xFF8B5CF6).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.School, contentDescription = null, tint = Color(0xFF8B5CF6))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(deck.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                                Text(
                                    text = "${deck.cardCount} cards · ${deck.dueCount} due",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (deck.dueCount > 0) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    scope.launch {
                                        val all = repo.getCards(deck.id)
                                        val due = all.filter { it.isDue() }.ifEmpty { all }
                                        sessionCards = due
                                        cardIndex = 0
                                        flipped = false
                                        activeDeck = deck
                                    }
                                }
                            ) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Study")
                            }
                            IconButton(onClick = { scope.launch { repo.deleteDeck(deck.id) } }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete deck")
                            }
                        }
                    }
                }
            }
        }
    }
}
