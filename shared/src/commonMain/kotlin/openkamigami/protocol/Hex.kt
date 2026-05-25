package openkamigami.protocol

fun ByteArray.toHexString(): String = joinToString(" ") { byte ->
    byte.toUByte().toString(16).padStart(2, '0').uppercase()
}
