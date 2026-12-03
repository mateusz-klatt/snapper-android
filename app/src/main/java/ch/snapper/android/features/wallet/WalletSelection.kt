package ch.snapper.android.features.wallet

import ch.snapper.android.AppUiState
import ch.snapper.android.data.WalletDto

sealed interface WalletSelectorLabel {
    data class Selected(val wallet: WalletDto) : WalletSelectorLabel
    data object Loading : WalletSelectorLabel
    data object Unavailable : WalletSelectorLabel
    data object SelectWallet : WalletSelectorLabel
}

data class WalletSelectorState(
    val wallets: List<WalletDto>,
    val selectedWalletId: String?,
    val selectedWallet: WalletDto?,
    val label: WalletSelectorLabel,
    val shouldShowLoadError: Boolean,
) {
    companion object {
        fun derive(state: AppUiState): WalletSelectorState {
            val wallets = state.snapshot?.wallets.orEmpty()
            val selectedId = state.user?.activeWalletPublicId
            val selectedWallet = selectedId?.let { id -> wallets.firstOrNull { it.publicId == id } }
            val label = when {
                selectedWallet != null -> WalletSelectorLabel.Selected(selectedWallet)
                wallets.isEmpty() -> if (state.isLoading && state.error == null) {
                    WalletSelectorLabel.Loading
                } else {
                    WalletSelectorLabel.Unavailable
                }
                else -> WalletSelectorLabel.SelectWallet
            }
            return WalletSelectorState(
                wallets = wallets,
                selectedWalletId = selectedId,
                selectedWallet = selectedWallet,
                label = label,
                shouldShowLoadError = state.error != null && wallets.isEmpty(),
            )
        }
    }
}

object WalletSelection {
    /**
     * Mirror iOS WalletPickerViewModel: auto-select the first wallet on initial load when no
     * wallet is selected yet, without overwriting an explicit selection or empty catalogs.
     */
    fun autoSelectTarget(
        allowAutoSelect: Boolean,
        activeWalletPublicId: String?,
        wallets: List<WalletDto>,
    ): String? {
        if (!allowAutoSelect || activeWalletPublicId != null) return null
        return wallets.firstOrNull()?.publicId
    }
}
