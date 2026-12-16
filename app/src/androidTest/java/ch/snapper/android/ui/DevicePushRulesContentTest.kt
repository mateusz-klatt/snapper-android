package ch.snapper.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.R
import ch.snapper.android.data.DeskDto
import ch.snapper.android.data.DevicePushRule
import ch.snapper.android.data.PushPreference
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.desks.DeskIssue
import ch.snapper.android.features.desks.DeskState
import ch.snapper.android.features.push.PushActions
import ch.snapper.android.features.push.PushPreferenceStatus
import ch.snapper.android.features.push.PushState
import ch.snapper.android.features.push.PushStatus
import ch.snapper.android.features.push.deviceRuleAlertTypes
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DevicePushRulesContentTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()

    private val desk = DeskDto("desk-public-id", "Research desk")
    private val paper = WalletDto("paper-public-id", "Practice wallet", isPaper = true)
    private val live = WalletDto("live-public-id", "Main wallet", isPaper = false)
    private val walletName get() = "${paper.label} (${text(R.string.paper)})"

    @Test
    fun createsWalletRuleWithQuietHoursAndTimedMuteUsingAlreadyLoadedCatalogs() {
        val fixture = Fixture(loadedCatalog())
        show(fixture)
        mainText(R.string.device_rules_empty).assertIsDisplayed()
        add()
        choose(R.string.device_rule_scope_device, R.string.device_rule_scope_wallet)
        save().assertIsNotEnabled()
        chooseFirstCatalogEntry(desk.label)
        save().assertIsNotEnabled()
        chooseFirstCatalogEntry(walletName)
        choose(R.string.notification_defaults_fill, R.string.records_alert_type_drift)
        choose(R.string.notification_defaults_medium, R.string.notification_defaults_high)

        switch(0).performClick().assertIsOff()
        switch(1).performClick().assertIsOn()
        editField(0, "24:00")
        save().assertIsNotEnabled()
        editField(0, "21:30")
        editField(1, "07:15")
        switch(2).performClick().assertIsOn()
        editField(2, "invalid datetime")
        save().assertIsNotEnabled()
        val beforeShortcut = Instant.now()
        pressDialog(R.string.device_rule_mute_thirty)
        save().assertIsEnabled().performClick()
        save().assertIsNotEnabled()
        dialogButton(R.string.device_rule_cancel).assertIsNotEnabled()

        compose.runOnIdle {
            val write = fixture.saves.single()
            val until = Instant.parse(requireNotNull(write.rule.muteUntil))
            assertTrue(until >= beforeShortcut.plusSeconds(1800) && until <= Instant.now().plusSeconds(1800))
            assertEquals(
                Save(DEVICE, null, DevicePushRule(
                    "drift", false, "high", 1290, 435, write.rule.muteUntil, "UTC", desk.publicId, paper.publicId,
                )),
                write,
            )
            assertEquals(0, fixture.deskLoads)
            assertEquals(0, fixture.walletLoads)
            fixture.setStatus(PushPreferenceStatus.READY, listOf(fixture.receipt("new-rule", write.rule)))
        }
        save().assertDoesNotExist()
        compose.onNodeWithText(desk.label).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(walletName).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("21:30 – 07:15 (UTC)").performScrollTo().assertIsDisplayed()
        mainText(R.string.device_rule_muted).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun editingLocksOriginalScopeAndKeepsDraftAcrossRejectionAndReadOnlyReconciliation() {
        val existing = rule("existing", operator = desk.publicId, wallet = live.publicId)
        val fixture = Fixture(DeviceRuleCatalog(), preferences = listOf(existing))
        show(fixture)
        pressMain(R.string.device_rule_edit)
        dialogText(R.string.records_alert_type_drift).assertIsNotEnabled()
        dialogText(R.string.device_rule_apply_to).assertDoesNotExist()
        dialogNode(hasText(desk.publicId.take(8))).assertIsDisplayed()
        dialogNode(hasText(live.publicId.take(8))).assertIsDisplayed()
        compose.runOnIdle { fixture.catalog.value = loadedCatalog() }
        dialogNode(hasText(desk.label)).assertIsDisplayed()
        dialogNode(hasText(live.label)).assertIsDisplayed()
        choose(R.string.notification_defaults_medium, R.string.notification_defaults_low)
        save().performClick()
        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.REJECTED) }
        dialogText(R.string.notification_defaults_save_failed).performScrollTo().assertIsDisplayed()
        dialogButton(R.string.notification_defaults_low).assertIsEnabled()
        save().assertIsEnabled()

        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.READY) }
        save().assertIsDisplayed()
        save().performClick()
        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.UNKNOWN) }
        dialogText(R.string.order_unknown_outcome).performScrollTo().assertIsDisplayed()
        save().assertIsNotEnabled()
        switch(0).assertIsNotEnabled()
        pressDialog(R.string.refresh)
        compose.runOnIdle {
            val expected = Save(DEVICE, existing.publicId, DevicePushRule(
                "drift", true, "low", null, null, null, "UTC", desk.publicId, live.publicId,
            ))
            assertEquals(listOf(expected, expected), fixture.saves)
            assertEquals(1, fixture.refreshes)
            assertEquals(0, fixture.deskLoads)
            fixture.setStatus(PushPreferenceStatus.READY, listOf(fixture.receipt("replacement", expected.rule)))
        }
        save().assertDoesNotExist()
        mainText(R.string.notification_defaults_low).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun removingLegacyScopedRuleUsesOwnedIdAndPreservesGlobalRuleAfterCancelAndRefusal() {
        val global = rule("global")
        val legacy = rule("legacy", type = "legacy_kind", operator = desk.publicId)
        val fixture = Fixture(loadedCatalog(), preferences = listOf(global, legacy))
        show(fixture)
        compose.onAllNodes(mainMatcher(button(R.string.device_rule_edit))).assertCountEquals(1)
        val removeLegacy = compose.onAllNodes(mainMatcher(button(R.string.device_rule_remove))).assertCountEquals(2)[1]
        removeLegacy.performScrollTo().performClick()
        dialogNode(hasText("legacy_kind")).assertIsDisplayed()
        dialogNode(hasText(desk.label)).assertIsDisplayed()
        dialogButton(R.string.device_rule_cancel).performClick()
        compose.runOnIdle { assertTrue(fixture.removals.isEmpty()) }

        removeLegacy.performScrollTo().performClick()
        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.SAVING) }
        dialogButton(R.string.device_rule_remove).assertIsNotEnabled()
        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.READY) }
        dialogButton(R.string.device_rule_remove).performClick()
        dialogNode(hasText("legacy_kind")).assertExists()
        compose.runOnIdle { fixture.allowRemoval = true }
        dialogButton(R.string.device_rule_remove).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("legacy_kind").assertDoesNotExist()
        mainText(R.string.device_rule_scope_device).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(DEVICE to "legacy", DEVICE to "legacy"), fixture.removals)
            assertEquals(listOf(global), fixture.state.value.preferences)
        }
    }

    @Test
    fun scopedPickerLoadsDeskOnceAndRecoversUnavailableCatalogsWithoutSubmitting() {
        val fixture = Fixture(DeviceRuleCatalog(loadingWallets = true))
        show(fixture)
        add()
        compose.runOnIdle { assertEquals(0, fixture.deskLoads) }
        choose(R.string.device_rule_scope_device, R.string.device_rule_scope_desk)
        save().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, fixture.deskLoads)
            fixture.catalog.value = fixture.catalog.value.copy(desks = DeskState(loaded = true, issue = DeskIssue.LOAD))
        }
        dialogText(R.string.desk_load_error).assertIsDisplayed()
        pressDialog(R.string.retry)
        compose.runOnIdle {
            assertEquals(2, fixture.deskLoads)
            fixture.catalog.value = fixture.catalog.value.copy(desks = DeskState(loaded = true))
        }
        dialogText(R.string.device_rules_no_desks).assertIsDisplayed()
        compose.runOnIdle { fixture.catalog.value = fixture.catalog.value.copy(desks = loadedCatalog().desks) }
        chooseFirstCatalogEntry(desk.label)
        save().assertIsEnabled().performClick()
        compose.runOnIdle {
            val saved = fixture.saves.single()
            assertEquals(
                Save(DEVICE, null, DevicePushRule("order_fill_full", true, "medium", null, null, null, "UTC", desk.publicId)),
                saved,
            )
            fixture.setStatus(PushPreferenceStatus.READY, listOf(fixture.receipt("desk-override", saved.rule)))
        }
        save().assertDoesNotExist()

        add()
        choose(R.string.device_rule_scope_device, R.string.device_rule_scope_wallet)
        chooseFirstCatalogEntry(desk.label)
        dialogText(R.string.device_rule_wallet_scope_help).performScrollTo().assertIsDisplayed()
        save().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(0, fixture.walletLoads)
            fixture.catalog.value = fixture.catalog.value.copy(loadingWallets = false)
        }
        pressDialog(R.string.retry)
        compose.runOnIdle {
            assertEquals(1, fixture.walletLoads)
            fixture.catalog.value = fixture.catalog.value.copy(wallets = emptyList(), loadingWallets = false)
        }
        dialogText(R.string.device_rules_no_wallets).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { fixture.catalog.value = fixture.catalog.value.copy(wallets = listOf(paper, live)) }
        chooseFirstCatalogEntry(live.label)
        save().assertIsEnabled()
        dialogButton(R.string.device_rule_cancel).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(2, fixture.deskLoads)
            assertEquals(1, fixture.saves.size)
        }
    }

    @Test
    fun duplicateAlertTypesAreExcludedOnlyFromTheirExactScope() {
        val globalRules = deviceRuleAlertTypes.map { rule("global-$it", type = it) }
        val fixture = Fixture(loadedCatalog(), preferences = globalRules)
        show(fixture)
        add()
        save().assertIsNotEnabled()
        dialogButton(R.string.device_rule_select_scope).assertIsNotEnabled()

        choose(R.string.device_rule_scope_device, R.string.device_rule_scope_desk)
        chooseFirstCatalogEntry(desk.label)
        dialogButton(R.string.notification_defaults_fill).assertIsEnabled()
        save().assertIsEnabled()
        dialogButton(R.string.device_rule_cancel).performClick()
        compose.runOnIdle {
            assertTrue(fixture.saves.isEmpty())
            assertEquals(globalRules, fixture.state.value.preferences)
            assertEquals(0, fixture.deskLoads)
        }
    }

    @Test
    fun listIsReadOnlyUntilLoadedAndRetiredRegistrationClosesOpenEditor() {
        val fixture = Fixture(loadedCatalog(), preferences = listOf(rule("known")))
        fixture.setStatus(PushPreferenceStatus.LOADING)
        show(fixture)
        compose.onNodeWithTag("push.rules.add").assertIsNotEnabled()
        mainText(R.string.device_rule_edit).assertIsNotEnabled()
        mainText(R.string.device_rule_remove).assertIsNotEnabled()

        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.LOAD_FAILED) }
        mainText(R.string.notification_defaults_load_failed).assertIsDisplayed()
        pressMain(R.string.refresh)
        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.UNKNOWN) }
        mainText(R.string.order_unknown_outcome).assertExists()
        compose.onNodeWithTag("push.rules.add").assertIsNotEnabled()
        pressMain(R.string.refresh)
        compose.runOnIdle { fixture.setStatus(PushPreferenceStatus.READY) }
        add()
        save().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, fixture.refreshes)
            fixture.state.value = PushState()
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithTag("push.rules").assertDoesNotExist()
        compose.runOnIdle {
            fixture.state.value = PushState(
                status = PushStatus.ACCEPTED, preferenceStatus = PushPreferenceStatus.READY,
                preferenceDeviceId = "replacement-device",
            )
        }
        save().assertDoesNotExist()
        compose.onNodeWithTag("push.rules.add").assertIsEnabled()
        mainText(R.string.device_rules_empty).assertIsDisplayed()
        compose.runOnIdle { assertTrue(fixture.saves.isEmpty()) }
    }

    private fun show(fixture: Fixture) {
        compose.setContent {
            SnapperTheme {
                CompositionLocalProvider(LocalDisplayTimeZone provides ZoneId.of("UTC")) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        DevicePushRulesContent(fixture.state.value, fixture.actions, fixture.catalog.value)
                    }
                }
            }
        }
    }

    private fun loadedCatalog() = DeviceRuleCatalog(
        desks = DeskState(desks = listOf(desk), loaded = true), wallets = listOf(paper, live),
    )

    private fun rule(id: String, type: String = "drift", operator: String? = null, wallet: String? = null) =
        PushPreference(id, DEVICE, type, true, "medium", operator, wallet)

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun button(id: Int) = hasText(text(id)) and hasClickAction()
    private fun mainMatcher(matcher: SemanticsMatcher) = matcher and !hasAnyAncestor(isDialog())
    private fun dialogNode(matcher: SemanticsMatcher) = compose.onNode(matcher and hasAnyAncestor(isDialog()))
    private fun dialogText(id: Int) = dialogNode(hasText(text(id)))
    private fun dialogButton(id: Int) = dialogNode(button(id))
    private fun mainText(id: Int) = compose.onNode(mainMatcher(hasText(text(id))))
    private fun mainButton(id: Int) = compose.onNode(mainMatcher(button(id)))
    private fun pressMain(id: Int) = mainButton(id).performScrollTo().performClick()
    private fun pressDialog(id: Int) = dialogButton(id).performScrollTo().performClick()
    private fun add() = compose.onNodeWithTag("push.rules.add").performScrollTo().performClick()
    private fun save() = compose.onNodeWithTag("push.rules.save")
    private fun switch(index: Int) = compose.onAllNodes(isToggleable() and hasAnyAncestor(isDialog()))
        .assertCountEquals(3)[index].performScrollTo()

    private fun choose(opener: Int, option: Int) {
        pressDialog(opener)
        choosePopup(text(option))
    }

    private fun chooseFirstCatalogEntry(name: String) {
        val selectors = compose.onAllNodes(button(R.string.device_rule_select_scope) and hasAnyAncestor(isDialog()) and isEnabled())
        selectors[0].performScrollTo().performClick()
        choosePopup(name)
    }

    private fun choosePopup(label: String) {
        compose.onNode(hasText(label) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
    }

    private fun editField(index: Int, value: String) {
        compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[index].performScrollTo().performTextReplacement(value)
    }

    private data class Save(val device: String, val existing: String?, val rule: DevicePushRule)

    private class Fixture(initial: DeviceRuleCatalog, preferences: List<PushPreference> = emptyList()) {
        val state = mutableStateOf(PushState(
            status = PushStatus.ACCEPTED, preferences = preferences,
            preferenceDeviceId = DEVICE, preferenceStatus = PushPreferenceStatus.READY,
        ))
        var refreshes = 0
        var deskLoads = 0
        var walletLoads = 0
        var allowRemoval = false
        val saves = mutableListOf<Save>()
        val removals = mutableListOf<Pair<String, String>>()
        val catalog = mutableStateOf(initial.copy(loadDesks = ::loadDesks, loadWallets = ::loadWallets))
        val actions = PushActions(
            refresh = {
                refreshes++
                setStatus(PushPreferenceStatus.LOADING)
            },
            savePreference = { device, existing, rule ->
                saves.add(Save(device, existing, rule))
                setStatus(PushPreferenceStatus.SAVING)
                true
            },
            removePreference = { device, id ->
                removals.add(device to id)
                if (allowRemoval) {
                    setStatus(PushPreferenceStatus.READY, state.value.preferences.filterNot { it.publicId == id })
                }
                allowRemoval
            },
        )

        fun setStatus(status: PushPreferenceStatus, preferences: List<PushPreference> = state.value.preferences) {
            state.value = state.value.copy(preferenceStatus = status, preferences = preferences)
        }

        fun receipt(id: String, rule: DevicePushRule) = PushPreference(
            id, DEVICE, rule.alertType, rule.enabled, rule.minPriority,
            rule.operatorPublicId, rule.walletPublicId, rule.quietHoursStartMin, rule.quietHoursEndMin,
            rule.muteUntil, rule.timezone,
        )

        private fun loadDesks() {
            deskLoads++
            catalog.value = catalog.value.copy(desks = catalog.value.desks.copy(loading = true, issue = null))
        }

        private fun loadWallets() {
            walletLoads++
            catalog.value = catalog.value.copy(loadingWallets = true)
        }
    }

    private companion object {
        const val DEVICE = "current-device"
    }
}
