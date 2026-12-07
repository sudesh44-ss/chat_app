package com.nexa.app.presentation.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.group.power.GroupMemberRestrictions
import com.nexa.app.core.group.power.GroupPoll
import com.nexa.app.core.group.power.GroupSlashCommand
import com.nexa.app.core.group.power.GroupTopic
import com.nexa.app.core.group.power.RestrictionDuration
import com.nexa.app.core.group.power.SpoilerTextParser
import com.nexa.app.core.group.power.TextSpoilerSegment
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import kotlin.math.roundToInt

/**
 * Horizontal Forum Topics strip shown at the top of a Group chat when `topicsEnabled` is true.
 */
@Composable
fun GroupTopicTabStrip(
    topics: List<GroupTopic>,
    activeTopicId: String,
    isAdmin: Boolean,
    onSelectTopic: (String) -> Unit,
    onCreateTopicClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val effectiveTopics = topics.ifEmpty { GroupTopic.defaultTopics() }

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(effectiveTopics, key = { it.topicId }) { topic ->
            val selected = topic.topicId == activeTopicId
            val bg = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
            } else if (isDark) {
                Color(0x881E293B)
            } else {
                Color(0xCCFFFFFF)
            }
            val border = if (selected) MaterialTheme.colorScheme.primary else Color(0x33888888)

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(bg)
                    .border(1.dp, border, RoundedCornerShape(18.dp))
                    .clickable { onSelectTopic(topic.topicId) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(topic.iconEmoji, fontSize = 12.sp)
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = topic.title,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else (if (isDark) Color.White else Color(0xFF0F172A)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (topic.unreadCount > 0 && !selected) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = topic.unreadCount.toString(),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDark) Color.Black else Color.White
                        )
                    }
                }
            }
        }

        if (isAdmin) {
            item {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0x2238BDF8))
                        .clickable(onClick = onCreateTopicClick)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "New Topic",
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Topic", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF38BDF8))
                }
            }
        }
    }
}

/**
 * Filter pill banner when viewing a specific group member's messages.
 */
@Composable
fun GroupMemberFilterBanner(
    memberName: String,
    matchCount: Int,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isDark) Color(0xCC1E293B) else Color(0xFFE0F2FE))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.FilterList,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "Messages by $memberName ($matchCount)",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isDark) Color.White else Color(0xFF0F172A),
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        TextButton(
            onClick = onClear,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.height(26.dp)
        ) {
            Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Compact Liquid Glass quick command palette triggered when typing `/`.
 */
@Composable
fun GroupSlashCommandMenu(
    commands: List<GroupSlashCommand>,
    onSelectCommand: (GroupSlashCommand) -> Unit,
    modifier: Modifier = Modifier
) {
    if (commands.isEmpty()) return
    val isDark = isSystemInDarkTheme()
    val textColor = if (isDark) Color.White else Color(0xFF0F172A)
    val subColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    NexaGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        surfaceColor = if (isDark) Color(0xEE141B29) else Color(0xF5FFFFFF),
        elevation = 4.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            commands.forEachIndexed { idx, cmd ->
                val icon = when (cmd) {
                    GroupSlashCommand.RULES -> Icons.Default.Gavel
                    GroupSlashCommand.POLL -> Icons.Default.Poll
                    GroupSlashCommand.EVENT -> Icons.Default.Event
                    GroupSlashCommand.PINNED -> Icons.Default.PushPin
                    GroupSlashCommand.NOTES -> Icons.Default.Tag
                    GroupSlashCommand.MUTE -> Icons.Default.NotificationsOff
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectCommand(cmd) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(cmd.command, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(cmd.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = textColor)
                        Text(cmd.subtitle, fontSize = 11.sp, color = subColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (idx < commands.lastIndex) {
                    HorizontalDivider(color = Color(0x1A888888))
                }
            }
        }
    }
}

/**
 * Spoiler-aware text renderer for `||hidden||` spans. Tap any spoiler segment to reveal/hide.
 */
@Composable
fun SpoilerAwareMessageText(
    rawText: String,
    textColor: Color,
    fontFamily: FontFamily,
    scale: Float,
    modifier: Modifier = Modifier
) {
    val segments = remember(rawText) { SpoilerTextParser.parse(rawText) }
    if (segments.size == 1 && segments[0] is TextSpoilerSegment.Plain) {
        Text(
            text = (segments[0] as TextSpoilerSegment.Plain).text,
            color = textColor,
            fontFamily = fontFamily,
            fontSize = (15f * scale).sp,
            lineHeight = (20f * scale).sp,
            modifier = modifier
        )
        return
    }

    var revealedIndices by remember(rawText) { mutableStateOf<Set<Int>>(emptySet()) }
    val shimmer = rememberInfiniteTransition(label = "spoiler_shimmer")
    val pulseAlpha by shimmer.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "spoiler_alpha"
    )

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (segment in segments) {
            when (segment) {
                is TextSpoilerSegment.Plain -> {
                    val trimmed = segment.text
                    if (trimmed.isNotEmpty()) {
                        Text(
                            text = trimmed,
                            color = textColor,
                            fontFamily = fontFamily,
                            fontSize = (15f * scale).sp,
                            lineHeight = (20f * scale).sp
                        )
                    }
                }

                is TextSpoilerSegment.Spoiler -> {
                    val isRevealed = segment.index in revealedIndices
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isRevealed) Color(0x2234D399)
                                else Color(0xFF475569).copy(alpha = pulseAlpha)
                            )
                            .clickable {
                                revealedIndices = if (isRevealed) {
                                    revealedIndices - segment.index
                                } else {
                                    revealedIndices + segment.index
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!isRevealed) {
                                Icon(
                                    imageVector = Icons.Default.VisibilityOff,
                                    contentDescription = "Spoiler hidden",
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            Text(
                                text = if (isRevealed) segment.text else "Tap to reveal spoiler",
                                color = if (isRevealed) textColor else Color.White.copy(alpha = 0.92f),
                                fontFamily = fontFamily,
                                fontSize = (if (isRevealed) 14.5f else 12f * scale).sp,
                                fontWeight = if (isRevealed) FontWeight.Normal else FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Interactive Poll & Quiz card rendered inside a chat bubble.
 */
@Composable
fun GroupPollCard(
    poll: GroupPoll,
    myNxId: String,
    textColor: Color,
    subColor: Color,
    onVote: (optionIndex: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val myVote = poll.userVote(myNxId)
    val hasVoted = myVote != null
    val total = poll.totalVotes.coerceAtLeast(1)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.Poll, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Text(
                text = when {
                    poll.isQuizMode && poll.isAnonymous -> "Anonymous Quiz"
                    poll.isQuizMode -> "Quiz Poll"
                    poll.isAnonymous -> "Anonymous Poll"
                    else -> "Group Poll"
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(text = poll.question, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = textColor)
        Spacer(modifier = Modifier.height(8.dp))

        poll.options.forEachIndexed { idx, opt ->
            val count = poll.countForOption(idx)
            val fraction = if (hasVoted) count.toFloat() / total.toFloat() else 0f
            val isChosen = myVote == idx
            val isCorrectOption = poll.isQuizMode && poll.correctOptionIndex == idx
            val accent = when {
                !hasVoted -> MaterialTheme.colorScheme.primary
                poll.isQuizMode && isCorrectOption -> Color(0xFF10B981)
                poll.isQuizMode && isChosen && !isCorrectOption -> Color(0xFFEF4444)
                isChosen -> MaterialTheme.colorScheme.primary
                else -> Color(0xFF64748B)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = if (isChosen || (hasVoted && isCorrectOption)) 0.16f else 0.08f))
                    .border(
                        width = if (isChosen) 1.2.dp else 0.6.dp,
                        color = accent.copy(alpha = if (isChosen) 0.8f else 0.25f),
                        shape = RoundedCornerShape(10.dp)
                    )
                    .clickable(enabled = !poll.isQuizMode || !hasVoted) { onVote(idx) }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = opt,
                        fontSize = 13.sp,
                        fontWeight = if (isChosen) FontWeight.Bold else FontWeight.Medium,
                        color = textColor,
                        modifier = Modifier.weight(1f)
                    )
                    if (hasVoted) {
                        if (poll.isQuizMode && isCorrectOption) {
                            Icon(Icons.Default.Check, contentDescription = "Correct", tint = Color(0xFF10B981), modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        if (poll.isQuizMode && isChosen && !isCorrectOption) {
                            Icon(Icons.Default.Close, contentDescription = "Incorrect", tint = Color(0xFFEF4444), modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            text = "${(fraction * 100f).roundToInt()}%",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    }
                }
                if (hasVoted) {
                    Spacer(modifier = Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { fraction },
                        color = accent,
                        trackColor = Color(0x22888888),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }
            }
        }

        if (poll.isQuizMode && hasVoted) {
            val isCorrect = poll.didUserAnswerCorrectly(myNxId) == true
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isCorrect) Color(0x2210B981) else Color(0x22EF4444))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Lightbulb,
                    contentDescription = null,
                    tint = if (isCorrect) Color(0xFF10B981) else Color(0xFFF59E0B),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isCorrect) "🎉 Correct Answer!" else "Not quite — check explanation",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isCorrect) Color(0xFF10B981) else Color(0xFFF59E0B)
                    )
                    if (poll.explanation.isNotBlank()) {
                        Text(poll.explanation, fontSize = 11.sp, color = textColor)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "${poll.totalVotes} vote${if (poll.totalVotes == 1) "" else "s"}",
            fontSize = 10.sp,
            color = subColor
        )
    }
}

@Composable
fun CreatePollDialog(
    onDismiss: () -> Unit,
    onCreatePoll: (
        question: String,
        options: List<String>,
        isAnonymous: Boolean,
        isQuizMode: Boolean,
        correctIndex: Int?,
        explanation: String
    ) -> Unit
) {
    var question by remember { mutableStateOf("") }
    val options = remember { mutableStateListOf("", "") }
    var isAnonymous by remember { mutableStateOf(true) }
    var isQuizMode by remember { mutableStateOf(false) }
    var correctIndex by remember { mutableIntStateOf(0) }
    var explanation by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Poll / Quiz", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    label = { Text("Ask a question") },
                    modifier = Modifier.fillMaxWidth()
                )
                options.forEachIndexed { idx, value ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isQuizMode) {
                            RadioButton(
                                selected = correctIndex == idx,
                                onClick = { correctIndex = idx }
                            )
                        }
                        OutlinedTextField(
                            value = value,
                            onValueChange = { options[idx] = it },
                            label = { Text("Option ${idx + 1}") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        if (options.size > 2) {
                            IconButton(onClick = {
                                options.removeAt(idx)
                                if (correctIndex >= options.size) correctIndex = 0
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Remove option")
                            }
                        }
                    }
                }
                if (options.size < 5) {
                    TextButton(onClick = { options.add("") }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Option")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Anonymous Voting", fontSize = 14.sp)
                    Switch(checked = isAnonymous, onCheckedChange = { isAnonymous = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Quiz Mode (1 Correct Answer)", fontSize = 14.sp)
                    Switch(checked = isQuizMode, onCheckedChange = { isQuizMode = it })
                }

                AnimatedVisibility(visible = isQuizMode) {
                    OutlinedTextField(
                        value = explanation,
                        onValueChange = { explanation = it },
                        label = { Text("Explanation (shown after vote)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            val validOptions = options.map { it.trim() }.filter { it.isNotEmpty() }
            Button(
                onClick = {
                    val safeCorrect = if (isQuizMode) correctIndex.coerceIn(0, validOptions.lastIndex) else null
                    onCreatePoll(question.trim(), validOptions, isAnonymous, isQuizMode, safeCorrect, explanation.trim())
                },
                enabled = question.isNotBlank() && validOptions.size >= 2
            ) {
                Text("Send Poll")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun CreateTopicDialog(
    onDismiss: () -> Unit,
    onCreateTopic: (title: String, emoji: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf("#") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Group Topic", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = emoji,
                    onValueChange = { if (it.length <= 4) emoji = it },
                    label = { Text("Icon / Emoji") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Topic Title (e.g. Doubts, Notes-PDFs)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreateTopic(title.trim(), emoji.ifBlank { "#" }) },
                enabled = title.isNotBlank()
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun RestrictMemberDialog(
    memberName: String,
    initial: GroupMemberRestrictions?,
    onDismiss: () -> Unit,
    onConfirm: (
        canSendText: Boolean,
        canSendMedia: Boolean,
        canSendLinks: Boolean,
        canCreatePolls: Boolean,
        duration: RestrictionDuration
    ) -> Unit
) {
    var canSendText by remember { mutableStateOf(initial?.canSendText ?: true) }
    var canSendMedia by remember { mutableStateOf(initial?.canSendMedia ?: false) }
    var canSendLinks by remember { mutableStateOf(initial?.canSendLinks ?: false) }
    var canCreatePolls by remember { mutableStateOf(initial?.canCreatePolls ?: false) }
    var selectedDuration by remember { mutableStateOf(RestrictionDuration.TWENTY_FOUR_HOURS) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restrict $memberName", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Permissions for this member:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = canSendText, onCheckedChange = { canSendText = it })
                    Text("Can send text messages")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = canSendMedia, onCheckedChange = { canSendMedia = it })
                    Text("Can send media / files")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = canSendLinks, onCheckedChange = { canSendLinks = it })
                    Text("Can send links")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = canCreatePolls, onCheckedChange = { canCreatePolls = it })
                    Text("Can create polls")
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text("Duration:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RestrictionDuration.entries.forEach { dur ->
                        val active = selectedDuration == dur
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                    else Color(0x18888888)
                                )
                                .clickable { selectedDuration = dur }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = dur.label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(canSendText, canSendMedia, canSendLinks, canCreatePolls, selectedDuration) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
