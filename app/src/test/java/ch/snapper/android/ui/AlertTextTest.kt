package ch.snapper.android.ui

import ch.snapper.android.R
import ch.snapper.android.data.AlertDto
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertTextTest {
    private val source = AlertDto(
        "id", "2026-12-03T10:00:00Z", "order_unknown", "high",
        title = "Server title", body = "Server body",
    )

    @Test
    fun knownUnknownOrderRendersLocallyAndOnlyTranslatesOwnedTokensInTheirSlots() {
        val alert = source.copy(
            titleLocKey = "alerts.title.order_unknown",
            bodyLocKey = "alerts.body.order_unknown_unresolved",
            bodyLocArgs = listOf("BUY", "0.12", "SELL", "ambiguous venue response"),
        )
        val english = mapOf(
            R.string.alert_title_order_unknown to "Order state unknown",
            R.string.alert_body_order_unknown_unresolved to "%1\$s %2\$s %3\$s state unknown: %4\$s",
            R.string.alert_argument_side_buy to "BUY",
            R.string.alert_argument_reason_ambiguous to "Ambiguous exchange response",
        )
        val polish = mapOf(
            R.string.alert_title_order_unknown to "Nieznany stan zlecenia",
            R.string.alert_body_order_unknown_unresolved to "%1\$s %2\$s %3\$s — stan nieznany: %4\$s",
            R.string.alert_argument_side_buy to "KUPNO",
            R.string.alert_argument_reason_ambiguous to "Niejednoznaczna odpowiedź giełdy",
        )
        assertEquals(
            AlertText("Order state unknown", "BUY 0.12 SELL state unknown: Ambiguous exchange response"),
            resolveAlertText(alert, english::getValue),
        )
        assertEquals(
            AlertText("Nieznany stan zlecenia", "KUPNO 0.12 SELL — stan nieznany: Niejednoznaczna odpowiedź giełdy"),
            resolveAlertText(alert, polish::getValue),
        )
        val externalMessage = "venue rejected 10% and echoed %1\$s"
        assertEquals(
            "KUPNO 0.12 SELL — stan nieznany: $externalMessage",
            resolveAlertText(alert.copy(bodyLocArgs = listOf("buy", "0.12", "SELL", externalMessage)), polish::getValue).body,
        )
    }

    @Test
    fun quotedAndLegacyFillsShareArityAndKeepFinancialArgumentsVerbatim() {
        val resources = mapOf(
            R.string.alert_body_order_fill_full to "%1\$s %2\$s %3\$s @ %4\$s filled on %5\$s",
            R.string.alert_body_order_fill_full_quoted to "%1\$s %2\$s %3\$s @ %4\$s filled on %5\$s",
            R.string.alert_argument_side_sell to "SPRZEDAŻ",
        )
        val values = listOf("Sell", "0.123456789123456789", "BUY", "0.000000000000000001 USD", "venue")
        for (key in listOf("alerts.body.order_fill_full", "alerts.body.order_fill_full_quoted")) {
            val alert = source.copy(bodyLocKey = key, bodyLocArgs = values)
            assertEquals(
                "SPRZEDAŻ 0.123456789123456789 BUY @ 0.000000000000000001 USD filled on venue",
                resolveAlertText(alert, resources::getValue).body,
            )
        }
    }

    @Test
    fun criticalTitleAndBodyFormatStringHeartbeatCountAndOnlyLocalizeStatus() {
        val resources = mapOf(
            R.string.alert_title_critical_system_error to "System: %1\$s",
            R.string.alert_body_critical_system_error to "%1\$s/%2\$s reported %3\$s %4\$s times",
            R.string.alert_argument_status_error to "Błąd",
        )
        val alert = source.copy(
            titleLocKey = "alerts.title.critical_system_error",
            titleLocArgs = listOf("error"),
            bodyLocKey = "alerts.body.critical_system_error",
            bodyLocArgs = listOf("error", "Warning", "ERROR", "12"),
        )
        assertEquals(AlertText("System: error", "error/Warning reported Błąd 12 times"), resolveAlertText(alert, resources::getValue))
    }

    @Test
    fun missingUnknownOrMalformedMetadataRetainsIndependentServerFallbacks() {
        val alert = source.copy(
            titleLocKey = "alerts.title.order_fill_full",
            bodyLocKey = "alerts.body.position_stop_loss_fired",
            bodyLocArgs = listOf("too few"),
        )
        val resources = mapOf(
            R.string.alert_title_order_fill_full to "Filled",
            R.string.alert_body_position_stop_loss_fired to "%1\$q %2\$s",
        )
        assertEquals(AlertText("Server title", "Server body"), resolveAlertText(source, resources::getValue))
        assertEquals(AlertText("Filled", "Server body"), resolveAlertText(alert, resources::getValue))
        assertEquals(
            AlertText("Filled", "Server body"),
            resolveAlertText(alert.copy(bodyLocArgs = listOf("BTC", "venue")), resources::getValue),
        )
        assertEquals(
            AlertText("Server title", "Server body"),
            resolveAlertText(alert.copy(titleLocKey = "alerts.body.position_stop_loss_fired", bodyLocKey = "alerts.body.unknown"), resources::getValue),
        )
    }

    @Test
    fun urgentSafetyAlertsRenderLocalizedHaltSummaryCancelReasonAndManualSide() {
        val resources = mapOf(
            R.string.alert_title_live_trading_stopped to "Handel na żywo zatrzymany",
            R.string.alert_body_live_trading_stopped to "Zatrzymano.",
            R.string.alert_title_live_halt_protection_update to "Aktualizacja ochrony",
            R.string.alert_body_live_halt_protection_partial to "Anulowane: %1\$s (%2\$s). Pozycje: %3\$s.",
            R.string.alert_argument_halt_pending to "w toku",
            R.string.alert_argument_halt_unknown to "nieznane",
            R.string.alert_title_order_cancel_unknown to "Stan anulowania nieznany",
            R.string.alert_body_order_cancel_unknown to "Anulowanie %1\$s (%2\$s): %3\$s",
            R.string.alert_argument_reason_ambiguous to "Niejednoznaczna odpowiedź giełdy",
            R.string.alert_title_order_manual_check to "Sprawdź ręcznie",
            R.string.alert_body_order_manual_check to "%1\$s %2\$s %3\$s na %4\$s",
            R.string.alert_argument_side_buy to "KUPNO",
            R.string.alert_argument_halt_more_count to "(+%1\$s więcej)",
            R.string.alert_title_portfolio_drift_resolved to "Odchylenie ustąpiło",
            R.string.alert_body_portfolio_drift_resolved_reason to "Odchylenie na %1\$s (%2\$s): %3\$s",
            R.string.alert_argument_reason_matched to "zgodne",
        )
        assertEquals(
            AlertText("Handel na żywo zatrzymany", "Zatrzymano."),
            resolveAlertText(
                source.copy(
                    alertType = "live_halt_latched",
                    titleLocKey = "alerts.title.live_trading_stopped",
                    bodyLocKey = "alerts.body.live_trading_stopped",
                ),
                resources::getValue,
            ),
        )
        assertEquals(
            AlertText("Aktualizacja ochrony", "Anulowane: BTC-EUR limit (o1) (w toku). Pozycje: nieznane."),
            resolveAlertText(
                source.copy(
                    alertType = "live_halt_latched",
                    titleLocKey = "alerts.title.live_halt_protection_update",
                    bodyLocKey = "alerts.body.live_halt_protection_partial",
                    bodyLocArgs = listOf("BTC-EUR limit (o1)", "pending", "unknown"),
                ),
                resources::getValue,
            ),
        )
        assertEquals(
            AlertText("Stan anulowania nieznany", "Anulowanie BTC-EUR (ex-1): Niejednoznaczna odpowiedź giełdy"),
            resolveAlertText(
                source.copy(
                    titleLocKey = "alerts.title.order_cancel_unknown",
                    bodyLocKey = "alerts.body.order_cancel_unknown",
                    bodyLocArgs = listOf("BTC-EUR", "ex-1", "ambiguous venue response"),
                ),
                resources::getValue,
            ),
        )
        assertEquals(
            AlertText("Sprawdź ręcznie", "KUPNO 0.5 BTC-EUR na kraken"),
            resolveAlertText(
                source.copy(
                    titleLocKey = "alerts.title.order_manual_check",
                    bodyLocKey = "alerts.body.order_manual_check",
                    bodyLocArgs = listOf("BUY", "0.5", "BTC-EUR", "kraken"),
                ),
                resources::getValue,
            ),
        )
        assertEquals(
            AlertText("Aktualizacja ochrony", "Anulowane: BTC-EUR limit (o1) (+3 więcej) (w toku). Pozycje: (+2 więcej)."),
            resolveAlertText(
                source.copy(
                    alertType = "live_halt_latched",
                    titleLocKey = "alerts.title.live_halt_protection_update",
                    bodyLocKey = "alerts.body.live_halt_protection_partial",
                    bodyLocArgs = listOf("BTC-EUR limit (o1) (+3 more)", "pending", "(+2 more)"),
                ),
                resources::getValue,
            ),
        )
        assertEquals(
            AlertText("Odchylenie ustąpiło", "Odchylenie na Kraken (w-1): zgodne"),
            resolveAlertText(
                source.copy(
                    alertType = "drift",
                    titleLocKey = "alerts.title.portfolio_drift_resolved",
                    bodyLocKey = "alerts.body.portfolio_drift_resolved_reason",
                    bodyLocArgs = listOf("Kraken", "w-1", "matched"),
                ),
                resources::getValue,
            ),
        )
    }
}
