package com.uskali.spotkiosk

import org.json.JSONObject

/** A published Mustache OS release: what the "Update Mustache OS" row needs from GitHub's answer. */
data class Release(val version: String, val apkUrl: String, val size: Long, val sha256: String?) {
    companion object {
        private const val APK = "MustacheOS.apk"

        /** Parses GitHub's "latest release" JSON. Null when the release carries no MustacheOS.apk. */
        fun parse(json: String): Release? {
            val root = JSONObject(json)
            val assets = root.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name") == APK } ?: return null
            return Release(
                version = root.getString("tag_name").removePrefix("v"),
                apkUrl = apk.getString("browser_download_url"),
                size = apk.getLong("size"),
                sha256 = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
            )
        }

        /** True when [candidate] is a later version than [current]: "0.10.0" is newer than "0.9.1". */
        fun isNewer(candidate: String, current: String): Boolean {
            val a = numbers(candidate); val b = numbers(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
                if (d != 0) return d > 0
            }
            return false
        }

        private fun numbers(v: String) =
            v.substringBefore('-').split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
    }
}
