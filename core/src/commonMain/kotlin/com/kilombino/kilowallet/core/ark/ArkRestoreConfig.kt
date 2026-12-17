package com.kilombino.kilowallet.core.ark

/**
 * The pinned Bark config is a flat set of scalar fields. Its native writer emits
 * that format. Read those fields before any restore writes; never copy arbitrary
 * TOML syntax into a file which will subsequently be interpreted by the engine.
 *
 * This deliberately supports only the flat schema (not a general TOML editor).
 * Unsupported/ambiguous settings fail without modifying the original backup.
 */
internal object ArkRestoreConfig {
    private const val INVALID = "Ark backup configuration is invalid or unsupported. Keep the original backup file."
    private const val CUSTOM_NETWORK = "Ark backup uses a custom proxy or access token. Keep the original backup file."
    private const val MAX_SIZE = 65_536
    private val replaced = setOf("server_address", "esplora_address", "bitcoind_address",
        "bitcoind_cookiefile", "bitcoind_user", "bitcoind_pass", "bitcoind_zmq_address")
    private val blockDeltas = setOf("vtxo_refresh_expiry_threshold", "vtxo_exit_margin",
        "htlc_recv_claim_delta", "round_tx_required_confirmations", "offboard_required_confirmations")
    private val integers = mapOf(
        "lightning_receive_claim_retries" to 255L,
        "fallback_fee_rate" to Long.MAX_VALUE,
        "offboard_lost_tx_grace_period_secs" to Long.MAX_VALUE,
        "daemon_sync_interval_secs" to Long.MAX_VALUE,
        "change_vtxo_split_factor" to 3L,
        "vtxo_key_gap_limit" to 100_000L
    )
    private fun invalid(): Nothing = throw IllegalStateException(INVALID)
    private fun ensure(ok: Boolean) { if (!ok) invalid() }
    private fun bare(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-'

    fun normalize(config: String): String {
        ensure(config.length in 1..MAX_SIZE)
        // Split only at physical LF. CR is permitted only as part of CRLF.
        val lines = config.split('\n')
        val seen = mutableSetOf<String>()
        val kept = linkedMapOf<String, String>()
        for ((index, raw) in lines.withIndex()) {
            val text = if (index < lines.lastIndex) raw.removeSuffix("\r") else raw
            ensure(text.none { it == '\r' || (it < ' ' && it != '\t') || it == '\u007f' })
            val line = Line(text)
            line.space()
            if (line.done() || line.peek() == '#') continue
            val key = line.key()
            ensure(key.isNotEmpty() && key.all(::bare))
            val canonical = key.lowercase()
            // Config's key lookup is case-insensitive; reject aliases/duplicates.
            ensure(seen.add(canonical))
            line.space()
            line.expect('=')
            line.space()
            when {
                canonical in replaced -> line.string() // Validate, then replace/remove this network setting.
                canonical == "socks5_proxy" || canonical == "server_access_token" -> {
                    line.string()
                    // Do not send an old server credential to the app's server or
                    // silently bypass an explicitly configured privacy proxy.
                    throw IllegalStateException(CUSTOM_NETWORK)
                }
                canonical in blockDeltas || canonical in integers -> {
                    val n = line.unsigned()
                    ensure(n <= if (canonical in blockDeltas) 65_535L else integers.getValue(canonical))
                    ensure(canonical != "change_vtxo_split_factor" || n >= 1L)
                    kept[canonical] = n.toString()
                }
                canonical == "daemon_manual_sync" -> {
                    val v = line.atom()
                    ensure(v == "true" || v == "false")
                    kept[canonical] = v
                }
                canonical == "user_agent" -> {
                    val v = line.string()
                    // Native RPCs require a lower-case ASCII implementation name;
                    // retain a visible single-line version, without header controls.
                    val slash = v.indexOf('/')
                    ensure(slash in 1..32 && slash < v.lastIndex && v.length <= 256)
                    ensure(v.take(slash).all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' })
                    ensure(v.drop(slash + 1).all { it in '!'..'~' })
                    // TOML basic-string output escapes the only two possible special characters.
                    kept[canonical] = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                }
                else -> invalid()
            }
            line.space()
            ensure(line.done() || line.peek() == '#')
        }
        ensure(seen.isNotEmpty())
        return buildString {
            append("server_address = \"").append(Ark.SERVER).append("\"\n")
            append("esplora_address = \"").append(Ark.ESPLORA).append("\"\n")
            for ((key, value) in kept) append(key).append(" = ").append(value).append('\n')
        }
    }

    private class Line(private val text: String) {
        private var pos = 0
        fun done() = pos == text.length
        fun peek() = text.getOrNull(pos)
        fun space() { while (peek() == ' ' || peek() == '\t') pos++ }
        fun expect(c: Char) { ensure(peek() == c); pos++ }
        fun key(): String {
            if (peek() == '"' || peek() == '\'') return string()
            val start = pos
            while (peek()?.let(::bare) == true) pos++
            return text.substring(start, pos)
        }
        fun atom(): String {
            val start = pos
            while (!done() && peek() != ' ' && peek() != '\t' && peek() != '#') pos++
            return text.substring(start, pos).also { ensure(it.isNotEmpty()) }
        }
        fun unsigned(): Long {
            val token = atom()
            // Canonical Bark integers are decimal, but TOML also allows radix
            // prefixes and underscores between digits. Reject overflow/coercion.
            val (digits, radix) = when {
                token.startsWith("0x") -> token.drop(2) to 16
                token.startsWith("0o") -> token.drop(2) to 8
                token.startsWith("0b") -> token.drop(2) to 2
                else -> token.removePrefix("+") to 10
            }
            fun validDigit(c: Char) = (c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F') &&
                c.digitToIntOrNull(radix) != null
            ensure(digits.isNotEmpty() && validDigit(digits.first()) && validDigit(digits.last()))
            for ((i, c) in digits.withIndex()) {
                ensure(validDigit(c) || (c == '_' && i > 0 && i < digits.lastIndex &&
                    validDigit(digits[i - 1]) && validDigit(digits[i + 1])))
            }
            val normalized = digits.replace("_", "")
            ensure(radix != 10 || normalized.length == 1 || normalized.first() != '0')
            return normalized.toLongOrNull(radix) ?: invalid()
        }

        fun string(): String {
            val quote = peek() ?: invalid()
            ensure(quote == '"' || quote == '\'')
            pos++
            val out = StringBuilder()
            while (!done()) {
                val c = text[pos++]
                if (c == quote) return out.toString()
                if (c == '\\' && quote == '"') {
                    val e = peek() ?: invalid()
                    pos++
                    when (e) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        'b' -> out.append('\b')
                        't' -> out.append('\t')
                        'n' -> out.append('\n')
                        'f' -> out.append('\u000c')
                        'r' -> out.append('\r')
                        'u', 'U' -> {
                            val count = if (e == 'u') 4 else 8
                            ensure(text.length - pos >= count)
                            val hex = text.substring(pos, pos + count)
                            ensure(hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
                            val cp = hex.toLongOrNull(16) ?: invalid()
                            ensure(cp in 0..0x10ffff && cp !in 0xd800..0xdfff)
                            pos += count
                            if (cp <= 0xffff) out.append(cp.toInt().toChar())
                            else {
                                val n = cp.toInt() - 0x10000
                                out.append((0xd800 + (n shr 10)).toChar())
                                out.append((0xdc00 + (n and 0x3ff)).toChar())
                            }
                        }
                        else -> invalid()
                    }
                } else {
                    // Do not accept lone UTF-16 surrogate units or unescaped controls.
                    if (c in '\ud800'..'\udbff') {
                        val next = peek() ?: invalid()
                        ensure(next in '\udc00'..'\udfff')
                        pos++
                        out.append(c).append(next)
                    } else {
                        ensure(c !in '\udc00'..'\udfff' && (c >= ' ' || c == '\t') && c != '\u007f')
                        out.append(c)
                    }
                }
            }
            invalid()
        }
    }
}
