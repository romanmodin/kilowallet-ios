package com.kilombino.kilowallet.core.ln

/** Stage an authenticated move in an exclusively created sibling. Publish must never replace a destination. */
fun installMovedNode(entries: List<Pair<String, ByteArray>>, occupied: () -> Boolean, stage: () -> String,
                     write: (String, ByteArray) -> Unit, read: (String) -> ByteArray?,
                     keepPassword: (String) -> Unit, publish: (String) -> Unit, discard: (String) -> Unit): Long {
    check(!occupied()) { "This wallet already has Lightning files. Nothing was replaced." }
    val seen = mutableSetOf<String>()
    for ((name, _) in entries) {
        require(name.all { it.code in 32..126 && it != '\\' } &&
            name.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
            seen.add(name.lowercase())) { "Unexpected or duplicate move file." }
    }
    val data = entries.toMap()
    val pw = data[LnMove.PASSWORD_ENTRY]?.decodeToString(throwOnInvalidSequence = true)
    require(!pw.isNullOrEmpty()) { "Missing Lightning password." }
    val birthday = data[LnMove.BIRTHDAY_ENTRY]?.decodeToString()?.toLongOrNull()
    require(birthday != null && birthday >= 0) { "Missing or invalid node birthday." }
    for (path in listOf("data/chain/bitcoin/mainnet/wallet.db", "data/graph/mainnet/channel.db"))
        require(data[path]?.isNotEmpty() == true) { "Missing or empty node database." }
    val temp = stage()
    try {
        for ((name, bytes) in entries) {
            if (name == LnMove.PASSWORD_ENTRY || name == LnMove.BIRTHDAY_ENTRY) continue
            val path = "$temp/$name"
            write(path, bytes)
            check(read(path)?.contentEquals(bytes) == true) { "The staged node did not match the move file." }
        }
        check(!occupied()) { "Lightning data appeared during import." }
        keepPassword(pw)
        publish(temp)
    } finally { discard(temp) }
    return birthday
}
