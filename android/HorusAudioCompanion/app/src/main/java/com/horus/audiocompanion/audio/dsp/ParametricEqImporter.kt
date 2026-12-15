package com.horus.audiocompanion.audio.dsp

/**
 * Parses standard AutoEQ / EqualizerAPO `ParametricEQ.txt` files:
 * - `Preamp: -6.2 dB`
 * - `Filter 1: ON PK Fc 105 Hz Gain -3.4 dB Q 0.70`
 */
object ParametricEqImporter {
    private val preampRegex = Regex("""(?i)^Preamp:\s*([+-]?\d+(?:\.\d+)?)\s*dB""")
    private val filterRegex = Regex(
        """(?i)^Filter\s+\d+:\s*ON\s+(?:PK|LSC|HSC|LS|HS)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s+Gain\s+([+-]?\d+(?:\.\d+)?)\s*dB""",
    )

    fun parse(
        rawText: String,
        profileName: String = "Imported AutoEQ",
        matchDeviceName: String? = null,
    ): AutoEqProfile? {
        var explicitPreamp: Float? = null
        val filters = mutableListOf<Pair<Float, Float>>()

        rawText.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            preampRegex.find(line)?.let { m ->
                explicitPreamp = m.groupValues[1].toFloatOrNull()?.coerceIn(-12.0f, 0.0f)
                return@forEach
            }
            filterRegex.find(line)?.let { m ->
                val freq = m.groupValues[1].toFloatOrNull()
                val gain = m.groupValues[2].toFloatOrNull()
                if (freq != null && gain != null) {
                    filters.add(freq to gain)
                }
            }
        }

        if (filters.isEmpty()) return null
        val (preampDb, bands10Db) = AutoEqCatalogResolver.mapFiltersTo10Band(filters, explicitPreamp)
        val cleanId = profileName.lowercase().replace(Regex("""[^a-z0-9]+"""), "_").trim('_').ifEmpty { "custom_autoeq" }
        return AutoEqProfile(
            id = "user_$cleanId",
            displayName = profileName,
            matchNames = listOfNotNull(matchDeviceName?.trim()?.takeIf { it.isNotEmpty() }, profileName),
            preampDb = preampDb,
            bands10Db = bands10Db,
            sourceLabel = "User ParametricEQ.txt",
        )
    }
}
