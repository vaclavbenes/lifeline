package interop

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule

@OptIn(ExperimentalSerializationApi::class)
internal class YamlDecoder(
    private val data: Map<String, Any>,
    override val serializersModule: SerializersModule
) : AbstractDecoder() {
    private var elementIndex = 0
    private var currentKeyName: String? = null

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        while (elementIndex < descriptor.elementsCount) {
            val name = descriptor.getElementName(elementIndex)
            if (data.containsKey(name)) {
                currentKeyName = name
                return elementIndex++
            }
            elementIndex++
        }
        return CompositeDecoder.DECODE_DONE
    }

    override fun decodeString(): String {
        val key = currentKeyName ?: throw SerializationException("No current key")
        val valObj = data[key] ?: throw SerializationException("Missing value for key $key")
        return valObj.toString()
    }

    override fun decodeInt(): Int {
        val key = currentKeyName ?: throw SerializationException("No current key")
        val valObj = data[key] ?: throw SerializationException("Missing value for key $key")
        return valObj.toString().toIntOrNull() ?: throw SerializationException("Invalid integer for key $key: $valObj")
    }

    override fun decodeBoolean(): Boolean {
        val key = currentKeyName ?: throw SerializationException("No current key")
        val valObj = data[key] ?: throw SerializationException("Missing value for key $key")
        return valObj.toString().lowercase().toBooleanStrictOrNull() ?: throw SerializationException("Invalid boolean for key $key: $valObj")
    }

    override fun decodeValue(): Any {
        val key = currentKeyName ?: throw SerializationException("No current key")
        return data[key] ?: throw SerializationException("Missing value for key $key")
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder {
        val key = currentKeyName
        if (key != null) {
            val value = data[key]
            if (value is List<*>) {
                return YamlListDecoder(value.map { it.toString() }, serializersModule)
            }
        }
        return this
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal class YamlListDecoder(
    private val list: List<String>,
    override val serializersModule: SerializersModule
) : AbstractDecoder() {
    private var index = 0

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        if (index < list.size) {
            return index++
        }
        return CompositeDecoder.DECODE_DONE
    }

    override fun decodeString(): String {
        return list[index - 1]
    }

    override fun decodeInt(): Int {
        return list[index - 1].toIntOrNull() ?: throw SerializationException("Invalid integer in list: ${list[index - 1]}")
    }

    override fun decodeBoolean(): Boolean {
        return list[index - 1].lowercase().toBooleanStrictOrNull() ?: throw SerializationException("Invalid boolean in list: ${list[index - 1]}")
    }

    override fun decodeLong(): Long {
        return list[index - 1].toLongOrNull() ?: throw SerializationException("Invalid long in list: ${list[index - 1]}")
    }

    override fun decodeDouble(): Double {
        return list[index - 1].toDoubleOrNull() ?: throw SerializationException("Invalid double in list: ${list[index - 1]}")
    }

    override fun decodeFloat(): Float {
        return list[index - 1].toFloatOrNull() ?: throw SerializationException("Invalid float in list: ${list[index - 1]}")
    }

    override fun decodeByte(): Byte {
        return list[index - 1].toByteOrNull() ?: throw SerializationException("Invalid byte in list: ${list[index - 1]}")
    }

    override fun decodeShort(): Short {
        return list[index - 1].toShortOrNull() ?: throw SerializationException("Invalid short in list: ${list[index - 1]}")
    }

    override fun decodeChar(): Char {
        return list[index - 1].singleOrNull() ?: throw SerializationException("Invalid char in list: ${list[index - 1]}")
    }

    override fun decodeValue(): Any {
        return list[index - 1]
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal open class Yaml(
    override val serializersModule: SerializersModule = EmptySerializersModule()
) : StringFormat {
    companion object Default : Yaml()

    override fun <T> decodeFromString(deserializer: DeserializationStrategy<T>, string: String): T {
        val data = parseYaml(string)
        val decoder = YamlDecoder(data, serializersModule)
        return decoder.decodeSerializableValue(deserializer)
    }

    override fun <T> encodeToString(serializer: SerializationStrategy<T>, value: T): String {
        throw UnsupportedOperationException("Encoding is not supported")
    }
}

internal fun parseYaml(yaml: String): Map<String, Any> {
    val result = mutableMapOf<String, Any>()
    val lines = yaml.lines()
    var currentKey: String? = null
    val currentList = mutableListOf<String>()

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

        if (trimmed.startsWith("-")) {
            val value = trimmed.removePrefix("-").trim().removeSurrounding("\"").removeSurrounding("'")
            currentList.add(value)
        } else if (trimmed.contains(":")) {
            if (currentKey != null && currentList.isNotEmpty()) {
                result[currentKey] = currentList.toList()
                currentList.clear()
            }
            val parts = trimmed.split(":", limit = 2)
            val key = parts[0].trim()
            val valStr = parts[1].trim()
            if (valStr.isEmpty()) {
                currentKey = key
            } else {
                if (valStr.startsWith("[") && valStr.endsWith("]")) {
                    val items = valStr.removeSurrounding("[", "]")
                        .split(",")
                        .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                        .filter { it.isNotEmpty() }
                    result[key] = items
                } else {
                    result[key] = valStr.removeSurrounding("\"").removeSurrounding("'")
                }
                currentKey = null
            }
        }
    }
    if (currentKey != null && currentList.isNotEmpty()) {
        result[currentKey] = currentList.toList()
    }
    return result
}

@OptIn(ExperimentalForeignApi::class)
internal fun readTextFile(path: String): String? {
    val file = platform.posix.fopen(path, "r") ?: return null
    try {
        platform.posix.fseek(file, 0, platform.posix.SEEK_END)
        val size = platform.posix.ftell(file)
        platform.posix.fseek(file, 0, platform.posix.SEEK_SET)
        if (size <= 0) return ""

        val buffer = ByteArray(size.toInt())
        buffer.usePinned { pinned ->
            val bytesRead = platform.posix.fread(pinned.addressOf(0), 1u, size.toULong(), file)
            return buffer.decodeToString(endIndex = bytesRead.toInt())
        }
    } finally {
        platform.posix.fclose(file)
    }
}
