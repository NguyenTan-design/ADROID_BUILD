package com.docmanager

import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

// Logic thuần Kotlin (không phụ thuộc Android), tương đương bản PC ngày 2026-12-09.

/** Chỉ cho phép import đúng file Excel này (không phân biệt hoa/thường). */
const val IMPORT_FILE_NAME = "SUM ADDRESS.xlsm"
const val SPECIAL_DOC = "SPECIAL DOC"
const val IMAGE_NOTE = "IMAGE NOTE"
/** Thư mục "Thùng rác" nằm ở gốc thư mục chứa file (khi xóa record kèm file). */
const val TRASH_DIR = "_DocManager_Trash"

fun isAllowedImportName(name: String?): Boolean =
    name != null && name.trim().equals(IMPORT_FILE_NAME, ignoreCase = true)

private val OUT_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US)
private val TEXT_MONTH_FORMATS = listOf(
    "d-MMM-yyyy", "d MMM yyyy", "d/MMM/yyyy", "d-MMM-yy", "d MMM yy", "d MMMM yyyy", "MMM d, yyyy", "MMMM d, yyyy"
).map { DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.US) }
private val SERIAL = Regex("\\d+(\\.\\d+)?")
private val ISO_T = Regex("^(\\d{4}-\\d{1,2}-\\d{1,2})T")

/**
 * Chuẩn hóa giá trị cột Release date về DD/MM/YYYY (ngày Excel, số serial hoặc chữ).
 * Chữ không đọc được thì giữ nguyên.
 */
fun formatReleaseDate(value: String, monthFirst: Boolean = false): String {
    val text = value.trim()
    if (text.isEmpty()) return ""
    if (SERIAL.matches(text)) {
        val n = text.toDouble()
        if (n in 20000.0..80000.0) return LocalDate.of(1899, 12, 30).plusDays(n.toLong()).format(OUT_DATE)
        if (text.length == 8) {
            try { return LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE).format(OUT_DATE) } catch (_: Exception) {}
        }
        return text
    }
    parseDateKey(ISO_T.replace(text, "$1 "), monthFirst)?.let {
        return LocalDate.ofEpochDay(Math.floorDiv(it, 86400L)).format(OUT_DATE)
    }
    for (f in TEXT_MONTH_FORMATS) {
        try { return LocalDate.parse(text, f).format(OUT_DATE) } catch (_: Exception) {}
    }
    return text
}

/** Ngày Quick Note của bản cũ (MM/dd/yyyy hoặc MM/dd/yy) -> dd/MM/yyyy. */
fun usDateToDmy(value: String): String = formatReleaseDate(value, monthFirst = true)

/**
 * Khóa "dấu vân tay" cho từng dòng Excel (giống dataframe_row_keys của PC): chỉ dùng ô có dữ liệu,
 * sắp theo tên cột; các dòng giống hệt nhau được đánh số để vẫn xóa được từng dòng.
 * Cột LINK dùng giá trị gốc trong Excel (không dùng link ghép trên điện thoại).
 */
fun buildRowKeys(columns: List<String>, rows: List<Array<String>>, linkIdx: Int, origLinks: List<String>): List<String> {
    val names = columns.map { norm(it) }
    val order = names.indices.sortedBy { names[it] }
    val md = MessageDigest.getInstance("SHA-256")
    val seen = HashMap<String, Int>()
    return rows.mapIndexed { i, r ->
        val payload = StringBuilder()
        for (c in order) {
            val v = (if (c == linkIdx) origLinks.getOrElse(i) { "" } else r[c]).trim()
            if (v.isEmpty()) continue
            // ghi kèm độ dài để nội dung ô không thể giả làm ranh giới giữa các ô
            payload.append(names[c].length).append(':').append(names[c]).append(v.length).append(':').append(v)
        }
        val digest = md.digest(payload.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val n = seen[digest] ?: 0
        seen[digest] = n + 1
        "$digest:$n"
    }
}

/** Tên chưa bị dùng: a.pdf -> a (2).pdf -> a (3).pdf ... */
fun uniqueDocName(name: String, taken: (String) -> Boolean): String {
    val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var cand = name
    var n = 2
    while (taken(cand)) { cand = "$stem ($n)$ext"; n++ }
    return cand
}
