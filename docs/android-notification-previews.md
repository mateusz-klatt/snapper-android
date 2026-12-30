# Android alert previews

Enable notifications first, then turn on **Alert previews** in the app’s
notification settings. The switch starts off for each installation. It appears
for an authorized registration after a configured HTTPS backend advertises the
preview protocol from [Snapper #1374](https://github.com/mateusz-klatt/snapper/pull/1374).
An older backend continues to send the same generic notification. Android uses
its lock screen settings to decide whether to show the preview or the
notification’s generic public version. Tapping either version opens the exact
alert after foreground authentication and a fresh permission check.

The server localizes the title and body using the account language and the same
catalog and stored-text fallback as iOS. The Android wire format contains the
rendered text, so catalog lookup stays on the server. An authenticated schema 2
preview must contain exactly a title and body. Missing or unusable preview data,
including an unsupported preview schema, uses the generic notification when
the underlying hint remains valid for the active installation.

Each preview registration uses a new binding and key. The server protocol
requires the raw shared secret for provisioning, so the app generates it in
memory, imports it into Android Keystore for decryption, and sends it once in
an authenticated HTTPS registration header. Keystore uses secure hardware
where supported. The retained key is non-exportable and available to the
background notification service without session credentials. Backups and
device transfers exclude the binding and opt-in setting.

Turning previews off suppresses them locally and deletes the binding key
before asking the backend to replace the registration with a generic one.
Signing out or observing changed notification authority clears local keys,
cancels the notification, and retires the device registration through the
authenticated API as connectivity and permissions allow. The server checks
notification-read permission before sending a preview. That check cannot
recall a message already accepted by Firebase.

A restore, reinstall, or app-data reset starts with a new installation and
requires fresh consent. The former device key and binding do not carry over.
A fresh installation has no previous binding identity to revoke. The server
can retire the old binding when Firebase reports it unregistered or when the
account owner revokes the old registration.
