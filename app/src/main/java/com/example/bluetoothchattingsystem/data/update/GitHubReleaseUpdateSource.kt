package com.example.bluetoothchattingsystem.data.update

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class GitHubReleaseUpdateSource : UpdateSource {

    override suspend fun fetchLatestVersion(): AppUpdateInfo? = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL("https://api.github.com/repos/danycli/Bluetooth-Chatting-System/releases/latest")
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", "bchat-android-update")
            connection.setRequestProperty("Accept", "application/vnd.github.v3+json")
            connection.connectTimeout = 10000
            connection.readTimeout = 10000

            val responseCode = connection.responseCode
            if (responseCode == HttpURLConnection.HTTP_OK) {
                val reader = BufferedReader(InputStreamReader(connection.inputStream))
                val response = StringBuilder()
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    response.append(line)
                }
                reader.close()

                val json = JSONObject(response.toString())
                val tagName = json.optString("tag_name", "")
                val versionName = tagName.removePrefix("v").trim()
                val releaseNotes = json.optString("body", "No release notes provided.")
                val releaseDateRaw = json.optString("published_at", "")
                val releaseDate = if (releaseDateRaw.length >= 10) releaseDateRaw.substring(0, 10) else releaseDateRaw
                val downloadUrl = json.optString("html_url", "https://github.com/danycli/Bluetooth-Chatting-System/releases")

                if (versionName.isNotEmpty()) {
                    // Fetch versionCode from the raw version.properties file at this specific tag
                    var versionCode = 0
                    var propertiesVersionName = versionName
                    
                    var propsConnection: HttpURLConnection? = null
                    try {
                        val propsUrl = URL("https://raw.githubusercontent.com/danycli/Bluetooth-Chatting-System/$tagName/version.properties")
                        propsConnection = propsUrl.openConnection() as HttpURLConnection
                        propsConnection.requestMethod = "GET"
                        propsConnection.connectTimeout = 5000
                        propsConnection.readTimeout = 5000

                        if (propsConnection.responseCode == HttpURLConnection.HTTP_OK) {
                            val propsReader = BufferedReader(InputStreamReader(propsConnection.inputStream))
                            val properties = java.util.Properties()
                            properties.load(propsReader)
                            propsReader.close()

                            versionCode = (properties.getProperty("VERSION_CODE") ?: "0").trim().toIntOrNull() ?: 0
                            val parsedName = properties.getProperty("VERSION_NAME")?.trim()
                            if (!parsedName.isNullOrEmpty()) {
                                propertiesVersionName = parsedName
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("GitHubReleaseUpdate", "Failed to fetch version.properties", e)
                    } finally {
                        propsConnection?.disconnect()
                    }

                    AppUpdateInfo(
                        versionName = propertiesVersionName,
                        versionCode = versionCode,
                        releaseNotes = releaseNotes,
                        releaseDate = releaseDate,
                        downloadUrl = downloadUrl
                    )
                } else null
            } else {
                Log.w("GitHubReleaseUpdate", "Failed to fetch update, response code: $responseCode")
                null
            }
        } catch (e: Exception) {
            Log.e("GitHubReleaseUpdate", "Error fetching latest release from GitHub", e)
            null
        } finally {
            connection?.disconnect()
        }
    }
}
