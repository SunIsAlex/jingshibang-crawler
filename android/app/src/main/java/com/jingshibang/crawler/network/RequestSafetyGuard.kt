package com.jingshibang.crawler.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder

object JingshibangRoutes {
    const val BASE = "https://www.jingshibang.com"
    const val PRODUCTS_API = "$BASE/api/products"
    const val FILE_PREVIEW_API = "$BASE/api/public/filepreview"

    fun paperDetailUrl(paperId: String, title: String = ""): String {
        val idEnc = URLEncoder.encode(paperId, "UTF-8").replace("+", "%20")
        val titleEnc = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
        val fromEnc = URLEncoder.encode("试卷", "UTF-8").replace("+", "%20")
        return "$BASE/home/#/paperDetail?id=$idEnc&title=$titleEnc&from=$fromEnc&video=0"
    }

    fun productDetailApi(paperId: String): String {
        val idEnc = URLEncoder.encode(paperId, "UTF-8").replace("+", "%20")
        return "$BASE/api/product/detail/$idEnc"
    }
}

enum class RequestPurpose {
    PAGE,
    API,
    PREVIEW,
}

class RequestSafetyGuard internal constructor(
    private val allowedOrigin: String,
) {
    constructor() : this(JingshibangRoutes.BASE)

    private val discoveredPaperIds = mutableSetOf<String>()

    @Synchronized
    fun registerPaperId(paperId: String) {
        if (!NUMERIC_ID.matches(paperId)) {
            throw IllegalArgumentException("Invalid paper id: $paperId")
        }
        discoveredPaperIds.add(paperId)
    }

    @Synchronized
    fun assertKnownPaperId(paperId: String, explicitlyRequested: Boolean = false) {
        if (!NUMERIC_ID.matches(paperId)) {
            throw IllegalArgumentException("Paper id must be numeric")
        }
        if (!explicitlyRequested && paperId !in discoveredPaperIds) {
            throw SecurityException("Paper $paperId was not discovered through a normal list page")
        }
    }

    fun assertAllowedRequest(rawUrl: String, purpose: RequestPurpose): HttpUrl {
        val url = rawUrl.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid URL: $rawUrl")
        val origin = originOf(url)
        if (origin != allowedOrigin) {
            throw SecurityException("Blocked cross-origin request to $origin")
        }
        val pathname = url.encodedPath
        if (FORBIDDEN_PATH.containsMatchIn(pathname)) {
            throw SecurityException("Blocked download/payment path: $pathname")
        }
        if (purpose == RequestPurpose.PAGE) {
            if (!pathname.startsWith("/home/")) {
                throw SecurityException("Blocked non-home page: $pathname")
            }
            return url
        }
        if (ALLOWED_API_PATHS.none { it.matches(pathname) }) {
            throw SecurityException("API path is not on the observed allowlist: $pathname")
        }
        if (purpose == RequestPurpose.PREVIEW && pathname != "/api/public/filepreview") {
            throw SecurityException("Preview requests must use the observed filepreview route")
        }
        return url
    }

    private fun originOf(url: HttpUrl): String {
        val defaultPort = when (url.scheme) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
        return if (url.port == defaultPort) {
            "${url.scheme}://${url.host}"
        } else {
            "${url.scheme}://${url.host}:${url.port}"
        }
    }

    companion object {
        private val NUMERIC_ID = Regex("""^\d+$""")
        private val FORBIDDEN_PATH = Regex("""/(?:download|downloads|basket|checkout|order|pay)(?:/|$)""", RegexOption.IGNORE_CASE)
        private val ALLOWED_API_PATHS = listOf(
            Regex("""^/api/products$"""),
            Regex("""^/api/product/detail/\d+$"""),
            Regex("""^/api/public/filepreview$"""),
            Regex("""^/api/store/getcategory$"""),
            Regex("""^/api/city/searchConfig$"""),
            Regex("""^/api/smallclass/recommendlist$"""),
            Regex("""^/api/cart/count$"""),
            Regex("""^/api/yunoss/get_license_key$"""),
            Regex("""^/api/myupload/choose_question$"""),
        )
    }
}
