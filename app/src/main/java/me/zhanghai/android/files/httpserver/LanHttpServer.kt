/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.httpserver

import android.webkit.MimeTypeMap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

class LanHttpServer(
    private val rootDir: File,
    private val port: Int,
    private val writable: Boolean
) {
    private val rootCanonical: String = rootDir.canonicalPath
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    @Volatile
    private var running = false

    @Throws(IOException::class)
    fun start() {
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(port))
        serverSocket = socket
        workerPool = Executors.newCachedThreadPool()
        running = true
        acceptThread = Thread({
            while (running) {
                try {
                    val client = socket.accept()
                    workerPool?.execute { handleClient(client) }
                } catch (_: SocketException) {
                    break
                } catch (e: IOException) {
                    if (running) e.printStackTrace()
                }
            }
        }, "LanHttpServer-Accept").apply { start() }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        workerPool?.shutdownNow()
        workerPool = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 60_000
                val input = BufferedInputStream(s.getInputStream(), 16 * 1024)
                val output = BufferedOutputStream(s.getOutputStream(), 32 * 1024)

                val requestLine = readLineCrlf(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    sendText(output, 400, "Bad Request", "Bad Request")
                    return
                }
                val method = parts[0].uppercase(Locale.ROOT)
                val rawTarget = parts[1]
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLineCrlf(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            line.substring(colon + 1).trim()
                    }
                }

                val qIdx = rawTarget.indexOf('?')
                val rawPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                val query = if (qIdx >= 0) parseQuery(rawTarget.substring(qIdx + 1)) else emptyMap()

                when {
                    method == "GET" && (rawPath == "/" || rawPath == "/index.html") -> {
                        val acceptLang = headers["accept-language"].orEmpty()
                        val isZh = isPrimaryChineseHeader(acceptLang)
                        sendBytes(
                            output, 200, "OK", "text/html; charset=utf-8",
                            buildWebUiHtml(isZh, writable).toByteArray(Charsets.UTF_8)
                        )
                    }
                    method == "GET" && rawPath == "/api/list" -> {
                        handleList(output, query["path"].orEmpty())
                    }
                    (method == "GET" || method == "HEAD") && rawPath.startsWith("/raw/") -> {
                        val rel = decodePath(rawPath.removePrefix("/raw/"))
                        handleFileServe(output, rel, headers["range"], attachment = false, headOnly = method == "HEAD")
                    }
                    (method == "GET" || method == "HEAD") && rawPath.startsWith("/download/") -> {
                        val rel = decodePath(rawPath.removePrefix("/download/"))
                        handleFileServe(output, rel, headers["range"], attachment = true, headOnly = method == "HEAD")
                    }
                    method == "POST" && rawPath == "/api/upload" -> {
                        handleUpload(input, output, query["path"].orEmpty(), headers)
                    }
                    method == "POST" && rawPath == "/api/mkdir" -> {
                        handleMkdir(output, query["path"].orEmpty(), query["name"].orEmpty())
                    }
                    method == "POST" && rawPath == "/api/zip" -> {
                        handleZipDownload(input, output, headers)
                    }
                    else -> sendText(output, 404, "Not Found", "Not Found")
                }
                output.flush()
            } catch (_: Exception) {
                // Client disconnected or I/O closed
            }
        }
    }

    private fun handleList(output: OutputStream, relativePath: String) {
        val dir = resolveSafeFile(relativePath)
        if (dir == null || !dir.exists() || !dir.isDirectory) {
            sendText(output, 404, "Not Found", "Directory not found")
            return
        }
        val children = dir.listFiles().orEmpty()
            .filterNot { it.name == ".MaterialFilesRecycleBin" }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        val items = JSONArray()
        for (child in children) {
            val rel = child.canonicalPath.removePrefix(rootCanonical).trimStart(File.separatorChar)
                .replace(File.separatorChar, '/')
            items.put(
                JSONObject().apply {
                    put("name", child.name)
                    put("path", rel)
                    put("isDirectory", child.isDirectory)
                    put("size", if (child.isDirectory) 0L else child.length())
                    put("lastModified", child.lastModified())
                    put("mimeType", if (child.isDirectory) "inode/directory" else guessMimeType(child.name))
                }
            )
        }
        val normalizedRel = dir.canonicalPath.removePrefix(rootCanonical).trimStart(File.separatorChar)
            .replace(File.separatorChar, '/')
        val body = JSONObject().apply {
            put("path", normalizedRel)
            put("writable", writable)
            put("items", items)
        }.toString().toByteArray(Charsets.UTF_8)
        sendBytes(output, 200, "OK", "application/json; charset=utf-8", body)
    }

    private fun handleFileServe(
        output: OutputStream,
        relativePath: String,
        rangeHeader: String?,
        attachment: Boolean,
        headOnly: Boolean
    ) {
        val file = resolveSafeFile(relativePath)
        if (file == null || !file.exists() || !file.isFile) {
            sendText(output, 404, "Not Found", "File not found")
            return
        }
        val fileLength = file.length()
        val mime = guessMimeType(file.name)
        val encodedName = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
        val disposition = if (attachment) {
            "attachment; filename*=UTF-8''$encodedName"
        } else {
            "inline; filename*=UTF-8''$encodedName"
        }

        var start = 0L
        var end = (fileLength - 1).coerceAtLeast(0L)
        var partial = false
        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=") && fileLength > 0) {
            val rangeSpec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val dash = rangeSpec.indexOf('-')
            if (dash >= 0) {
                val startStr = rangeSpec.substring(0, dash).trim()
                val endStr = rangeSpec.substring(dash + 1).trim()
                val parsedStart = startStr.toLongOrNull()
                val parsedEnd = endStr.toLongOrNull()
                if (parsedStart != null) {
                    start = parsedStart
                    end = (parsedEnd ?: (fileLength - 1)).coerceAtMost(fileLength - 1)
                    partial = true
                } else if (parsedEnd != null && parsedEnd > 0) {
                    start = (fileLength - parsedEnd).coerceAtLeast(0L)
                    end = fileLength - 1
                    partial = true
                }
            }
            if (partial && (start < 0 || start >= fileLength || end < start)) {
                val headers = StringBuilder()
                    .append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                    .append("Content-Range: bytes */$fileLength\r\n")
                    .append("Content-Length: 0\r\n")
                    .append("Connection: close\r\n\r\n")
                output.write(headers.toString().toByteArray(Charsets.US_ASCII))
                return
            }
        }

        val contentLength = if (fileLength == 0L) 0L else (end - start + 1)
        val statusLine = if (partial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
        val sb = StringBuilder()
            .append("$statusLine\r\n")
            .append("Content-Type: $mime\r\n")
            .append("Content-Disposition: $disposition\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("Content-Length: $contentLength\r\n")
        if (partial) {
            sb.append("Content-Range: bytes $start-$end/$fileLength\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (headOnly || contentLength == 0L) {
            return
        }

        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(64 * 1024)
            var remaining = contentLength
            while (remaining > 0) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val read = raf.read(buf, 0, toRead)
                if (read <= 0) break
                output.write(buf, 0, read)
                remaining -= read
            }
        }
    }

    private fun handleUpload(
        input: InputStream,
        output: OutputStream,
        relativeDir: String,
        headers: Map<String, String>
    ) {
        if (!writable) {
            sendText(output, 403, "Forbidden", "Write access is disabled")
            return
        }
        val targetDir = resolveSafeFile(relativeDir)
        if (targetDir == null || !targetDir.exists() || !targetDir.isDirectory) {
            sendText(output, 404, "Not Found", "Target folder not found")
            return
        }
        val rawName = headers["x-file-name"]?.let { decodePath(it) }?.trim().orEmpty()
        val safeName = File(rawName).name
        if (safeName.isEmpty() || safeName == "." || safeName == ".." || safeName.contains('/') || safeName.contains('\\')) {
            sendText(output, 400, "Bad Request", "Invalid file name")
            return
        }
        val contentLength = headers["content-length"]?.toLongOrNull()
        if (contentLength == null || contentLength < 0) {
            sendText(output, 411, "Length Required", "Content-Length required")
            return
        }
        val destFile = resolveUniqueFile(File(targetDir, safeName))
        if (!destFile.canonicalPath.startsWith(rootCanonical)) {
            sendText(output, 403, "Forbidden", "Invalid path")
            return
        }
        var ok = false
        try {
            FileOutputStream(destFile).use { fos ->
                val buf = ByteArray(64 * 1024)
                var remaining = contentLength
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = input.read(buf, 0, toRead)
                    if (read <= 0) break
                    fos.write(buf, 0, read)
                    remaining -= read
                }
                fos.flush()
                ok = remaining == 0L
            }
        } finally {
            if (!ok) {
                destFile.delete()
            }
        }
        if (ok) {
            val json = JSONObject().put("savedAs", destFile.name).toString().toByteArray(Charsets.UTF_8)
            sendBytes(output, 200, "OK", "application/json; charset=utf-8", json)
        } else {
            sendText(output, 500, "Internal Server Error", "Incomplete upload")
        }
    }

    private fun handleMkdir(output: OutputStream, relativeDir: String, rawName: String) {
        if (!writable) {
            sendText(output, 403, "Forbidden", "Write access is disabled")
            return
        }
        val parent = resolveSafeFile(relativeDir)
        val safeName = File(rawName.trim()).name
        if (parent == null || !parent.isDirectory || safeName.isEmpty() || safeName == "." || safeName == "..") {
            sendText(output, 400, "Bad Request", "Invalid folder name")
            return
        }
        val dir = File(parent, safeName)
        if (!dir.canonicalPath.startsWith(rootCanonical)) {
            sendText(output, 403, "Forbidden", "Forbidden")
            return
        }
        if (dir.exists() || dir.mkdir()) {
            sendBytes(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""".toByteArray())
        } else {
            sendText(output, 500, "Internal Server Error", "Cannot create folder")
        }
    }

    private fun handleZipDownload(
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>
    ) {
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength <= 0 || contentLength > 2 * 1024 * 1024) {
            sendText(output, 400, "Bad Request", "Invalid request body")
            return
        }
        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
            if (r <= 0) break
            readTotal += r
        }
        val requestedPaths = try {
            val arr = JSONObject(String(bodyBytes, 0, readTotal, Charsets.UTF_8)).getJSONArray("paths")
            (0 until arr.length()).mapNotNull { resolveSafeFile(arr.optString(it)) }.filter { it.exists() }
        } catch (_: Exception) {
            emptyList()
        }
        if (requestedPaths.isEmpty()) {
            sendText(output, 400, "Bad Request", "No valid files selected")
            return
        }
        val header = StringBuilder()
            .append("HTTP/1.1 200 OK\r\n")
            .append("Content-Type: application/zip\r\n")
            .append("Content-Disposition: attachment; filename=\"download.zip\"\r\n")
            .append("Connection: close\r\n\r\n")
        output.write(header.toString().toByteArray(Charsets.US_ASCII))
        ZipOutputStream(output).use { zos ->
            val buf = ByteArray(32 * 1024)
            fun addToZip(file: File, entryPath: String) {
                if (file.isDirectory) {
                    val children = file.listFiles().orEmpty()
                    if (children.isEmpty()) {
                        zos.putNextEntry(ZipEntry("$entryPath/"))
                        zos.closeEntry()
                    } else {
                        for (child in children) {
                            addToZip(child, "$entryPath/${child.name}")
                        }
                    }
                } else if (file.isFile) {
                    zos.putNextEntry(ZipEntry(entryPath))
                    file.inputStream().use { fis ->
                        while (true) {
                            val r = fis.read(buf)
                            if (r <= 0) break
                            zos.write(buf, 0, r)
                        }
                    }
                    zos.closeEntry()
                }
            }
            for (f in requestedPaths) {
                addToZip(f, f.name)
            }
            zos.finish()
        }
    }

    private fun resolveSafeFile(relativePath: String): File? {
        val cleaned = relativePath.trimStart('/')
        val candidate = if (cleaned.isEmpty()) rootDir else File(rootDir, cleaned)
        return try {
            val canonical = candidate.canonicalPath
            if (canonical == rootCanonical || canonical.startsWith("$rootCanonical${File.separator}")) {
                candidate
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun resolveUniqueFile(desired: File): File {
        if (!desired.exists()) return desired
        val parent = desired.parentFile ?: return desired
        val name = desired.name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (i < 10_000) {
            val c = File(parent, "$base ($i)$ext")
            if (!c.exists()) return c
            i++
        }
        return File(parent, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun sendText(output: OutputStream, code: Int, reason: String, text: String) {
        sendBytes(output, code, reason, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8))
    }

    private fun sendBytes(output: OutputStream, code: Int, reason: String, contentType: String, body: ByteArray) {
        val headers = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(body)
    }

    private fun readLineCrlf(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
        }
    }

    private fun parseQuery(qs: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (pair in qs.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq >= 0) {
                map[decodePath(pair.substring(0, eq))] = decodePath(pair.substring(eq + 1))
            } else {
                map[decodePath(pair)] = ""
            }
        }
        return map
    }

    private fun decodePath(raw: String): String =
        try {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            raw
        }

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "pdf" -> "application/pdf"
            "apk" -> "application/vnd.android.package-archive"
            "json", "xml", "md", "txt", "log", "kt", "java", "py", "js", "css" -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }
    }

    private fun isPrimaryChineseHeader(acceptLanguage: String): Boolean {
        val first = acceptLanguage.split(',').firstOrNull()?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            ?: return false
        return first == "zh" || first.startsWith("zh-") || first.startsWith("zh_")
    }

    private fun buildWebUiHtml(isZh: Boolean, writable: Boolean): String {
        val title = if (isZh) "质感文件 · 局域网网页快传" else "Material Files · LAN Web Transfer"
        val uploadLabel = if (isZh) "上传文件" else "Upload files"
        val mkdirLabel = if (isZh) "新建文件夹" else "New folder"
        val zipLabel = if (isZh) "打包下载已选" else "Download ZIP"
        val rootLabel = if (isZh) "根目录" else "Root"
        val dropHint = if (isZh) "可将文件拖放到页面任意位置快速上传" else "Drag & drop files anywhere to upload"
        val emptyText = if (isZh) "当前文件夹为空" else "Empty folder"
        val promptDir = if (isZh) "输入新文件夹名称：" else "Enter new folder name:"
        val dlBtn = if (isZh) "下载" else "Download"
        val previewBtn = if (isZh) "预览/播放" else "Preview"
        return """<!DOCTYPE html>
<html lang="${if (isZh) "zh-CN" else "en"}">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>$title</title>
<style>
  :root{--bg:#f5f7fb;--card:#fff;--text:#1c2434;--muted:#64748b;--accent:#1976d2;--border:#e2e8f0;}
  @media(prefers-color-scheme:dark){:root{--bg:#121418;--card:#1c1f26;--text:#eef2f6;--muted:#94a3b8;--accent:#64b5f6;--border:#2d333f;}}
  body{margin:0;font-family:"Noto Sans SC",system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--text);}
  header{position:sticky;top:0;z-index:10;background:var(--card);border-bottom:1px solid var(--border);padding:14px 20px;display:flex;flex-wrap:wrap;gap:12px;align-items:center;justify-content:space-between;}
  h1{margin:0;font-size:18px;font-weight:700;}
  .actions{display:flex;flex-wrap:wrap;gap:8px;align-items:center;}
  button,.btn{background:var(--accent);color:#fff;border:none;border-radius:8px;padding:8px 14px;font-size:13px;cursor:pointer;text-decoration:none;font-weight:600;}
  button.sec{background:transparent;color:var(--text);border:1px solid var(--border);}
  main{max-width:1040px;margin:18px auto;padding:0 16px 40px;}
  .crumbs{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-bottom:12px;font-size:14px;color:var(--muted);}
  .crumbs a{color:var(--accent);text-decoration:none;font-weight:500;}
  .drop{border:2px dashed var(--border);border-radius:12px;padding:12px 16px;margin-bottom:14px;font-size:13px;color:var(--muted);text-align:center;background:var(--card);}
  .drop.active{border-color:var(--accent);color:var(--accent);}
  .card{background:var(--card);border:1px solid var(--border);border-radius:12px;overflow:hidden;}
  table{width:100%;border-collapse:collapse;font-size:14px;}
  th,td{padding:11px 12px;border-bottom:1px solid var(--border);text-align:left;}
  th{font-size:12px;color:var(--muted);font-weight:600;}
  tr:last-child td{border-bottom:none;}
  tr:hover td{background:rgba(125,125,125,0.06);}
  .name{font-weight:500;color:var(--text);text-decoration:none;word-break:break-all;}
  .ops{white-space:nowrap;display:flex;gap:8px;justify-content:flex-end;}
  .ops a{color:var(--accent);text-decoration:none;font-size:13px;}
  #status{font-size:13px;color:var(--accent);margin:8px 0;min-height:18px;}
</style>
</head>
<body>
<header>
  <h1>$title</h1>
  <div class="actions">
    ${if (writable) """<input id="fileInput" type="file" multiple hidden /><button onclick="document.getElementById('fileInput').click()">$uploadLabel</button><button class="sec" onclick="createFolder()">$mkdirLabel</button>""" else ""}
    <button class="sec" id="zipBtn" style="display:none" onclick="downloadZip()">$zipLabel</button>
  </div>
</header>
<main>
  <div class="crumbs" id="crumbs"></div>
  ${if (writable) """<div class="drop" id="dropZone">$dropHint</div>""" else ""}
  <div id="status"></div>
  <div class="card">
    <table><tbody id="listBody"></tbody></table>
  </div>
</main>
<script>
let currentPath = new URLSearchParams(location.search).get('path') || '';
const selected = new Set();
function fmtSize(b){if(!b)return'-';const u=['B','KB','MB','GB','TB'];let i=0,v=b;while(v>=1024&&i<u.length-1){v/=1024;i++;}return v.toFixed(i?1:0)+' '+u[i];}
function encPath(p){return p.split('/').map(encodeURIComponent).join('/');}
function updateZipBtn(){document.getElementById('zipBtn').style.display=selected.size?'inline-block':'none';}
async function load(p){
  currentPath=p||''; selected.clear(); updateZipBtn();
  history.replaceState(null,'',currentPath?'?path='+encodeURIComponent(currentPath):'/');
  const res=await fetch('/api/list?path='+encodeURIComponent(currentPath));
  const data=await res.json();
  const c=document.getElementById('crumbs');
  let html='<a href="javascript:void(0)" onclick="load(\'\')">$rootLabel</a>';
  if(data.path){let acc=''; for(const seg of data.path.split('/')){acc=acc?acc+'/'+seg:seg; html+=' / <a href="javascript:void(0)" onclick="load(\''+acc.replace(/'/g,"\\'")+'\')">'+seg+'</a>';}}
  c.innerHTML=html;
  const tbody=document.getElementById('listBody');
  if(!data.items.length){tbody.innerHTML='<tr><td colspan="4" style="text-align:center;color:var(--muted);padding:32px">$emptyText</td></tr>';return;}
  tbody.innerHTML=data.items.map(it=>{
    const icon=it.isDirectory?'📁':'📄';
    const ep=encPath(it.path);
    const link=it.isDirectory
      ? '<a class="name" href="javascript:void(0)" onclick="load(\''+it.path.replace(/'/g,"\\'")+'\')">'+icon+' '+escapeHtml(it.name)+'</a>'
      : '<a class="name" href="/raw/'+ep+'" target="_blank">'+icon+' '+escapeHtml(it.name)+'</a>';
    const ops=it.isDirectory?'':'<a href="/raw/'+ep+'" target="_blank">$previewBtn</a><a href="/download/'+ep+'">$dlBtn</a>';
    return '<tr><td style="width:28px"><input type="checkbox" onchange="toggleSel(\''+it.path.replace(/'/g,"\\'")+'\',this.checked)"/></td><td>'+link+'</td><td style="white-space:nowrap;color:var(--muted)">'+fmtSize(it.size)+'</td><td><div class="ops">'+ops+'</div></td></tr>';
  }).join('');
}
function escapeHtml(s){return s.replace(/[&<>"]/g,m=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[m]));}
function toggleSel(p,ck){if(ck)selected.add(p);else selected.delete(p);updateZipBtn();}
async function uploadFiles(files){
  const st=document.getElementById('status');
  for(let i=0;i<files.length;i++){
    const f=files[i];
    st.textContent='('+ (i+1)+'/'+files.length+') '+f.name+' ...';
    const res=await fetch('/api/upload?path='+encodeURIComponent(currentPath),{method:'POST',headers:{'X-File-Name':encodeURIComponent(f.name)},body:f});
    if(!res.ok){alert('Upload failed: '+f.name); break;}
  }
  st.textContent='';
  load(currentPath);
}
async function createFolder(){
  const name=prompt('$promptDir');
  if(!name||!name.trim())return;
  await fetch('/api/mkdir?path='+encodeURIComponent(currentPath)+'&name='+encodeURIComponent(name.trim()),{method:'POST'});
  load(currentPath);
}
async function downloadZip(){
  const res=await fetch('/api/zip',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({paths:Array.from(selected)})});
  const blob=await res.blob();
  const a=document.createElement('a'); a.href=URL.createObjectURL(blob); a.download='files.zip'; a.click();
}
const fi=document.getElementById('fileInput');
if(fi) fi.addEventListener('change',e=>{if(e.target.files.length)uploadFiles(e.target.files);e.target.value='';});
const dz=document.getElementById('dropZone');
if(dz){
  window.addEventListener('dragover',e=>{e.preventDefault();dz.classList.add('active');});
  window.addEventListener('dragleave',()=>dz.classList.remove('active'));
  window.addEventListener('drop',e=>{e.preventDefault();dz.classList.remove('active');if(e.dataTransfer.files.length)uploadFiles(e.dataTransfer.files);});
}
load(currentPath);
</script>
</body>
</html>"""
    }
}
