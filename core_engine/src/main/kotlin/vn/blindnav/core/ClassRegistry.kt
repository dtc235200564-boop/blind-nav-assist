package vn.blindnav.core

/** Thông tin một lớp vật cản, đọc từ `ai_pipeline/classes.yaml` (TV1). */
data class ClassInfo(
    val id: Int,
    val name: String,
    val labelVi: String,
    val tier: Int,
    /** Trọng số nguy hiểm (class_weight) dùng trong RiskScorer. */
    val riskWeight: Double,
    /** "STOP" hoặc "NONE". NONE = không bao giờ phát cảnh báo cho lớp này (vd. vạch qua đường). */
    val audioClip: String,
    val groundContact: Boolean,
    /** true = ổ gà / cầu thang xuống / bậc thềm: nhớ tiếp khi ra khỏi khung (StepMemory). */
    val stepMemory: Boolean,
) {
    val alertable: Boolean get() = audioClip != "NONE" && riskWeight > 0.0
}

/**
 * Danh sách lớp vật cản. Nguồn duy nhất: `ai_pipeline/classes.yaml`.
 * TV3 đọc file (assets) thành chuỗi rồi gọi [fromYaml].
 */
class ClassRegistry(classes: Collection<ClassInfo>) {
    private val byId: Map<Int, ClassInfo> = classes.associateBy { it.id }

    init {
        require(byId.size == classes.size) { "class_id bị trùng" }
    }

    val size: Int get() = byId.size
    val all: List<ClassInfo> get() = byId.values.sortedBy { it.id }

    operator fun get(id: Int): ClassInfo? = byId[id]

    /**
     * Lớp lạ (không có trong danh sách) vẫn coi là vật cản chạm đất với trọng số 1.0:
     * an toàn hơn là bỏ qua.
     */
    fun infoOrDefault(id: Int): ClassInfo = byId[id]
        ?: ClassInfo(id, "unknown_$id", "Vật cản", tier = 2, riskWeight = 1.0, audioClip = "STOP", groundContact = true, stepMemory = false)

    companion object {
        /**
         * Đọc classes.yaml theo đúng cấu trúc TV1 đang dùng:
         * ```
         * classes:
         *   0:
         *     name: "person"
         *     risk_weight: 1.0
         *     ...
         * ```
         * Chỉ hỗ trợ dạng khối như trên (không cần thư viện YAML).
         */
        fun fromYaml(text: String): ClassRegistry {
            val entries = LinkedHashMap<Int, MutableMap<String, String>>()
            var inClasses = false
            var classIndent = -1
            var current: MutableMap<String, String>? = null
            for (rawLine in text.lines()) {
                val line = stripComment(rawLine).trimEnd()
                if (line.isBlank()) continue
                val indent = line.length - line.trimStart().length
                val content = line.trim()
                if (indent == 0) {
                    inClasses = content == "classes:"
                    current = null
                    classIndent = -1
                    continue
                }
                if (!inClasses) continue
                val idMatch = Regex("^(\\d+):\\s*(\\{.*\\})?$").find(content)
                if (idMatch != null && (classIndent == -1 || indent == classIndent)) {
                    classIndent = indent
                    val m = LinkedHashMap<String, String>()
                    entries[idMatch.groupValues[1].toInt()] = m
                    current = m
                    // Dạng một dòng: 0: { name: "person", tier: 1, ... }
                    val inline = idMatch.groupValues[2]
                    if (inline.isNotEmpty()) {
                        splitInline(inline.removePrefix("{").removeSuffix("}")).forEach { kv ->
                            val k = kv.substringBefore(':').trim()
                            if (k.isNotEmpty()) m[k] = unquote(kv.substringAfter(':', "").trim())
                        }
                        current = null
                    }
                    continue
                }
                val c = current ?: continue
                if (indent > classIndent && content.contains(':')) {
                    c[content.substringBefore(':').trim()] = unquote(content.substringAfter(':').trim())
                }
            }
            require(entries.isNotEmpty()) { "classes.yaml không có mục 'classes:' nào" }
            return ClassRegistry(
                entries.map { (id, m) ->
                    ClassInfo(
                        id = id,
                        name = m["name"] ?: "class_$id",
                        labelVi = m["label_vi"] ?: (m["name"] ?: "class_$id"),
                        tier = m["tier"]?.toIntOrNull() ?: 2,
                        riskWeight = m["risk_weight"]?.toDoubleOrNull() ?: 1.0,
                        audioClip = m["audio_clip"] ?: "STOP",
                        groundContact = m["ground_contact"]?.toBooleanStrictOrNull() ?: true,
                        stepMemory = m["step_memory"]?.toBooleanStrictOrNull() ?: false,
                    )
                },
            )
        }

        private fun stripComment(line: String): String {
            var inQuote = false
            for (i in line.indices) {
                val ch = line[i]
                if (ch == '"') inQuote = !inQuote
                if (ch == '#' && !inQuote) return line.substring(0, i)
            }
            return line
        }

        private fun unquote(v: String): String =
            if (v.length >= 2 && ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith('\'') && v.endsWith('\'')))) v.substring(1, v.length - 1) else v

        private fun splitInline(s: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var inQuote = false
            for (ch in s) {
                if (ch == '"') inQuote = !inQuote
                if (ch == ',' && !inQuote) {
                    out.add(sb.toString())
                    sb.clear()
                } else {
                    sb.append(ch)
                }
            }
            if (sb.isNotBlank()) out.add(sb.toString())
            return out
        }
    }
}
