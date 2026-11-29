package com.davex.movies.data.engine

import java.net.URLDecoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

/**
 * Pure-JVM TR request signing, exactly as the official MovieBox app (and
 * the Davex API's own client) signs gateway calls:
 *
 *   canonical = METHOD \n Accept \n Content-Type \n Content-Length \n
 *               timestamp-ms \n md5(body) \n path?sorted-decoded-query
 *   signature = "{ts}|2|{base64(HMAC-MD5(canonical, gateway secret))}"
 *
 * Kept free of Android APIs (okio Base64 instead of android.util.Base64)
 * so JVM unit tests pin it to fixed vectors — see TrSignerTest.
 */
object TrSigner {

    // The gateway's online secret (base64), as used by the official app
    // and already present in the Davex API's own client.
    private const val GATEWAY_SECRET_B64 = "76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O"

    const val ACCEPT = "application/json"
    const val CONTENT_TYPE = "application/json;charset=UTF-8"

    fun md5Hex(data: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(data.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** X-Client-Token: "{tsMs},{md5(reverse(tsMs))}". */
    fun clientToken(tsMs: Long): String {
        val ts = tsMs.toString()
        return "$ts,${md5Hex(ts.reversed())}"
    }

    fun trSignature(method: String, url: String, body: String?, tsMs: Long): String {
        val canonical = listOf(
            method.uppercase(),
            ACCEPT,
            CONTENT_TYPE,
            if (body.isNullOrEmpty()) "" else body.length.toString(),
            tsMs.toString(),
            if (body.isNullOrEmpty()) "" else md5Hex(body.take(0x19000)),
            resourceOf(url),
        ).joinToString("\n")
        val key = GATEWAY_SECRET_B64.decodeBase64()?.toByteArray()
            ?: error("gateway secret is not valid base64")
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key, "HmacMD5"))
        val sig = mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).toByteString().base64()
        return "$tsMs|2|$sig"
    }

    /** path + "?" + query pairs sorted by key, with decoded keys/values. */
    private fun resourceOf(url: String): String {
        val queryStart = url.indexOf('?')
        val beforeQuery = if (queryStart >= 0) url.substring(0, queryStart) else url
        val afterScheme = beforeQuery.substringAfter("://", beforeQuery)
        val path = "/" + afterScheme.substringAfter('/', "")
        if (queryStart < 0) return path
        val pairs = url.substring(queryStart + 1)
            .split('&')
            .filter { it.isNotEmpty() }
            .map { pair ->
                val eq = pair.indexOf('=')
                if (eq >= 0) {
                    decode(pair.substring(0, eq)) to decode(pair.substring(eq + 1))
                } else {
                    decode(pair) to ""
                }
            }
            .sortedBy { it.first }
        if (pairs.isEmpty()) return path
        return path + "?" + pairs.joinToString("&") { "${it.first}=${it.second}" }
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
