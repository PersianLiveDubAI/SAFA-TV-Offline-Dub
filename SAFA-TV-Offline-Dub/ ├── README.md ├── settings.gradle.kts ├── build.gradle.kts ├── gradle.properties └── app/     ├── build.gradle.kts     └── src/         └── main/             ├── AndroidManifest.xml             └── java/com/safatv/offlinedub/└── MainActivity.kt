
private object M3uParser {
    fun load(address: String): List<TvChannel> {
        require(
            address.startsWith("https://") ||
            address.startsWith("http://")
        ) {
            "نشانی باید با http:// یا https:// شروع شود."
        }

        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "SAFA-TV/0.1")

        return try {
            connection.connect()

            connection.inputStream.bufferedReader().use { reader ->
                val lines = reader.readLines()
                val result = mutableListOf<TvChannel>()

                var name = "شبکه"
                var logo: String? = null

                for (line in lines) {
                    when {
                        line.startsWith("#EXTINF", ignoreCase = true) -> {
                            name = line.substringAfterLast(",")
                                .trim()
                                .ifBlank { "شبکه" }

                            logo = Regex("""tvg-logo="([^"]+)"""")
                                .find(line)
                                ?.groupValues
                                ?.getOrNull(1)
                        }

                        line.isNotBlank() && !line.startsWith("#") -> {
                            result.add(
                                TvChannel(
                                    name = name,
                                    streamUrl = line.trim(),
                                    logoUrl = logo
                                )
                            )

                            name = "شبکه"
                            logo = null
                        }
                    }
                }

                result
            }
        } finally {
            connection.disconnect()
        }
    }
}
