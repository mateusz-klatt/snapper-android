package ch.snapper.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import ch.snapper.android.data.FinancialColorConvention
import ch.snapper.android.data.FinancialDirectionColor
import ch.snapper.android.data.financialDirectionColor
import java.math.BigDecimal

/** The app's positive green, shared by rising values and the Market "Live" status dot. */
val FinancialGreen = Color(0xFF16A34A)

/** The app's loss red, shared by falling values and the iOS `lossRed` order-status tint. */
val LossRed = Color(0xFFDC2626)

val LocalFinancialColorConvention = staticCompositionLocalOf { FinancialColorConvention.RISING_GREEN }

/** Supply a signed value; zero/unavailable remain neutral. Severity colors are independent. */
@Composable
fun financialColor(value: BigDecimal?, convention: FinancialColorConvention = LocalFinancialColorConvention.current): Color =
    financialDirectionPaletteColor(financialDirectionColor(value, convention), MaterialTheme.colorScheme.onSurfaceVariant)

/** The app palette for a financial direction; [neutral] is the theme's neutral tone. */
fun financialDirectionPaletteColor(direction: FinancialDirectionColor, neutral: Color): Color = when (direction) {
    FinancialDirectionColor.GREEN -> FinancialGreen
    FinancialDirectionColor.RED -> LossRed
    FinancialDirectionColor.NEUTRAL -> neutral
}
