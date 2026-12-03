package org.novadialer.phone.sip

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.ChatRoom
import org.linphone.core.ChatMessage
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.Reason
import org.novadialer.phone.model.AccountStatus
import org.novadialer.phone.model.AudioRoute
import org.novadialer.phone.model.RegistrationState
import org.novadialer.phone.model.SipAccount
import org.novadialer.phone.model.SipChatMessage
import org.novadialer.phone.model.SipConversation
import org.novadialer.phone.model.SipTransport
import java.util.UUID
import org.linphone.core.RegistrationState as LinRegState

interface VoipEngineListener {
    fun onRegistrationChanged(status: AccountStatus)
    fun onIncomingCall(callKey: String, accountId: String, number: String, name: String)
    fun onCallRinging(callKey: String, earlyMedia: Boolean)
    fun onCallConnected(callKey: String, codecName: String)
    fun onCallEnded(callKey: String, reason: String)
    fun onRemoteHoldChanged(callKey: String, onHold: Boolean)
    fun onAudioDevicesChanged()
    fun onSipLog(line: String)
    fun onSipMessagesChanged()
    fun onIncomingSipMessage(peerUri: String, peerName: String, text: String)
}

/**
 * SIP/RTP engine built on Linphone SDK (liblinphone, GPLv3).
 * Zero GMS, zero Firebase, zero push telemetry.
 * Must be created and used on the main thread.
 */
class LinphoneEngine(context: Context, private val listener: VoipEngineListener) {

    private val factory: Factory = Factory.instance()
    private val core: Core
    private val mainHandler = Handler(Looper.getMainLooper())

    private val accounts = HashMap<String, Account>()
    private val accountMeta = HashMap<String, SipAccount>()
    private val signatures = HashMap<String, String>()

    private val calls = HashMap<String, Call>()
    private val connectedKeys = HashSet<String>()
    private val remoteHeldKeys = HashSet<String>()
    private val endedKeys = HashSet<String>()

    private val coreListener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(
            core: Core,
            account: Account,
            state: LinRegState,
            message: String
        ) {
            handleRegistration(account, state, message)
        }

        override fun onMessageReceived(core: Core, chatRoom: ChatRoom, message: ChatMessage) {
            val text = message.utf8Text.orEmpty()
            val peer = message.fromAddress
            val peerUri = sipUriOf(peer)
            val peerName = peer.displayName.orEmpty().ifBlank { peer.username.orEmpty() }
            if (text.isNotBlank()) {
                listener.onIncomingSipMessage(peerUri, peerName, text)
            }
            listener.onSipMessagesChanged()
        }

        override fun onMessageSent(core: Core, chatRoom: ChatRoom, message: ChatMessage) {
            listener.onSipMessagesChanged()
        }

        override fun onCallStateChanged(
            core: Core,
            call: Call,
            state: Call.State,
            message: String
        ) {
            handleCallState(call, state, message)
        }

        override fun onAudioDevicesListUpdated(core: Core) {
            listener.onAudioDevicesChanged()
        }

        override fun onAudioDeviceChanged(core: Core, audioDevice: AudioDevice) {
            listener.onAudioDevicesChanged()
        }
    }

    init {
        factory.setDebugMode(false, "NovaDialer")
        core = factory.createCore(null, null, context.applicationContext)
        core.setUserAgent("NovaDialer", "1.1.0")
        core.setIpv6Enabled(false)
        core.setVideoCaptureEnabled(false)
        core.setVideoDisplayEnabled(false)
        core.setKeepAliveEnabled(true)
        core.setNativeRingingEnabled(false)
        core.setPushNotificationEnabled(false)
        core.config.setBool("sip", "use_rport", true)
        core.config.setBool("sip", "guess_hostname", true)
        core.config.setInt("sip", "keepalive_period", 15000)
        core.config.setBool("audio", "android_disable_audio_focus_requests", false)

        core.transports?.let { transports ->
            transports.udpPort = -1
            transports.tcpPort = -1
            transports.tlsPort = -1
            core.transports = transports
        }

        core.addListener(coreListener)
        core.enableChat()
        core.start()
        log("Linphone core started (SIP messaging enabled)")
    }

    // ---------------------------------------------------------------- Accounts

    fun syncAccounts(list: List<SipAccount>) {
        val wanted = list.filter { it.enabled }.associateBy { it.id }

        (accounts.keys - wanted.keys).toList().forEach { removeAccount(it) }

        wanted.values.forEach { acc ->
            val sig = signatureOf(acc)
            if (signatures[acc.id] == sig && accounts.containsKey(acc.id)) return@forEach
            removeAccount(acc.id)
            addAccount(acc, sig)
        }

        wanted.values.firstOrNull()?.let { first ->
            accounts[first.id]?.let { core.setDefaultAccount(it) }
        }
    }

    fun refreshRegistrations() {
        log("Refreshing SIP registrations")
        core.refreshRegisters()
    }

    fun removeAll() {
        accounts.keys.toList().forEach { removeAccount(it) }
    }

    private fun addAccount(acc: SipAccount, sig: String) {
        val domain = acc.domain.trim()
        val user = acc.cleanUser
        val identity = factory.createAddress("sip:$user@$domain")
        val server = factory.createAddress(serverUriOf(acc))
        if (identity == null || server == null) {
            listener.onRegistrationChanged(
                AccountStatus(acc.id, RegistrationState.ERROR, "Invalid SIP address")
            )
            log("[${acc.effectiveLabel}] invalid identity/server address")
            return
        }
        if (acc.displayName.isNotBlank()) {
            identity.setDisplayName(acc.displayName)
        }

        core.findAuthInfo(null, user, domain)?.let { core.removeAuthInfo(it) }
        val authUser = acc.authUsername.trim().ifBlank { null }
        val authInfo = factory.createAuthInfo(user, authUser, acc.password, null, null, domain)
        core.addAuthInfo(authInfo)

        val params = core.createAccountParams()
        params.identityAddress = identity
        params.serverAddress = server
        params.isRegisterEnabled = true
        params.expires = acc.registerExpirySec.coerceIn(60, 120)
        params.setPushNotificationAllowed(false)
        params.isOutboundProxyEnabled = true

        if (!isLocalAddress(domain)) {
            val natPolicy = core.createNatPolicy()
            natPolicy.stunServer = "stun.zadarma.com"
            natPolicy.setStunEnabled(true)
            natPolicy.setIceEnabled(false)
            params.natPolicy = natPolicy
        }

        val linAccount = core.createAccount(params)
        core.addAccount(linAccount)

        accounts[acc.id] = linAccount
        accountMeta[acc.id] = acc
        signatures[acc.id] = sig

        log("[${acc.effectiveLabel}] REGISTER -> ${serverUriOf(acc)}")
        listener.onRegistrationChanged(AccountStatus(acc.id, RegistrationState.REGISTERING))
    }

    private fun removeAccount(id: String) {
        val linAccount = accounts.remove(id) ?: return
        accountMeta.remove(id)
        signatures.remove(id)
        runCatching { core.removeAccount(linAccount) }
        listener.onRegistrationChanged(AccountStatus(id, RegistrationState.UNREGISTERED))
    }

    private fun handleRegistration(account: Account, state: LinRegState, message: String) {
        val id = accountIdOf(account) ?: return
        val label = accountMeta[id]?.effectiveLabel ?: id
        val errInfo = account.errorInfo
        val code = errInfo?.protocolCode ?: 0
        val phrase = errInfo?.phrase.orEmpty()

        val mapped: RegistrationState
        var detail = ""
        when {
            state == LinRegState.Ok -> {
                mapped = RegistrationState.REGISTERED
                detail = "OK"
            }
            state == LinRegState.Progress -> mapped = RegistrationState.REGISTERING
            state.name == "Refreshing" -> mapped = RegistrationState.REGISTERED
            state == LinRegState.Failed -> {
                mapped = RegistrationState.ERROR
                detail = buildString {
                    if (code > 0) append("SIP $code ")
                    append(phrase.ifBlank { message }.ifBlank { "Registration failed" })
                }.trim()
            }
            else -> mapped = RegistrationState.UNREGISTERED
        }

        log("[$label] ${state.name} ${if (code > 0) "$code " else ""}${message.ifBlank { phrase }}".trim())
        listener.onRegistrationChanged(AccountStatus(id, mapped, detail))
    }


    // ---------------------------------------------------------------- SIP instant messaging

    /** Send a plain-text SIP chat message using the exact selected account. */
    fun sendMessage(accountId: String, target: String, text: String): Boolean {
        val account = accounts[accountId] ?: return false
        val meta = accountMeta[accountId] ?: return false
        if (account.state != LinRegState.Ok) return false
        val peer = factory.createAddress(targetUriOf(target, meta.domain.trim())) ?: return false
        val local = account.params.identityAddress ?: return false
        return runCatching {
            val params = core.createDefaultChatRoomParams()
            // Basic backend uses SIP MESSAGE and interoperates with Asterisk/non-Flexisip PBXs.
            params.backend = ChatRoom.Backend.Basic
            val room = core.createChatRoom(params, local, peer) ?: return false
            val message = room.createMessageFromUtf8(text.trim()) ?: return false
            message.send()
            listener.onSipMessagesChanged()
            log("[${meta.effectiveLabel}] MESSAGE -> ${sipUriOf(peer)}")
            true
        }.getOrElse {
            log("SIP MESSAGE failed: ${it.javaClass.simpleName}: ${it.message}")
            false
        }
    }

    /** Linphone stores chat history in its local database. */
    fun getConversations(): List<SipConversation> = runCatching {
        core.chatRooms.mapNotNull { room ->
            val peer = room.peerAddress ?: return@mapNotNull null
            val peerUri = sipUriOf(peer)
            val peerName = peer.displayName.orEmpty().ifBlank { peer.username.orEmpty().ifBlank { peerUri } }
            val history = room.getHistory(200).mapNotNull { message ->
                val body = message.utf8Text.orEmpty()
                if (body.isBlank()) return@mapNotNull null
                SipChatMessage(
                    id = message.messageId.ifBlank { "${message.time}-${message.isOutgoing}" },
                    peerUri = peerUri,
                    peerName = peerName,
                    text = body,
                    timestampMs = message.time * 1000L,
                    outgoing = message.isOutgoing,
                    state = message.state.name
                )
            }
            if (history.isEmpty()) null else SipConversation(
                peerUri = peerUri,
                peerName = peerName,
                lastMessage = history.last().text,
                lastMessageAtMs = history.last().timestampMs,
                messages = history
            )
        }.sortedByDescending { it.lastMessageAtMs }
    }.getOrElse {
        log("Unable to read SIP chat history: ${it.message}")
        emptyList()
    }

    /** Delete one message from Linphone's local chat database only. */
    fun deleteSipMessage(peerUri: String, messageId: String): Boolean = runCatching {
        val room = core.chatRooms.firstOrNull { candidate ->
            candidate.peerAddress?.let { sipUriOf(it) == peerUri } == true
        } ?: return false
        val message = room.getHistory(500).firstOrNull { candidate ->
            val id = candidate.messageId.ifBlank { "${candidate.time}-${candidate.isOutgoing}" }
            id == messageId
        } ?: return false
        val deleted = invokeLinphoneMethod(room, "deleteMessage", message)
        if (deleted) listener.onSipMessagesChanged()
        deleted
    }.getOrElse {
        log("Unable to delete SIP message: ${it.message}")
        false
    }

    /** Delete one conversation's local history and remove its local chat room when supported. */
    fun deleteSipConversation(peerUri: String): Boolean = runCatching {
        val room = core.chatRooms.firstOrNull { candidate ->
            candidate.peerAddress?.let { sipUriOf(it) == peerUri } == true
        } ?: return false
        val historyDeleted = invokeLinphoneMethod(room, "deleteHistory")
        val roomDeleted = invokeLinphoneMethod(core, "deleteChatRoom", room)
        val deleted = historyDeleted || roomDeleted
        if (deleted) listener.onSipMessagesChanged()
        deleted
    }.getOrElse {
        log("Unable to delete SIP conversation: ${it.message}")
        false
    }

    /** Delete all local SIP chat histories. This does not send deletion requests to the PBX. */
    fun deleteAllSipConversations(): Boolean = runCatching {
        val rooms = core.chatRooms.toList()
        if (rooms.isEmpty()) return true
        var deletedAny = false
        rooms.forEach { room ->
            val historyDeleted = invokeLinphoneMethod(room, "deleteHistory")
            val roomDeleted = invokeLinphoneMethod(core, "deleteChatRoom", room)
            deletedAny = deletedAny || historyDeleted || roomDeleted
        }
        if (deletedAny) listener.onSipMessagesChanged()
        deletedAny
    }.getOrElse {
        log("Unable to delete all SIP conversations: ${it.message}")
        false
    }

    /** Invoke an SDK operation without binding this source to a specific Linphone minor API signature. */
    private fun invokeLinphoneMethod(receiver: Any, methodName: String, vararg args: Any): Boolean {
        val method = receiver.javaClass.methods.firstOrNull { candidate ->
            candidate.name == methodName && candidate.parameterTypes.size == args.size &&
                candidate.parameterTypes.zip(args).all { (parameter, argument) ->
                    parameter.isAssignableFrom(argument.javaClass)
                }
        } ?: return false
        val result = method.invoke(receiver, *args)
        return result !is Boolean || result
    }

    private fun sipUriOf(address: org.linphone.core.Address): String {
        return address.asStringUriOnly()
    }

    // ---------------------------------------------------------------- Calls

    /** Strictly requires the exact requested accountId to exist in Linphone Core. Never falls back. */
    fun makeCall(accountId: String, target: String): String? {
        val meta = accountMeta[accountId]
        val linAccount = accounts[accountId]
        if (meta == null || linAccount == null) {
            log("Call blocked: SIP account $accountId not registered/loaded in engine")
            return null
        }
        val uri = targetUriOf(target, meta.domain.trim())
        val address = factory.createAddress(uri)
        if (address == null) {
            log("Call failed: invalid address $uri")
            return null
        }
        val params = core.createCallParams(null)
        if (params == null) {
            log("Call failed: cannot create call params")
            return null
        }
        params.setAccount(linAccount)
        params.setVideoEnabled(false)

        val call = core.inviteAddressWithParams(address, params)
        if (call == null) {
            log("Call failed: INVITE could not be sent to $uri")
            return null
        }
        val key = UUID.randomUUID().toString()
        calls[key] = call
        log("[${meta.effectiveLabel}] INVITE $uri")

        val st = call.state
        if (st == Call.State.Error || st == Call.State.End || st == Call.State.Released) {
            mainHandler.post { finishCall(key, call.errorInfo?.phrase ?: "Call failed") }
        }
        return key
    }

    fun answer(key: String) {
        val call = calls[key] ?: run {
            log("Answer failed: call $key not found")
            return
        }
        val st = call.state
        if (st != Call.State.IncomingReceived && st != Call.State.IncomingEarlyMedia) {
            log("Answer skipped: call state is ${st.name}")
            return
        }
        runCatching {
            val params = core.createCallParams(call)
            if (params != null) {
                params.setAudioEnabled(true)
                params.setVideoEnabled(false)
                log("Accepting SIP call (state=${st.name})")
                call.acceptWithParams(params)
            } else {
                call.accept()
            }
        }.onFailure { err ->
            log("Answer error: ${err.javaClass.simpleName}: ${err.message}")
        }
    }

    fun decline(key: String, busy: Boolean = false) {
        val call = calls[key] ?: return
        runCatching { call.decline(if (busy) Reason.Busy else Reason.Declined) }
    }

    fun hangup(key: String): Boolean {
        val call = calls[key] ?: return false
        runCatching { call.terminate() }
        return true
    }

    fun hasCall(key: String): Boolean = calls.containsKey(key)

    fun setMute(muted: Boolean) {
        core.setMicEnabled(!muted)
    }

    fun setHold(key: String, hold: Boolean) {
        val call = calls[key] ?: return
        runCatching { if (hold) call.pause() else call.resume() }
    }

    fun sendDtmf(key: String, digit: Char) {
        runCatching { calls[key]?.sendDtmf(digit) }
    }

    fun setAudioRoute(key: String?, route: AudioRoute) {
        val types = typesOf(route)
        val device = core.audioDevices.firstOrNull { it.type in types } ?: return
        val call = key?.let { calls[it] } ?: core.currentCall
        if (call != null) {
            call.outputAudioDevice = device
        } else {
            core.outputAudioDevice = device
        }
    }

    fun availableRoutes(): Set<AudioRoute> {
        val types = core.audioDevices.map { it.type }.toSet()
        return AudioRoute.entries.filter { route -> typesOf(route).any { it in types } }
            .toSet()
            .ifEmpty { setOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER) }
    }

    fun currentRoute(key: String?): AudioRoute? {
        val call = key?.let { calls[it] } ?: core.currentCall ?: return null
        val type = call.outputAudioDevice?.type ?: return null
        return AudioRoute.entries.firstOrNull { type in typesOf(it) }
    }

    private fun handleCallState(call: Call, state: Call.State, message: String) {
        log("SIP state: ${state.name} ${message.ifBlank { "" }}".trim())
        when (state) {
            Call.State.IncomingReceived, Call.State.IncomingEarlyMedia -> {
                if (keyOf(call) != null) return
                val key = UUID.randomUUID().toString()
                calls[key] = call
                val remote = call.remoteAddress
                val number = remote?.username.orEmpty()
                val name = remote?.displayName.orEmpty().ifBlank { number }
                val accountId = accountIdForIncoming(call)
                log("<- INVITE from $number")
                listener.onIncomingCall(key, accountId, number, name)
            }

            Call.State.OutgoingRinging -> {
                keyOf(call)?.let { listener.onCallRinging(it, earlyMedia = false) }
            }

            Call.State.OutgoingEarlyMedia -> {
                keyOf(call)?.let { listener.onCallRinging(it, earlyMedia = true) }
            }

            Call.State.Connected, Call.State.StreamsRunning -> {
                val key = keyOf(call) ?: return
                if (connectedKeys.add(key)) {
                    val codec = call.currentParams?.usedAudioPayloadType?.mimeType ?: "SIP"
                    log("SIP connected ($codec)")
                    listener.onCallConnected(key, codec)
                } else if (remoteHeldKeys.remove(key)) {
                    listener.onRemoteHoldChanged(key, false)
                }
            }

            Call.State.PausedByRemote -> {
                val key = keyOf(call) ?: return
                remoteHeldKeys.add(key)
                listener.onRemoteHoldChanged(key, true)
            }

            Call.State.End, Call.State.Error -> {
                val key = keyOf(call) ?: return
                val info = call.errorInfo
                val code = info?.protocolCode ?: 0
                val reason = buildString {
                    if (code > 0) append("SIP $code ")
                    append(info?.phrase.orEmpty().ifBlank { message })
                }.trim()
                finishCall(key, reason)
            }

            Call.State.Released -> {
                keyOf(call)?.let { key ->
                    if (!endedKeys.contains(key)) finishCall(key, message)
                    calls.remove(key)
                    endedKeys.remove(key)
                }
            }

            else -> Unit
        }
    }

    private fun finishCall(key: String, reason: String) {
        if (!endedKeys.add(key)) return
        connectedKeys.remove(key)
        remoteHeldKeys.remove(key)
        log("SIP ended ${reason.ifBlank { "" }}".trim())
        listener.onCallEnded(key, reason)
    }

    private fun keyOf(call: Call): String? {
        calls.entries.firstOrNull { it.value === call }?.let { return it.key }
        val cid = runCatching { call.callLog?.callId }.getOrNull()
        if (!cid.isNullOrEmpty()) {
            calls.entries.firstOrNull {
                runCatching { it.value.callLog?.callId }.getOrNull() == cid
            }?.let { return it.key }
        }
        return null
    }

    private fun accountIdOf(account: Account): String? {
        accounts.entries.firstOrNull { it.value === account }?.let { return it.key }
        val identity = account.params.identityAddress ?: return null
        val user = identity.username
        val domain = identity.domain
        return accountMeta.entries.firstOrNull {
            it.value.cleanUser == user && it.value.domain.trim().equals(domain, ignoreCase = true)
        }?.key
    }

    private fun accountIdForIncoming(call: Call): String {
        val to = call.toAddress
        val user = to?.username
        val domain = to?.domain
        return accountMeta.entries.firstOrNull {
            it.value.cleanUser == user && it.value.domain.trim().equals(domain, ignoreCase = true)
        }?.key
            ?: accountMeta.entries.firstOrNull { it.value.cleanUser == user }?.key
            ?: accountMeta.keys.firstOrNull()
            ?: ""
    }

    private fun typesOf(route: AudioRoute): Set<AudioDevice.Type> = when (route) {
        AudioRoute.EARPIECE -> setOf(AudioDevice.Type.Earpiece)
        AudioRoute.SPEAKER -> setOf(AudioDevice.Type.Speaker)
        AudioRoute.BLUETOOTH -> setOf(AudioDevice.Type.Bluetooth)
        AudioRoute.WIRED_HEADSET -> setOf(AudioDevice.Type.Headset, AudioDevice.Type.Headphones)
    }

    private fun serverUriOf(acc: SipAccount): String {
        val host = acc.outboundProxy.trim().ifBlank { acc.domain.trim() }
            .removePrefix("sip:").removePrefix("sips:")
        val defaultPort = if (acc.transport == SipTransport.TLS) 5061 else 5060
        val hostPort = when {
            host.contains(':') -> host
            acc.port != defaultPort -> "$host:${acc.port}"
            else -> host
        }
        val transport = when (acc.transport) {
            SipTransport.UDP -> "udp"
            SipTransport.TCP -> "tcp"
            SipTransport.TLS -> "tls"
        }
        return "sip:$hostPort;transport=$transport"
    }

    private fun targetUriOf(target: String, domain: String): String {
        val t = target.trim()
        if (t.startsWith("sip:", ignoreCase = true) || t.startsWith("sips:", ignoreCase = true)) return t
        if (t.contains('@')) return "sip:$t"
        val clean = if (t.any { it.isLetter() }) {
            t.filter { it.isLetterOrDigit() || it in setOf('.', '-', '_', '+') }
        } else {
            t.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        }
        return "sip:$clean@$domain"
    }

    private fun signatureOf(acc: SipAccount): String = listOf(
        acc.cleanUser, acc.authUsername.trim(), acc.password, acc.domain.trim(), acc.port,
        acc.outboundProxy.trim(), acc.transport.name, acc.displayName, acc.registerExpirySec
    ).joinToString("|")

    private fun isLocalAddress(host: String): Boolean {
        val h = host.trim().lowercase()
        return h == "localhost" ||
            h.endsWith(".local") ||
            h.endsWith(".lan") ||
            h.startsWith("10.") ||
            h.startsWith("192.168.") ||
            h.startsWith("127.") ||
            Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(h)
    }

    private fun log(line: String) {
        listener.onSipLog(line)
    }
}
