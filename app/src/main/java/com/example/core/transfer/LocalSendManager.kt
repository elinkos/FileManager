package com.example.core.transfer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import com.example.core.archive.ArchiveManager
import com.example.core.backend.HashUtils
import com.example.core.backend.IoDispatchers
import com.example.core.database.AppDatabase
import com.example.core.database.PendingIntakeEntity
import com.example.core.database.TransferMessageEntity
import com.example.core.database.TransferRecordEntity
import com.example.core.model.*
import com.example.core.prefs.PreferencesRepository
import com.example.core.resolver.MetadataSampler
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class IncomingTransferPrompt(
    val sessionId: String,
    val peerAlias: String,
    val peerFingerprint: String,
    val offeredFiles: List<IncomingFileOffer>,
    val collectionTitle: String? = null,
    val deferred: CompletableDeferred<IncomingTransferDecision?>
) {
    val filesCount: Int get() = offeredFiles.size
    val totalBytes: Long get() = offeredFiles.sumOf { it.size }
    val fileNames: List<String> get() = offeredFiles.map { it.fileName }
}

data class ReverseShareState(
    val active: Boolean = false,
    val url: String? = null,
    val title: String = "",
    val fileCount: Int = 0,
    val remainingSeconds: Int = 0
)

private data class ActiveReceiveSession(
    val sessionId: String,
    val recordId: Long,
    val messageId: Long,
    val peerAlias: String,
    val peerFingerprint: String,
    val targetDir: File,
    val disposition: ReceiveDisposition,
    val collectionTitle: String?,
    val collectionType: CollectionType,
    val expectedFiles: MutableMap<String, Triple<String, Long, String>>,
    val receivedFiles: MutableList<File> = mutableListOf(),
    val partFiles: MutableList<File> = mutableListOf()
)

class LocalSendManager(
    private val context: Context,
    private val db: AppDatabase,
    private val archiveManager: ArchiveManager,
    private val scope: CoroutineScope,
    private val prefsRepo: PreferencesRepository? = null
) {
    companion object {
        const val PORT = 53317
        const val MULTICAST_ADDR = "224.0.0.167"
        private const val REVERSE_SHARE_TTL_SECONDS = 600
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    val localFingerprint: String by lazy {
        val raw = "${Build.MODEL}_${Build.DEVICE}_${context.packageName}"
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16).uppercase()
    }

    private val _peers = MutableStateFlow<List<LocalSendPeer>>(emptyList())
    val peers: StateFlow<List<LocalSendPeer>> = _peers.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _multicastLockHeld = MutableStateFlow(false)
    val multicastLockHeld: StateFlow<Boolean> = _multicastLockHeld.asStateFlow()

    private val _incomingPrompt = MutableStateFlow<IncomingTransferPrompt?>(null)
    val incomingPrompt: StateFlow<IncomingTransferPrompt?> = _incomingPrompt.asStateFlow()

    private val _statusMessage = MutableStateFlow("未开启局域网发现")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _reverseShare = MutableStateFlow(ReverseShareState())
    val reverseShare: StateFlow<ReverseShareState> = _reverseShare.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryJob: Job? = null
    private var serverJob: Job? = null
    private var reverseCountdownJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private var currentAlias: String = Build.MODEL ?: "Android 设备"
    private val activeSessions = ConcurrentHashMap<String, ActiveReceiveSession>()
    private val sharedDownloads = ConcurrentHashMap<String, File>()

    fun startDiscoveryAndServer(alias: String) {
        currentAlias = alias
        if (_isDiscovering.value) return
        _isDiscovering.value = true
        _statusMessage.value = "正在监听 224.0.0.167:$PORT ..."

        acquireMulticastLock()
        startHttpServer()

        discoveryJob = scope.launch(Dispatchers.IO) {
            val listenJob = launch { listenUdpMulticast() }
            val announceJob = launch {
                while (isActive) {
                    sendUdpAnnounce()
                    delay(4000L)
                }
            }
            listenJob.join()
            announceJob.cancel()
        }
    }

    fun stopDiscoveryAndServer() {
        stopReverseBrowserShare()
        _isDiscovering.value = false
        discoveryJob?.cancel()
        discoveryJob = null
        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        releaseMulticastLock()
        _statusMessage.value = "已停止发现服务"
    }

    fun startReverseBrowserShare(title: String, files: List<File>, alias: String): Result<String> {
        val valid = files.filter { it.exists() && it.isFile }
        if (valid.isEmpty()) return Result.failure(IllegalStateException("没有可分享的文件"))
        val localIp = getLocalWifiIp()
            ?: return Result.failure(IllegalStateException("未检测到本地 Wi-Fi 局域网 IP（浏览器共享仅限 Wi-Fi 内网）"))

        startDiscoveryAndServer(alias)
        sharedDownloads.clear()
        valid.forEachIndexed { idx, file ->
            sharedDownloads["d_$idx"] = file
        }
        val url = "http://$localIp:$PORT/"
        _reverseShare.value = ReverseShareState(
            active = true,
            url = url,
            title = title,
            fileCount = valid.size,
            remainingSeconds = REVERSE_SHARE_TTL_SECONDS
        )
        reverseCountdownJob?.cancel()
        reverseCountdownJob = scope.launch {
            var rem = REVERSE_SHARE_TTL_SECONDS
            while (rem > 0 && isActive && _reverseShare.value.active) {
                delay(1000L)
                rem--
                _reverseShare.update { it.copy(remainingSeconds = rem) }
            }
            if (_reverseShare.value.active) {
                stopReverseBrowserShare()
            }
        }
        return Result.success(url)
    }

    fun stopReverseBrowserShare() {
        reverseCountdownJob?.cancel()
        reverseCountdownJob = null
        sharedDownloads.clear()
        _reverseShare.value = ReverseShareState()
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                val lock = wm.createMulticastLock("FolioVaultLocalSend")
                lock.setReferenceCounted(false)
                lock.acquire()
                multicastLock = lock
                _multicastLockHeld.value = lock.isHeld
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
        _multicastLockHeld.value = false
    }

    private fun buildRegisterJson(announce: Boolean = true): String {
        return JSONObject().apply {
            put("alias", currentAlias)
            put("version", "2.0")
            put("deviceModel", Build.MODEL ?: "Android")
            put("deviceType", "mobile")
            put("fingerprint", localFingerprint)
            put("port", PORT)
            put("protocol", "http")
            put("download", _reverseShare.value.active)
            put("announce", announce)
            put("capabilities", JSONArray(listOf("collection_manifest_v1")))
        }.toString()
    }

    private fun sendUdpAnnounce() {
        runCatching {
            val bytes = buildRegisterJson(announce = true).toByteArray(Charsets.UTF_8)
            val group = InetAddress.getByName(MULTICAST_ADDR)
            DatagramSocket().use { sock ->
                val pkt = DatagramPacket(bytes, bytes.size, group, PORT)
                sock.send(pkt)
            }
        }
    }

    private suspend fun listenUdpMulticast() {
        var sock: MulticastSocket? = null
        try {
            sock = MulticastSocket(PORT).apply {
                reuseAddress = true
                soTimeout = 3000
                joinGroup(InetAddress.getByName(MULTICAST_ADDR))
            }
            val buf = ByteArray(8192)
            while (currentCoroutineContext().isActive && _isDiscovering.value) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val json = JSONObject(text)
                    val fp = json.optString("fingerprint")
                    if (fp.isNotBlank() && fp != localFingerprint) {
                        val peerIp = pkt.address.hostAddress ?: continue
                        val peerPort = json.optInt("port", PORT)
                        val proto = json.optString("protocol", "http")
                        val caps = json.optJSONArray("capabilities")
                        val isCustom = caps != null && (0 until caps.length()).any {
                            caps.optString(it) == "collection_manifest_v1"
                        }
                        val trusted = isPeerTrusted(fp)
                        val peer = LocalSendPeer(
                            fingerprint = fp,
                            alias = json.optString("alias", peerIp),
                            ip = peerIp,
                            port = peerPort,
                            protocol = proto,
                            deviceModel = json.optString("deviceModel", "Unknown"),
                            isCustomApp = isCustom,
                            isTrusted = trusted
                        )
                        upsertPeer(peer)
                        if (json.optBoolean("announce", false)) {
                            scope.launch(Dispatchers.IO) { registerWithPeer(peerIp, peerPort, proto) }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (e: Throwable) {
            _statusMessage.value = "多播受限(${e.message ?: "请尝试HTTP扫描或手动输入IP"})"
        } finally {
            runCatching { sock?.close() }
        }
    }

    suspend fun scanSubnetFallback(): Int = withContext(Dispatchers.IO) {
        val localIp = getLocalWifiIp() ?: return@withContext 0
        val prefix = localIp.substringBeforeLast('.')
        var found = 0
        _statusMessage.value = "多播回退：正在探测 $prefix.1~254 ..."
        coroutineScope {
            val semaphore = kotlinx.coroutines.sync.Semaphore(24)
            (1..254).map { host ->
                async {
                    val ip = "$prefix.$host"
                    if (ip == localIp) return@async
                    semaphore.acquire()
                    try {
                        if (probeManualIp(ip, PORT).isSuccess) found++
                    } finally {
                        semaphore.release()
                    }
                }
            }.awaitAll()
        }
        _statusMessage.value = "HTTP 探测完成，发现 $found 台设备"
        found
    }

    suspend fun probeManualIp(ip: String, port: Int = PORT): Result<LocalSendPeer> = withContext(Dispatchers.IO) {
        runCatching {
            val peer = registerWithPeer(ip.trim(), port, "http")
                ?: throw IllegalStateException("无法连接 $ip:$port，请检查 AP 隔离、VPN 或防火墙")
            upsertPeer(peer)
            peer
        }
    }

    private suspend fun registerWithPeer(ip: String, port: Int, proto: String): LocalSendPeer? {
        return runCatching {
            val url = "$proto://$ip:$port/api/localsend/v2/register"
            val req = Request.Builder()
                .url(url)
                .post(buildRegisterJson(announce = false).toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val fp = json.optString("fingerprint", ip)
                if (fp == localFingerprint) return null
                val caps = json.optJSONArray("capabilities")
                val isCustom = caps != null && (0 until caps.length()).any {
                    caps.optString(it) == "collection_manifest_v1"
                }
                val trusted = isPeerTrusted(fp)
                LocalSendPeer(
                    fingerprint = fp,
                    alias = json.optString("alias", ip),
                    ip = ip,
                    port = port,
                    protocol = proto,
                    deviceModel = json.optString("deviceModel", "LocalSend"),
                    isCustomApp = isCustom,
                    isTrusted = trusted
                )
            }
        }.getOrNull()
    }

    private suspend fun isPeerTrusted(fp: String): Boolean {
        val repo = prefsRepo ?: return false
        return runCatching { fp in repo.prefsFlow.first().trustedPeerFingerprints }.getOrDefault(false)
    }

    fun refreshPeerTrustFlags(trustedSet: Set<String>) {
        _peers.update { list -> list.map { it.copy(isTrusted = it.fingerprint in trustedSet) } }
    }

    private fun upsertPeer(peer: LocalSendPeer) {
        _peers.update { current ->
            val filtered = current.filterNot { it.fingerprint == peer.fingerprint || it.ip == peer.ip }
            listOf(peer) + filtered
        }
    }

    fun respondIncomingPrompt(decision: IncomingTransferDecision?) {
        val prompt = _incomingPrompt.value ?: return
        prompt.deferred.complete(decision)
        _incomingPrompt.value = null
    }

    fun respondIncomingPrompt(accept: Boolean) {
        val prompt = _incomingPrompt.value ?: return
        val decision = if (accept) {
            IncomingTransferDecision(acceptedFileIds = prompt.offeredFiles.map { it.fileId }.toSet())
        } else null
        respondIncomingPrompt(decision)
    }

    suspend fun sendTextMessage(
        peer: LocalSendPeer,
        text: String,
        kind: ChatMessageKind = ChatMessageKind.TEXT
    ): Result<Unit> = withContext(IoDispatchers.scan) {
        runCatching {
            val clean = text.trim()
            if (clean.isEmpty()) throw IllegalStateException("消息内容不能为空")
            val msgId = db.transferDao().insertMessage(
                TransferMessageEntity(
                    peerFingerprint = peer.fingerprint,
                    peerAlias = peer.alias,
                    direction = TransferDirection.SEND,
                    kind = kind,
                    textContent = clean,
                    status = TransferStatus.PENDING
                )
            )
            try {
                if (peer.isCustomApp) {
                    val baseUrl = "${peer.protocol}://${peer.ip}:${peer.port}"
                    val payload = JSONObject().apply {
                        put("info", JSONObject(buildRegisterJson(false)))
                        put("kind", kind.name)
                        put("text", clean)
                    }.toString()
                    val req = Request.Builder()
                        .url("$baseUrl/api/localsend/v2/message")
                        .post(payload.toRequestBody("application/json".toMediaType()))
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("发送消息失败: HTTP ${resp.code}")
                    }
                    db.transferDao().updateMessage(msgId, TransferStatus.COMPLETED)
                } else {
                    // Fallback for standard LocalSend peers: wrap text as small .txt file
                    val tmpNote = File(context.cacheDir, "note_${System.currentTimeMillis() % 100000}.txt").apply {
                        writeText(clean, Charsets.UTF_8)
                    }
                    try {
                        sendFilesInternal(peer, listOf(tmpNote), logChatMessage = false).getOrThrow()
                        db.transferDao().updateMessage(msgId, TransferStatus.COMPLETED)
                    } finally {
                        tmpNote.delete()
                    }
                }
            } catch (t: Throwable) {
                db.transferDao().updateMessage(msgId, TransferStatus.FAILED)
                throw t
            }
        }
    }

    suspend fun sendFiles(
        peer: LocalSendPeer,
        files: List<File>,
        packAsZipForStandardPeer: Boolean = false,
        collectionTitle: String? = null,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> }
    ): Result<Unit> = sendFilesInternal(peer, files, packAsZipForStandardPeer, collectionTitle, logChatMessage = true, onProgress)

    private suspend fun sendFilesInternal(
        peer: LocalSendPeer,
        files: List<File>,
        packAsZipForStandardPeer: Boolean = false,
        collectionTitle: String? = null,
        logChatMessage: Boolean = true,
        onProgress: (String, Int, Int) -> Unit = { _, _, _ -> }
    ): Result<Unit> = withContext(IoDispatchers.heavy) {
        runCatching {
            val actualFiles = if (packAsZipForStandardPeer && !peer.isCustomApp && files.size > 1) {
                val cacheZip = File(context.cacheDir, "${collectionTitle ?: "collection"}_${System.currentTimeMillis()}.zip")
                onProgress("正在 STORE 打包合集...", 0, files.size)
                archiveManager.createZip(files, cacheZip, includeHidden = false, storeOnly = true).getOrThrow()
                listOf(cacheZip)
            } else {
                files.filter { it.exists() && it.isFile }
            }

            if (actualFiles.isEmpty()) throw IllegalStateException("没有可发送的文件")
            val totalBytes = actualFiles.sumOf { it.length() }
            val recordId = db.transferDao().insertRecord(
                TransferRecordEntity(
                    direction = TransferDirection.SEND,
                    sessionId = "pending",
                    peerFingerprint = peer.fingerprint,
                    peerAlias = peer.alias,
                    isPeerCustomApp = peer.isCustomApp,
                    filesCount = actualFiles.size,
                    totalBytes = totalBytes,
                    status = TransferStatus.PENDING
                )
            )
            val filesMetaJson = JSONArray().apply {
                actualFiles.take(30).forEach { f ->
                    put(JSONObject().apply {
                        put("name", f.name)
                        put("size", f.length())
                        put("path", f.absolutePath)
                    })
                }
            }.toString()
            val chatMsgId = if (logChatMessage) {
                db.transferDao().insertMessage(
                    TransferMessageEntity(
                        peerFingerprint = peer.fingerprint,
                        peerAlias = peer.alias,
                        direction = TransferDirection.SEND,
                        kind = if (collectionTitle != null) ChatMessageKind.COLLECTION_BATCH else ChatMessageKind.FILE_BATCH,
                        textContent = collectionTitle ?: "发送 ${actualFiles.size} 个文件",
                        filesJson = filesMetaJson,
                        totalBytes = totalBytes,
                        status = TransferStatus.PENDING
                    )
                )
            } else null

            try {
                val filesObj = JSONObject()
                val fileIdMap = mutableMapOf<String, File>()
                actualFiles.forEachIndexed { idx, f ->
                    val fid = "f_${idx}_${f.name.hashCode()}"
                    fileIdMap[fid] = f
                    filesObj.put(fid, JSONObject().apply {
                        put("id", fid)
                        put("fileName", f.name)
                        put("size", f.length())
                        put("fileType", "application/octet-stream")
                    })
                }

                val preparePayload = JSONObject().apply {
                    put("info", JSONObject(buildRegisterJson(false)))
                    put("files", filesObj)
                    if (collectionTitle != null) put("collectionTitle", collectionTitle)
                }.toString()

                val baseUrl = "${peer.protocol}://${peer.ip}:${peer.port}"
                val prepReq = Request.Builder()
                    .url("$baseUrl/api/localsend/v2/prepare-upload")
                    .post(preparePayload.toRequestBody("application/json".toMediaType()))
                    .build()

                val (sessionId, tokens) = httpClient.newCall(prepReq).execute().use { resp ->
                    if (resp.code == 403) throw IllegalStateException("对方拒绝接收")
                    if (!resp.isSuccessful) throw IllegalStateException("协商失败: HTTP ${resp.code}")
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val sid = json.getString("sessionId")
                    val tokObj = json.getJSONObject("files")
                    val map = mutableMapOf<String, String>()
                    tokObj.keys().forEach { k -> map[k] = tokObj.getString(k) }
                    sid to map
                }

                var sentCount = 0
                val selectedEntries = fileIdMap.filterKeys { it in tokens }
                for ((fid, file) in selectedEntries) {
                    val token = tokens[fid] ?: continue
                    onProgress("发送 ${file.name}", sentCount, selectedEntries.size)
                    val uploadReq = Request.Builder()
                        .url("$baseUrl/api/localsend/v2/upload?sessionId=$sessionId&fileId=$fid&token=$token")
                        .post(fileRequestBody(file))
                        .build()
                    httpClient.newCall(uploadReq).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("上传 ${file.name} 失败: HTTP ${resp.code}")
                    }
                    sentCount++
                }
                db.transferDao().updateRecordStatus(recordId, TransferStatus.COMPLETED)
                if (chatMsgId != null) db.transferDao().updateMessage(chatMsgId, TransferStatus.COMPLETED)
                onProgress("全部发送完成 ($sentCount/${fileIdMap.size})", sentCount, selectedEntries.size)
            } catch (t: Throwable) {
                db.transferDao().updateRecordStatus(recordId, TransferStatus.FAILED, t.message)
                if (chatMsgId != null) db.transferDao().updateMessage(chatMsgId, TransferStatus.FAILED)
                throw t
            }
        }
    }

    private fun fileRequestBody(file: File): RequestBody = object : RequestBody() {
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = file.length()
        override fun writeTo(sink: BufferedSink) {
            file.inputStream().use { ins ->
                val buf = ByteArray(32 * 1024)
                var read: Int
                while (ins.read(buf).also { read = it } != -1) {
                    sink.write(buf, 0, read)
                }
            }
        }
    }

    private fun startHttpServer() {
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PORT))
                }
                serverSocket = ss
                while (isActive && _isDiscovering.value) {
                    val client = ss.accept()
                    launch { handleClientSocket(client) }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun handleClientSocket(socket: Socket) {
        socket.use { s ->
            val input = BufferedInputStream(s.getInputStream())
            val output = BufferedOutputStream(s.getOutputStream())
            val headerBytes = readHttpHeaders(input) ?: return
            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val reqLine = lines.firstOrNull() ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val pathWithQuery = parts[1]
            val path = pathWithQuery.substringBefore('?')
            val queryParams = parseQuery(pathWithQuery.substringAfter('?', ""))
            val contentLength = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()?.toLongOrNull() ?: 0L

            when (path) {
                "/" -> {
                    readFixedBytes(input, contentLength)
                    val rs = _reverseShare.value
                    if (!rs.active) {
                        writeHttpHtml(output, 403, "<html><body><h3>文件管理器局域网浏览器共享未开启或已过期</h3></body></html>")
                        return
                    }
                    val listHtml = buildString {
                        append("<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>")
                        append("<title>${escapeHtml(rs.title)}</title>")
                        append("<style>body{font-family:sans-serif;max-width:680px;margin:24px auto;padding:0 16px;background:#f8fafc;color:#0f172a}")
                        append(".card{background:#fff;border:1px solid #e2e8f0;border-radius:12px;padding:12px 16px;margin:10px 0;display:flex;justify-content:space-between;align-items:center}")
                        append("a.btn{background:#0f766e;color:#fff;padding:8px 14px;border-radius:8px;text-decoration:none;font-size:14px}</style></head><body>")
                        append("<h2>${escapeHtml(rs.title)}</h2>")
                        append("<p>来自 ${escapeHtml(currentAlias)} · 共 ${sharedDownloads.size} 个文件 · 剩余有效时间 ${rs.remainingSeconds}s</p>")
                        sharedDownloads.entries.sortedBy { it.key }.forEach { (fid, file) ->
                            append("<div class='card'><div><b>${escapeHtml(file.name)}</b><br><small>${HashUtils.formatSize(file.length())}</small></div>")
                            append("<a class='btn' href='/api/localsend/v2/download?fileId=$fid'>下载</a></div>")
                        }
                        append("</body></html>")
                    }
                    writeHttpHtml(output, 200, listHtml)
                }
                "/api/localsend/v2/download", "/api/localsend/v1/download" -> {
                    readFixedBytes(input, contentLength)
                    if (!_reverseShare.value.active) {
                        writeHttpJson(output, 403, """{"message":"Browser share inactive"}""")
                        return
                    }
                    val fid = queryParams["fileId"].orEmpty()
                    val file = sharedDownloads[fid]
                    if (file == null || !file.exists() || !file.isFile) {
                        writeHttpJson(output, 404, """{"message":"File not found"}""")
                        return
                    }
                    val encodedName = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
                    val hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/octet-stream\r\n" +
                        "Content-Length: ${file.length()}\r\n" +
                        "Content-Disposition: attachment; filename*=UTF-8''$encodedName\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(hdr.toByteArray(Charsets.UTF_8))
                    file.inputStream().use { ins ->
                        val buf = ByteArray(32 * 1024)
                        var r: Int
                        while (ins.read(buf).also { r = it } != -1) {
                            output.write(buf, 0, r)
                        }
                    }
                    output.flush()
                }
                "/api/localsend/v2/register" -> {
                    readFixedBytes(input, contentLength)
                    writeHttpJson(output, 200, buildRegisterJson(announce = false))
                }
                "/api/localsend/v2/message" -> {
                    val bodyStr = String(readFixedBytes(input, contentLength), Charsets.UTF_8)
                    val json = JSONObject(bodyStr)
                    val info = json.optJSONObject("info")
                    val peerAlias = info?.optString("alias", "未知设备") ?: "未知设备"
                    val peerFp = info?.optString("fingerprint", "unknown") ?: "unknown"
                    val peerIp = s.inetAddress?.hostAddress ?: peerFp
                    val kind = runCatching { ChatMessageKind.valueOf(json.optString("kind", "TEXT")) }.getOrDefault(ChatMessageKind.TEXT)
                    val text = json.optString("text", "")
                    if (peerFp != "unknown" && peerFp != localFingerprint) {
                        upsertPeer(
                            LocalSendPeer(
                                fingerprint = peerFp,
                                alias = peerAlias,
                                ip = peerIp,
                                port = info?.optInt("port", PORT) ?: PORT,
                                isCustomApp = true,
                                isTrusted = isPeerTrusted(peerFp)
                            )
                        )
                    }
                    db.transferDao().insertMessage(
                        TransferMessageEntity(
                            peerFingerprint = peerFp,
                            peerAlias = peerAlias,
                            direction = TransferDirection.RECEIVE,
                            kind = kind,
                            textContent = text,
                            status = TransferStatus.COMPLETED
                        )
                    )
                    writeHttpJson(output, 200, """{"status":"ok"}""")
                }
                "/api/localsend/v2/prepare-upload" -> {
                    val bodyStr = String(readFixedBytes(input, contentLength), Charsets.UTF_8)
                    val json = JSONObject(bodyStr)
                    val info = json.optJSONObject("info")
                    val peerAlias = info?.optString("alias", "未知设备") ?: "未知设备"
                    val peerFp = info?.optString("fingerprint", "unknown") ?: "unknown"
                    val incomingCollectionTitle = json.optString("collectionTitle").takeIf { it.isNotBlank() }
                    val filesObj = json.getJSONObject("files")

                    val offers = mutableListOf<IncomingFileOffer>()
                    filesObj.keys().forEach { fid ->
                        val f = filesObj.getJSONObject(fid)
                        offers.add(
                            IncomingFileOffer(
                                fileId = fid,
                                fileName = f.getString("fileName"),
                                size = f.optLong("size", 0L),
                                mimeType = f.optString("fileType", "application/octet-stream")
                            )
                        )
                    }

                    val sid = UUID.randomUUID().toString().take(12)
                    val autoAccept = isPeerTrusted(peerFp)
                    val decision = if (autoAccept) {
                        IncomingTransferDecision(
                            acceptedFileIds = offers.map { it.fileId }.toSet(),
                            disposition = ReceiveDisposition.PENDING_INTAKE,
                            targetCollectionName = incomingCollectionTitle
                        )
                    } else {
                        val deferred = CompletableDeferred<IncomingTransferDecision?>()
                        _incomingPrompt.value = IncomingTransferPrompt(
                            sessionId = sid,
                            peerAlias = peerAlias,
                            peerFingerprint = peerFp,
                            offeredFiles = offers,
                            collectionTitle = incomingCollectionTitle,
                            deferred = deferred
                        )
                        val res = withTimeoutOrNull(90_000L) { deferred.await() }
                        _incomingPrompt.value = null
                        res
                    }

                    val acceptedIds = decision?.acceptedFileIds.orEmpty()
                    if (decision == null || acceptedIds.isEmpty()) {
                        db.transferDao().insertMessage(
                            TransferMessageEntity(
                                peerFingerprint = peerFp,
                                peerAlias = peerAlias,
                                direction = TransferDirection.RECEIVE,
                                kind = if (incomingCollectionTitle != null) ChatMessageKind.COLLECTION_BATCH else ChatMessageKind.FILE_BATCH,
                                textContent = "已拒绝接收 (${offers.size} 个文件)",
                                totalBytes = offers.sumOf { it.size },
                                status = TransferStatus.REJECTED
                            )
                        )
                        writeHttpJson(output, 403, """{"message":"Rejected"}""")
                        return
                    }

                    if (decision.trustThisPeer && prefsRepo != null) {
                        if (!isPeerTrusted(peerFp)) {
                            prefsRepo.toggleTrustedPeer(peerFp)
                        }
                    }

                    val acceptedOffers = offers.filter { it.fileId in acceptedIds }
                    val expected = mutableMapOf<String, Triple<String, Long, String>>()
                    val respTokens = JSONObject()
                    var totalSize = 0L
                    acceptedOffers.forEach { offer ->
                        val tok = UUID.randomUUID().toString().take(12)
                        expected[offer.fileId] = Triple(offer.fileName, offer.size, tok)
                        respTokens.put(offer.fileId, tok)
                        totalSize += offer.size
                    }

                    val targetRoot = when (decision.disposition) {
                        ReceiveDisposition.DIRECT_FOLDER -> {
                            val custom = decision.targetFolderPath?.let { File(it) }
                            if (custom != null && (custom.exists() || custom.mkdirs())) custom
                            else File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LocalSendDirect").apply { mkdirs() }
                        }
                        else -> File(
                            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                            "LocalSendIntake/$sid"
                        ).apply { mkdirs() }
                    }

                    val recId = db.transferDao().insertRecord(
                        TransferRecordEntity(
                            direction = TransferDirection.RECEIVE,
                            sessionId = sid,
                            peerFingerprint = peerFp,
                            peerAlias = peerAlias,
                            filesCount = acceptedOffers.size,
                            totalBytes = totalSize,
                            status = TransferStatus.ACCEPTED
                        )
                    )
                    val filesMetaJson = JSONArray().apply {
                        acceptedOffers.take(30).forEach { o ->
                            put(JSONObject().apply {
                                put("name", o.fileName)
                                put("size", o.size)
                            })
                        }
                    }.toString()
                    val msgId = db.transferDao().insertMessage(
                        TransferMessageEntity(
                            peerFingerprint = peerFp,
                            peerAlias = peerAlias,
                            direction = TransferDirection.RECEIVE,
                            kind = if (incomingCollectionTitle != null) ChatMessageKind.COLLECTION_BATCH else ChatMessageKind.FILE_BATCH,
                            textContent = incomingCollectionTitle ?: "接收 ${acceptedOffers.size}/${offers.size} 个文件",
                            filesJson = filesMetaJson,
                            totalBytes = totalSize,
                            sessionId = sid,
                            disposition = decision.disposition,
                            status = TransferStatus.ACCEPTED,
                            localDirPath = targetRoot.absolutePath
                        )
                    )
                    activeSessions[sid] = ActiveReceiveSession(
                        sessionId = sid,
                        recordId = recId,
                        messageId = msgId,
                        peerAlias = peerAlias,
                        peerFingerprint = peerFp,
                        targetDir = targetRoot,
                        disposition = decision.disposition,
                        collectionTitle = decision.targetCollectionName ?: incomingCollectionTitle,
                        collectionType = decision.targetCollectionType,
                        expectedFiles = expected
                    )

                    val respBody = JSONObject().apply {
                        put("sessionId", sid)
                        put("files", respTokens)
                    }.toString()
                    writeHttpJson(output, 200, respBody)
                }
                "/api/localsend/v2/upload" -> {
                    val sid = queryParams["sessionId"].orEmpty()
                    val fid = queryParams["fileId"].orEmpty()
                    val tok = queryParams["token"].orEmpty()
                    val session = activeSessions[sid]
                    val spec = session?.expectedFiles?.get(fid)
                    if (session == null || spec == null || spec.third != tok) {
                        readFixedBytes(input, contentLength)
                        writeHttpJson(output, 403, """{"message":"Invalid session or token"}""")
                        return
                    }

                    val safeName = spec.first.substringAfterLast('/').ifBlank { "file_$fid" }
                    val partFile = File(session.targetDir, "$safeName.part")
                    val finalFile = File(session.targetDir, safeName)
                    session.partFiles.add(partFile)
                    streamToFile(input, partFile, contentLength)
                    partFile.renameTo(finalFile)
                    session.receivedFiles.add(finalFile)

                    if (session.receivedFiles.size >= session.expectedFiles.size) {
                        finalizeReceiveSession(session)
                    }
                    writeHttpJson(output, 200, """{"status":"ok"}""")
                }
                "/api/localsend/v2/cancel" -> {
                    val sid = queryParams["sessionId"].orEmpty()
                    readFixedBytes(input, contentLength)
                    activeSessions.remove(sid)?.let { s ->
                        s.partFiles.forEach { it.delete() }
                        db.transferDao().updateRecordStatus(s.recordId, TransferStatus.CANCELED)
                        db.transferDao().updateMessage(s.messageId, TransferStatus.CANCELED)
                    }
                    writeHttpJson(output, 200, """{"status":"canceled"}""")
                }
                else -> {
                    readFixedBytes(input, contentLength)
                    writeHttpJson(output, 404, """{"message":"Not Found"}""")
                }
            }
        }
    }

    private suspend fun finalizeReceiveSession(session: ActiveReceiveSession) {
        activeSessions.remove(session.sessionId)
        db.transferDao().updateRecordStatus(session.recordId, TransferStatus.COMPLETED)

        val files = session.receivedFiles
        val imgCount = files.count { MetadataSampler.isImage(it.name) }
        val audioCount = files.count { MetadataSampler.isAudio(it.name) }
        val videoCount = files.count { MetadataSampler.isVideo(it.name) }

        val (suggestedType, evidence, conf) = when {
            imgCount >= 3 -> Triple(CollectionType.COMIC, "接收批次含 $imgCount 张图片", 0.78f)
            audioCount >= 2 -> Triple(CollectionType.ALBUM, "接收批次含 $audioCount 首音频", 0.80f)
            videoCount >= 2 -> Triple(CollectionType.SERIES, "接收批次含 $videoCount 个视频", 0.78f)
            files.size == 1 && MetadataSampler.isArchive(files.first().name) ->
                Triple(CollectionType.ARCHIVE, "接收压缩包 ${files.first().name}", 0.82f)
            else -> Triple(CollectionType.PROJECT, "接收 ${files.size} 个文件自 ${session.peerAlias}", 0.62f)
        }

        when (session.disposition) {
            ReceiveDisposition.NEW_COLLECTION -> {
                val colName = session.collectionTitle?.takeIf { it.isNotBlank() } ?: "接收合集_${session.sessionId.take(4)}"
                val finalType = if (session.collectionType != CollectionType.UNKNOWN) session.collectionType else suggestedType
                val colId = db.collectionDao().upsert(
                    com.example.core.database.CollectionEntity(
                        name = colName,
                        type = finalType,
                        sourceType = CollectionSourceType.FOLDER,
                        confidence = 1.0f,
                        status = CollectionStatus.CONFIRMED,
                        backendType = BackendType.LOCAL,
                        sourcePath = session.targetDir.absolutePath,
                        coverPath = files.firstOrNull { MetadataSampler.isImage(it.name) }?.absolutePath,
                        memberCount = files.size,
                        totalSize = files.sumOf { it.length() },
                        sourceLabel = "LocalSend · ${session.peerAlias}",
                        userModified = true
                    )
                )
                val members = files.mapIndexed { idx, f ->
                    com.example.core.database.CollectionMemberEntity(
                        collectionId = colId,
                        filePath = f.absolutePath,
                        fileName = f.name,
                        mimeType = com.example.core.backend.LocalFileBackend.guessMime(f.name),
                        size = f.length(),
                        orderIndex = idx
                    )
                }
                db.collectionDao().insertMembers(members)
                db.transferDao().updateMessage(
                    id = session.messageId,
                    status = TransferStatus.COMPLETED,
                    disposition = ReceiveDisposition.NEW_COLLECTION,
                    collectionId = colId,
                    localDirPath = session.targetDir.absolutePath
                )
            }
            ReceiveDisposition.DIRECT_FOLDER -> {
                db.transferDao().updateMessage(
                    id = session.messageId,
                    status = TransferStatus.COMPLETED,
                    disposition = ReceiveDisposition.DIRECT_FOLDER,
                    localDirPath = session.targetDir.absolutePath
                )
            }
            ReceiveDisposition.PENDING_INTAKE -> {
                val pathsArr = JSONArray().apply { files.forEach { put(it.absolutePath) } }
                db.transferDao().insertPendingIntake(
                    PendingIntakeEntity(
                        transferId = session.recordId,
                        sourceLabel = "LocalSend · ${session.peerAlias}",
                        targetDirPath = session.targetDir.absolutePath,
                        filesJson = pathsArr.toString(),
                        fileCount = files.size,
                        totalBytes = files.sumOf { it.length() },
                        suggestedCollectionType = suggestedType,
                        suggestedEvidence = evidence,
                        confidence = conf,
                        status = PendingIntakeStatus.PENDING
                    )
                )
                db.transferDao().updateMessage(
                    id = session.messageId,
                    status = TransferStatus.COMPLETED,
                    disposition = ReceiveDisposition.PENDING_INTAKE,
                    localDirPath = session.targetDir.absolutePath
                )
            }
        }
    }

    private fun readHttpHeaders(input: BufferedInputStream): ByteArray? {
        val baos = ByteArrayOutputStream()
        var prev3 = 0; var prev2 = 0; var prev1 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            baos.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                return baos.toByteArray()
            }
            prev3 = prev2; prev2 = prev1; prev1 = b
            if (baos.size() > 64 * 1024) return null
        }
    }

    private fun readFixedBytes(input: InputStream, len: Long): ByteArray {
        if (len <= 0L) return ByteArray(0)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var rem = len
        while (rem > 0) {
            val r = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (r == -1) break
            out.write(buf, 0, r)
            rem -= r
        }
        return out.toByteArray()
    }

    private fun streamToFile(input: InputStream, out: File, len: Long) {
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { fos ->
            val buf = ByteArray(16 * 1024)
            var rem = len
            while (rem > 0) {
                val r = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (r == -1) break
                fos.write(buf, 0, r)
                rem -= r
            }
        }
    }

    private fun writeHttpJson(output: OutputStream, status: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val statusText = if (status == 200) "OK" else "Error"
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun writeHttpHtml(output: OutputStream, status: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val statusText = if (status == 200) "OK" else "Forbidden"
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { kv ->
            val idx = kv.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(kv.substring(0, idx), "UTF-8") to URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun getLocalWifiIp(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces().toList()
            val wifiFirst = interfaces.filter {
                val n = it.name.lowercase()
                n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("eth")
            }.flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
            wifiFirst?.hostAddress ?: interfaces
                .filterNot { it.name.lowercase().startsWith("rmnet") || it.name.lowercase().startsWith("tun") }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress
        }.getOrNull()
    }
}
