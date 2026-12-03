package org.novadialer.phone.model

data class SipChatMessage(
    val id: String,
    val peerUri: String,
    val peerName: String,
    val text: String,
    val timestampMs: Long,
    val outgoing: Boolean,
    val state: String
)

data class SipConversation(
    val peerUri: String,
    val peerName: String,
    val lastMessage: String,
    val lastMessageAtMs: Long,
    val messages: List<SipChatMessage>
)
