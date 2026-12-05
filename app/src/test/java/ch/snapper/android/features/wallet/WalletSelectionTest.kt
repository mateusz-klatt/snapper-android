package ch.snapper.android.features.wallet

import ch.snapper.android.AppUiState
import ch.snapper.android.UiError
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletSelectionTest {
    private val paperWallet = WalletDto("wallet-paper", "Practice", isPaper = true)
    private val liveWallet = WalletDto("wallet-live", "Live", isPaper = false)
    private val user = UserDto("alice", "trader")

    @Test
    fun autoSelectTargetReturnsFirstWalletOnlyWhenAllowedAndUnselected() {
        assertEquals(
            "wallet-paper",
            WalletSelection.autoSelectTarget(
                allowAutoSelect = true,
                activeWalletPublicId = null,
                wallets = listOf(paperWallet, liveWallet),
            ),
        )
        assertNull(
            WalletSelection.autoSelectTarget(
                allowAutoSelect = false,
                activeWalletPublicId = null,
                wallets = listOf(paperWallet, liveWallet),
            ),
        )
        assertNull(
            WalletSelection.autoSelectTarget(
                allowAutoSelect = true,
                activeWalletPublicId = "wallet-live",
                wallets = listOf(paperWallet, liveWallet),
            ),
        )
        assertNull(
            WalletSelection.autoSelectTarget(
                allowAutoSelect = true,
                activeWalletPublicId = null,
                wallets = emptyList(),
            ),
        )
    }

    @Test
    fun deriveShowsLoadingWhenWalletsEmptyAndLoadingWithoutError() {
        val derived = WalletSelectorState.derive(
            AppUiState(user = user, snapshot = null, isLoading = true, error = null),
        )

        assertEquals(WalletSelectorLabel.Loading, derived.label)
        assertFalse(derived.shouldShowLoadError)
        assertNull(derived.selectedWallet)
    }

    @Test
    fun deriveShowsUnavailableAndLoadErrorWhenWalletsEmptyAfterFailure() {
        val derived = WalletSelectorState.derive(
            AppUiState(user = user, snapshot = null, isLoading = false, error = UiError.NETWORK),
        )

        assertEquals(WalletSelectorLabel.Unavailable, derived.label)
        assertTrue(derived.shouldShowLoadError)
        assertTrue(derived.wallets.isEmpty())
    }

    @Test
    fun deriveShowsUnavailableWithoutLoadErrorWhenSnapshotHasNoWallets() {
        val snapshot = DashboardSnapshot(user, emptyList(), emptyList(), emptyList(), emptyList())
        val derived = WalletSelectorState.derive(
            AppUiState(user = user, snapshot = snapshot, isLoading = false, error = null),
        )

        assertEquals(WalletSelectorLabel.Unavailable, derived.label)
        assertFalse(derived.shouldShowLoadError)
    }

    @Test
    fun deriveShowsSelectWalletWhenWalletsExistWithoutMatchingSelection() {
        val missingUser = user.copy(activeWalletPublicId = "missing")
        val snapshot = DashboardSnapshot(missingUser, listOf(paperWallet, liveWallet), emptyList(), emptyList(), emptyList())

        val nullSelection = WalletSelectorState.derive(
            AppUiState(user = user, snapshot = snapshot.copy(user = user), isLoading = false),
        )
        val staleSelection = WalletSelectorState.derive(
            AppUiState(user = missingUser, snapshot = snapshot, isLoading = false),
        )

        assertEquals(WalletSelectorLabel.SelectWallet, nullSelection.label)
        assertEquals(WalletSelectorLabel.SelectWallet, staleSelection.label)
        assertFalse(staleSelection.shouldShowLoadError)
    }

    @Test
    fun deriveShowsSelectedWalletWhenActiveWalletExistsInSnapshot() {
        val activeUser = user.copy(activeWalletPublicId = liveWallet.publicId)
        val snapshot = DashboardSnapshot(activeUser, listOf(paperWallet, liveWallet), emptyList(), emptyList(), emptyList())

        val derived = WalletSelectorState.derive(
            AppUiState(user = activeUser, snapshot = snapshot, isLoading = false, error = UiError.NETWORK),
        )

        assertEquals(WalletSelectorLabel.Selected(liveWallet), derived.label)
        assertEquals(liveWallet, derived.selectedWallet)
        assertFalse(derived.shouldShowLoadError)
    }
}
