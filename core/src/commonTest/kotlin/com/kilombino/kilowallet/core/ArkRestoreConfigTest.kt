package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ark.Ark
import kotlin.test.*

class ArkRestoreConfigTest {
    private val pinned = "server_address = \"" + Ark.SERVER + "\"\nesplora_address = \"" + Ark.ESPLORA + "\"\n"

    @Test fun equivalentEndpointKeysAndRpcOnlyAlwaysUsePublisherEndpoints() {
        for (config in listOf(
            "server_address = 'https://other.invalid'\nesplora_address = 'https://chain.invalid'",
            "\"server_address\" = \"https://other.invalid\"\n'esplora_address' = 'https://chain.invalid'",
            "\"\\u0073erver_address\" = 'https://other.invalid'\n\"\\U00000065splora_address\" = 'https://chain.invalid'",
            "SERVER_ADDRESS = 'https://other.invalid'\nESPLORA_ADDRESS = 'https://chain.invalid'",
            "server_address = 'https://other.invalid'\nbitcoind_address = 'http://rpc.invalid'\nbitcoind_user = 'synthetic'\nbitcoind_pass = 'synthetic'",
            "'bitcoind_address' = 'http://rpc.invalid'\n\"bitcoind_cookiefile\" = '/synthetic/cookie'",
            "server_address = 'https://other.invalid'",
            "esplora_address = 'https://chain.invalid'"
        )) assertEquals(pinned, Ark.withOurServers(config))
    }

    @Test fun preservesEverySupportedNonNetworkScalarWithCanonicalTypes() {
        val input = """
            # Native scalar fields, including settings older backups omit.
            server_address = 'https://other.invalid#x'
            esplora_address = 'https://chain.invalid'
            vtxo_refresh_expiry_threshold = 200
            vtxo_exit_margin = 15
            htlc_recv_claim_delta = 19
            lightning_receive_claim_retries = 7
            fallback_fee_rate = 750
            round_tx_required_confirmations = 3
            offboard_required_confirmations = 4
            offboard_lost_tx_grace_period_secs = 7_200
            daemon_sync_interval_secs = +120
            change_vtxo_split_factor = 0b11
            daemon_manual_sync = true
            "VTXO_KEY_GAP_LIMIT" = 0x4d2
            user_agent = 'synthetic/1.2#test'
        """.trimIndent().replace("\n", "\r\n")
        val expected = pinned + """
            vtxo_refresh_expiry_threshold = 200
            vtxo_exit_margin = 15
            htlc_recv_claim_delta = 19
            lightning_receive_claim_retries = 7
            fallback_fee_rate = 750
            round_tx_required_confirmations = 3
            offboard_required_confirmations = 4
            offboard_lost_tx_grace_period_secs = 7200
            daemon_sync_interval_secs = 120
            change_vtxo_split_factor = 3
            daemon_manual_sync = true
            vtxo_key_gap_limit = 1234
            user_agent = "synthetic/1.2#test"
        """.trimIndent() + "\n"
        val output = Ark.withOurServers(input)
        assertEquals(expected, output)
        assertEquals(output, Ark.withOurServers(output))
    }

    @Test fun avoidsCopyingAmbiguousUnsupportedOrMalformedConfiguration() {
        val old = "server_address = 'https://other.invalid'\n"
        for (extra in listOf(
            "server_address = 'https://duplicate.invalid'",
            "\"SERVER_ADDRESS\" = 'https://duplicate.invalid'",
            "\"\\u0073erver_address\" = 'https://duplicate.invalid'",
            "server_address_extra = 'https://other.invalid'",
            "[server]\naddress = 'https://other.invalid'",
            "server.address = 'https://other.invalid'",
            "vtxo_key_gap_limit = 100001",
            "vtxo_key_gap_limit = -1",
            "vtxo_key_gap_limit = 1__2",
            "vtxo_key_gap_limit = '123'",
            "vtxo_key_gap_limit = 01",
            "vtxo_exit_margin = 65536",
            "lightning_receive_claim_retries = 256",
            "change_vtxo_split_factor = 0",
            "daemon_sync_interval_secs = 9223372036854775808",
            "daemon_manual_sync = 1",
            "user_agent = \"synthetic/1\\nheader\"",
            "user_agent = \"\"\"synthetic/1\nextra\"\"\"",
            "bitcoind_pass = 'synthetic' trailing",
            "bitcoind_pass = \"\\uD800\"",
            "bitcoind_pass = \"\\q\"",
            "bitcoind_address = ['http://rpc.invalid']",
            "unknown_future_policy = 2",
            "socks5_proxy = 'socks5h://proxy.invalid:9050'",
            "server_access_token = 'synthetic-token'"
        )) {
            val error = assertFailsWith<IllegalStateException> { Ark.withOurServers(old + extra) }
            assertTrue(error.message.orEmpty().contains("Keep the original backup file."))
            assertFalse(error.message.orEmpty().contains("synthetic-token"))
        }
        assertFailsWith<IllegalStateException> { Ark.withOurServers("# no fields") }
        assertFailsWith<IllegalStateException> { Ark.withOurServers("x".repeat(65_537)) }
    }
}
