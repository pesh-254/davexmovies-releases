package com.davex.movies.data.engine

import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

/**
 * Pure-JVM TR request signing for MovieBox gateway calls.
 *
 *   canonical = METHOD \n Accept \n Content-Type \n Content-Length \n
 *               timestamp-ms \n md5(body) \n path?sorted-decoded-query
 *   signature = "{ts}|2|{base64(HMAC-MD5(canonical, gateway secret))}"
 *
 * Body length and MD5 are measured over the UTF-8 bytes actually sent. The
 * digest covers at most the first 102,400 bytes. Query names are unique,
 * sorted decoded names and each uses OkHttp's first decoded query value.
 * Kept free of Android APIs so JVM tests can pin it to fixed vectors.
 */
object TrSigner {

    private const val MAX_BODY_DIGEST_BYTES = 102_400

    const val ACCEPT = "application/json"
    const val CONTENT_TYPE = "application/json;charset=UTF-8"

    fun md5Hex(data: String): String = md5Hex(data.toByteArray(Charsets.UTF_8))

    /** X-Client-Token: "{timestamp-ms},{md5(reverse(timestamp-ms))}". */
    fun clientToken(tsMs: Long): String {
        val ts = tsMs.toString()
        return "$ts,${md5Hex(ts.reversed())}"
    }

    fun trSignature(
        method: String,
        url: String,
        body: String?,
        tsMs: Long,
        keyB64: String,
    ): String {
        val canonical = canonicalInput(method, url, body, tsMs)
        require(keyB64.isNotBlank()) { "MovieBox signing key is not configured" }
        val key = keyB64.decodeBase64()?.toByteArray()
            ?: error("MovieBox signing key is not valid base64")
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key, "HmacMD5"))
        val encodedMac = mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
            .toByteString().base64()
        return "$tsMs|2|$encodedMac"
    }

    /** Visible to same-package JVM tests to pin byte-exact canonicalization. */
    internal fun canonicalInput(method: String, url: String, body: String?, tsMs: Long): String {
        val bodyBytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val bodyLength = if (bodyBytes.isEmpty()) "" else bodyBytes.size.toString()
        val bodyDigest = if (bodyBytes.isEmpty()) {
            ""
        } else {
            md5Hex(bodyBytes.copyOfRange(0, minOf(bodyBytes.size, MAX_BODY_DIGEST_BYTES)))
        }
        return listOf(
            method.uppercase(Locale.ROOT),
            ACCEPT,
            CONTENT_TYPE,
            bodyLength,
            tsMs.toString(),
            bodyDigest,
            resourceOf(url),
        ).joinToString("\n")
    }

    /** Path plus sorted decoded query names and each name's first decoded value. */
    private fun resourceOf(url: String): String {
        val httpUrl = url.toHttpUrl()
        val path = httpUrl.encodedPath
        val names = httpUrl.queryParameterNames.sorted()
        if (names.isEmpty()) return path
        return path + "?" + names.joinToString("&") { name ->
            "$name=${httpUrl.queryParameter(name).orEmpty()}"
        }
    }

    private fun md5Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
