# Changelog

All notable changes to the Kirora Android SDK are recorded here. Each entry says whether apps
need to do anything to upgrade.

## 0.2.0 (unreleased)

### Added
- **In-app messages and the inbox.** Modals, banners, full-screen messages, tooltips, inline
  messages and surveys from your workspace, drawn with Jetpack Compose, and an inbox with an
  unread count. They show only to a signed-in user and follow the workspace's in-app setting.
  New: `KiroraPlacement` and `KiroraPlacementView`, `KiroraInboxButton` and
  `KiroraInboxButtonView`, `KiroraInbox` and `KiroraInboxView` (the inbox in your own screen),
  `Modifier.kiroraElement` and `KiroraElements.setElementId`, `openInbox()`, `closeInbox()`,
  `setInboxTheme()`, `setColorScheme()`, `setLanguage()`, `addInboxListener`, `getInboxMessages()`,
  `fetchNextInboxPage()`, `openInboxMessage()`, `markInboxMessageRead()`,
  `markAllInboxMessagesRead()`, `deleteInboxMessage()`, `addInAppListener`, `pauseInApp()`,
  `resumeInApp()` and `showMessage()`, and the methods that remove those listeners. New options:
  `inApp`, `allowCustomHtml`, `handleInAppAction`, `linkSchemes`, `inboxTheme`, `colorScheme`
  and `language`.
  See "In-app messages and the inbox" in the README. **Action:** in-app messages are on by default
  and follow your workspace's setting. To keep them off in this app, pass
  `inApp = KiroraInAppOptions(enabled = false)`.
- **`KiroraOptions.Builder`**, for Java apps: set only the options you need.
- **`AuthenticationFailureReason`**, the name our other SDKs use for `AuthFailureReason`. In Kotlin you
  can use either name; Java apps keep using `AuthFailureReason`.
- **Dependencies:** Jetpack Compose UI and foundation (no Material), AndroidX Activity and AndroidX
  Startup. Compose UI is part of the public API, so it's on your compile classpath. If your app uses
  an older Compose version, Gradle raises it to the SDK's.

### Changed
- **Links open only screens that accept browsable links**, for push links too: an activity needs
  `<category android:name="android.intent.category.BROWSABLE" />` in its intent filter, as for
  a link from a web page. A screen the app keeps internal can no longer be opened by a link.
  **Action:** add the category to the intent filter of any screen your push links open. Intent
  filters for app links and custom schemes usually include it already.
- `handleDeepLink` is also called for in-app and inbox message links.

### Fixed
- **Signing out behind a Wi-Fi sign-in page.** If the page answered in Kirora's place, the SDK
  stopped trying to remove the user's push registration, so the device could still get their
  notifications. It now tries again for up to 24 hours, until Kirora itself answers.
  **Action:** none.
- **Signing out as the app closes.** If the app closed before `logout()` had finished, events the
  user had left unsent could go to the next person to sign in. The next start now removes them.
  **Action:** none.
- **Signing out while the device registers for push.** If the app closed before Kirora answered,
  the device could go on getting the signed-out user's notifications. The next start now removes
  the registration. **Action:** none.
- **An event tracked while someone signs in or out.** One tracked on another thread at that moment
  could go to the wrong user. Each event now goes to whoever was signed in when it was recorded.
  **Action:** none.
- **An `identify()` replaced by a later one** no longer throws if its token can't be fetched. The
  later one answers for who is signed in. **Action:** none.
- **Events tracked just before `logout()`.** An event tracked right before a sign-out could be
  dropped instead of sent. The sign-out now waits for it, within its 5-second limit.
  **Action:** none.
- **`setPushEnabled()` during a slow sign-in.** The choice was saved only after the sign-in ended, so
  closing the app before then lost it, and a device with push turned off could keep getting pushes.
  It's now saved at once, and the next start finishes turning push off if the app was closed first.
  Of several quick calls, the last one now always wins. Turning push off also removes a
  registration left by an earlier user of the device.
  **Action:** none.
- **`setPushConsent()` just before a change of user.** If the user signed out and someone else signed
  in before the call finished, the choice could be recorded for the new user. It's now always recorded
  for the user it was made for, or the call fails.
  **Action:** none.
- **Events tracked while `identify()` waits for `fetchUserToken`.** With someone already signed in, they
  were recorded as that person's, even when the token was for someone else. They now belong to
  whoever the token signs in. If the token can't be fetched, they wait for the next sign-in.
  **Action:** none.
- **Push links with capital letters in the scheme**, such as `Https://example.com`. Tapping the
  notification opened the app instead of the link. The link now opens.
  **Action:** none.

## 0.1.0 (2026-11-23)

### Changed (public API, before 1.0)
- **Maven coordinates** are `io.kirora:android-sdk` and `io.kirora:android-sdk-push` (were
  `com.kirora:…`), the group Maven Central verifies through Kirora's domain, `kirora.io`. The
  Kotlin package stays `com.kirora.androidsdk`. **Action:** use the new group in your dependencies.
- **`KiroraOptions(clientKey = …)`**: `clientKey` is required. It defaulted to `""`, which was
  always refused at run time. **Action:** pass it (every integration already does).
- **`KiroraState`** is a plain class, not a `data class`: no `copy()`, destructuring or public
  constructor, so fields can be added later without breaking apps. Its properties, equality and
  text form are unchanged. **Action** only for code that called `copy()`, destructured it, or
  built one itself (a test fixture, say): read its properties instead; only the SDK creates one.

### Added
- **Firebase installation IDs**: when the app (or any SDK it includes) turns on Firebase's
  installation-ID registration (`firebase_messaging_installation_id_enabled`), the device registers
  its installation ID (`targetKind` `firebase_installation_id`) instead of an FCM token, as
  Customer.io, OneSignal, MoEngage and Batch do. Firebase's token calls fail app-wide in that mode,
  so a token registration would otherwise stop silently. A token kept from before the switch is
  never sent as an installation ID. Needs the backend that accepts `firebase_installation_id`; an
  older one refuses it with a 400 and the device registers on a later launch once it's upgraded.
  **Action:** none with the built-in service; an app with its own `FirebaseMessagingService` also
  forwards `onRegistered` to `KiroraPush.onRegistered`.

### Fixed
- **`track()` before start-up ends** no longer reads storage on the caller's thread: until the
  stored consent and visit are in memory, the event (and any lifecycle change or sign-out that
  follows it) is captured on the SDK's queue, in call order, judged by the consent and the user of
  the moment it was called.
- **Push registration offline**: a signed-in device that couldn't register (a first launch with no
  network, when Firebase gives up on its token) registers once the network is back, instead of at
  the next launch.
- **`Retry-After`** from Kirora, for events and app opens, is kept across restarts: a relaunch
  doesn't send sooner.
- **Consent withdrawal**: a send just starting can no longer slip past it, and an event captured as
  consent is withdrawn can't make the device id again. A grant given while start-up is clearing an
  earlier refusal keeps the visit, events and device id it allowed.
- **A notification tap** whose process died while it was being handed over reaches the app when
  Android recreates the tap screen.
- **`Application Installed`/`Updated`** is tracked when consent becomes readable after start (storage
  locked until the first unlock), instead of being skipped for that launch.
- **Without `androidx.startup`'s `InitializationProvider`** in the app's manifest, the SDK logs an
  error and follows the app's activities itself, instead of never seeing the app in the foreground.
  **No action required** for these fixes.
- **Event context** matches Kirora's event schema of 17 November: `sessionId`, `locale`, `timezone`,
  `device` (`id`, `manufacturer`, `type: "android"`), `app`, `os`, `screen` and `library`, read when
  the event is tracked. The device model and network details (Wi-Fi, cellular, carrier) are no longer
  collected: with the rest, they help fingerprint a device.
  Needs the backend version that accepts the mobile fields. **No action required.**
- **`logout()`** signs the user out locally before any network work: events tracked while it runs wait
  for the next sign-in instead of joining the outgoing user or being dropped with their events.
- **Device detachment** waits for a push registration still under way and names its `lastSeenAt`, so
  a token refresh or first registration in flight is detached too.
- **Failed deletions** (consent withdrawal, sign-out) are remembered across restarts; the records they
  cover stay unused until the database deletes them, so they can't come back when storage recovers.
- **Queue budget**: the database and the in-memory fallback share one 1,000-event, 1,000,000-byte
  budget; events held in memory move into the database once it works again.
- **Acknowledgements**: a result is settled only as `{ event: {…} }` or `{ error: { code } }`; a
  malformed one is retried with its key.
- **`Retry-After`** is no longer cut to one hour, and very large values no longer overflow. A push
  report asked to wait more than a minute is dropped rather than retried early.
- **Replacement clients** keep the signed-in user only for the same client key and API URL.
- **A client created right after another** (a replacement, or a wrapper's new engine) takes a tracking
  choice the previous client is still writing, instead of the older one in storage.
- **`getQueuedEventCountFlow()`** counts events held in memory too, and nothing a deletion is owed for.
- **App-open spacing** is kept in memory when `trackSessions` is off, and forgotten when tracking
  consent is withdrawn.

### Removed (not in the shared SDK interface)
- `KiroraOptions.tokenRefreshLeadSeconds`: a token is always refreshed 60 seconds before it expires.
- `KiroraOptions.onEventsDropped` and `Kirora.droppedEventCount` (with `EventDropReason`): not in the
  shared interface; dropped events are logged. **Action:** remove the option if you set it.

### Changed (shared interface, 17 November)
- **`onAuthenticationFailed(reason)`**, now in every SDK: called on the main thread when the user can't
  stay authenticated in the background. `AuthFailureReason.FETCH_FAILED` when `fetchUserToken` threw or
  timed out; `REFUSED` when Kirora answered 401 to a fresh token, or there was none to try. Once per
  failure, again only after Kirora accepts the user's token or `identify()` is called; never for a
  failure `identify()` throws, nor for a user signing out. **Action:** change `{ … }` to
  `{ reason -> … }` if you set the earlier, reason-less version.
- **Taps reach the app after their report**, waiting 1.5 seconds at most: the link, `handleDeepLink`,
  and tap listeners hear of a tap once its `opened`/`clicked` report has been answered, or after 1.5
  seconds, with the report carrying on in the background.
- `android-sdk-push` now exposes Firebase Messaging as an `api` dependency. `KiroraPush.handleMessage`
  takes a `RemoteMessage`, so apps previously had to add `firebase-messaging` themselves to compile.
  **No action required.**

### Changed (aligned with the client SDK interface)
- **Wire fixes.** Events are sent as `name` (they were `eventName` and refused); devices register at
  `PUT /client/v1/devices/{externalInstallationId}` with the id in the path; app opens carry the
  `pushAppId` the device registered with; a drawn push reports `delivered` (it was `shown`); answers
  are read from Kirora's `{ data }` envelope. Taps and deliveries no longer send the device id.
- **Acknowledgements.** A successful answer no longer clears a whole batch: each event is settled by
  its own result. Retryable per-event codes and missing or repeated results are retried with the same
  idempotency key. Batches are capped at 200,000 bytes; the queue at 1,000 events and 1,000,000 bytes.
  `flush()` no longer skips `Retry-After`.
- **Ownership.** Events tracked before sign-in are adopted by the next sign-in at once; a different
  user signing in never sends or relabels the first user's events; logout drops only the outgoing
  user's. Storage (queue, visit, consent, device id, registration) is per workspace and API URL.
- **Consent.** A remembered `setTrackingConsent(false)` always wins, also without
  `requireTrackingConsent`, and clears queued events, app opens and the visit and cancels sends.
- **`logout()` is now `suspend`** with a 5-second deadline (`logoutAsync()` for callbacks). A failed
  detachment is retried in the background for up to 24 hours. **Action:** call `logout()` from a
  coroutine or switch to `logoutAsync()`.
- **Detach precondition.** `DELETE /client/v1/devices/{id}` sends `?lastSeenAt=` from the device's last
  successful registration, at logout and at `setPushEnabled(false)`. A 409 (registered again since)
  ends the detachment like a 204; 401, 403, 404 and other 4xx except 429 end it without retrying.
  **Needs the backend change that adds this precondition before release.**
- **Push registration** happens at `identify()` and then only when the user, the token, a device
  detail or the day changes, reads `targetKind`, and reports a denied permission in its own form.
- Taps and deliveries are retried once, then dropped (no longer stored for 7 days); app opens are kept
  up to 7 days (was 24 hours) and only for a device registered for push.
- `fetchUserToken` times out after 30 seconds (was 15). Lifecycle events carry `version`, `build`,
  `from_background` and `previous_build`; `Screen Viewed` carries `name` only.
- Database schema is version 6, one file per workspace; a queue from an earlier schema is discarded on upgrade.

### Added
- `getPushStatus()`, `setPushEnabled(enabled)`, `destroy()`, `KiroraApiError`, and the options
  `beforeSend` (redaction before storage) and `handleDeepLink`.
- Push reporting: device registration sends `appVersion`, `osVersion`, `locale` and `timezone` (a
  value that can't be read is left out). App opens go to `POST /client/v1/devices/{id}/app-opens`.

- Wrapper support for React Native and Flutter: `Kirora.setWrapperSdk(name, version)` and
  `Kirora.setWrapperCallbacks(handleDeepLink, onForegroundNotification)` (internal API, answers awaited
  at most 1.5 s), and callback forms `flushAsync`, `getPushStatusAsync`, `setPushEnabledAsync`.
- `getState()` (and `getStateAsync`): a read-only `KiroraState` snapshot for support and debug
  screens: `isInitialized`, `isIdentified`, `deviceId`, `sessionId`, `pushToken`, `trackingConsent`,
  `pushConsent`, `queuedEventCount`. No network call, never prompts, never fails.
  `pushToken` is the current registration's token (null with none, even when Firebase holds one);
  `pushConsent` is the signed-in user's choice as Kirora last accepted it, cleared at logout and when
  another user signs in (a refused `setPushConsent` keeps the previous value).
- Push at launch for wrappers: `Kirora.installPushIntegration(context)` (internal API). A launch
  tap's link waits up to 10 s for the wrapper's first `setWrapperCallbacks`; the app opens at once.
- **Breaking:** `setPushConsent(granted)` is now `suspend` and throws when Kirora hasn't recorded the
  choice (`KiroraApiError`, `UserTokenError`, or `KiroraError` for no signed-in user or a network
  error), instead of recording in the background. Callers outside coroutines use
  `setPushConsentAsync(granted) { error -> }`. A choice made before sign-in is no longer held for the
  next user: it throws.
- `identify()` throws `KiroraError` for a setup error: no token and no `fetchUserToken` (was
  `UserTokenError`), or a client key or `apiUrl` the client was disabled for (was a silent no-op).
- Tracking consent storage: a refusal is also kept in a separate file outside the SDK's settings,
  and either copy counts. An unreadable saved choice follows the consent mode: with
  `requireTrackingConsent` nothing is collected; without it, tracking resumes as on a fresh install
  when the refusal copy was read and holds none (it used to stop in both modes). Neither copy
  readable: nothing is collected. A diagnostic is logged in each case.
  The choice in effect is held in memory (no disk read per event) and saved off the caller's thread,
  in order; a refusal is written to its own copy first and a grant clears that copy first, so a
  crash between the two writes never turns one answer into the other. Only `setTrackingConsent`
  writes either copy: nothing is repaired on start or on a check, since a repair made in the middle
  of a grant (another process starting, say) would undo the grant for good.
- `Kirora.wrapperDetached()` (internal API) for a wrapper's engine teardown. A deep link the app's
  handler takes brings the app forward; a launch tap's link that becomes ready in the background
  opens when the app returns. `setPushConsent` on a destroyed client throws, overlapping calls run one
  at a time, and the callback forms (`setPushConsentAsync`, `getPushStatusAsync`, `flushAsync`)
  answer after `destroy()`.
- **Behaviour change:** reading `Kirora.deviceId` no longer creates a device id; it is null until
  Kirora needs one (the first event or push registration).

### Removed
- `KiroraOptions.maxQueuedEvents` (the queue is fixed at 1,000 events) and
  `KiroraPushOptions.onNotificationLink` (use `KiroraOptions.handleDeepLink`). **Action:** move a
  link handler to `handleDeepLink = { url -> … }`.

### Also added
- Published under the MIT licence (`LICENSE`), with the licence, developer and source-repository
  details Maven Central requires in both artifacts' POMs (source repository: `kiroratech/kirora-android`).
- Early token refresh: with `fetchUserToken` and a token that has `exp`, a new token is fetched 60 seconds
  before expiry and when the app comes to the foreground.
- `KiroraPushOptions.allowedLinkSchemes` restricts which schemes Kirora opens. A link the app doesn't
  handle opens with whatever the system offers, and the app opens instead when nothing can (no
  `<queries>` declaration is needed).
- `Kirora` refuses secret client keys (`kirora_sk_…`) and stays disabled, logging an error.
- The sample app's release build is minified, so R8 problems with the SDK's consumer rules surface in CI.

### Changed
- **Migration:** removed `KiroraOptions.advertisingId`. The SDK no longer sends `device.advertisingId`
  or `device.adTrackingEnabled`; delete the option if you set it.
- Made `KiroraLogger`/`LogEntry` and `KiroraPushTrampolineActivity` internal. **Migration:** apps
  that referenced them must stop; none was documented.
- `Kirora.handlePushMessage`, `Kirora.handleNewPushToken` and `KiroraPushBridge` are marked
  `@KiroraInternalApi`: they exist for the `android-sdk-push` artifact, not for apps.
