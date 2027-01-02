package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.TwApp
import com.tw.downloader.data.nas.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl

internal enum class StepState { IDLE, CHECKING, READY, ACTION, MISSING }
/** What the user still has to provide before a service can be used. */
internal enum class StepNeed { NONE, PAIR, KEY, ACCOUNT, SHARE }

internal data class ServiceStep(
    val state: StepState = StepState.IDLE, val message: String = "", val need: StepNeed = StepNeed.NONE,
    val port: Int = 0, val tls: Boolean = false,
)

internal data class MoveRequest(val from: String, val to: HttpUrl, val host: String, val service: Boolean,
                                val version: Int, val origins: List<String>) {
    fun destinations(connections: List<NasConnection>, profile: NasProfile) =
        connections.filter { it.id in profile.linked }.map { it.movedTo(to.host).origin() }
}

/**
 * Turns one address into working connections. Looking around never sends a credential; signing in starts
 * only after the user entered an account here or confirmed that the NAS moved.
 */
internal class NasSetup(private val app: TwApp, private val scope: CoroutineScope, private val nas: NasViewModel) {
    private val client = app.nasDownloads
    private val probe = NasProbe()
    private val opMutex = Mutex()
    private var opSeq = 0L
    private var work: Job? = null
    private var scan: Job? = null

    var target by mutableStateOf<HttpUrl?>(null)
        private set
    var steps by mutableStateOf(emptyMap<NasServiceKind, ServiceStep>())
        private set
    var pendingRecheck by mutableStateOf(emptySet<NasServiceKind>())
        private set
    var checking by mutableStateOf(false)
        private set
    var signingIn by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var pairing by mutableStateOf(false)
        private set
    var pairError by mutableStateOf("")
    var move by mutableStateOf<MoveRequest?>(null)
        private set
    /** Shared folders seen over WebDAV: on most NAS systems these are also the SMB share names. */
    var shares by mutableStateOf(emptyList<String>())
        private set

    var scanning by mutableStateOf(false)
        private set
    var scanProgress by mutableFloatStateOf(0f)
        private set
    var found by mutableStateOf(emptyList<FoundNas>())
        private set

    val profile get() = nas.profile
    operator fun get(kind: NasServiceKind) = steps[kind] ?: ServiceStep()
    private fun set(kind: NasServiceKind, step: ServiceStep) { steps = steps + (kind to step) }

    /** The address in use, even before anything was checked in this session. */
    val address: HttpUrl? get() = target ?: nasServiceAddress(client.address) ?: nasServiceAddress(profile.address) ?: nasServiceAddress(profile.host)

    // ── Finding the NAS ──

    fun search() {
        if (scanning) return
        val hosts = lanHosts(app)
        found = emptyList()
        if (hosts.isEmpty()) {
            message = "没有连接 Wi-Fi，无法自动查找。请连接家里的 Wi-Fi，或直接输入 NAS 的 IP"
            return
        }
        message = ""
        scanning = true
        scanProgress = 0f
        scan = scope.launch {
            try {
                // Results arrive from several workers; hop to Main before touching the list.
                scanLan(hosts, progress = { value -> scope.launch { if (value > scanProgress) scanProgress = value } }) { item ->
                    scope.launch { found = (found + item).distinctBy { it.address } }
                }
                delay(100)
                if (found.isEmpty()) message = "没有找到下载服务。请确认容器已启动并和手机在同一个 Wi-Fi，或直接输入 NAS 的 IP"
            } finally {
                scanning = false
            }
        }
    }

    fun stopSearch() { scan?.cancel() }

    /** Returns false when the text is not an address this app may use. */
    fun check(text: String): Boolean {
        val url = nasServiceAddress(text)
        if (url == null) {
            message = "请输入局域网 IP，例如 192.168.1.10。外网地址需要以 https:// 开头"
            return false
        }
        inspect(url)
        return true
    }

    /** [passive]: the page was merely opened. Only existing connections sign in, so a service the user never
     *  set up does not collect failed logins and lock the account on the NAS. */
    fun recheck(passive: Boolean = false) { address?.let { inspect(it, passive) } }

    private fun inspect(url: HttpUrl, passive: Boolean = false) {
        stopSearch()
        work?.cancel()
        val token = ++opSeq
        pendingRecheck = emptySet()
        target = url
        message = ""
        pairError = ""
        move = null
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                inspectLocked(url, passive, token)
            }
        }
    }

    private suspend fun inspectLocked(url: HttpUrl, passive: Boolean, token: Long) {
        look(url, NasServiceKind.entries, token)
        if (token == opSeq) settle(url, passive)
    }

    private fun known(url: HttpUrl) = url.host.equals(profile.host, ignoreCase = true)
    private fun hints(url: HttpUrl): NasServices? = client.capabilities.services.takeIf {
        client.connected && nasServiceAddress(client.address)?.host.equals(url.host, ignoreCase = true)
    }

    private suspend fun look(url: HttpUrl, kinds: List<NasServiceKind>, token: Long = opSeq) {
        checking = true
        steps = steps + kinds.associateWith { ServiceStep(StepState.CHECKING, "正在查找…") }
        val services = hints(url)
        try {
            coroutineScope {
                kinds.forEachIndexed { index, kind ->
                    launch {
                        // A short stagger lets the rows settle one after another instead of flickering together.
                        delay(120L * index)
                        val step = when (kind) {
                            NasServiceKind.DOWNLOAD -> download(url, probe.download(url))
                            NasServiceKind.WEBDAV -> file(kind, probe.webdav(url.host, services?.webdav, preferTls = url.isHttps))
                            NasServiceKind.SMB -> file(kind, probe.smb(url.host, services?.smb))
                            NasServiceKind.OPENLIST -> file(kind, probe.openList(url.host, services?.openlist, preferTls = url.isHttps))
                        }
                        if (token == opSeq) set(kind, step)
                    }
                }
            }
        } finally {
            checking = false
        }
    }

    private fun download(url: HttpUrl, outcome: ProbeOutcome): ServiceStep = when (outcome) {
        is ProbeOutcome.Missing -> ServiceStep(StepState.MISSING, outcome.reason)
        ProbeOutcome.Legacy -> if (connectedTo(url)) ready() else
            ServiceStep(StepState.ACTION, "旧版服务端，需要访问密钥", StepNeed.KEY, url.port, url.isHttps)
        is ProbeOutcome.Found -> if (connectedTo(url)) ready() else
            ServiceStep(StepState.ACTION, "输入网页后台的配对码", StepNeed.PAIR, outcome.port, outcome.tls)
    }

    private fun connectedTo(url: HttpUrl) = nasServiceAddress(client.address) == url && !client.rejected
    private fun ready() = ServiceStep(StepState.READY, client.name.ifBlank { "已连接" })

    private fun file(kind: NasServiceKind, outcome: ProbeOutcome): ServiceStep = when (outcome) {
        is ProbeOutcome.Found -> ServiceStep(StepState.ACTION, if (outcome.anonymous) "可以直接连接" else "需要登录",
            if (outcome.anonymous) StepNeed.NONE else StepNeed.ACCOUNT, outcome.port, outcome.tls)
        is ProbeOutcome.Missing -> ServiceStep(StepState.MISSING, outcome.reason)
        ProbeOutcome.Legacy -> ServiceStep(StepState.MISSING)
    }

    /** Decide what the address means: a first setup, the known NAS, or possibly the same NAS after an IP change. */
    private suspend fun settle(url: HttpUrl, passive: Boolean) {
        if (steps.values.none { it.state == StepState.ACTION || it.state == StepState.READY }) {
            message = "这个地址上没有找到可用的服务。请检查 IP 是否正确、NAS 是否开机，手机是否连着同一个 Wi-Fi"
            return
        }
        val current = nasServiceAddress(client.address)
        val service = current != null && current.host.equals(profile.host, ignoreCase = true) && !current.sameOrigin(url)
        if (service || (!known(url) && profile.linked.isNotEmpty())) {
            val from = (if (service) current else nasServiceAddress(profile.address))?.fullAddress() ?: profile.host
            val request = MoveRequest(from, url, profile.host, service, client.connectionVersion, emptyList())
            move = request.copy(origins = request.destinations(nas.connections, profile))
            return
        }
        // A password saved for an earlier address is dropped here: only a confirmed move may take it along.
        if (!known(url) || profile.address != url.toString()) try {
            nas.editProfile {
                if (it.host.isEmpty() || it.host.equals(url.host, true)) it.copy(host = url.host, address = url.toString())
                else NasProfile(host = url.host, address = url.toString())
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            message = "无法保存 NAS 地址，请解锁手机后重试"
            return
        }
        signInAll(passive = passive)
    }

    // ── Moving to another address ──

    fun cancelMove() {
        work?.cancel()
        opSeq++
        move = null
        target = null
        steps = emptyMap()
        pendingRecheck = emptySet()
    }

    /** The user confirmed it is the same device, so everything follows and nothing has to be entered again. */
    fun confirmMove() {
        val request = move ?: return
        move = null
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq || request.version != client.connectionVersion || target != request.to) return@withLock
                val service = if (!request.service) null else try {
                    client.prepareMove(request.to)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    message = nasFailure(e) + "。原配置未更改，请重新配对或重试"
                    val need = if (this@NasSetup[NasServiceKind.DOWNLOAD].need == StepNeed.KEY) StepNeed.KEY else StepNeed.PAIR
                    set(NasServiceKind.DOWNLOAD, ServiceStep(StepState.ACTION, "请重新连接下载服务", need, request.to.port, request.to.isHttps))
                    return@withLock
                }
                try {
                    nas.moveTo(request, service)
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    message = "无法保存新地址，请解锁手机后重试。原来的配置没有改变"
                    return@withLock
                }
                if (request.service) set(NasServiceKind.DOWNLOAD, ready())
                app.nasMedia.resume()
                // Only linked services were shown in the confirmation dialog.
                signInAll(passive = true, token = token)
            }
        }
    }

    /** Another device: the earlier connections stay as they are, under "advanced". */
    fun useAsNewNas() {
        val request = move ?: return
        move = null
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                try {
                    nas.moveTo(request, if (request.service) client.prepareDisconnect() else null, newDevice = true)
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    message = "无法保存新地址，请解锁手机后重试"
                    return@withLock
                }
                signInAll(token = token)
            }
        }
    }

    // ── Download service ──

    /** [link]: the user confirmed the address shown after opening a pairing link. */
    fun pair(code: String, link: PairLink? = null) {
        val url = link?.address ?: address ?: return
        if (pairing || (link == null && (checking || signingIn))) return
        if (!isPairCode(code)) { pairError = "配对码是 6 位数字"; return }
        if (link != null) {
            stopSearch()
            work?.cancel()
            pendingRecheck = emptySet()
            move = null
            message = ""
            target = url
            steps = mapOf(NasServiceKind.DOWNLOAD to ServiceStep(StepState.CHECKING, "正在配对…"))
        }
        val token = ++opSeq
        pairing = true
        pairError = ""
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                try {
                    client.pair(url, code)
                    if (token == opSeq) connectedLocked(url, rediscover = link != null, token = token)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (token == opSeq) {
                        pairError = nasFailure(e)
                        if (link != null) set(NasServiceKind.DOWNLOAD,
                            ServiceStep(StepState.ACTION, "输入网页后台的配对码", StepNeed.PAIR, url.port, url.isHttps))
                    }
                } finally {
                    pairing = false
                }
            }
        }
    }

    fun connectWithKey(key: String) {
        val url = address ?: return
        if (pairing || checking || signingIn) return
        val token = ++opSeq
        pairing = true
        pairError = ""
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                try {
                    client.connectWithKey(url, key)
                    if (token == opSeq) connectedLocked(url, rediscover = false, token = token)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (token == opSeq) pairError = nasFailure(e)
                } finally {
                    pairing = false
                }
            }
        }
    }

    private suspend fun connectedLocked(url: HttpUrl, rediscover: Boolean, token: Long) {
        app.nasMedia.resume()
        set(NasServiceKind.DOWNLOAD, ready())
        if (rediscover || !known(url) || profile.address != url.toString()) {
            inspectLocked(url, passive = false, token = token)
            return
        }
        // The NAS may now name its real ports and shares. Look again at those, and at any search this interrupts.
        if (client.capabilities.services == null || !known(url)) return
        val retry = listOf(NasServiceKind.WEBDAV, NasServiceKind.SMB, NasServiceKind.OPENLIST).filter { kind ->
            val state = this[kind].state
            state == StepState.CHECKING || (state != StepState.READY && hint(kind) != null)
        }
        if (retry.isEmpty()) return
        look(url, retry, token)
        if (token == opSeq) signInAll(token = token)
    }

    fun disconnectService() {
        work?.cancel()
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                try {
                    client.disconnect()
                    set(NasServiceKind.DOWNLOAD, ServiceStep())
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    message = "无法保存断开状态，请重试"
                }
            }
        }
    }

    // ── File services ──

    /** One account for every service that was found. Services with an account of their own are left alone. */
    fun signIn(username: String, password: String) {
        if (signingIn || checking || pairing) return
        if (profile.locked || target?.let { !known(it) } == true) {
            message = "请解锁手机并重新检查 NAS 地址后再登录"
            return
        }
        val name = username.trim()
        val secret = password.ifEmpty { if (name == profile.username) profile.password else "" }
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                try {
                    nas.editProfile { it.copy(username = name, password = secret, passwordSaved = secret.isNotEmpty()) }
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    message = "无法安全保存密码，请解锁手机后重试"
                    return@withLock
                }
                signInAll(force = true, token = token)
            }
        }
    }

    fun chooseShare(share: String) {
        val name = share.trim().replace('\\', '/').trim('/')
        if (name.isEmpty() || !validNasPath(name)) { message = "请输入共享文件夹的名称，例如 video"; return }
        if (checking || pairing || signingIn) return
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                signIn(NasServiceKind.SMB, name, token = token)
            }
        }
    }

    /** One service with the shared account, for a row that was left alone so far. */
    fun connect(kind: NasServiceKind) {
        if (checking || pairing || signingIn) return
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                signIn(kind, force = true, useShared = true, token = token)
            }
        }
    }

    /** Re-checks only services invalidated after editing a single connection elsewhere. */
    fun recheckPending() {
        val kinds = pendingRecheck.toList()
        if (kinds.isEmpty()) return
        val url = address
        pendingRecheck = emptySet()
        if (url == null || checking || pairing || signingIn) return
        val token = ++opSeq
        work = scope.launch {
            opMutex.withLock {
                if (token != opSeq) return@withLock
                look(url, kinds, token)
                if (token != opSeq) return@withLock
                if (kinds.any { it != NasServiceKind.DOWNLOAD } && known(url)) {
                    signingIn = true
                    try {
                        coroutineScope {
                            kinds.filter { it != NasServiceKind.DOWNLOAD }.forEach { kind ->
                                val linked = kind.protocol?.let { nas.connections.linkedTo(profile, it) } != null
                                if (this@NasSetup[kind].state == StepState.ACTION && linked) {
                                    launch { signIn(kind, token = token) }
                                }
                            }
                        }
                    } finally {
                        signingIn = false
                    }
                }
            }
        }
    }

    /** What the manual editor starts from: the real connection, or everything that is already known about it. */
    fun draft(kind: NasServiceKind): NasConnection? = kind.protocol?.let { protocol ->
        nas.connections.linkedTo(profile, protocol) ?: defaultConnection(protocol, profile, client.name, hint(kind),
            this[kind].port.takeIf { it > 0 } ?: 1, this[kind].tls, System.currentTimeMillis())
    }

    private fun hint(kind: NasServiceKind): NasServiceHint? = client.capabilities.services?.takeIf { client.connected }?.let { services ->
        when (kind) {
            NasServiceKind.WEBDAV -> services.webdav
            NasServiceKind.SMB -> services.smb
            NasServiceKind.OPENLIST -> services.openlist
            NasServiceKind.DOWNLOAD -> null
        }
    }

    private suspend fun signInAll(force: Boolean = false, passive: Boolean = false, token: Long = opSeq) {
        signingIn = true
        try {
            coroutineScope {
                listOf(NasServiceKind.WEBDAV, NasServiceKind.SMB, NasServiceKind.OPENLIST).forEach { kind ->
                    val linked = kind.protocol?.let { nas.connections.linkedTo(profile, it) }
                    val state = this@NasSetup[kind].state
                    val isShared = linked != null && linked.id in profile.shared
                    val shouldTry = (state == StepState.ACTION && (linked != null || !passive)) ||
                        (force && state == StepState.READY && isShared)
                    if (shouldTry) launch { signIn(kind, force = force, token = token) }
                }
            }
        } finally {
            signingIn = false
        }
    }

    private suspend fun signIn(
        kind: NasServiceKind,
        share: String = "",
        force: Boolean = false,
        useShared: Boolean = false,
        token: Long = opSeq,
    ) {
        if (token != opSeq) return
        val protocol = kind.protocol ?: return
        if (target?.let { !known(it) } == true) return
        val step = this[kind]
        val linked = nas.connections.linkedTo(profile, protocol)
        val own = !useShared && linked != null && linked.id !in profile.shared
        if ((own && linked?.locked == true) || (!own && profile.locked)) {
            set(kind, step.copy(state = StepState.ACTION, message = "请解锁手机后重新检查连接", need = StepNeed.ACCOUNT))
            return
        }
        val candidate = when {
            linked == null -> defaultConnection(protocol, profile, client.name, hint(kind), step.port, step.tls, System.currentTimeMillis())
            own -> linked
            // A lost or unsaved shared password must not replace one that still works unless explicitly switching to shared.
            !useShared && profile.password.isEmpty() && linked.password.isNotEmpty() -> linked
            useShared && profile.username.isEmpty() -> linked.copy(username = "", password = "", passwordRequired = false, locked = false)
            else -> linked.usingAccount(profile)
        }.let { if (share.isEmpty()) it else it.copy(basePath = share) }
        fun waiting(message: String, need: StepNeed) = set(kind, step.copy(state = StepState.ACTION, message = message, need = need))

        // Without an account there is nothing to try, unless the service does not ask for one.
        if (candidate.needsPassword) return waiting("密码没有保存，请重新输入", StepNeed.ACCOUNT)
        if (candidate.username.isEmpty() && candidate.password.isEmpty() && step.need == StepNeed.ACCOUNT && !force) {
            return waiting("需要登录", StepNeed.ACCOUNT)
        }
        if (protocol == NasProtocol.SMB && candidate.basePath.isEmpty()) return waiting("选择一个共享文件夹", StepNeed.SHARE)

        set(kind, step.copy(state = StepState.CHECKING, message = "正在登录…"))
        try {
            val folders = withContext(Dispatchers.IO) { NasSessions.open(candidate).use { it.list("") } }
                .filter { it.isDirectory }.map { it.name }
            if (token != opSeq) return
            if (candidate != linked || (useShared && linked.id !in profile.shared)) {
                nas.adopt(candidate, shared = !own)
            }
            if (protocol == NasProtocol.WEBDAV && candidate.basePath.isEmpty()) shares = folders.take(40)
            set(kind, step.copy(state = StepState.READY, message = when (protocol) {
                NasProtocol.SMB -> "已连接 · ${candidate.basePath}"
                else -> "已连接 · 端口 ${candidate.port}"
            }, need = StepNeed.NONE))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (token != opSeq) return
            val reason = connectionFailure(e, protocol)
            waiting(reason, if (protocol == NasProtocol.SMB && "共享文件夹" in reason) StepNeed.SHARE else StepNeed.ACCOUNT)
        }
    }

    /** A connection was edited or deleted elsewhere: re-check its state the next time this page is shown. */
    fun invalidate(protocol: NasProtocol) {
        val kind = NasServiceKind.of(protocol)
        steps = steps - kind
        pendingRecheck = pendingRecheck + kind
    }
}
