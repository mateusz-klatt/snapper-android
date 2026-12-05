package ch.snapper.android

import android.app.Application

class SnapperApplication : Application() {
    val push by lazy { ch.snapper.android.features.push.AndroidPushPlatform(this) }
    override fun onCreate() { super.onCreate(); push }
    val settings: SettingsStore by lazy { DataStoreSettings(this) }

    /** The one create-intent store of the process, shared by every activity and view model. */
    val pendingOrders by lazy {
        ch.snapper.android.data.PendingOrderStore(ch.snapper.android.data.FilePendingSlots(
            { java.io.File(noBackupFilesDir, "orders") }, ch.snapper.android.data.AndroidKeystorePendingCipher()))
    }
}
