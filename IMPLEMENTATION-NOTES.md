# NovaDialer 1.1.0 implementation notes

## Changes

- Replaced the single dial action in the dialpad with separate `Call via SIM` and `Call via SIP` buttons.
- SIM calls use the selected SIM, or the only available SIM. If several SIMs exist and no SIM is selected, the SIM action remains disabled rather than silently selecting one.
- SIP calls use the selected registered SIP account, or the only registered account. If several SIP accounts are registered and none is selected, the SIP action remains disabled rather than silently selecting one.
- Emergency routing respects the existing `forceEmergencyViaSim` setting.
- Added a Messages tab with one-to-one plain-text SIP messaging, local Linphone chat history, and incoming-message notifications.
- SIP chat uses Linphone's Basic backend and the standard SIP `MESSAGE` method. No Firebase, GMS, external chat service, or push provider was added.
- Bumped app version to 1.1.0 (versionCode 2).

## Asterisk / FreePBX

SIP registration does not by itself guarantee text-message delivery. The PBX must accept and route SIP `MESSAGE` requests for the PJSIP endpoints. On Asterisk, check the endpoint's `message_context` and the corresponding dialplan message handling for the installed Asterisk version. Test with the PJSIP logger enabled.

## Message storage and notification behavior

Linphone stores chat history in its local on-device database. Incoming-message notifications use Android's notification system and require notification permission. They are delivered while the SIP foreground service remains active and registered; this implementation does not add a cloud push service or guarantee wake-up if Android has terminated the app process.

Standard SIP MESSAGE is not end-to-end encrypted by this implementation. Configure SIP over TLS if transport encryption is required and supported by the PBX.

## Build

The existing `.github/workflows/android-ci.yml` builds Debug and Release APKs with Gradle 8.9 and JDK 17. Push this source tree to GitHub; the workflow will run `testDebugUnitTest`, `assembleDebug`, and `assembleRelease`.

# NovaDialer 1.1.2 implementation notes

## Changes

- Added local deletion of an individual SIP chat message.
- Added local deletion of one SIP conversation and its chat history.
- Added local deletion of all SIP conversations.
- Added confirmation dialogs for all three deletion operations.
- Deletion is performed against the Linphone local chat database; no SIP request is sent to delete messages from the PBX or email systems.
- Bumped app version to 1.1.2 (versionCode 4).

## Compatibility note

- Linphone chat deletion methods are invoked against the runtime SDK API so the app source remains compatible across the configured Linphone 5.4.x patch releases. If the installed SDK does not expose a required deletion method, the operation reports failure and does not report a successful deletion.
