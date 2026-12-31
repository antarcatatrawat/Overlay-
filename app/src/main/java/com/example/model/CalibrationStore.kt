package com.example.model

import android.content.Context
import com.example.vision.ColorProfileKind
import com.example.vision.HsvClassifier
import com.example.vision.HsvColor
import com.example.vision.NormalizedPipStrip
import com.example.vision.NormalizedRoi
import java.io.StringReader

data class QuickPreset(
    val id: String,
    val label: String,
    val officialModeId: String,
    val boosterId: String? = null,
    val perk1Id: String? = null,
    val perk2Id: String? = null,
    val gridDim: Int = 7
) {
    companion object {
        val defaultTemplates: List<QuickPreset> = listOf(
            QuickPreset(id = "tpl_score_rally", label = "Score Rally", officialModeId = "score_rally"),
            QuickPreset(id = "tpl_pvp_daily", label = "PvP Daily", officialModeId = "pvp_daily"),
            QuickPreset(id = "tpl_super_sized", label = "Super Sized 8×8", officialModeId = "super_sized", gridDim = 8)
        )
    }
}

/**
 * Complete lightweight persisted state (SharedPreferences + SAF JSON export/import).
 * Zero Room database, zero network permissions.
 */
data class CalibrationSnapshot(
    val version: Int = CURRENT_VERSION,
    val roiPortrait: NormalizedRoi = NormalizedRoi.DEFAULT_PORTRAIT,
    val pipStrip: NormalizedPipStrip? = null,
    val controlXFrac: Float = 0.72f,
    val controlYFrac: Float = 0.14f,
    val overlayMarkerAlpha: Float = 0.68f,
    val overlayBarScale: Float = 1.0f,
    val showBoosterTargetOverlay: Boolean = true,
    val assistOption: ColorBlindAssistOption = ColorBlindAssistOption.AUTO,
    val boardRows: Int = 7,
    val boardCols: Int = 7,
    val superSizedGridSize: Int = 8,
    val paletteSize: Int = 6,
    val normalPrototypes: Map<PieceColor, HsvColor> = HsvClassifier.DEFAULT_NORMAL_PROTOTYPES,
    val assistPrototypes: Map<PieceColor, HsvColor> = HsvClassifier.DEFAULT_ASSIST_PROTOTYPES,
    val inventory: UserInventoryProfile = UserInventoryProfile(),
    val killSwitch: KillSwitchConfig = KillSwitchConfig(),
    val fairPlayAcknowledged: Boolean = false,
    val onboardingCollapsed: Boolean = false,
    val autoTrackRoiEnabled: Boolean = true,
    val roiProfiles: Map<String, NormalizedRoi> = emptyMap(),
    val lastSetupSnapshot: LastSetupSnapshot? = null,
    val quickPresets: List<QuickPreset> = QuickPreset.defaultTemplates
) {
    fun roiForProfile(profileKey: String): NormalizedRoi =
        roiProfiles[profileKey]?.takeIf { it.isValid() }?.clamped() ?: roiPortrait.clamped()

    companion object {
        const val CURRENT_VERSION = 3
        fun resolutionKey(width: Int, height: Int): String {
            val orient = if (height >= width) "portrait" else "landscape"
            return "${orient}_${width}x${height}"
        }
    }
}

/**
 * Pure Kotlin JSON codec for [CalibrationSnapshot] so SAF export/import round-trips
 * identically on both Android devices and plain JVM unit tests (no org.json stub errors).
 */
object CalibrationJsonCodec {

    fun encode(data: CalibrationSnapshot): String = buildString {
        append('{')
        append("\"version\":").append(data.version).append(',')
        append("\"roi\":[").append(data.roiPortrait.left).append(',').append(data.roiPortrait.top).append(',')
            .append(data.roiPortrait.right).append(',').append(data.roiPortrait.bottom).append("],")
        append("\"pip\":")
        val p = data.pipStrip
        if (p == null) {
            append("null")
        } else {
            append('[').append(p.startX).append(',').append(p.startY).append(',')
                .append(p.endX).append(',').append(p.endY).append(',')
                .append(p.totalSlots).append(',').append(p.dotRadiusFrac).append(']')
        }
        append(',')
        append("\"controlX\":").append(data.controlXFrac).append(',')
        append("\"controlY\":").append(data.controlYFrac).append(',')
        append("\"overlayAlpha\":").append(data.overlayMarkerAlpha).append(',')
        append("\"overlayScale\":").append(data.overlayBarScale).append(',')
        append("\"showBoosterTarget\":").append(data.showBoosterTargetOverlay).append(',')
        append("\"assist\":\"").append(data.assistOption.name).append("\",")
        append("\"rows\":").append(data.boardRows).append(',')
        append("\"cols\":").append(data.boardCols).append(',')
        append("\"superSizedSize\":").append(data.superSizedGridSize).append(',')
        append("\"paletteSize\":").append(data.paletteSize).append(',')
        append("\"fairPlayAck\":").append(data.fairPlayAcknowledged).append(',')
        append("\"onboardingCollapsed\":").append(data.onboardingCollapsed).append(',')
        append("\"autoTrackRoi\":").append(data.autoTrackRoiEnabled).append(',')
        append("\"roiProfiles\":").append(encodeRoiProfiles(data.roiProfiles)).append(',')
        append("\"normalProto\":").append(encodePrototypes(data.normalPrototypes)).append(',')
        append("\"assistProto\":").append(encodePrototypes(data.assistPrototypes)).append(',')
        append("\"inventory\":").append(encodeInventory(data.inventory)).append(',')
        append("\"killSwitch\":").append(encodeKillSwitch(data.killSwitch)).append(',')
        append("\"lastSetup\":").append(encodeLastSetup(data.lastSetupSnapshot)).append(',')
        append("\"quickPresets\":").append(encodeQuickPresets(data.quickPresets))
        append('}')
    }

    private fun encodeQuickPresets(presets: List<QuickPreset>): String = buildString {
        append('[')
        presets.forEachIndexed { idx, preset ->
            if (idx > 0) append(',')
            append('{')
            append("\"id\":\"").append(escapeJson(preset.id)).append("\",")
            append("\"label\":\"").append(escapeJson(preset.label)).append("\",")
            append("\"modeId\":\"").append(escapeJson(preset.officialModeId)).append("\",")
            append("\"boosterId\":").append(preset.boosterId?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
            append("\"perk1Id\":").append(preset.perk1Id?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
            append("\"perk2Id\":").append(preset.perk2Id?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
            append("\"gridDim\":").append(preset.gridDim)
            append('}')
        }
        append(']')
    }

    private fun encodeLastSetup(setup: LastSetupSnapshot?): String {
        if (setup == null) return "null"
        return buildString {
            append('{')
            append("\"modeId\":\"").append(escapeJson(setup.officialModeId)).append("\",")
            append("\"modifiers\":").append(encodeStringSet(setup.modifiers.map { it.name }.toSet())).append(',')
            append("\"boosterId\":").append(setup.boosterId?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
            append("\"perk1Id\":").append(setup.perk1Id?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
            append("\"perk2Id\":").append(setup.perk2Id?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
            append("\"hotColor\":").append(setup.hotColor?.let { "\"${it.name}\"" } ?: "null").append(',')
            append("\"energized\":").append(encodeStringSet(setup.energizedColors.map { it.name }.toSet())).append(',')
            append("\"extraX\":").append(setup.extraMoveMinMatch).append(',')
            append("\"mutVariant\":\"").append(setup.mutationLabVariant.name).append("\",")
            append("\"questSub\":").append(setup.soloQuestSubModeId?.let { "\"${escapeJson(it)}\"" } ?: "null")
            append('}')
        }
    }

    private fun encodeRoiProfiles(map: Map<String, NormalizedRoi>): String = buildString {
        append('{')
        var first = true
        for ((key, roi) in map) {
            if (!roi.isValid()) continue
            if (!first) append(',')
            first = false
            append('"').append(escapeJson(key)).append("\":[")
                .append(roi.left).append(',').append(roi.top).append(',')
                .append(roi.right).append(',').append(roi.bottom).append(']')
        }
        append('}')
    }

    private fun encodePrototypes(map: Map<PieceColor, HsvColor>): String = buildString {
        append('{')
        var first = true
        for ((color, hsv) in map) {
            if (!first) append(',')
            first = false
            append('"').append(color.name).append("\":[")
                .append(hsv.h).append(',').append(hsv.s).append(',').append(hsv.v).append(']')
        }
        append('}')
    }

    private fun encodeStringSet(set: Set<String>): String =
        set.joinToString(prefix = "[", postfix = "]") { "\"${escapeJson(it)}\"" }

    private fun encodeInventory(inv: UserInventoryProfile): String = buildString {
        append('{')
        append("\"configured\":").append(inv.isConfigured).append(',')
        append("\"trophies\":").append(inv.trophyCount).append(',')
        append("\"shield\":").append(inv.shieldActive).append(',')
        append("\"stakes\":").append(inv.stakesMultiplier).append(',')
        append("\"ownedBoosters\":").append(encodeStringSet(inv.ownedBoosterIds)).append(',')
        append("\"ownedPerks\":").append(encodeStringSet(inv.ownedPerkIds)).append(',')
        append("\"powerUps\":").append(encodeStringSet(inv.powerUpBoosterIds)).append(',')
        append("\"lastUsed\":{")
        var first = true
        for ((mode, triple) in inv.lastUsedByMode) {
            if (!first) append(',')
            first = false
            append('"').append(mode.name).append("\":[")
                .append(triple.first?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
                .append(triple.second?.let { "\"${escapeJson(it)}\"" } ?: "null").append(',')
                .append(triple.third?.let { "\"${escapeJson(it)}\"" } ?: "null")
                .append(']')
        }
        append("}}")
    }

    private fun encodeKillSwitch(ks: KillSwitchConfig): String = buildString {
        append('{')
        append("\"mc\":").append(ks.enableMonteCarlo).append(',')
        append("\"beam\":").append(ks.enableBeam2Ply).append(',')
        append("\"exp\":").append(ks.enableOpponentExpectimax).append(',')
        append("\"timing\":").append(ks.enableTimingAdvisor).append(',')
        append("\"spec\":").append(ks.enableSpecialDetector).append(',')
        append("\"autoHide\":").append(ks.enableAutoHideNonGame).append(',')
        append("\"hapticTurn\":").append(ks.enableHapticTurnAlert).append(',')
        append("\"autoFlashTimer\":").append(ks.autoFlashOnTimerMode).append(',')
        append("\"speedPreset\":\"").append(ks.speedPreset.name).append('"')
        append('}')
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    @Suppress("UNCHECKED_CAST")
    fun decode(json: String): CalibrationSnapshot? = runCatching {
        val parsed = MiniJsonParser(json).parseValue() as? Map<String, Any?> ?: return null
        val roiArr = parsed["roi"] as? List<Any?>
        val roi = if (roiArr != null && roiArr.size == 4) {
            NormalizedRoi(
                (roiArr[0] as Number).toFloat(),
                (roiArr[1] as Number).toFloat(),
                (roiArr[2] as Number).toFloat(),
                (roiArr[3] as Number).toFloat()
            ).clamped()
        } else NormalizedRoi.DEFAULT_PORTRAIT

        val pipArr = parsed["pip"] as? List<Any?>
        val pip = if (pipArr != null && pipArr.size >= 5) {
            NormalizedPipStrip(
                startX = (pipArr[0] as Number).toFloat(),
                startY = (pipArr[1] as Number).toFloat(),
                endX = (pipArr[2] as Number).toFloat(),
                endY = (pipArr[3] as Number).toFloat(),
                totalSlots = (pipArr[4] as Number).toInt(),
                dotRadiusFrac = (pipArr.getOrNull(5) as? Number)?.toFloat() ?: 0.018f
            ).clamped()
        } else null

        val assistOpt = (parsed["assist"] as? String)?.let { name ->
            ColorBlindAssistOption.entries.firstOrNull { it.name == name }
        } ?: ColorBlindAssistOption.AUTO

        val normalProtos = decodePrototypes(parsed["normalProto"] as? Map<String, Any?>, HsvClassifier.DEFAULT_NORMAL_PROTOTYPES)
        val assistProtos = decodePrototypes(parsed["assistProto"] as? Map<String, Any?>, HsvClassifier.DEFAULT_ASSIST_PROTOTYPES)

        val invMap = parsed["inventory"] as? Map<String, Any?>
        val lastUsedMap = mutableMapOf<GameMode, Triple<String?, String?, String?>>()
        (invMap?.get("lastUsed") as? Map<String, Any?>)?.forEach { (k, v) ->
            val mode = GameMode.entries.firstOrNull { it.name == k }
            val arr = v as? List<Any?>
            if (mode != null && arr != null && arr.size == 3) {
                lastUsedMap[mode] = Triple(arr[0] as? String, arr[1] as? String, arr[2] as? String)
            }
        }
        val inventory = if (invMap != null) {
            UserInventoryProfile(
                isConfigured = (invMap["configured"] as? Boolean) ?: false,
                trophyCount = ((invMap["trophies"] as? Number)?.toInt() ?: 4000).coerceIn(0, 200_000),
                ownedBoosterIds = decodeStringSet(invMap["ownedBoosters"]),
                ownedPerkIds = decodeStringSet(invMap["ownedPerks"]),
                powerUpBoosterIds = decodeStringSet(invMap["powerUps"]),
                shieldActive = (invMap["shield"] as? Boolean) ?: false,
                stakesMultiplier = ((invMap["stakes"] as? Number)?.toInt() ?: 1).coerceIn(1, 5),
                lastUsedByMode = lastUsedMap
            )
        } else UserInventoryProfile()

        val ksMap = parsed["killSwitch"] as? Map<String, Any?>
        val killSwitch = if (ksMap != null) {
            val preset = (ksMap["speedPreset"] as? String)?.let { name ->
                EngineSpeedPreset.entries.firstOrNull { it.name == name }
            } ?: EngineSpeedPreset.BALANCED
            KillSwitchConfig(
                enableMonteCarlo = (ksMap["mc"] as? Boolean) ?: true,
                enableBeam2Ply = (ksMap["beam"] as? Boolean) ?: true,
                enableOpponentExpectimax = (ksMap["exp"] as? Boolean) ?: true,
                enableTimingAdvisor = (ksMap["timing"] as? Boolean) ?: true,
                enableSpecialDetector = (ksMap["spec"] as? Boolean) ?: true,
                enableAutoHideNonGame = (ksMap["autoHide"] as? Boolean) ?: true,
                enableHapticTurnAlert = (ksMap["hapticTurn"] as? Boolean) ?: false,
                autoFlashOnTimerMode = (ksMap["autoFlashTimer"] as? Boolean) ?: true,
                speedPreset = preset
            )
        } else KillSwitchConfig()

        val decodedVersion = (parsed["version"] as? Number)?.toInt() ?: 1
        val rawRows = ((parsed["rows"] as? Number)?.toInt() ?: 7).coerceIn(5, 9)
        val rawCols = ((parsed["cols"] as? Number)?.toInt() ?: 7).coerceIn(5, 9)
        val safeSuperSized = ((parsed["superSizedSize"] as? Number)?.toInt() ?: 8).let { if (it >= 9) 9 else 8 }
        // Legacy snapshots (< v3) or non-square detections (e.g. 8x7) normalize permanently back to 7x7
        val normalizedGrid = if (decodedVersion < CalibrationSnapshot.CURRENT_VERSION || rawRows != rawCols || rawRows !in listOf(7, 8, 9)) {
            7 to 7
        } else {
            rawRows to rawCols
        }

        CalibrationSnapshot(
            version = CalibrationSnapshot.CURRENT_VERSION,
            roiPortrait = roi,
            pipStrip = pip,
            controlXFrac = ((parsed["controlX"] as? Number)?.toFloat() ?: 0.72f).coerceIn(0.02f, 0.90f),
            controlYFrac = ((parsed["controlY"] as? Number)?.toFloat() ?: 0.14f).coerceIn(0.04f, 0.86f),
            overlayMarkerAlpha = ((parsed["overlayAlpha"] as? Number)?.toFloat() ?: 0.68f).coerceIn(0.30f, 1.0f),
            overlayBarScale = ((parsed["overlayScale"] as? Number)?.toFloat() ?: 1.0f).coerceIn(0.85f, 1.25f),
            showBoosterTargetOverlay = (parsed["showBoosterTarget"] as? Boolean) ?: true,
            assistOption = assistOpt,
            boardRows = normalizedGrid.first,
            boardCols = normalizedGrid.second,
            superSizedGridSize = safeSuperSized,
            paletteSize = ((parsed["paletteSize"] as? Number)?.toInt() ?: 6).coerceIn(5, 7),
            normalPrototypes = normalProtos,
            assistPrototypes = assistProtos,
            inventory = inventory,
            killSwitch = killSwitch,
            fairPlayAcknowledged = (parsed["fairPlayAck"] as? Boolean) ?: false,
            onboardingCollapsed = (parsed["onboardingCollapsed"] as? Boolean) ?: false,
            autoTrackRoiEnabled = (parsed["autoTrackRoi"] as? Boolean) ?: true,
            roiProfiles = decodeRoiProfiles(parsed["roiProfiles"] as? Map<String, Any?>),
            lastSetupSnapshot = decodeLastSetup(parsed["lastSetup"] as? Map<String, Any?>),
            quickPresets = decodeQuickPresets(parsed["quickPresets"] as? List<Any?>)
        )
    }.getOrNull()

    @Suppress("UNCHECKED_CAST")
    private fun decodeQuickPresets(raw: List<Any?>?): List<QuickPreset> {
        if (raw == null) return QuickPreset.defaultTemplates
        val out = ArrayList<QuickPreset>(raw.size)
        for (item in raw) {
            val map = item as? Map<String, Any?> ?: continue
            val id = map["id"] as? String ?: continue
            val label = (map["label"] as? String)?.trim()?.take(28)?.takeIf { it.isNotEmpty() } ?: continue
            val modeId = map["modeId"] as? String ?: continue
            val dim = ((map["gridDim"] as? Number)?.toInt() ?: 7).let { if (it in listOf(7, 8, 9)) it else 7 }
            out += QuickPreset(
                id = id,
                label = label,
                officialModeId = modeId,
                boosterId = map["boosterId"] as? String,
                perk1Id = map["perk1Id"] as? String,
                perk2Id = map["perk2Id"] as? String,
                gridDim = dim
            )
        }
        return out
    }

    private fun decodeLastSetup(raw: Map<String, Any?>?): LastSetupSnapshot? {
        val modeId = raw?.get("modeId") as? String ?: return null
        val mods = decodeStringSet(raw["modifiers"]).mapNotNull { n ->
            ModifierId.entries.firstOrNull { it.name == n }
        }.toSet()
        val hot = (raw["hotColor"] as? String)?.let { n -> PieceColor.entries.firstOrNull { it.name == n } }
        val energized = decodeStringSet(raw["energized"]).mapNotNull { n ->
            PieceColor.entries.firstOrNull { it.name == n }
        }.toSet()
        val variant = (raw["mutVariant"] as? String)?.let { n ->
            MutationLabVariant.entries.firstOrNull { it.name == n }
        } ?: MutationLabVariant.SOLO
        return LastSetupSnapshot(
            officialModeId = modeId,
            modifiers = mods,
            boosterId = raw["boosterId"] as? String,
            perk1Id = raw["perk1Id"] as? String,
            perk2Id = raw["perk2Id"] as? String,
            hotColor = hot,
            energizedColors = energized,
            extraMoveMinMatch = ((raw["extraX"] as? Number)?.toInt() ?: 4).coerceIn(3, 6),
            mutationLabVariant = variant,
            soloQuestSubModeId = raw["questSub"] as? String
        )
    }

    private fun decodeRoiProfiles(raw: Map<String, Any?>?): Map<String, NormalizedRoi> {
        val out = LinkedHashMap<String, NormalizedRoi>()
        raw?.forEach { (k, v) ->
            val arr = v as? List<Any?>
            if (arr != null && arr.size == 4) {
                val r = NormalizedRoi(
                    (arr[0] as Number).toFloat(),
                    (arr[1] as Number).toFloat(),
                    (arr[2] as Number).toFloat(),
                    (arr[3] as Number).toFloat()
                ).clamped()
                if (r.isValid()) out[k] = r
            }
        }
        return out
    }

    private fun decodePrototypes(
        raw: Map<String, Any?>?,
        fallback: Map<PieceColor, HsvColor>
    ): Map<PieceColor, HsvColor> {
        val out = fallback.toMutableMap()
        raw?.forEach { (k, v) ->
            val color = PieceColor.entries.firstOrNull { it.name == k }
            val arr = v as? List<Any?>
            if (color != null && arr != null && arr.size == 3) {
                out[color] = HsvColor(
                    (arr[0] as Number).toFloat().coerceIn(0f, 360f),
                    (arr[1] as Number).toFloat().coerceIn(0f, 1f),
                    (arr[2] as Number).toFloat().coerceIn(0f, 1f)
                )
            }
        }
        return out
    }

    private fun decodeStringSet(raw: Any?): Set<String> =
        (raw as? List<Any?>)?.mapNotNull { it as? String }?.toSet() ?: emptySet()

    /**
     * Minimal RFC-8259 recursive-descent JSON parser (~90 lines, zero deps).
     */
    private class MiniJsonParser(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) error("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') { pos++; return map }
            while (pos < src.length) {
                skipWs()
                val key = parseString()
                skipWs()
                if (src[pos] != ':') error("Expected ':' at $pos")
                pos++
                val value = parseValue()
                map[key] = value
                skipWs()
                if (src[pos] == '}') { pos++; return map }
                if (src[pos] != ',') error("Expected ',' at $pos")
                pos++
            }
            error("Unterminated object")
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') { pos++; return list }
            while (pos < src.length) {
                list += parseValue()
                skipWs()
                if (src[pos] == ']') { pos++; return list }
                if (src[pos] != ',') error("Expected ',' at $pos")
                pos++
            }
            error("Unterminated array")
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\' && pos < src.length) {
                    val esc = src[pos++]
                    when (esc) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            while (pos < src.length && src[pos] in "0123456789+-.eE") pos++
            val token = src.substring(start, pos)
            return if (token.contains('.') || token.contains('e') || token.contains('E')) {
                token.toDouble()
            } else {
                token.toLong()
            }
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}

/**
 * Lightweight SharedPreferences-backed calibration store (strictly no Room DB).
 */
class CalibrationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    @Volatile
    private var cachedSnapshot: CalibrationSnapshot? = null

    fun load(): CalibrationSnapshot = synchronized(storeLock) {
        cachedSnapshot?.let { return it }
        val raw = prefs.getString(KEY_SNAPSHOT_JSON, null)
        if (raw == null) {
            return CalibrationSnapshot().also { cachedSnapshot = it }
        }
        val decoded = CalibrationJsonCodec.decode(raw)
        if (decoded == null) {
            return CalibrationSnapshot().also { cachedSnapshot = it }
        }
        return if (decoded.version < CalibrationSnapshot.CURRENT_VERSION) {
            // Migrate v1 -> v2: refresh default colors while preserving Fair-Play ack, inventory,
            // bar position, kill-switch, and valid existing pipStrip / roiProfiles.
            val migrated = decoded.copy(
                version = CalibrationSnapshot.CURRENT_VERSION,
                normalPrototypes = HsvClassifier.DEFAULT_NORMAL_PROTOTYPES,
                pipStrip = decoded.pipStrip?.clamped(),
                roiProfiles = decoded.roiProfiles.filterValues { it.isValid() }
            )
            saveLocked(migrated)
            migrated
        } else {
            cachedSnapshot = decoded
            decoded
        }
    }

    private fun saveLocked(snapshot: CalibrationSnapshot) {
        cachedSnapshot = snapshot
        prefs.edit().putString(KEY_SNAPSHOT_JSON, CalibrationJsonCodec.encode(snapshot)).apply()
    }

    fun save(snapshot: CalibrationSnapshot) = synchronized(storeLock) {
        saveLocked(snapshot)
    }

    fun update(transform: (CalibrationSnapshot) -> CalibrationSnapshot): CalibrationSnapshot = synchronized(storeLock) {
        val next = transform(load())
        saveLocked(next)
        next
    }

    fun resetProfile(profile: ColorProfileKind): CalibrationSnapshot = update { cur ->
        if (profile == ColorProfileKind.ASSIST) {
            cur.copy(assistPrototypes = HsvClassifier.DEFAULT_ASSIST_PROTOTYPES)
        } else {
            cur.copy(normalPrototypes = HsvClassifier.DEFAULT_NORMAL_PROTOTYPES)
        }
    }

    fun resetRoiAndPip(): CalibrationSnapshot = update { cur ->
        cur.copy(roiPortrait = NormalizedRoi.DEFAULT_PORTRAIT, pipStrip = null)
    }

    fun resetAll(): CalibrationSnapshot = synchronized(storeLock) {
        val fresh = CalibrationSnapshot(fairPlayAcknowledged = load().fairPlayAcknowledged)
        saveLocked(fresh)
        fresh
    }

    fun exportJson(): String = CalibrationJsonCodec.encode(load())

    fun importJson(json: String): CalibrationSnapshot? = synchronized(storeLock) {
        val decoded = CalibrationJsonCodec.decode(json) ?: return null
        saveLocked(decoded)
        decoded
    }

    companion object {
        private val storeLock = Any()
        private const val PREFS_NAME = "match_masters_advisor_cal_v1"
        private const val KEY_SNAPSHOT_JSON = "snapshot_json"
    }
}
