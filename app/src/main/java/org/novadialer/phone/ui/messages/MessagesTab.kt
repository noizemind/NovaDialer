package org.novadialer.phone.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.novadialer.phone.model.SipConversation
import org.novadialer.phone.model.SipChatMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PendingDeletion(
    val type: Type,
    val peerUri: String = "",
    val messageId: String = ""
) {
    enum class Type { MESSAGE, CONVERSATION, ALL }
}

@Composable
fun MessagesTab(
    conversations: List<SipConversation>,
    sipReady: Boolean,
    onSend: (target: String, text: String) -> Boolean,
    onDeleteMessage: (peerUri: String, messageId: String) -> Boolean,
    onDeleteConversation: (peerUri: String) -> Boolean,
    onDeleteAll: () -> Boolean,
    modifier: Modifier = Modifier
) {
    var target by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var selectedPeer by remember { mutableStateOf<String?>(null) }
    var pendingDeletion by remember { mutableStateOf<PendingDeletion?>(null) }

    val activeConversation = conversations.firstOrNull { it.peerUri == selectedPeer }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Chat, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text("SIP Messages", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(
                if (sipReady) "SIP Connected" else "SIP Unavailable",
                color = if (sipReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall
            )
            if (conversations.isNotEmpty()) {
                IconButton(onClick = { pendingDeletion = PendingDeletion(PendingDeletion.Type.ALL) }) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Delete all conversations")
                }
            }
        }
        OutlinedTextField(
            value = target,
            onValueChange = { target = it; selectedPeer = conversations.firstOrNull { c -> c.peerUri == it }?.peerUri },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            label = { Text("SIP Recipient (extension or sip:user@host)") },
            singleLine = true
        )
        if (conversations.isNotEmpty()) {
            Text("Conversations", modifier = Modifier.padding(top = 12.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall)
            LazyColumn(
                modifier = Modifier.weight(0.35f, fill = true),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(conversations, key = { it.peerUri }) { conversation ->
                    Card(
                        onClick = { selectedPeer = conversation.peerUri; target = conversation.peerUri; status = null },
                        colors = CardDefaults.cardColors(
                            containerColor = if (selectedPeer == conversation.peerUri) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(conversation.peerName, fontWeight = FontWeight.SemiBold)
                                Text(conversation.lastMessage, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = {
                                pendingDeletion = PendingDeletion(PendingDeletion.Type.CONVERSATION, conversation.peerUri)
                            }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete conversation")
                            }
                        }
                    }
                }
            }
            if (activeConversation != null) {
                Text("Messages with ${activeConversation.peerName}", modifier = Modifier.padding(top = 10.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall)
                LazyColumn(
                    modifier = Modifier.weight(0.65f, fill = true),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(activeConversation.messages, key = { it.id }) { message ->
                        MessageBubble(
                            message = message,
                            onDelete = {
                                pendingDeletion = PendingDeletion(
                                    PendingDeletion.Type.MESSAGE,
                                    activeConversation.peerUri,
                                    message.id
                                )
                            }
                        )
                    }
                }
            }
        } else {
            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No conversations yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Enter a SIP extension to get started.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        OutlinedTextField(
            value = body,
            onValueChange = { body = it; status = null },
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            label = { Text("Message") },
            enabled = sipReady,
            maxLines = 4
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (status != null) Text(status!!, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            else Spacer(Modifier.weight(1f))
            Button(
                enabled = sipReady && target.isNotBlank() && body.isNotBlank(),
                onClick = {
                    val ok = onSend(target.trim(), body.trim())
                    status = if (ok) null else "Failed to send. Check SIP registration and MESSAGE support on the PBX."
                    if (ok) body = ""
                }
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Send")
            }
        }
    }

    pendingDeletion?.let { request ->
        val title = when (request.type) {
            PendingDeletion.Type.MESSAGE -> "Delete message?"
            PendingDeletion.Type.CONVERSATION -> "Delete conversation?"
            PendingDeletion.Type.ALL -> "Delete all conversations?"
        }
        val description = when (request.type) {
            PendingDeletion.Type.MESSAGE -> "This message will only be deleted from the phone's local history."
            PendingDeletion.Type.CONVERSATION -> "All messages in this conversation will be deleted from the phone's local history."
            PendingDeletion.Type.ALL -> "All SIP messages and conversations will be deleted from the phone's local history."
        }
        AlertDialog(
            onDismissRequest = { pendingDeletion = null },
            title = { Text(title) },
            text = { Text(description) },
            confirmButton = {
                TextButton(onClick = {
                    val deleted = when (request.type) {
                        PendingDeletion.Type.MESSAGE -> onDeleteMessage(request.peerUri, request.messageId)
                        PendingDeletion.Type.CONVERSATION -> onDeleteConversation(request.peerUri)
                        PendingDeletion.Type.ALL -> onDeleteAll()
                    }
                    status = if (deleted) null else "Deletion failed. Local history has been preserved."
                    if (deleted && request.type != PendingDeletion.Type.MESSAGE) {
                        selectedPeer = null
                        if (request.type == PendingDeletion.Type.ALL) target = ""
                    }
                    pendingDeletion = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletion = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MessageBubble(message: SipChatMessage, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .background(
                    if (message.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    RoundedCornerShape(14.dp)
                )
                .padding(10.dp)
        ) {
            Text(message.text, color = MaterialTheme.colorScheme.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Delete message")
                }
            }
        }
    }
}
