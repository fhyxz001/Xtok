package com.tw.downloader.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.tw.downloader.data.network.readResponse
import com.tw.downloader.data.repository.MediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

internal const val LATEST_RELEASE_API_URL =
    "https://api.github.com/repos/fhyxz001/twAndroid/releases/latest"

internal const val MIRROR_AUTO = "auto"
internal const val MIRROR_DIRECT = "direct"
internal const val MIRROR_CUSTOM = "custom"

/** Built-in GitHub mirror prefix list (no trailing slashes) in fallback order. */
internal val BUILTIN_MIRRORS: List<String> = listOf(
    "https://gh-proxy.com",
    "https://gh-proxy.org",
    "https://github.ednovas.xyz",
    "https://tvv.tw",
    "https://ghproxy.imciel.com",
    "https://fastgit.cc",
)

/** Mirrors confirmed to proxy api.github.com, used as API fallback order before GitHub direct. */
internal val API_FALLBACK_MIRRORS: List<String> = listOf(
    "https://gh-proxy.com",
    "https://gh-proxy.org",
)

internal data class MirrorSelection(
    val mode: String = MIRROR_AUTO, // auto | direct | custom | <builtin url>
    val customUrl: String = "",
) {
    fun displayLabel(): String = when (mode) {
        MIRROR_AUTO -> "自动"
        MIRROR_DIRECT -> "GitHub 直连"
        MIRROR_CUSTOM -> customUrl.ifBlank { "自定义" }
        else -> mode
    }
}

internal data class ReleaseAssetInfo(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256Hex: String?, // normalized lowercase 64-char hex, null if digest absent
)

internal data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val buildNumber: Long?,
    val notes: String,
    val apk: ReleaseAssetInfo,
)

internal data class UpdateCheckResult(
    val release: ReleaseInfo,
    val hasUpdate: Boolean,
    val usedMirror: String,
)

internal object AppUpdater {
    private const val PREFS_NAME = "tw_downloader"
    private const val KEY_MIRROR_MODE = "update_mirror_mode"
    private const val KEY_MIRROR_CUSTOM = "update_mirror_custom"
    private const val MAX_APK_BYTES = 400L * 1024 * 1024

    private val BUILD_REGEX = Regex("\\(build\\s+(\\d+)\\)", RegexOption.IGNORE_CASE)
    private val RELEASE_TITLE_NUM_REGEX = Regex("\\d+")
    private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")
    private val UPDATES_NOTES_HEADING_REGEX = Regex("(?m)^#{1,4}\\s*更新内容\\s*$")
    private val NEXT_HEADING_REGEX = Regex("(?m)^#{1,4}\\s+|^---\\s*$")
    private val TAG_VERSION_REGEX = Regex("^v?([0-9][0-9A-Za-z._]*?)(?:-[0-9a-fA-F]{6,40})?$")

    fun loadSelection(context: Context): MirrorSelection {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMode = prefs.getString(KEY_MIRROR_MODE, MIRROR_AUTO)?.trim().orEmpty()
        val rawCustom = prefs.getString(KEY_MIRROR_CUSTOM, "")?.trim().orEmpty()
        val mode = when {
            rawMode == MIRROR_AUTO || rawMode == MIRROR_DIRECT -> rawMode
            rawMode == MIRROR_CUSTOM && normalizeCustomMirror(rawCustom) != null -> MIRROR_CUSTOM
            rawMode in BUILTIN_MIRRORS -> rawMode
            else -> MIRROR_AUTO
        }
        val custom = if (mode == MIRROR_CUSTOM) normalizeCustomMirror(rawCustom).orEmpty() else normalizeCustomMirror(rawCustom).orEmpty()
        return MirrorSelection(mode = mode, customUrl = custom)
    }

    fun saveSelection(context: Context, selection: MirrorSelection) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit().putString(KEY_MIRROR_MODE, selection.mode)
        if (selection.customUrl.isNotBlank()) {
            editor.putString(KEY_MIRROR_CUSTOM, selection.customUrl.trimEnd('/'))
        }
        editor.apply()
    }

    /** Custom mirror must start with https://, strip trailing slashes, no credentials/query/fragment. */
    fun normalizeCustomMirror(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps || parsed.host.isBlank()) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (parsed.query != null || parsed.fragment != null) return null
        return "https://${parsed.host}${if (parsed.port != 443) ":${parsed.port}" else ""}${parsed.encodedPath.trimEnd('/')}"
    }

    /** Prefix composition: "" (direct) -> rawUrl; otherwise "$prefix/$rawUrl". */
    fun buildMirroredUrl(prefix: String, rawUrl: String): String {
        val clean = prefix.trim().trimEnd('/')
        return if (clean.isEmpty()) rawUrl else "$clean/$rawUrl"
    }

    /** API order: selected mirror -> gh-proxy.com -> gh-proxy.org -> GitHub direct (deduped). */
    fun buildApiOrder(selection: MirrorSelection): List<String> = buildList {
        when (selection.mode) {
            MIRROR_AUTO -> Unit
            MIRROR_DIRECT -> add("")
            MIRROR_CUSTOM -> normalizeCustomMirror(selection.customUrl)?.let { add(it) }
            else -> if (selection.mode in BUILTIN_MIRRORS) add(selection.mode)
        }
        addAll(API_FALLBACK_MIRRORS)
        add("")
    }.distinct()

    /** Download order: selected mirror -> built-in list order -> GitHub direct (deduped). */
    fun buildDownloadOrder(selection: MirrorSelection): List<String> = buildList {
        when (selection.mode) {
            MIRROR_AUTO -> Unit
            MIRROR_DIRECT -> add("")
            MIRROR_CUSTOM -> normalizeCustomMirror(selection.customUrl)?.let { add(it) }
            else -> if (selection.mode in BUILTIN_MIRRORS) add(selection.mode)
        }
        addAll(BUILTIN_MIRRORS)
        add("")
    }.distinct()

    /** Parse GitHub latest release JSON using kotlinx.serialization.json (works on Android & JVM tests). */
    fun parseLatestRelease(rawJson: String): ReleaseInfo {
        val root = try {
            Json.parseToJsonElement(rawJson) as? JsonObject
        } catch (e: Exception) {
            throw IOException("响应不是合法 JSON", e)
        } ?: throw IOException("响应不是合法 JSON 对象")

        fun JsonObject.str(key: String): String =
            (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.trim().orEmpty()

        val tagName = root.str("tag_name")
        if (tagName.isEmpty()) throw IOException("响应缺少 tag_name")
        val assets = root["assets"] as? JsonArray ?: throw IOException("响应缺少 assets")
        val body = root.str("body")

        var apkAsset: ReleaseAssetInfo? = null
        for (element in assets) {
            val obj = element as? JsonObject ?: continue
            val name = obj.str("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = obj.str("browser_download_url")
            if (!url.startsWith("https://", ignoreCase = true)) continue
            val size = (obj["size"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.let {
                it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull()
            } ?: -1L
            val rawDigest = obj.str("digest")
            val sha256 = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                rawDigest.substringAfter(':').trim().lowercase().takeIf { SHA256_HEX_REGEX.matches(it) }
            } else {
                null
            }
            apkAsset = ReleaseAssetInfo(name = name, downloadUrl = url, sizeBytes = size, sha256Hex = sha256)
            break
        }
        val foundApk = apkAsset ?: throw IOException("Release 中未找到 APK 附件")

        val buildNumber = BUILD_REGEX.find(body)?.groupValues?.getOrNull(1)?.toLongOrNull()
        val versionName = TAG_VERSION_REGEX.matchEntire(tagName)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?: tagName.removePrefix("v").substringBefore('-')

        return ReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            buildNumber = buildNumber,
            notes = extractReleaseNotes(body),
            apk = foundApk,
        )
    }

    /** Extract the 「更新内容」 section; fall back to a concise plain summary. */
    fun extractReleaseNotes(body: String): String {
        val text = body.replace("\r\n", "\n").trim()
        if (text.isEmpty()) return "暂无更新说明"
        val heading = UPDATES_NOTES_HEADING_REGEX.find(text)
        if (heading != null) {
            val after = text.substring(heading.range.last + 1).trimStart('\n', ' ')
            val endMatch = NEXT_HEADING_REGEX.find(after)
            val section = (if (endMatch != null) after.substring(0, endMatch.range.first) else after).trim()
            if (section.isNotEmpty()) return section.take(1000)
        }
        return text.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("---") && !it.startsWith("*构建自") }
            .take(5)
            .joinToString("\n")
            .take(500)
            .ifEmpty { "暂无更新说明" }
    }

    /**
     * Compare remote release against current installed app version.
     * Primary rule: remote (build N) vs current versionCode (workflow sets VERSION_CODE = github.run_number).
     * Fallback rule: numeric segment comparison of versionName.
     */
    fun isRemoteNewer(
        release: ReleaseInfo,
        currentVersionCode: Long,
        currentVersionName: String,
    ): Boolean {
        val remoteBuild = release.buildNumber
        if (remoteBuild != null) {
            return remoteBuild > currentVersionCode
        }
        return compareVersionSegments(release.versionName, currentVersionName) > 0
    }

    fun compareVersionSegments(remote: String, local: String): Int {
        val a = RELEASE_TITLE_NUM_REGEX.findAll(remote).mapNotNull { it.value.toLongOrNull() }.toList()
        val b = RELEASE_TITLE_NUM_REGEX.findAll(local).mapNotNull { it.value.toLongOrNull() }.toList()
        val len = maxOf(a.size, b.size)
        for (i in 0 until len) {
            val av = a.getOrElse(i) { 0L }
            val bv = b.getOrElse(i) { 0L }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    fun currentVersionCode(context: Context): Long {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        return packageVersionCode(pkg)
    }

    fun currentVersionName(context: Context): String {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        return pkg.versionName.orEmpty()
    }

    private fun packageVersionCode(pkg: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode
        else @Suppress("DEPRECATION") pkg.versionCode.toLong()

    /** Check latest release trying mirrors in API order. No token/credentials ever sent. */
    suspend fun checkLatestRelease(
        context: Context,
        client: OkHttpClient,
        selection: MirrorSelection,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val order = buildApiOrder(selection)
        val errors = mutableListOf<String>()
        for (prefix in order) {
            coroutineContext.ensureActive()
            val url = buildMirroredUrl(prefix, LATEST_RELEASE_API_URL)
            val label = if (prefix.isEmpty()) "GitHub 直连" else prefix
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json, application/json")
                .header("User-Agent", MediaRepository.DESKTOP_UA)
                .get()
                .build()
            try {
                val release = client.newCall(request).readResponse { resp ->
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (resp.header("cf-mitigated") == "challenge") {
                        throw IOException("触发验证")
                    }
                    if (resp.code != 200) throw IOException("HTTP ${resp.code}")
                    if ("html" in contentType) throw IOException("返回 HTML 错误页")
                    val body = resp.body ?: throw IOException("空响应")
                    if (body.source().request(2_097_153)) throw IOException("响应超出大小限制")
                    parseLatestRelease(body.string())
                }
                val hasUpdate = isRemoteNewer(
                    release = release,
                    currentVersionCode = currentVersionCode(context),
                    currentVersionName = currentVersionName(context),
                )
                return@withContext UpdateCheckResult(
                    release = release,
                    hasUpdate = hasUpdate,
                    usedMirror = label,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors += "$label：${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException("所有更新源均检查失败\n" + errors.joinToString("\n"))
    }

    /**
     * Download and fully verify APK across mirror fallback list into `cacheDir/updates/`.
     * Any failed check (HTTP, HTML, size, SHA-256, packageName/versionCode, signing cert) deletes
     * the file and advances to the next mirror.
     */
    suspend fun downloadAndVerifyApk(
        context: Context,
        client: OkHttpClient,
        release: ReleaseInfo,
        selection: MirrorSelection,
        onProgress: (percent: Int, mirrorLabel: String) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean stale APKs/parts before downloading
        updatesDir.listFiles()?.forEach { it.delete() }

        val safeName = release.apk.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "update.apk" }
        val finalFile = File(updatesDir, safeName)
        val partFile = File(updatesDir, "$safeName.part")
        val installedSigners = readInstalledSignerSha256s(context)
        if (installedSigners.isEmpty()) {
            throw IOException("无法读取当前应用签名信息，已中止安装更新")
        }
        val currentCode = currentVersionCode(context)

        if (release.apk.sizeBytes > MAX_APK_BYTES) {
            throw IOException("安装包大小超过安全上限")
        }
        val order = buildDownloadOrder(selection)
        val errors = mutableListOf<String>()

        for (prefix in order) {
            coroutineContext.ensureActive()
            val label = if (prefix.isEmpty()) "GitHub 直连" else prefix
            val url = buildMirroredUrl(prefix, release.apk.downloadUrl)
            partFile.delete()
            finalFile.delete()
            onProgress(0, label)

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", MediaRepository.DESKTOP_UA)
                .header("Accept-Encoding", "identity")
                .get()
                .build()
            try {
                client.newCall(request).readResponse { resp ->
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (resp.header("cf-mitigated") == "challenge") {
                        throw IOException("触发验证")
                    }
                    if (resp.code != 200) throw IOException("HTTP ${resp.code}")
                    if ("html" in contentType || "json" in contentType) {
                        throw IOException("返回非 APK 内容（$contentType）")
                    }
                    val body = resp.body ?: throw IOException("空响应")
                    if (body.contentLength() > MAX_APK_BYTES) {
                        throw IOException("安装包大小异常")
                    }
                    val maxAllowed = release.apk.sizeBytes.takeIf { it > 0L }?.coerceAtMost(MAX_APK_BYTES) ?: MAX_APK_BYTES
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastPercent = -1
                    partFile.outputStream().use { out ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            // A mirror or tampered metadata must never exceed the hard APK size cap.
                            if (downloaded > maxAllowed) {
                                throw IOException("安装包大小异常")
                            }
                            val expectedTotal = release.apk.sizeBytes.takeIf { it > 0L }
                                ?: body.contentLength().takeIf { it > 0L }
                                ?: -1L
                            if (expectedTotal > 0L) {
                                val pct = ((downloaded * 99L) / expectedTotal).toInt().coerceIn(0, 99)
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    onProgress(pct, label)
                                }
                            }
                        }
                    }
                }
                coroutineContext.ensureActive()

                // 1. File size check
                if (release.apk.sizeBytes > 0L && partFile.length() != release.apk.sizeBytes) {
                    throw IOException("文件大小不符（期望 ${release.apk.sizeBytes}，实际 ${partFile.length()}）")
                }

                // 2. SHA-256 digest check
                val expectedSha = release.apk.sha256Hex
                if (expectedSha != null) {
                    val actualSha = computeSha256(partFile)
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        throw IOException("SHA-256 校验失败")
                    }
                }

                // 3. Package name & versionCode check
                // 4. Signing certificate check against currently installed app
                verifyApkArchive(context, partFile, currentCode, installedSigners)

                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                onProgress(100, label)
                return@withContext finalFile
            } catch (e: CancellationException) {
                partFile.delete()
                finalFile.delete()
                throw e
            } catch (e: Exception) {
                partFile.delete()
                finalFile.delete()
                errors += "$label：${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException("所有镜像下载或校验均失败\n" + errors.joinToString("\n"))
    }

    internal fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun verifyApkArchive(
        context: Context,
        apkFile: File,
        currentVersionCode: Long,
        installedSigners: Set<String>,
    ) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archiveInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw IOException("APK 文件损坏，无法解析")
        if (archiveInfo.packageName != context.packageName) {
            throw IOException("APK 包名不匹配（${archiveInfo.packageName}）")
        }
        val archiveVersionCode = packageVersionCode(archiveInfo)
        if (archiveVersionCode <= currentVersionCode) {
            throw IOException("APK 版本号（$archiveVersionCode）不大于当前版本（$currentVersionCode）")
        }
        val archiveSigners = extractSignerSha256s(archiveInfo)
        if (archiveSigners.isEmpty()) {
            throw IOException("APK 缺少签名信息")
        }
        if (archiveSigners != installedSigners) {
            throw IOException("APK 签名与当前应用不一致，已拒绝安装")
        }
    }

    @Suppress("DEPRECATION")
    private fun readInstalledSignerSha256s(context: Context): Set<String> {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageInfo(context.packageName, flags)
        return extractSignerSha256s(info)
    }

    @Suppress("DEPRECATION")
    private fun extractSignerSha256s(info: PackageInfo): Set<String> {
        val sigs: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            signingInfo.apkContentsSigners ?: emptyArray()
        } else {
            info.signatures ?: emptyArray()
        }
        return sigs.mapNotNullTo(mutableSetOf()) { sig ->
            val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        }
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
