package ru.ivanivorontsov.tropa.extract

/**
 * Reads the few manifest fields needed to tell split APKs of one app from
 * another. aapt2 writes them as binary XML; the package, version and split
 * name are attributes on the manifest element.
 */
internal data class ManifestFacts(
    val packageName: String?,
    val versionCode: Long?,
    val versionName: String?,
    val splitName: String?,
    val requiredSplitTypes: String?,
    val label: String?,
)

internal fun readManifestFacts(xml: ByteArray): ManifestFacts? {
    if (xml.size < 8 || u16(xml, 0) != RES_XML) return null
    val strings = stringPool(xml) ?: return null
    var packageName: String? = null
    var versionCode: Long? = null
    var versionName: String? = null
    var splitName: String? = null
    var requiredSplitTypes: String? = null
    var label: String? = null
    var position = 8
    while (position + 8 <= xml.size) {
        val type = u16(xml, position)
        val size = u32(xml, position + 4).toInt()
        if (size < 8 || position + size > xml.size) break
        if (type == START_ELEMENT) {
            val element = elementName(xml, strings, position)
            if (element == "manifest") {
                for (attr in attributes(xml, strings, position)) {
                    when (attr.name) {
                        "package" -> packageName = packageName ?: attr.text
                        "versionCode" -> versionCode = versionCode ?: attr.number
                        "versionName" -> versionName = versionName ?: attr.text
                        "split" -> splitName = splitName ?: attr.text
                        "requiredSplitTypes" -> requiredSplitTypes = requiredSplitTypes ?: attr.text
                    }
                }
            } else if (element == "application") {
                label = label ?: attributes(xml, strings, position).firstOrNull { it.name == "label" }?.text
            }
        }
        position += size
    }
    if (packageName == null && versionCode == null && splitName == null) return null
    return ManifestFacts(packageName, versionCode, versionName, splitName, requiredSplitTypes, label)
}

private data class Attr(val name: String, val text: String?, val number: Long?)

private fun attributes(xml: ByteArray, strings: List<String>, position: Int): List<Attr> {
    val ext = position + 16
    if (ext + 20 > xml.size) return emptyList()
    val attrStart = u16(xml, ext + 8)
    val attrSize = u16(xml, ext + 10)
    val attrCount = u16(xml, ext + 12)
    if (attrSize < 20 || attrCount > 64) return emptyList()
    val out = ArrayList<Attr>(attrCount)
    for (index in 0 until attrCount) {
        val at = ext + attrStart + index * attrSize
        if (at + 20 > xml.size) break
        val name = strings.getOrNull(u32(xml, at + 4).toInt()) ?: continue
        val raw = u32(xml, at + 8)
        val dataType = xml[at + 15].toInt() and 0xff
        val data = u32(xml, at + 16)
        val text = when (dataType) {
            TYPE_STRING -> strings.getOrNull(data.toInt()) ?: strings.getOrNull(raw.toInt())
            else -> null
        }
        val number = when (dataType) {
            TYPE_INT_DEC, TYPE_INT_HEX -> data
            else -> null
        }
        out += Attr(name, text, number)
    }
    return out
}

private fun elementName(xml: ByteArray, strings: List<String>, position: Int): String? {
    val ext = position + 16
    if (ext + 8 > xml.size) return null
    return strings.getOrNull(u32(xml, ext + 4).toInt())
}

private fun stringPool(xml: ByteArray): List<String>? {
    var position = 8
    while (position + 8 <= xml.size) {
        val type = u16(xml, position)
        val headerSize = u16(xml, position + 2)
        val size = u32(xml, position + 4).toInt()
        if (size < 8 || position + size > xml.size) return null
        if (type == STRING_POOL) {
            if (headerSize < 28 || position + headerSize > xml.size) return null
            val count = u32(xml, position + 8).toInt()
            val flags = u32(xml, position + 16).toInt()
            val stringsStart = u32(xml, position + 20).toInt()
            if (count < 0 || count > 100_000) return null
            if (position + headerSize + count * 4 > xml.size) return null
            val utf8 = flags and UTF8_FLAG != 0
            return List(count) { index ->
                val relative = u32(xml, position + headerSize + index * 4).toInt()
                decodeString(xml, position + stringsStart + relative, utf8)
            }
        }
        position += size
    }
    return null
}

private fun decodeString(xml: ByteArray, start: Int, utf8: Boolean): String {
    if (start < 0 || start >= xml.size) return ""
    return if (utf8) {
        val (_, afterChars) = utf8Length(xml, start)
        val (byteLength, data) = utf8Length(xml, afterChars)
        if (data < 0 || byteLength < 0 || data + byteLength > xml.size) ""
        else xml.decodeToString(data, data + byteLength)
    } else {
        val (length, data) = utf16Length(xml, start)
        val byteLength = length * 2
        if (data < 0 || byteLength < 0 || data + byteLength > xml.size) ""
        else String(xml, data, byteLength, Charsets.UTF_16LE)
    }
}

private fun utf8Length(xml: ByteArray, offset: Int): Pair<Int, Int> {
    if (offset >= xml.size) return 0 to -1
    val first = xml[offset].toInt() and 0xff
    return if (first and 0x80 != 0) {
        if (offset + 1 >= xml.size) return 0 to -1
        val value = ((first and 0x7f) shl 8) or (xml[offset + 1].toInt() and 0xff)
        value to offset + 2
    } else {
        first to offset + 1
    }
}

private fun utf16Length(xml: ByteArray, offset: Int): Pair<Int, Int> {
    if (offset + 2 > xml.size) return 0 to -1
    val first = u16(xml, offset)
    return if (first and 0x8000 != 0) {
        if (offset + 4 > xml.size) return 0 to -1
        val value = ((first and 0x7fff) shl 16) or u16(xml, offset + 2)
        value to offset + 4
    } else {
        first to offset + 2
    }
}

private fun u16(bytes: ByteArray, offset: Int): Int {
    if (offset + 2 > bytes.size) return 0
    return (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
}

private fun u32(bytes: ByteArray, offset: Int): Long {
    if (offset + 4 > bytes.size) return 0
    return (bytes[offset].toLong() and 0xff) or
        ((bytes[offset + 1].toLong() and 0xff) shl 8) or
        ((bytes[offset + 2].toLong() and 0xff) shl 16) or
        ((bytes[offset + 3].toLong() and 0xff) shl 24)
}

private const val RES_XML = 0x0003
private const val STRING_POOL = 0x0001
private const val START_ELEMENT = 0x0102
private const val UTF8_FLAG = 1 shl 8
private const val TYPE_STRING = 0x03
private const val TYPE_INT_DEC = 0x10
private const val TYPE_INT_HEX = 0x11
