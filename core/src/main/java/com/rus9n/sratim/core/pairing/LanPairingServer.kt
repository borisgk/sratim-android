package com.rus9n.sratim.core.pairing

import android.content.Context
import android.os.Build
import android.util.Log
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.network.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class LanPairingServer private constructor(
    val pairingUrl: String,
    val localIp: String,
    val port: Int,
    val expiresAtEpochMs: Long,
    private val deviceName: String,
    private val sessionToken: String,
    private val keyMaterial: QrPairingCrypto.SessionKeyMaterial,
    private val serverSocket: ServerSocket,
    private val onClientConnected: () -> Unit,
    private val onVerifyingChanged: (Boolean) -> Unit,
    private val onSubmitServers: suspend (List<PairingServerEntryDto>) -> PairingSubmitResponseDto,
    private val onPairingCompleted: () -> Unit,
    private val onExpired: () -> Unit
) {
    companion object {
        private const val TAG = "LanPairingServer"
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L
        private const val SOCKET_READ_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_BYTES = 8_192
        private const val MAX_BODY_BYTES = 65_536

        fun start(
            context: Context,
            ttlMs: Long = DEFAULT_TTL_MS,
            onClientConnected: () -> Unit = {},
            onVerifyingChanged: (Boolean) -> Unit = {},
            onSubmitServers: suspend (List<PairingServerEntryDto>) -> PairingSubmitResponseDto,
            onPairingCompleted: () -> Unit,
            onExpired: () -> Unit
        ): LanPairingServer? {
            val localIp = NetworkUtils.findLocalLanIpv4(context.applicationContext) ?: run {
                Log.w(TAG, "No local Wi-Fi/Ethernet IPv4 interface available for QR pairing")
                return null
            }

            return try {
                val bindAddr = InetAddress.getByName(localIp)
                val serverSocket = ServerSocket(0, 16, bindAddr)
                val port = serverSocket.localPort
                val token = QrPairingCrypto.generateSessionToken()
                val keyMaterial = QrPairingCrypto.generateSessionKeyMaterial()
                val expiresAt = System.currentTimeMillis() + ttlMs
                val rawModel = Build.MODEL?.trim().orEmpty()
                val deviceName = rawModel.ifBlank { "Android TV" }
                val pairingUrl = "http://$localIp:$port/pair?t=$token"

                LanPairingServer(
                    pairingUrl = pairingUrl,
                    localIp = localIp,
                    port = port,
                    expiresAtEpochMs = expiresAt,
                    deviceName = deviceName,
                    sessionToken = token,
                    keyMaterial = keyMaterial,
                    serverSocket = serverSocket,
                    onClientConnected = onClientConnected,
                    onVerifyingChanged = onVerifyingChanged,
                    onSubmitServers = onSubmitServers,
                    onPairingCompleted = onPairingCompleted,
                    onExpired = onExpired
                ).also { it.beginListening(ttlMs) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start LAN pairing server", e)
                null
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopped = AtomicBoolean(false)
    private val submitMutex = Mutex()
    private var acceptJob: Job? = null
    private var expiryJob: Job? = null

    private fun beginListening(ttlMs: Long) {
        Log.i(TAG, "QR pairing server listening on $localIp:$port (TTL=${ttlMs / 1000}s)")

        expiryJob = scope.launch {
            delay(ttlMs.milliseconds)
            if (stopped.compareAndSet(false, true)) {
                Log.i(TAG, "QR pairing session expired")
                closeSocketQuietly()
                onExpired()
                scope.cancel()
            }
        }

        acceptJob = scope.launch {
            while (isActive && !stopped.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                } catch (e: Exception) {
                    if (!stopped.get()) {
                        Log.w(TAG, "Accept error on LAN pairing server", e)
                    }
                    break
                }

                launch {
                    handleClient(client)
                }
            }
        }
    }

    fun stop() {
        if (stopped.compareAndSet(false, true)) {
            Log.i(TAG, "Stopping QR pairing server on $localIp:$port")
            closeSocketQuietly()
            acceptJob?.cancel()
            expiryJob?.cancel()
            scope.cancel()
        }
    }

    private fun closeSocketQuietly() {
        try {
            serverSocket.close()
        } catch (_: Exception) {
        }
    }

    private class ParsedHttpRequest(
        val method: String,
        val path: String,
        val queryParams: Map<String, String>,
        val bodyBytes: ByteArray
    )

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        var triggerCompletionAfterClose = false
        try {
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val req = readHttpRequest(input)
            if (req == null) {
                writeJsonResponse(socket, 400, """{"ok":false,"error":"Malformed HTTP request"}""")
                return@withContext
            }

            if (stopped.get()) {
                writeJsonResponse(socket, 410, """{"ok":false,"error":"Pairing session has ended"}""")
                return@withContext
            }

            val queryToken = req.queryParams["t"]
            if (!QrPairingCrypto.tokensMatch(sessionToken, queryToken)) {
                writeJsonResponse(socket, 403, """{"ok":false,"error":"Invalid or expired pairing token"}""")
                return@withContext
            }

            when {
                req.method == "GET" && req.path == "/pair" -> {
                    onClientConnected()
                    val html = buildPairingHtml(
                        deviceName = deviceName,
                        token = sessionToken,
                        modulusHex = keyMaterial.modulusHex,
                        exponentHex = keyMaterial.exponentHex
                    )
                    writeHttpResponse(
                        socket = socket,
                        statusCode = 200,
                        contentType = "text/html; charset=utf-8",
                        bodyBytes = html.toByteArray(Charsets.UTF_8)
                    )
                }

                req.method == "GET" && req.path == "/pair/info" -> {
                    onClientConnected()
                    val remainingSec = ((expiresAtEpochMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                    val info = PairingInfoResponseDto(
                        ok = true,
                        app = "sratim-tv",
                        deviceName = deviceName,
                        publicKey = keyMaterial.publicKeyBase64,
                        expiresInSeconds = remainingSec
                    )
                    writeJsonResponse(socket, 200, NetworkClient.sharedGson.toJson(info))
                }

                req.method == "POST" && req.path == "/pair/submit" -> {
                    submitMutex.withLock {
                        if (stopped.get()) {
                            writeJsonResponse(socket, 410, """{"ok":false,"error":"Pairing session already completed"}""")
                            return@withLock
                        }

                        val bodyStr = req.bodyBytes.toString(Charsets.UTF_8)
                        val encryptedReq = try {
                            NetworkClient.sharedGson.fromJson(bodyStr, PairingEncryptedRequestDto::class.java)
                        } catch (_: Exception) {
                            null
                        }

                        if (encryptedReq == null || encryptedReq.chunks.isEmpty()) {
                            writeJsonResponse(socket, 400, """{"ok":false,"error":"Missing encrypted payload"}""")
                            return@withLock
                        }

                        val decryptedJson = try {
                            QrPairingCrypto.decryptPayload(encryptedReq.chunks, keyMaterial.keyPair.private)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to decrypt pairing payload", e)
                            writeJsonResponse(socket, 400, """{"ok":false,"error":"Failed to decrypt payload. Please refresh the QR code and try again."}""")
                            return@withLock
                        }

                        val payload = try {
                            NetworkClient.sharedGson.fromJson(decryptedJson, PairingPlaintextPayloadDto::class.java)
                        } catch (_: Exception) {
                            null
                        }

                        if (payload == null || !QrPairingCrypto.tokensMatch(sessionToken, payload.token)) {
                            writeJsonResponse(socket, 403, """{"ok":false,"error":"Session token mismatch"}""")
                            return@withLock
                        }

                        if (payload.servers.isEmpty()) {
                            writeJsonResponse(socket, 400, """{"ok":false,"error":"No server details provided"}""")
                            return@withLock
                        }

                        onVerifyingChanged(true)
                        val result = try {
                            onSubmitServers(payload.servers)
                        } catch (e: Exception) {
                            Log.w(TAG, "Error validating submitted servers", e)
                            PairingSubmitResponseDto(ok = false, error = "Unexpected error verifying server")
                        } finally {
                            onVerifyingChanged(false)
                        }

                        val status = if (result.ok) 200 else 422
                        writeJsonResponse(socket, status, NetworkClient.sharedGson.toJson(result))

                        if (result.ok) {
                            triggerCompletionAfterClose = true
                        }
                    }
                }

                else -> {
                    writeJsonResponse(socket, 404, """{"ok":false,"error":"Not found"}""")
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Client socket closed or failed", e)
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
            if (triggerCompletionAfterClose && stopped.compareAndSet(false, true)) {
                closeSocketQuietly()
                expiryJob?.cancel()
                onPairingCompleted()
                scope.cancel()
            }
        }
    }

    private fun readHttpRequest(input: InputStream): ParsedHttpRequest? {
        val headerBuf = ByteArrayOutputStream(512)
        var state = 0 // 0=none, 1=\r, 2=\r\n, 3=\r\n\r
        while (headerBuf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            headerBuf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        if (state != 4) return null

        val headerText = headerBuf.toByteArray().toString(Charsets.ISO_8859_1)
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null

        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val qIdx = rawTarget.indexOf('?')
        val rawPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val rawQuery = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""

        var contentLength = 0
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim().lowercase(Locale.US)
                if (name == "content-length") {
                    contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
                }
            }
        }

        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null
        val body = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val n = input.read(body, readTotal, contentLength - readTotal)
            if (n < 0) throw EOFException("Unexpected EOF while reading HTTP body")
            readTotal += n
        }

        return ParsedHttpRequest(
            method = method,
            path = rawPath,
            queryParams = parseQueryParams(rawQuery),
            bodyBytes = body
        )
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            try {
                val k = URLDecoder.decode(rawKey, "UTF-8")
                val v = URLDecoder.decode(rawVal, "UTF-8")
                result[k] = v
            } catch (_: Exception) {
            }
        }
        return result
    }

    private fun writeJsonResponse(socket: Socket, statusCode: Int, json: String) {
        writeHttpResponse(
            socket = socket,
            statusCode = statusCode,
            contentType = "application/json; charset=utf-8",
            bodyBytes = json.toByteArray(Charsets.UTF_8)
        )
    }

    private fun writeHttpResponse(
        socket: Socket,
        statusCode: Int,
        contentType: String,
        bodyBytes: ByteArray
    ) {
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            410 -> "Gone"
            422 -> "Unprocessable Entity"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        out.write(bodyBytes)
        out.flush()
    }

    private fun escapeHtml(input: String): String {
        return buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }
    }

    private fun buildPairingHtml(
        deviceName: String,
        token: String,
        modulusHex: String,
        exponentHex: String
    ): String {
        val safeDevice = escapeHtml(deviceName)
        return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<title>Sratim TV Setup</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    min-height: 100vh;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
    background: #09090b;
    color: #fafafa;
    display: flex;
    align-items: center;
    justify-content: center;
    padding: 20px;
  }
  .card {
    width: 100%;
    max-width: 420px;
    background: #141418;
    border: 1px solid #27272a;
    border-radius: 18px;
    padding: 26px 22px;
    box-shadow: 0 20px 40px rgba(0,0,0,0.55);
  }
  .badge {
    display: inline-block;
    font-size: 12px;
    font-weight: 600;
    color: #a1a1aa;
    background: #27272a;
    padding: 4px 10px;
    border-radius: 999px;
    margin-bottom: 12px;
  }
  h1 {
    font-size: 22px;
    margin: 0 0 6px 0;
    font-weight: 700;
  }
  p.sub {
    margin: 0 0 22px 0;
    font-size: 14px;
    color: #a1a1aa;
    line-height: 1.45;
  }
  label {
    display: block;
    font-size: 13px;
    font-weight: 600;
    color: #d4d4d8;
    margin-bottom: 6px;
  }
  .field { margin-bottom: 15px; }
  .pw-wrap { position: relative; }
  input {
    width: 100%;
    background: #09090b;
    border: 1px solid #3f3f46;
    border-radius: 10px;
    padding: 12px 13px;
    font-size: 16px;
    color: #fafafa;
    outline: none;
    transition: border-color 0.15s;
  }
  input:focus { border-color: #fafafa; }
  .pw-toggle {
    position: absolute;
    right: 10px;
    top: 50%;
    transform: translateY(-50%);
    background: none;
    border: none;
    color: #a1a1aa;
    font-size: 13px;
    font-weight: 600;
    padding: 6px;
    cursor: pointer;
  }
  .err {
    display: none;
    background: rgba(239, 68, 68, 0.14);
    border: 1px solid rgba(239, 68, 68, 0.45);
    color: #fca5a5;
    border-radius: 10px;
    padding: 11px 13px;
    font-size: 13.5px;
    line-height: 1.4;
    margin-bottom: 15px;
  }
  button.primary {
    width: 100%;
    background: #fafafa;
    color: #09090b;
    border: none;
    border-radius: 11px;
    padding: 13.5px;
    font-size: 16px;
    font-weight: 700;
    cursor: pointer;
    margin-top: 4px;
  }
  button.primary:disabled {
    opacity: 0.55;
    cursor: default;
  }
  .note {
    margin-top: 14px;
    font-size: 12px;
    color: #71717a;
    text-align: center;
  }
  .success-view {
    display: none;
    text-align: center;
    padding: 14px 4px;
  }
  .check {
    width: 54px;
    height: 54px;
    border-radius: 50%;
    background: rgba(34, 197, 94, 0.16);
    color: #4ade80;
    font-size: 28px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 14px;
  }
</style>
</head>
<body>
  <div class="card">
    <div id="formView">
      <div class="badge">Encrypted Local Pairing</div>
      <h1>Connect $safeDevice</h1>
      <p class="sub">Enter your Sratim server details below. Your TV will verify the connection immediately.</p>
      <div id="errBox" class="err"></div>
      <form id="pairForm" autocomplete="on">
        <div class="field">
          <label for="serverUrl">Server Address</label>
          <input id="serverUrl" name="serverUrl" type="text" inputmode="url"
                 placeholder="movies.example.com or 10.0.0.10"
                 autocapitalize="none" autocorrect="off" spellcheck="false" required>
        </div>
        <div class="field">
          <label for="displayName">Display Name (optional)</label>
          <input id="displayName" name="displayName" type="text"
                 placeholder="e.g. Home Server" autocomplete="off">
        </div>
        <div class="field">
          <label for="username">Username</label>
          <input id="username" name="username" type="text"
                 autocomplete="username" autocapitalize="none" autocorrect="off" spellcheck="false" required>
        </div>
        <div class="field">
          <label for="password">Password</label>
          <div class="pw-wrap">
            <input id="password" name="password" type="password"
                   autocomplete="current-password" style="padding-right: 64px;" required>
            <button type="button" class="pw-toggle" id="pwBtn">Show</button>
          </div>
        </div>
        <button type="submit" class="primary" id="submitBtn">Connect TV</button>
      </form>
      <div class="note">Encrypted end-to-end between your phone and TV</div>
    </div>

    <div id="successView" class="success-view">
      <div class="check">&#10003;</div>
      <h1>Connected!</h1>
      <p class="sub" id="successMsg" style="margin-bottom: 4px;"></p>
      <div class="note">You can close this page now.</div>
    </div>
  </div>

<script>
(function() {
  var TOKEN = "$token";
  var MOD_N = BigInt("0x$modulusHex");
  var EXP_E = BigInt("0x$exponentHex");
  var KEY_BYTES = 256;
  var MAX_CHUNK = 190;

  var pwInput = document.getElementById("password");
  var pwBtn = document.getElementById("pwBtn");
  pwBtn.addEventListener("click", function() {
    var hidden = pwInput.type === "password";
    pwInput.type = hidden ? "text" : "password";
    pwBtn.textContent = hidden ? "Hide" : "Show";
  });

  function modPow(base, exp, mod) {
    var res = 1n;
    base = base % mod;
    while (exp > 0n) {
      if ((exp & 1n) === 1n) res = (res * base) % mod;
      exp = exp >> 1n;
      base = (base * base) % mod;
    }
    return res;
  }

  function encryptString(plainText) {
    var bytes = new TextEncoder().encode(plainText);
    var chunks = [];
    var rnd = new Uint8Array(1);
    for (var off = 0; off < bytes.length; off += MAX_CHUNK) {
      var slice = bytes.subarray(off, Math.min(off + MAX_CHUNK, bytes.length));
      var psLen = KEY_BYTES - slice.length - 3;
      var em = new Uint8Array(KEY_BYTES);
      em[0] = 0;
      em[1] = 2;
      for (var i = 0; i < psLen; i++) {
        do { window.crypto.getRandomValues(rnd); } while (rnd[0] === 0);
        em[2 + i] = rnd[0];
      }
      em[2 + psLen] = 0;
      em.set(slice, 3 + psLen);

      var m = 0n;
      for (var j = 0; j < KEY_BYTES; j++) {
        m = (m << 8n) | BigInt(em[j]);
      }
      var c = modPow(m, EXP_E, MOD_N);
      var out = new Uint8Array(KEY_BYTES);
      for (var k = KEY_BYTES - 1; k >= 0; k--) {
        out[k] = Number(c & 0xffn);
        c = c >> 8n;
      }
      var bin = "";
      for (var b = 0; b < KEY_BYTES; b++) bin += String.fromCharCode(out[b]);
      chunks.push(btoa(bin));
    }
    return chunks;
  }

  var form = document.getElementById("pairForm");
  var errBox = document.getElementById("errBox");
  var submitBtn = document.getElementById("submitBtn");

  function showError(msg) {
    errBox.textContent = msg;
    errBox.style.display = "block";
  }

  form.addEventListener("submit", function(ev) {
    ev.preventDefault();
    errBox.style.display = "none";

    var serverUrl = document.getElementById("serverUrl").value.trim();
    var displayName = document.getElementById("displayName").value.trim();
    var username = document.getElementById("username").value.trim();
    var password = pwInput.value;

    if (!serverUrl || !username || !password) {
      showError("Please fill in Server Address, Username, and Password.");
      return;
    }

    submitBtn.disabled = true;
    submitBtn.textContent = "Verifying on TV...";

    try {
      var payload = JSON.stringify({
        token: TOKEN,
        servers: [{
          name: displayName,
          serverUrl: serverUrl,
          username: username,
          password: password,
          makeActive: true
        }]
      });
      var chunks = encryptString(payload);

      fetch("/pair/submit?t=" + encodeURIComponent(TOKEN), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ chunks: chunks })
      }).then(function(resp) {
        return resp.json().catch(function() {
          return { ok: false, error: "Unexpected response from TV (HTTP " + resp.status + ")" };
        });
      }).then(function(data) {
        if (data && data.ok) {
          document.getElementById("formView").style.display = "none";
          var label = data.activeLabel || serverUrl;
          document.getElementById("successMsg").textContent =
            label + " is now configured on $safeDevice.";
          document.getElementById("successView").style.display = "block";
        } else {
          submitBtn.disabled = false;
          submitBtn.textContent = "Connect TV";
          showError((data && data.error) ? data.error : "Could not connect to server.");
        }
      }).catch(function() {
        submitBtn.disabled = false;
        submitBtn.textContent = "Connect TV";
        showError("Lost connection to TV. Make sure the QR screen is still open on your TV.");
      });
    } catch (e) {
      submitBtn.disabled = false;
      submitBtn.textContent = "Connect TV";
      showError("Browser encryption error: " + e.message);
    }
  });
})();
</script>
</body>
</html>"""
    }
}
