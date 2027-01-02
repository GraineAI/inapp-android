## 0.16.4

- **In a typed chat, the guide's answer stays in sight.** The ring stays on what the agent points at until the person
  touches the screen, writes again or is shown something else, for up to 30 seconds. While the chat is folded back to the
  bar, the agent's words stand on a card above it. A tap on the card brings the chat back, and the card gives way when it
  would cover what is ringed.
- **After a tap, the agent is told which screen opened.** The guide waits for the next screen to be there and sends what
  it shows before the agent speaks again, so your agent says something is in the basket when the basket shows it. Call
  `setScreen` with a title on each of your screens, and the agent hears that name too.
- **What the guide shows comes out from behind the voice bar.** When your list runs on under the bar, or under the agent's
  words above it, the guide scrolls the element clear of both before it rings it.
- **The chat steps aside when it is in the way, whatever its size.** The small window above the bar now folds back to the
  bar too while the guide shows something, as a sheet and a full screen did. On a tablet, a chat that fills the screen
  folds the same way, and one that stands beside your app folds only when it, or the keyboard, covers what the guide is
  about to show.
- **Fixed: the guide's first action works with a big chat open.** With the chat as a sheet or a full screen, the first
  thing the guide did after a message was refused, and the person had to ask again.
- **Fixed: the keyboard closes with the chat.** When the chat closed, was hidden, or stepped aside for the guide, the
  keyboard could stay open over your app. A text field of your own that the person is typing in keeps its keyboard.
- **Fixed: the voice bar no longer rises twice above the keyboard** in an app that moves its own screen above it, with
  `imePadding()` or a root that fits the system windows.
- There is nothing to change in your app. Update `inapp-android-rtc` beside `inapp-android`, both to 0.16.4.

## 0.16.3

- **An app with two agents no longer closes by itself on a first launch.** When two agents used the same typeface and
  both loaded it for the first time at the same moment, Android could close the app. It was rare. One agent now loads the
  typeface and the other uses the same file, so both also show it straight away. There is nothing to change in your app.
- Nothing else changes. Update `inapp-android-rtc` beside `inapp-android`, both to 0.16.3.

## 0.16.2

- **A new chat under earlier messages is marked "New conversation".** When the conversation on screen can't go on and the
  agent starts a new one, a quiet line shows where it begins. The line used to say "Disconnected · new conversation",
  though the chat was connected. A screen reader says "A new conversation started." There is nothing to change in your
  app: a chat you draw with `ChatRows.build` shows the new words too.
- Nothing else changes. Update `inapp-android-rtc` beside `inapp-android`, both to 0.16.2.

## 0.16.1

- **The debug log no longer holds what was said, or any value.** With `debug = true`, the in-app voice bar wrote its
  messages with the words of the conversation and the values your app and the agent exchange. The log now shows what
  happened and in which order: a sentence is its length (`text=text(20)`), your app's data is its field names
  (`result={balance, name}`), and Graine's own words, such as a call's stage or how it travels, stay as they were.
- Calls, chats and the page guide work as in 0.16.0, and there is nothing to change in your app. Update
  `inapp-android-rtc` beside `inapp-android`, both to 0.16.1.

## 0.16.0

- **The page guide works in your app.** Turn on **In your apps** under **Embed & Widgets → Page guide**, and the agent
  shows people around your screens, as it does on your website: a ring closes in on the control it means, a small tag
  beside it says what it is doing ("Ava · Tapping Continue"), and where you allow it, it taps, types and chooses for them
  while they watch. There is no cursor on a phone. A touch of the person's own stops it at once, and it does nothing while
  your app is out of sight.
- **It can highlight a control with a few words beside it**, such as "Best for small teams". Ring and note follow the
  control as the screen scrolls, and the note keeps clear of the voice bar and the keyboard.
- **It scrolls for them**: to a control that is out of view, and the screen's main list up, down, to the top or to the
  bottom when they ask. A list you draw yourself moves through the marks in it, with `GraineGuideTarget`'s `scrollBy`.
- **It sees only what you mark**: `GraineGuide.mark(view, "Continue")` for your views — a button is clicked, an
  `EditText` typed into, a switch or checkbox switched with its listener told, a `Spinner`'s items are its options — and
  `GraineGuide.register(…)` for anything you draw yourself. `GraineGuide.keepPrivate(view)` keeps a part of a screen
  from it. It never reads or types into a password field, a card field, or one named like a password, a one-time code or
  a PIN such as a UPI PIN.
- **Your app decides.** `GraineGuide.beforeAction` is asked before every action, and only `true` lets it go.
  `GraineGuide.onNavigate` opens your screens; without it, the guide opens none.
- **On a phone, the chat folds back to the bar** while the guide shows something on the screen. The conversation is
  kept, the bar says "Tap to show the chat", and one tap brings it back. A chat your app shows itself gets
  `GraineGuide.onStepAside`.
- **With Remove animations on, nothing moves**: the ring and its tag are there at once. TalkBack says what it shows.
- Nothing changes until you turn it on in the dashboard; `GraineConfig(..., pageGuide = false)` keeps it off in a
  build. Works from Java too (`GraineGuideTarget.builder(…)`). Update `inapp-android-rtc` beside `inapp-android`, both
  to 0.16.0.

## 0.15.13

- **The same library as 0.15.12, with the new number.** Every Graine library has the same version, and this one changes
  the times in Kotlin Multiplatform. Nothing in `inapp-android` or `inapp-android-rtc` changed, and there is nothing to
  change in your app. Update both together. They are on Graine's own Maven repository, [maven.graine.ai](https://maven.graine.ai): your build needs the lines the
  [guide](https://www.graine.ai/docs/in-app/maven#add-it-to-your-build) shows.

## 0.15.12

- **A chat opened well after your app no longer waits on a dropped connection.** A phone keeps a finished request's
  connection and puts the next request on it. A network may drop a connection that rests without telling the phone, and
  a request on it is never answered: a chat could then stay on "Connecting" for half a minute. The SDK now uses a
  connection again for ten seconds only. When no answer comes within a second and a half, it asks once more on a new
  connection and takes the first answer.
- **A call placed after such a rest starts sooner**: its second try goes on a connection of its own. Nothing is added when
  the user taps: a call's first request goes out as before.
- **An open chat notices when its connection has gone.** Graine answers the chat every 25 seconds. When nothing at all
  has arrived for 50 seconds, the chat reconnects by itself, and a message the user sent meanwhile goes again on the new
  connection.
- **With `debug = true`, the log says both**: `no answer yet: asked once more, on a new connection`, and
  `the connection closed` with `nothing arrived for 50 seconds`.
- Nothing to change in your app. Update `inapp-android` and `inapp-android-rtc` together, both to 0.15.12. They are on
  Graine's own Maven repository, [maven.graine.ai](https://maven.graine.ai): your build needs the lines the
  [guide](https://www.graine.ai/docs/in-app/maven#add-it-to-your-build) shows.

## 0.15.11

- **A chat opened during a call connects when the call is over.** One conversation runs at a time, so a chat waits while a
  phone-style call is on. One that your app opened during the call, or as the call ended, stayed `IDLE` afterwards, with
  no welcome. It now connects by itself once the call is over, and the agent's welcome follows.
- **An agent you add after your app's first screen keeps its chat.** When `GraineInApp.init` ran for an agent with a
  screen already open, the next change of screen counted as your app going to the background, and that agent's chat was
  closed. We still recommend adding every agent in `Application.onCreate`.
- **With `debug = true`, the log says what each chat is doing.** Filter logcat on the tag `Graine`:
  `chat "support": waiting for the call to end; it connects then`, `connected`, `the agent's first message arrived`, and
  the reason when a chat closes. What the user and the agent say is not in these lines.
- Nothing to change in your app. Update `inapp-android` and `inapp-android-rtc` together, both to 0.15.11. They are on
  Graine's own Maven repository, [maven.graine.ai](https://maven.graine.ai): your build needs the lines the
  [guide](https://www.graine.ai/docs/in-app/maven#add-it-to-your-build) shows.

## 0.15.10

- **"Couldn't load · tap to retry" works when your app was opened with no network.** The voice bar cannot load its agent
  then. Once the network was back, the tap did nothing: the bar stayed on "Still connecting…" until the app was started
  again. The tap now loads the agent, and the call the user asked for starts.
- **The same for a Talk button of your own.** `voice.start()` after a failed load (`voice.connectivity` is `FAILED`) loads
  the agent again, and the call starts as soon as it is ready. Before, it waited for a page that never came.
- **`voice.status` is `FAILED` while the agent could not load**, so a voice bar of your own can say so. Before, it stayed
  `IDLE`, and `RECONNECTING` after a tap on Talk.
- Nothing to change in your app. Update `inapp-android` and `inapp-android-rtc` together, both to 0.15.10. They are on
  Graine's own Maven repository, [maven.graine.ai](https://maven.graine.ai): your build needs the lines the
  [guide](https://www.graine.ai/docs/in-app/maven#add-it-to-your-build) shows.

## 0.15.9

- **A call tapped the moment your app opens is the signed-in user's.** The agent's settings load as the app opens, and
  they say which of the traits you give `identify(...)` names the user. A call placed before they were there started
  without the user: Call History said that the app sent no user ID, and the agent did not remember them. The call still
  starts at once, on the settings the phone kept from the last launch, and it now carries the user, their memory choice,
  their identity token and the agent's default variables.
- **A call tapped in the first seconds after your app opens connects sooner.** What a call needs to reach the agent is
  now asked for as soon as your app says who the user is, instead of once the agent's settings have loaded. If the
  network loses that request, the SDK asks again after a second and a half.
- **A call that Graine rings starts the moment it is answered, as before.** When the ring woke a closed app, the call now
  carries all of that too.
- **On the first launch after this update** the phone still has what the earlier version kept, which does not say who the
  user is. A call tapped before the settings are there gives them a second at most to arrive, then starts as it did.
- Call `identify(...)` as soon as your app knows who is signed in, right after `init`. Nothing else to change.
- Update `inapp-android` and `inapp-android-rtc` together, both to 0.15.9. They are on Graine's own Maven repository,
  [maven.graine.ai](https://maven.graine.ai): your build needs the lines the
  [guide](https://www.graine.ai/docs/in-app/maven#add-it-to-your-build) shows.

## 0.15.8

- **The same library as 0.15.7, with the new number.** Every Graine library has the same version, and this one changes
  what calls do on the iPhone Simulator, in the iOS SDK. Nothing in `inapp-android` or `inapp-android-rtc` changed, and
  there is nothing to change in your app.
- It is on Graine's own Maven repository, [maven.graine.ai](https://maven.graine.ai): your build needs the lines the
  [guide](https://www.graine.ai/docs/in-app/maven#add-it-to-your-build) shows. Update both libraries together.

## 0.15.7

- **A user who signs out is signed out on this phone, even after the app restarts.** The SDK now keeps, one-way, who
  each agent last signed in on this install. When your app next says who is signed in — `identify(...)` with someone
  else, or `identify(null)` — the user who left is signed out then, so the phone is no longer rung for their booked
  calls, even when the app was closed in between. A sign-out that got no answer (no network) is sent again when the app
  comes to the front, a few times while it stays open, and at the next launch. Call `identify(null)` when a user signs
  out, and `identify(...)` or `identify(null)` at every launch.
- **The next user's device registration waits for the last user's sign-out**, so the phone is rung for the new user
  from the start.
- **A user who signs out and back in is rung again straight away.** Signing out takes the user's link off the phone, and
  the SDK now puts it back whenever they return: the same user, one who is back before the sign-out was answered, and
  for every agent of an app with several. Until now that could wait for the next day's registration.
- **`identify(null)` counts without a network.** Said before the agent's settings had loaded, with the app closed after
  it, it is kept: the user is signed out at the next launch that reaches Graine.
- **One user's calls never show for the next.** `scheduledCalls` asked for one user answers for whoever is signed in
  when it comes back. `chat.upcomingCalls` empties the moment the user changes, and fills with the new user's calls. A
  call the last user missed goes with them: the notification, the call screen, and what your app shows of it, which
  hears the new `GraineCallListener.onMissedCallCleared(callId)`.
- **The agent's welcome comes first in the chat.** A message typed before the welcome is over, while the chat connects
  or just after, waits for it, at most 2 seconds, and goes right after it: the welcome is drawn above the message, never
  under it as if it answered it. The same holds each time the chat reconnects.
- **A busy moment adds no connections.** When Graine answers the chat's ticket with 429 (busy), the chat no longer
  tries another way in, which was refused as well: that try fails, and the chat asks again on its usual back-off.
- **`devicesPerUser` is the number set in the dashboard.** An agent set to 6 to 10 devices per user was read as 5. Only
  the number your app reads was wrong: how many devices a user has is decided by Graine.
- Nothing else to change in your app. `inapp-android-rtc` moves to 0.15.7 beside it: the two always share a version.
  Update both together.

## 0.15.6

- **A WebRTC call to a server that is slow to answer connects, instead of continuing on the standard connection.** A
  dial the server has acknowledged but not answered within half a second is cancelled and made once more on a fresh
  connection. When the server was only slow, the second dial was cancelled the same way just as its answer came, and
  the call continued on the standard connection; when that answer crossed the cancel, the credential the call was
  using ended with it and the next registration was refused. Once a dial of a call has missed its half second, every
  later dial of that call now waits 3 seconds for its answer. A server that never answers still moves the call to the
  standard connection, 3 seconds later, with `transportFallbackReason` `no_answer`.
- **A registration refused on a fresh connection asks for a new credential**, once per call, and the call goes on over
  WebRTC. A call's first registration that is refused continues on the standard connection, as before.
- Nothing to change in your app. `inapp-android-rtc` moves to 0.15.6 beside it: the two always share a version. Update
  both together.

## 0.15.5

- **The agent's greeting no longer waits out its hold when the call's control connection reconnects.** The agent
  waits to greet until your app's call audio is really playing, which the SDK tells it over the call's control
  connection. If that connection closed and opened again before the agent was heard, the word could go with it,
  and the greeting then started only once the wait ran out, about four seconds later. The SDK now says it again on
  the reopened connection. Nothing to change in your app.
- **An app on its own Graine install never falls back to Graine's own socket host.** When your `baseUrl` is your
  install's, a session that names no socket host is an error your app sees, never a connection to Graine's cloud.
  Apps on Graine's platform are unchanged.
- `inapp-android-rtc` moves to 0.15.5 beside it: the two always share a version. Update both together.

## 0.15.4

- **The face is drawn inside the avatar view.** On the voice bar's calls the agent's face now plays inside your
  `GraineAvatarView`, under anything else in it, so whatever you lay over it (your transcript, your buttons, the SDK's
  bar) is drawn over the face. Before, it was laid over the avatar view's place, above everything in the window. The
  native call's face sits under the view's other children too. Nothing to change in your app.
- **The face stage.** `GraineAvatarStageView`: the agent's face edge to edge with the call drawn over it — name and
  role, LIVE and the call's duration, the line being said, the component the agent drew, and Call, Mute, Chat, End
  (Cancel, Decline) and Speaker. `onChat` draws the Chat button, `onClose` a close control; neither ends a call.
- **All of it is public state:** `GraineInApp.stage` (`GraineStage`, `GraineStageState`, `GraineStageListener`,
  `GraineStageCall`, `GraineStagePhase`, `GraineStageControl`, `GraineStageCalls`, `GraineStageCaption`), and for
  bridges `GraineStage.stateJson()`.
- **The voice bar's loudspeaker:** `GraineVoice.speaker` and `setSpeaker(on)` (the loudspeaker, or a headset or the
  earpiece, for the call; the next one starts on the loudspeaker again), `GraineVoice.startedAt`, when the call went
  live, and `GraineListener.onVoiceControls(muted, speaker)`.
- **The SDK's call screen opens on Android 16 with the agent's face on.** It set its status-bar colours before its
  window was ready and closed at once; it now waits for the window. Nothing to change in your app.
- `inapp-android-rtc` moves to 0.15.4 beside it: the two always share a version. Update both together.

## 0.15.3

- **The brand's ring tone stops when the ring ends.** With a brand ring (`graine` or `soft`), a missed call could keep
  ringing after its notification was gone, when Android had paused the app. The default system ringtone was not affected.
- **A booked call can be answered even when Android ended the app while it rang.** Answering from the notification opened
  an empty screen and the notification kept ringing. The call screen now rings the call again for what is left of its
  ring, and the Answer answers it: never for a call this launch already had, beside a live call, or past the ring's end.
- **A call screen opened in a fresh launch stays open for apps that host the SDK from React Native or Flutter:** it
  restores the SDK from the options the app last gave it, as a push already does. Reaches those apps with their next
  release.
- **A booked call carries your app's variables.** `scheduleCall(at, reason)` sends the variables your app has set
  (`setVariables` and the config's, the first 12 by name) with the booking, so the agent greets the person by name even
  when the call is what starts your app.

## 0.15.2

- No change to the Android SDK: it moves to 0.15.2 with iOS so the native SDKs keep one version (iOS 0.15.2 fixes the
  agent's face in Kotlin Multiplatform apps). Kotlin Multiplatform 0.15.2 builds on it.

## 0.15.1

- **Talk works on an agent that admits only your apps.** The voice bar's call page now asks the SDK for what its own
  web address cannot get — the agent's settings and the call's tickets — and the SDK fetches them as your app, with its
  declaration and proofs, exactly as its own requests. An agent with Allowed domains `app://` only, "Only my apps" and
  "Require a verified app" now places Talk calls over WebRTC (and its standard-audio fallback), judged as your app;
  nothing in the agent's settings is relaxed. Nothing to change in your app.

## 0.15.0

- **The agent's face (Avatar).** When the agent has Avatar turned on in the dashboard, a call can show its live talking
  face. Place a `GraineAvatarView` where the face should go, and follow `GraineAvatar.state` /
  `GraineAvatar.addListener` (`OFF`, `AVAILABLE`, `LIVE`, with a `reason` when off). Assistant-bar calls draw it with the
  core SDK alone. The SDK's call screen draws it when you set `GraineCalls.showsAvatar = true` (off by default); native
  calls need `ai.graine:inapp-android-rtc` and a call on WebRTC — otherwise the reason is `unsupported` and the call is
  voice-only.
- **The voice moves to the face at a pause, never mid-sentence,** and comes back to the call at once if the face's
  connection drops for 2 seconds, it cannot be shown, or the avatar view leaves the screen. The customer never hears the
  agent twice, and never hears nothing.
- **Nothing changes for an app that does not place an avatar view:** a face nobody can see is never connected, and the call
  stays voice-only, exactly as before.
- `inapp-android-rtc` moves to 0.15.0 beside it: a native call shows the face only with it. Update both together.

## 0.14.12

- **A call the customer places reaches the agent's voice sooner.** A tap no longer waits for the SIP registration before it
  dials: it runs beside the dial. `inapp-android-rtc` moves beside it.
- **A call the person answers keeps its order, however long it rang.** Nothing is dialled and nothing plays until they pick
  up, and it registers first.
- **If a dial ahead of its registration is refused**, it is made once more, registered first, and the app registers first
  until it restarts. Nothing to do.

## 0.14.11

- No change of its own: the version moves with the iOS SDK (one version line for the native SDKs). `inapp-android-rtc` moves
  beside it.

## 0.14.10

- No change of its own: the version moves with the iOS SDK (one version line for the native SDKs). `inapp-android-rtc` moves
  beside it.

## 0.14.9

- **The calls setup check names the app, not the agent.** `GraineCalls.callSetupProblems` reported `hosted_ringing_off`
  with "no push credentials for Android are uploaded for this agent". Push credentials belong to the workspace, one set
  per app, and Graine rings a phone only with the set saved for its own package name, so the sentence now reads "no
  agent's workspace has Android push credentials for this app's package name". The code and the fix it names
  (Workspace settings → In-app calling) are unchanged; nothing else changes. `inapp-android-rtc` moves to 0.14.9 beside
  it, with no change of its own.

## 0.14.8

- **Components built from blocks are drawn.** A component made with *Start blank* in the dashboard (kind `blank`) — headings, text, pictures, dividers and buttons — is now drawn by `GraineWidgetView`, on the voice bar and in the chat, instead of its fallback sentence. It is drawn in the component's look, like every other kind: its accent and corners, its density, its button style (filled, outline, or the whole row) and its picture size, in the phone's own shapes (Material, or One UI on a Samsung). A picture is as wide as the component and cropped to its height, with a neutral fill while it loads. A button's tap answers the agent as the dashboard's preview does — `{"action": <its words>}`, and its words as the user's turn — and runs the component's *When they tap* first, like any other tap. A component with no block to draw still shows its fallback sentence. Nothing to change in your app.
- **Its blocks, for a design of your own.** `GraineWidget.blocks` (a list of `GraineWidgetBlock`: `id`, `type`, `content`, `imageUrl`) are a *Start blank* component's blocks in order, typed (`GraineWidgetBlockType`: `HEADING`, `TEXT`, `IMAGE`, `DIVIDER`, `BUTTON`, each with the dashboard's word as `wire`), each with a unique `id`; empty for any other kind. Blocks of a type this version does not know, and blocks with nothing to draw, are left out, and a picture given as a path on the agent's site is a full URL. Answer a button with `graine.answerWidget(widget.id, mapOf("action" to block.content), block.content.orEmpty())`.

## 0.14.7

- **The call warm-up waits for your refresher's token without holding anything up.** With `inapp-android-rtc` in the app, the SDK fetches the next call's credential ahead of the tap, and `GraineCalls.prepareCall` gets a call ready. When you identify the user without an identity token, set `identityTokenRefresher`, and the agent checks its users (*Verified users* on report or enforce), both now wait for your refresher in the background — the same refresh a conversation would wait for, never twice at once, at most once every 30 seconds per user — and go once your token arrives, with it: never without it while it is on its way, so the agent's Security log shows no anonymous call rows at launch. Null, an error, or no answer within 10 seconds lets them go without it, as before, so the first tap stays fast. When the token arrives the next call's credential is fetched once, with it, and a call `prepareCall` got ready while it was on its way now carries it, so the tap dials that call instead of setting it up again. Nothing changes when you pass the token to `identify`, when no refresher is set, or for an agent with *Verified users* off. Answering a call that rings never waits for the token.

## 0.14.6

- **The first conversation waits for your refresher's token.** When you identify the user without an identity token, set `identityTokenRefresher`, and the agent checks its users (*Verified users* on report or enforce), the SDK now asks your refresher before a conversation starts — the chat, the voice bar, a call your app places — and before the user's memories, past sessions, booked calls, workflows and a new conversation, and waits up to 10 seconds for your answer. The user's first conversation is no longer answered anonymously: the token you answer goes out with it and is kept, as `setIdentityToken` keeps one. Null, an error, or no answer within 10 seconds lets the request go without a token, as before. Requests waiting at the same moment share one refresh, and answering a call that rings never waits. The refresher's 30-second limit is per user: another user signing in is asked for at once, and a token that arrives late for the last user is never theirs. Nothing changes when you pass the token to `identify` or `setIdentityToken`, when no refresher is set, or for an agent with *Verified users* off.
- **Users identified without a token are rung on their device.** Registering the device for the calls Graine rings waits for your refresher the same way; and a registration that went without the token — the refresher answered nothing in time, or you set the token later with `setIdentityToken` — is made again, once, when a token for the same user arrives, so the agent can ring them. Never for a user who has since signed out.

## 0.14.4

- **`startWorkflow`: your app starts a workflow.** `GraineInApp.startWorkflow(workflow, data, idempotencyKey, done)` starts one of your outreach workflows for the signed-in user (the workflow needs **Your app can start this** on), with the fields the workflow allows — never who the run is for, never where it sends. It answers a `GraineWorkflowRun` (`runId`, `workflowId`, `alreadyRunning`) to `done`: the user's run already under way comes back (`alreadyRunning`), never a second. Every call carries an idempotency key — yours, or one the SDK makes — and a request that got no answer is asked once more with it, never twice started. New codes: `GraineErrorCode.NOT_ALLOWED`, `NOT_VERIFIED`.
- **Calls hold on through a weak or changing network.** When a call's connection drops — a lift, a tunnel, Wi-Fi to mobile data — the call now reconnects itself inside the same call and waits for the network to come back, instead of ending: it ends as dropped only after about 15 seconds without audio while the phone has a network (longer on a slow connection). A call whose audio does not start right after it is answered is reconnected the same way before it moves to the fallback connection, which is now used only when the call's own connection truly cannot carry audio.
- **Slow and restrictive networks connect.** On a slow connection the SDK waits longer before giving up; a call the network loses on the way is placed again, up to twice, once the phone has a network; and on a network that blocks some kinds of traffic, the next attempt uses only the routes that network allows.
- **Your app and your users.** Two protections an agent can switch on in its dashboard, each with a report-only stage and each off until turned on. Every request now says which app it is (the package name and the SHA-256 of its signing certificates), so an agent with *Only my apps* turns other apps away. With *Require a verified app*, the SDK proves the app with Play Integrity in the background — add `implementation("com.google.android.play:integrity:1.4.0")`; the SDK only compiles against it — keeps the app pass for 24 hours and renews it when under six hours remain; `prepareAppVerification` proves it on first launch. A debuggable build sends a debug token instead, logged once per install, to register on the agent (`debugTokenMode`, `debugToken`). With *Verified users*, `identify(traits, memory, identityToken)` sends your server's HMAC or your sign-in's JWT inside the identity only; `setIdentityToken` replaces it and `identityTokenRefresher` lets the SDK ask for a fresh one. `verification` (with `addVerificationListener`, and `verificationFlow` with coroutines) says what Graine has proven. New error codes: `APP_NOT_ALLOWED` (final), `APP_NOT_VERIFIED` and `IDENTITY_UNVERIFIED` (the SDK proves the app, or refreshes the token, and tries once more first). Nothing changes for an agent with neither on.
- **Server tokens.** `GraineConfig.tokenProvider` (`GraineTokenProvider { done -> … }`, or `GraineTokenProvider.suspending { … }`) fetches a short-lived token your server mints for the signed-in user (`POST /v2/client-tokens`), and every request to Graine carries it. The SDK asks at start, shortly before the token expires (with jitter, backing off after a failure, never while the app is in the background), when a call rings and when Graine refuses a token; a new conversation waits at most 10 seconds for a fresh one, and a token that expires never ends a live chat or call. Without a provider nothing changes.
- **New codes:** `TOKEN_REQUIRED`, `TOKEN_INVALID`, `TOKEN_EXPIRED` (the SDK has already asked for a fresh token and tried once more), `TOKEN_SCOPE` and `KEY_REVOKED` (final: update the app with the agent's new key), and `BOT_CHECK_FAILED` (websites only). `GraineError.reason` carries the server's word beside the code (`scope`, `user`, `signature`…). A chat refused for its token or key fails with `GraineChat.error` and does not retry by itself; a call fails with the code at the start of its error.
- **React Native and Flutter:** `GraineCallsHost.setClientToken(token)` and the `needClientToken` event bridge their own token managers to the native call engine.
- **The agent waits for the phone's audio.** A call over WebRTC tells Graine once the speaker is playing, so the agent's greeting is never spoken before the user can hear it — on calls the user places, rings they answer and redials alike. Update `inapp-android-rtc` beside `inapp-android`.
- **The right reason while the agent's settings load.** `memories()`, `forgetMemory()`, `scheduleCall`, `scheduledCalls`, `cancelScheduledCall`, a new conversation and past sessions wait for the agent's settings (a screen opened right after launch no longer says "Nobody is signed in" to a signed-in user) and, when they could not be loaded, hand on that reason — `unavailable`, `network`, `invalid_key` or `origin_refused`, with Graine's sentence; the next call loads them again. `identity_required` names the trait the agent identifies users by.
- **Booking says "not yet".** While a user is identified and the agent's settings are still to come, `bookingUnavailableReason` is `not_loaded` and the booking sheet never asks them to sign in. Read booking again in `GraineListener.onSessionReady` and after `identify`.
- A bare HTTP 500 now reads as `unknown` (`http_500`), as on iOS; 502, 503 and 504 are `unavailable`.
- **A request is answered only for the user who asked.** `memories()`, `forgetMemory()`, `scheduleCall`, `startWorkflow`, a new conversation and `chat.sessionTranscript` asked for one user, who signs out — another user signing in on the phone — before the agent's settings arrive, hear `IDENTITY_REQUIRED`: another user's memories are never forgotten or shown, nor a call booked in their name.
- **A memory choice is the user's it was made for.** A choice made before the agent's settings arrived, or taken on by an agent made later, is never filed for the next user on the phone — it could turn their "don't remember me" into "remember me".
- `reportEvent` and `track` write NaN and infinity in their data as `null`: they no longer throw `JSONException` into the app, or lose the event on the chat.
- **The same user written another way is the same user.** Re-identifying a user spelt another way — `Asha@Example.com` then `asha@example.com`, a phone with and without its country code — no longer signs them out (unlinking this phone from their booked calls), restarts their chat or loses their memory choice: users are compared as Graine keys them.
- **One rule for a refusal's code, on every SDK.** A code Graine sends wins; otherwise 400/422 `INVALID_REQUEST`, 401 `INVALID_KEY`, 403 `ORIGIN_REFUSED`, 404 `NOT_FOUND`, 429 `RATE_LIMITED`, 502–504 and the CDN's 520–524 `UNAVAILABLE`, anything else `Unknown("http_<status>")` — before, a 501 read as unavailable and a 409 as invalid_request.
- **`reportEvent` data never renames the event.** In the chat and on a call the name and detail are the call's own, the pacing keys sit at the event's level and everything else travels under its `data` (a `data` "detail" used to replace the detail in the chat, and a `data` "name" renamed the event on a call).

## 0.14.3

- **Past sessions, like Execution History.** The signed-in user's earlier sessions with the agent, from Call History, newest first and paged: id, start and end, duration, chat / voice / call, direction, how it ended, message count and a preview, and each one's full transcript on request. Only the user's own sessions, only on a device bound to them. `GraineChat.pastSessions`, `refreshPastSessions()`, `loadMorePastSessions()`, `sessionTranscript(id)`.
- **A chat session closes with its screen.** When no window shows the chat, its session closes `chatCloseDelaySeconds` later (15 by default, 0 = at once, at most 300), instead of staying connected for 5 idle minutes, so a chat nobody is looking at is never an open, billed session. Opening the chat again continues the conversation from its history. `GraineConfig.chatCloseDelaySeconds`.

## 0.14.1

- **Booking follows the agent's calling hours.** `bookingSlots(day)` and the SDK's booking sheet offer only times inside the agent's calling window, in the user's time zone, so a picker of your own never offers a time Graine would refuse. The window is part of the scheduling rules (`callingWindow`: start, end, days).
- **Talk levels while live:** `GraineVoice.agentLevel` and `micLevel` (0–1, about five times a second) and `GraineListener.onLevels(agent, mic)`, for a voice visualiser of your own.
- **The call's transcript:** `GraineCalls.captions`, the call's recent lines as the call screen draws them.

## 0.14.0

- **Closing the chat no longer ends the conversation.** With no window showing it, the chat stays connected until it has been idle for 5 minutes — no message either way, Graine's own idle window — instead of closing 15 seconds after it left the screen, so the chat opened again continues the same conversation, with no new welcome. `GraineChat.CLOSE_UNSEEN_MS` is now `300_000L`. `endOnBackground` and `close()` end it as before.
- **"Disconnected" when Graine ends an idle conversation.** A close for inactivity (4408) or at the session's time limit (4410) no longer reconnects by itself into a conversation the customer did not ask for: the lines stay, the header reads *Disconnected*, and the next open or message connects again. A dropped connection still reconnects by itself.
- **No more stacked welcomes.** When the chat connects again and Graine cannot continue the conversation, an opening the customer never answered is replaced by the new one, and after a conversation the customer took part in, a line — *Disconnected · new conversation* — shows where the new one begins. A conversation that continues opens as before. `chat.messages` and the lines are unchanged for a chat of your own.
- **Every screen, drawn your own way.** Every state the SDK's own screens read is now public, so your app can draw its own chat, voice bar, call screen, booking picker and components, with no Graine-drawn view:
  - chat: `GraineChat.disconnected`, `GraineChat.newConversationBefore`, and `ChatRows.Row.NewConversation(before)` (with `label` and `spoken`) from `ChatRows.build(turns, newConversationBefore, …)`;
  - voice: `GraineVoice.status` (`GraineVoiceStatus`: idle, connecting, listening, thinking, speaking, reconnecting, muted, failed, ended), `GraineVoice.transport` and `transportFallbackReason`;
  - calls: `GraineCalls.connection` (`GraineCallConnection`, the Connection card of Execution Logs, live and final: transport, prepared, credential, setup, login, answer, first words and tap-to-voice times, audio loss, jitter, round trip and quality, recoveries), `GraineCallListener.onCallConnection`, and `connection` on every `GraineCallOutcome`;
  - booking: `GraineInApp.bookingUnavailableReason` (`not_loaded`, `rings_not_set_up`, `scheduling_off`, `not_identified`; null when booking is available) and `GraineInApp.bookingSlots(day)`, the times the booking sheet itself offers that day;
  - components: `GraineInApp.loadingWidget` (the agent asked for one and it is loading) and `GraineInApp.dismissWidget(id)`.
  Nothing changes for an app that uses the SDK's screens. If your code matches the chat's row kinds with an exhaustive `when`, add the `NewConversation` branch.
- **Calls start on the loudspeaker.** An agent call, placed by your app or a scheduled ring the user answers, now starts on the speaker unless a headset is connected (a headset connected mid-call takes the call). `setSpeaker(false)` moves it to the earpiece as before, and `GraineCalls.speaker` reports the route the phone really uses. To start on the earpiece, set `GraineCalls.speakerByDefault = false` before the call.
- **A call connects sooner on a slow network.** A call no longer waits on the background readiness check before it dials; the request that sets the call up gives up after 1.5 seconds and takes Graine's web route instead; and the 12-second dial budget starts once that request has answered, so a slow setup no longer eats the time a call has to connect.
- **Why a call ended.** `GraineCallOutcome.endCause` says what ended it: `local_end` (your app or the user), `remote_bye` (the agent's side), `media_drop` (the connection was lost), `audio_watch` (the call's audio could not start) or `failed`. Every call end also sends a row that Execution Logs shows. `endReason` is unchanged.
- **Chat sessions:** `GraineChat.sessionId`, `GraineChat.sessions` (`GraineChatSession`) and `session` on every turn — the id Execution Logs shows.
- **Talk reports its transport while live:** `GraineVoice.transport` is set as soon as a call connects, and a fallback keeps its reason.

## 0.13.1

- **A WebRTC call no longer redials while the agent is picking up.** On a slow connection the half-second wait for the agent to answer could start before the server had the call, so a call about to be answered was cancelled and dialled again: a longer *Connecting…*, and at times the agent's greeting captioned twice and an extra, empty call in the call history. The wait now starts once the server confirms it has the call, and a dial that must be made again is always ended on the server first, so each call is answered by one agent. Nothing to change in your app. Update `ai.graine:inapp-android` and `ai.graine:inapp-android-rtc` together.

## 0.13.0

- **Chat window v2.** The chat window is drawn piece by piece from the design the dashboard sets (Chat window → Style): ten styles — Classic (the chat as it always looked, the default), Soft, Bold, Glass, Minimal, Crisp, Cozy, Calm, Compact and Lively — and every piece tuned on its own: the header (surface, accent, gradient or none; centred or not; its status line), bubbles (rounded, squircle, tailed or flat, grouped, gradients, outlines, shadows), times (by group or every message, below or inside, with sent marks), the wallpaper (a colour, a gradient, or dots, a grid or diagonal lines), chips, cards, the composer (a bar, a pill or a floating capsule; a microphone that calls, a paperclip, the send button's shape), the typing indicator (dots, a wave, or words), the welcome (a card or a hero), the rating, and a call button. Nothing to change in your app; a design saved before draws exactly as it did. `ChatTokens.style` (`ChatStyle`) carries every piece for a chat of your own.
- Replies are revealed smoothly as they arrive and drawn formatted — bold, italic, lists, links (which open), code. A long press copies a message. A message waiting for the connection says so; one that could not be sent says "Not sent · Tap to retry", and a tap sends it again. A calm banner says when the chat is reconnecting or offline with a message waiting. Scrolled up, the thread stays put and a pill offers the latest messages, counting what arrived. Long conversations scroll in a recycled list.
- **Quick replies:** the agent can suggest replies for its turn, drawn as chips; a tap is the user's own message. `chat.quickReplies` and `chat.sendQuickReply(reply)` (`GraineQuickReply`) for a chat of your own.
- **A rating at the end:** when the agent ends the conversation (`chat.ended`), the window asks "How was this chat?" where the design does — thumbs, stars or faces. The answer is recorded on the conversation and handed to `chat.onRated` (`GraineChatRating`: value, scale, style); `chat.rating` keeps it; `chat.rate(style, value)` is there for a rating UI of your own.
- **Pin what the chat is about:** `chat.pin(GraineChatPin(title, subtitle, imageUrl, badge))`, `chat.pin(null)` — a bar under the header or a card atop the thread, as the design says. Never sent to the agent.
- **Attachments:** `chat.onAttach` — the composer's paperclip shows where the design has one, and only while this is set; your app picks and sends the file.
- Accessibility: each message is one element ("You: …", "{name}: …", then its time and status), with Copy (and Retry) actions; chips, rating choices and buttons are buttons; the typing indicator and the banner are announced politely; text follows the system's size; right-to-left mirrors bubbles, tails and the send icon; no reveal, typing motion or slides when animations are off.

## 0.12.0

- **The call screen draws its look from the dashboard.** The Garage's call screen design reaches the SDK's call screen with no app release: ten ready looks, or your own — a backdrop that is a colour, a linear or radial gradient, a mesh of glows or your logo blurred under a tint, drifting or breathing slowly; five layouts (classic, full-bleed, card, orb, minimal); the avatar's size and its ring (pulse, ripple, glow); the agent's voice as bars, a wave or an orb; captions plain, on a card, as a subtitle or as a bubble, in the middle or at the bottom; buttons solid, frosted glass (blurred behind on Android 12+) or outlined, round, squircle or pill, at any size from 52 to 80, with or without labels, in a colour each; the name's and status's size and weight; and a look of its own for each moment of a call — a call your app places now has a moment of its own while it connects, saying your connecting words unless the design gives it words of its own. Words and icons always read at 4.5:1 on the backdrop. A design saved before this draws exactly as before.
- **Nothing on the call screen costs battery while it is still.** Motion runs only while the screen is visible, never with animations off on the phone or in the design, and the backdrop comes to rest on a call nobody has touched for 10 seconds.
- **`GraineCallListener.onAgentLevel(level)` and `calls.agentLevel`**: the agent's voice level (0–1) as it is heard, on both transports — about five times a second on a call carried over WebRTC, about ten on the WebSocket, where it is measured from the agent's audio as it plays, its pauses reading 0. It is what the call screen's visualiser follows, so a call on the WebSocket now moves with the agent's real voice. Optional, like every listener method; nothing to change in your app.
- **A call that loses its connection shows it.** When the connection of a call carried over WebRTC drops after the call was up, the call screen says “Reconnecting…” — the design's reconnecting words and look — until the audio is back or the call ends; the call stays active throughout. For your own screen: `calls.reconnecting` and `GraineCallListener.onCallReconnecting(reconnecting)`, and `reconnecting` in `GraineCallsHost.snapshot()` for a bridge. A call on the WebSocket never reconnects: losing its connection ends it, as before.

## 0.11.0

- **Calls connect faster.** The SDK now sets each WebRTC call up with Graine's call servers directly, with a short-lived permission it fetches ahead in the background, instead of an extra hop through Graine's web service. A call that can't use it connects exactly as before. Nothing to change in your app. In `ai.graine:inapp-android` and `ai.graine:inapp-android-rtc` 0.11.0.
- **New, optional: `GraineCalls.prepareCall(reason, variables, agent)` — the next call set up before the tap.** Call it on a screen with a call button, each time the screen appears; the tap then only dials. Pass the same reason and variables you will pass to `startCall` — anything different and the call is set up at the tap, as before. Nothing is dialled, recorded or billed before the tap: the microphone stays off until the user taps Call. The prepared call is let go when the app goes to the background, when the signed-in user, their memory choice or their time zone changes, after 4 minutes, or when a call rings.
- **Every call reports how it connected**, shown in Execution Logs: WebRTC or the standard connection (and why), whether it was set up ahead, the time from the tap to the agent's first words, and the call's audio quality. Timings only — nothing personal. Nothing to change in your app.

## 0.10.3

- **A stalled WebRTC dial is redialled after half a second, not 3 seconds.** A dial the server has acknowledged is answered within a few dozen milliseconds; one still unanswered half a second after that is cancelled and made once more on a fresh connection, and a second stalled dial continues on the standard connection, with `transportFallbackReason` `no_answer`. 0.10.2's 3 seconds only delayed that fallback. Nothing to change in your app. Update `ai.graine:inapp-android` and `ai.graine:inapp-android-rtc` together.

## 0.10.2

- **Withdrawn the same day — use 0.10.3,** which redials after half a second.
- **A WebRTC call the server acknowledges but never answers is dialled again after 3 seconds.** The engine used to wait out the whole 12-second WebRTC attempt for such a call — a long *Connecting…*, then the call continued without WebRTC — because its 15-second answer ceiling could never fire inside that budget. Now, 3 s after the server's first reply with no answer, the stuck dial is cancelled and made once more on a fresh connection (what a second tap did by hand); a second stuck dial continues on the standard connection, with `transportFallbackReason` `no_answer`. Nothing to change in your app. Update `ai.graine:inapp-android` and `ai.graine:inapp-android-rtc` together.

## 0.10.1

- **The SDK registers for pushes itself: no `FirebaseMessagingService` to write.** With Firebase Cloud Messaging in the app (`google-services.json`, the Google services plugin and `com.google.firebase:firebase-messaging`), the SDK's own messaging service (`ai.graine.inapp.GraineMessagingService`, merged from its manifest) receives every new token and rings Graine's call pushes, leaving every other message alone; and once a process, when the SDK starts, it reads the current token, so an install whose token is older than this version registers too. A token the SDK already holds is not sent again. An app that turned Firebase's automatic token creation off is left to its choice. Firebase stays optional: the SDK is compiled against it and ships without it (no new dependency), an app without it builds — R8 included — and runs as before.
- **Already have your own `FirebaseMessagingService`?** Nothing changes: the SDK's is declared at priority -1, below yours, so yours keeps receiving every message and hands Graine's over with `GraineCalls.onNewToken(context, token)` and `GraineCalls.handlePush(context, data)`, as before. A debug build logs it when another messaging service receives the app's messages.
- `no_push_token` now says what is missing: Firebase Cloud Messaging not in the app, Firebase not set up (google-services.json or the plugin), automatic token creation turned off, or the reason Firebase gave no token — each with its fix.

## 0.10.0

- **Call permissions, asked when the app chooses.** `calls.requestCallPermissions(activity) { p -> }` asks for the microphone and, on Android 13+, notifications — from a transparent screen of the SDK's own (`GraineCallPermissionActivity`, merged with the library), so no activity forwards a permission result. Never on its own at launch; a call that starts without the microphone still asks on the call screen. `calls.callPermissions` reads the microphone, notifications and the full-screen ring (Android 14+, `canUseFullScreenIntent`), each `GRANTED`, `DENIED` (not yet), `BLOCKED` (only Settings can change it) or `NOT_NEEDED`, with `allGranted`. `calls.openCallSettings(item)` opens the full-screen ring's own page on Android 14+, the app's notification settings, or the app's page. Types: `GraineCallPermission`, `GraineCallPermissionStatus`, `GraineCallPermissions`, `GraineCallPermissionsCallback`.
- **The SDK says what your setup still lacks.** `calls.callSetupProblems` — a list of `GraineCallSetupProblem(code, message)`, each with the exact fix: `manifest_entry_missing` (a call entry the manifest merge dropped), `no_push_token` (no FCM token 15 seconds after `configure`), `notifications_not_allowed`, `full_screen_not_allowed`, `microphone_blocked`, `hosted_ringing_off` (no push credentials uploaded for Android). Each one is logged once a launch as a warning (`Calls setup (code): …`). A problem is never an exception: calls still work where they can.
- `GraineCallsHost`: `callPermissions`, `requestCallPermissions`, `openCallSettings` and `callSetupProblems`, for the React Native and Flutter packages.

## 0.9.0

- **Calls over WebRTC, opt-in.** Add `ai.graine:inapp-android-rtc` (the same version as the SDK) and calls — the ones the customer places and the ones they answer — carry their audio over WebRTC: a jitter buffer and loss concealment, a path that survives a moment's dropout, the phone's own echo canceller. The call is prepared at the tap, or while the phone rings, so it connects as fast as before. A call WebRTC cannot set up continues over the WebSocket inside the same ring and screen. `GraineCallsConfig.callTransport` (`GraineCallTransport`: `AUTO`, the default, `WEBSOCKET`, `WEBRTC`) chooses; the agent's In-app call audio setting in the dashboard can switch WebRTC off. `calls.transport` and `calls.transportFallbackReason` say how a call was carried and why. The module's manifest adds `ACCESS_NETWORK_STATE`; its licences are in `graine-inapp-rtc/THIRD-PARTY-NOTICES.md`. The SDK itself still has no dependencies.
- **`chat.reconnecting`**: true while a dropped chat — or a first try to open it that failed — is being made again, until it is back, gives up (`failed`) or is closed; `connecting` is true too. Say *Reconnecting…* then, not *Offline*. The same moment the iOS SDK reports as `.reconnecting(attempt:)` and the React Native SDK as `reconnecting`.
- **`answerWidget(widgetId, data, summary)`** on each agent is public: answer a component from a UI of your own, on whichever conversation is live — the call's page, or the chat (the structured answer, then the sentence that is the user's turn). The SDK's component views did this already; now an app drawing its own can too.
- **What was said on a call, and the captions switch**, as React Native's: `voice.captions` (`GraineCaption`: role, text, live — the last 12 turns, a live one replaced as its words arrive, empty again when a call starts), `voice.captionsOn` (on by default), `setCaptionsOn(on)` and `clearCaptions()`. `GraineAgentBarView` shows its caption only while the switch is on; `clearCaptions()` forgets what was said without ending the call.
- **The rows a chat window draws, for a chat of your own**: `ChatRows.build(messages)` — a bubble per message, one "Voice call" row for a run of an earlier call's turns (`ChatRows.Row`: `Day`, `Voice`, `Turn`), and a day line wherever the day changes — with `dayLabel`, `callLabel`, `callSpoken`, `offersStarters` and `offersNewConversation`, callable from Java. What the SDK's chat window draws, now public.
- `voice.attached`: whether the engine is mounted, as iOS's `isAttached` and Flutter's `attached`. `voice.viewOpened()` / `viewClosed()`, as Flutter's: a voice UI of your own on screen counts as a bar — a page still loading behind it is the customer's wait, reported as `slowConnect`.
- **Variables over the ticket's kilobyte are trimmed to fit, not all dropped.** A chat's variables past 1 KB lost the whole set on the way to the agent — and a call's, when its own alone passed it. Now `who_called` and `call_reason` ride first and the biggest of the rest are left off, one at a time, until the rest fit — the same rule on every SDK (React Native's `variablesForTicket`, pinned by the shared vectors).
- **`scheduleCall`'s own refusals say the booking sheet's words.** Booking switched off, too soon and too far — refused before anything is sent — now read "Booking a call isn't available right now", "Pick a time at least 5 minutes from now" ("1 minute" for one, where it said "1 minutes") and "Pick a time within 14 days", the same on every SDK and the website.

## 0.8.0

- The booking sheet's minute wheel moves in 5-minute steps (00, 05 … 55), as the agent's booking rules do; where a phone's picker has no wheel to find, the picked minute is rounded to 5.
- **Booking a call, drawn by the SDK.** `presentBooking(activity, reason) { call, error -> }` shows the booking sheet over the activity — a sheet up from the bottom on a phone, a centred panel on a tablet — in the agent's design: the day (chips from today to the furthest day the agent allows), the time (the platform's time picker in spinner mode, held to the times the agent's rules allow), the phone's time zone, "What's it about? (optional)" and **Book call**. `done` hears the booked call once the sheet closes, or null when the user closed it without booking. A refusal stays in the sheet as one line in plain words ("Pick a time at least 5 minutes from now", "That time is outside the hours we can call — pick another", "Sign in to book a call", …). `GraineBookingDialog` is the sheet itself, for an app that shows it its own way. Still no dependencies: a plain platform `Dialog`, no Material.
- **`bookingAvailable`**, on each agent: Graine rings this phone, the agent lets users book, and the user is identified with the trait the agent's Identity setting names. Show your own "Call me" button only then.
- **The chat window offers "Book a call"** where booking is available: under the booked calls in the Upcoming calls card, or on its own in the card's place when none are booked — never when the design hides the booked-calls card. A booking — from the sheet or from `scheduleCall` — refreshes the card.
- **A slow or stalled network no longer freezes a call.** Sending never waits for the network: a writer thread carries the frames, keeping at most 300 ms of the customer's audio (the oldest goes when the line falls behind) and never dropping anything else. Before, every send waited for the network on the call's one thread, so on a weak uplink the agent heard the customer later and later, and the agent's speech and the hang-up queued behind it.
- **Hanging up lets go of the microphone at once**, and a close the network cannot carry is forced within about a second.
- **A dead connection ends the call.** A live connection answers every keep-alive; nothing at all arriving for 50 seconds ends the call as failed: "Nothing arrived for 50 seconds: the connection was lost."
- **A call starts at once on the configuration the SDK already has** — this launch's, or the one kept on the device — and refreshes it behind the call, instead of waiting for the network first. The device now also keeps where the agent's connection lives, which a call needs to start on the kept configuration.
- The prompt's variables are no longer added to the ticketed connection's URL — a call's or a chat's — which never read them (they ride the ticket); the direct connection still carries them.

## 0.7.0

- **Every piece of the chat is set in the dashboard** (Embed & Widgets → Appearance → Chat window): **Booked calls** (the Upcoming calls card, and its title), **Earlier messages** and the **New conversation button**. `ChatTokens` gains `showUpcomingCalls`, `upcomingTitle`, `showHistory` and `newConversation` (appended with defaults) — on, and the SDK's words, unless the design says otherwise. With Earlier messages hidden, a user who comes back finds a chat that opens like a new one (the empty chat, the starters) while the agent still continues the conversation. `chat.newConversation()` and `scheduledCalls()` work whatever the chat shows. The voice bar's sheet and panel now offer New conversation as the window above the bar does.
- A multi-select answers with its button's label, then the names — "Taken: Morning and Evening" — where it said "Let's taken Morning and Evening."; it is the user's own line in a text chat.
- **Conversations continue.** A signed-in user who comes back finds the chat where they left it: the chat restores the earlier conversation the server sends when it opens (no welcome then — the user types next), followed by anything still waiting to be sent. `GraineChatTurn` gains `restored` and `channel` (`GraineChatTurn.Channel`: `CHAT`, `VOICE`), appended with defaults so Java callers compile as before. The chat window draws a day line where the day changes (Today, Yesterday, a date) and an earlier call as one "Voice call · 6:05 PM" row, never its transcript; the starters are not offered on a conversation that continues. `forgetMemory` also clears the chat on screen — only once it succeeded. Restored lines never reach `onChatMessage`.
- **A new conversation.** `chat.newConversation(done)`: the chat hangs up, Graine lets go of the conversation it kept for this agent and user, the chat clears and opens fresh, with the welcome and the starters; memories are untouched. The chat window's header offers it (a compose icon, `compose` in the SDK's icons) while an earlier conversation is on screen.
- A multi-select list's button says "Pick 2 more" — not "Pick 2 more to taken" for a list whose button says Taken. A full-screen component that arrived in the chat no longer says "Still listening": that footer is a call's.

- **A bigger chat window.** The dashboard sets how big the voice bar's chat opens (Embed & Widgets → Appearance → Chat window → Window size): Compact, the window above the bar as before; Large, a sheet over most of a phone (the app dimmed behind it, a handle to drag it closed, Back too) or a 420 dp panel in a tablet's corner; Full screen, the whole screen with the chevron leading the header. `GraineConfig(chatSize = …)` chooses for the app, and `chat.open(size)` for one open — which also moves a voice bar on screen to the chat. `GraineChatSize`, `GraineChat.openedSize`, `ChatTokens.size`. Still no dependencies: the sheet is the SDK's own.
- `GraineCallsHost` says which agent each call is with: `agent` (the agent's name) on the snapshot, `incoming`, `outcome` and `action`.
- **Several agents in one app.** `GraineInApp.init(application, config, name = "sales")` makes another agent beside the default one; `GraineInApp.get(name)`, `find(name)` and `all` reach them. Each agent has its own session, chat, voice bar, actions, and scheduling and memory calls, sent with its own key; the install id, who the user is (`identify` on one is for all, `identify(null)` signs out of all), the memory choice, the screen and the call engine are the app's. Views take the agent: `GraineAgentBarView.graine`, `GraineChatView.source = GraineInApp.get("sales").chat`, `GraineChatActivity.open(context, agent)`, `GraineWidgetView.graine`, `GraineLauncherView.graine`. `calls.startCall(activity, reason, variables, agent)` places a call with that agent, `calls.callAgent` says which agent the call in progress is with, and a ring Graine sends rings with the agent its `agent_id` names (else the default, with a warning in the log), in that agent's design — kept per agent for a cold start. The device is registered with every agent's key. One conversation at a time across every agent. `GraineCallsHost` (React Native and Flutter) takes `agents: {name: {publishableKey, baseUrl?}}` in its options and `agent` in `startCall`. An app with one agent changes nothing.
- **Who the user is, and memory.** `identify(traits, memory)`: the trait the agent's Identity setting names (`user_id` unless the dashboard chose `email`, `phone` or a custom one) is how Graine tells your users apart, so the agent can remember a user across conversations and ring them back. It travels only with the SDK's own requests to Graine — never as a prompt variable beyond the trait itself, never in a log. `memory = false` turns memory off for that user, and the choice is kept on the install. `setMemory(enabled)`, `memories { list, error -> }` (what the agent remembers about the signed-in user, for your privacy screen), `forgetMemory { deleted, error -> }`, and `identify(null)` signs out — so does identifying a different user: the device is released for the last one and their chat is cleared. The identifying trait itself is kept out of prompt variables and the screen context. `installId` is a random id made on first launch, kept in the app's no-backup storage (a restored phone is a new install).
- **Text chat.** `GraineInApp.get().chat` is a real conversation with the agent: the same screen context, actions and components as a call, one bubble per agent turn, a typing indicator while a reply is on its way, lines typed while connecting sent when it connects, and reconnection by itself after a drop. The voice bar follows the dashboard's mode (voice, chat or both) and switches between them — **an agent set to "both" (the default) now offers the chat beside the call**; set `bar.chat = null` for the call alone. `GraineChatView` and `GraineChatActivity.open(context)` show the chat as a whole screen, in the brand's chat design: header (surface or accent), avatar, title and subtitle, a dotted thread, the empty chat, starters, timestamps, composer — and an **Upcoming calls** card with the user's booked calls (the time in their zone, Cancel). `ChatSource` is public, for a conversation the app runs itself.
- **Scheduled calls.** `schedulingRules` (who may book, `earliest(now)`, `latest(now)`, the ring's length and call name), `scheduleCall(at, reason) { call, error -> }`, `scheduledCalls { calls, error -> }`, `cancelScheduledCall(id) { status, error -> }`. A `GraineScheduledCall` carries `status` (`GraineCallStatus`) and `source` (`GraineCallSource`), `isUpcoming` and `canCancel`. Booking switched off, too soon or too far is refused on the device before any request; every refusal is a `GraineError(code: GraineErrorCode, message, retryAfterSeconds)`.
- **Graine rings your users.** With your push credentials uploaded in Workspace settings → In-app calling, two lines in your `FirebaseMessagingService` are all it takes: `GraineCalls.onNewToken(this, token)` and `GraineCalls.handlePush(this, message.data)`. The SDK registers the device (on every new token, when what it says changes, else at most once a day), rings calls the agent booked ("Scheduled call") exactly as your own pushes ring, and reports what became of each. Every call ticket now carries the call's id and who the user is, so the call record and memory follow the user.
- **The call screen is the brand's.** `GraineCallActivity` is drawn from the design's call tokens in six moments — a scheduled call ringing, any other call ringing, connecting, on the call, ended, missed: background (or gradient), the avatar (logo, glyph or initials, in its shape), every colour and status word, the controls in the design's order, the end button round or as a pill, captions and timer on or off, a halo while it rings and the avatar growing while the agent speaks. The ring is the brand's too: `graine` and `soft` are tone patterns the SDK plays on the ringtone stream (silent mode and Do Not Disturb silence them as they silence the phone's own); `system` is the phone's ringtone, and a ringtone set in `GraineCallsConfig` still wins. The last design is kept on the device, so a push that wakes a closed app draws it too (before any session, Graine Classic's). A ring nobody answers leaves the screen on "Missed call" with **Call back**, and a missed-call notification with the same action.
- **Screen context, as on React Native.** The first change goes out at once and later ones at most every 400 ms (a screen updated on every keystroke used to wait until it stopped changing); a screen's own list of actions is narrowed to the ones this build registered; `updateField`, `removeField` and `clearScreen(id)`; taps on labelled controls are noticed by themselves (`GraineConfig.captureTaps`, on by default) and `tap(name)` reports one; `track(name, data, coalesce)`; `reportEvent` reaches whichever conversation is live, the chat included.
- `GraineListener.onChatState` and `onChatMessage`; the chat's `messages` are `GraineChatTurn`s (`id`, `role`, `text`, `at`, `delivery` — sending, sent, failed — `proactive`, `component`); `GraineCallOutcome` also carries `callId`, `outcome`, `reason`, `durationSeconds` and `hosted`; `SessionConfig.identity`, `memoryEnabled` and `schedulingRules`; `ThemeTokens.chat` and `call`; `Retry-After` honoured.
- `GraineCallsHost.onNewToken`, `setMemory` and `installId` for the React Native and Flutter packages (the React Native module gains `onNewToken`, `setMemory` and `getInstallId`, so every SDK on a device shares one install id).
- Still no runtime dependencies.

## 0.6.2

- **A call goes on hold when the phone takes its audio** — a phone call ringing, another app's call or player: nothing the customer says is sent and nothing the agent says is played until the audio comes back, and then the call carries on. A notification sound changes nothing. **If the customer answers a phone call during the hold, the agent's call ends** (`ended`, `local`), as iOS's End & Accept ends it.

## 0.6.1

- **Calls follow the headset**, as a phone call does: a Bluetooth headset first (LE audio, hands-free, hearing aids), then a wired or USB headset, then the earpiece. Turning the loudspeaker off brings the call back to the headset, and the choice is made again whenever a headset is switched on, off, plugged in or pulled out. No new permission.
- **A repeated push for the call in progress is ignored**, as on iOS, instead of being reported `missed` while that call goes on.
- **A microphone that stops mid-call is rebuilt once**; if it cannot be, the call ends — `ended` with `failed` and "The microphone stopped working." — instead of staying up with the customer silent.
- `GraineCallsHost` takes a `debug` option, so React Native and Flutter apps can turn on the SDK's debug log for calls.

## 0.6.0

- **Calls like WhatsApp**: `GraineInApp.get().calls`. Your agent rings the customer — hand your FCM data message (`type: "agent_call"`, `call_id`, `reason`, `caller_name`, `variables`) to `calls.handlePush(data)`, and the phone rings with a call notification (the ringtone, Answer and Decline, CallStyle on Android 12+) and a call screen over the lock screen. Or the customer calls the agent with `calls.startCall(activity, reason, variables)`.
- **The call keeps going with the screen off**, with its audio in your app — the microphone with the platform's echo canceller, the earpiece or speaker — inside a microphone foreground service, with an ongoing-call notification and Hang up.
- **Outcomes for your server**: `GraineCallListener` reports the call's state, captions and speech, and its outcome with the call's id — answered, declined, missed (30 s by default, or busy), ended (local, remote, failed) or failed.
- `GraineCallsConfig` sets the name, the status-bar icon, the ringtone, your own call screen and the ring timeout. The library's manifest declares the call screen, the service, the receiver and their permissions.
- Starting a call ends a conversation in the assistant bar, and the bar cannot start one while a call is live.
- `SessionConfig.wsHost`, filled in by the server.
- `GraineCallsHost`, for the React Native and Flutter call packages: the calls driven in plain values (maps, lists, strings), the options kept for a cold start, the call as one snapshot, and the agent's actions answered from JavaScript or Dart. A native app keeps using `GraineInApp.get().calls`.
- `GraineInApp.registerDeferredAction(name) { args, answer -> }`: an action answered later — after a network call, a confirmation, another screen — held to the same six seconds and the first answer.
- Still no runtime dependencies.
- The library's manifest adds what a call needs. On Android 14+, Google Play asks apps that declare `USE_FULL_SCREEN_INTENT` or `FOREGROUND_SERVICE_MICROPHONE` to explain them; an app that does not use calls removes those two permissions and `ai.graine.inapp.GraineCallService` with `tools:node="remove"` (snippet in the Android guide).

Guide: [In-app calling](https://www.graine.ai/docs/in-app/calling).

## 0.5.0

- A connect says where it is. The engine now reports each stage of placing a call (`graine:progress`): setting up the line, dialling, a fresh try after the first attempt went unanswered (on mobile data, usually a connection the phone dropped while it sat idle), a move to the other transport, or that nothing could carry the call. The voice bar draws a retry or a switch as the loader's "reconnecting" moment, in the brand's own words. A connect the customer has waited on for 4 seconds — a call they placed, or their bar open on a page still loading — says "Still connecting…", but only while the brand's connecting words are the default "Connecting…": a wording the brand chose, often not English, is never replaced. A call that could not be connected on either transport stops saying "connecting" and says "Couldn’t connect · tap to retry"; the microphone (or the words) places it again. An app drawing its own UI reads the same from `GraineVoice.connectStage`, `slowConnect` and `callFailed`, and hears every change in `GraineListener.onConnectProgress`; `GraineConfig.Timing.slowConnectMs` moves the 4-second mark. A stage this build does not know is ignored.
- The brand's logo is drawn whole. Wherever it stands in for the launcher glyph — `GraineLauncherView`, the voice bar's avatar, the chat window's header mark — it is fitted, never cropped, into the largest square its shape holds: 70% of a circle, a squircle or a pill's height, 80% of a rounded or plain square. The avatar used to crop it to fill its circle, which cut a wordmark down to its middle and a square logo's corners off. It sits on its plate, `appearance.logoPlate`, which the dashboard picks from the logo's pixels when it is uploaded and the brand can change: the accent, as logos were drawn before, or white with a hairline in the design's border (a pill's label is then dark). A launcher with a hard offset keeps its own outline. `NativeAppearance.logoPlate` carries the plate; `Logo.box` and `Logo.plate` are the rules. A picture the app sets on `GraineAgentBarView.avatarUrl` still fills the circle, as it always said it would.
- The dashboard's six new designs (Swiss Grid, Precision, Japandi Calm, Fintech Clear, Bauhaus, Gamified) are in the contract file the tests read; they draw from the session's tokens like every other design.
- Nothing to change in your code.

## 0.4.0

- Window chrome: the chat, caption and components open as desktop windows when the design says so — Desktop Buddy does. The tokens carry `chrome`, `none` or `window` (`ThemeTokens.chrome`, and `DesignConfig.chrome` when the brand turned the knob); from an older server that sends none, it is `none`. With `window`, the caption card, every component card and the chat window get a title bar across their top (`contract/DESIGN.md` → Window chrome): solid `surfaceRaised` (even under glass) with a bottom outline and the surface's own top corners, 32 dp high (24 on the caption card); three traffic lights 12 dp in from the left, 10 dp across (8 on the caption card) and 6 apart, always #FF5F57, #FEBC2E and #28C840; and the title centred on the whole bar on one line, in the platform's monospace at its regular weight and the design's caption size, in `textMuted`, lower case — "captions" on the caption card, the heading on the chat window (after the `success` dot, 6 dp before it, while online; the heading alone while connecting). A component card's own title moves into its bar and is not drawn again below, and its body is `surface` rather than `surfaceRaised`, so the bar reads as a title bar — a white window under a grey bar (a surface the app set on `GraineWidgetView.theme` still wins); a component with no title shows the lights alone. The chat window's title bar replaces its header, with the collapse chevron 12 dp in from the bar's right end. The loader card of a component on its way and the answered row stay as they were; so does everything else, and every other design stays a plain surface.

## 0.3.0

- The voice bar is the Garage's design, element by element (`contract/DESIGN.md` → Voice bar). A 60 dp bar in the design's `surface` (translucent under glass), outlined, at `radius.xl`, with the floating shadow or the hard offset. The avatar is the accent with the design's launcher glyph drawn from its path (else the logo filling the circle, else the first letter). The heading sits in the body face at the design's strong weight over a status line at caption size, with a four-bar meter that moves at the design's pace while the agent listens or speaks, and holds still when the design or the phone asks for no motion. The microphone is the accent (danger, struck through, when muted; at 40% while it cannot act); it starts a call, mutes one, or retries a failed load. The end button is danger on a call and a quiet close otherwise, which the new `onClose` hears.
- The caption above the bar is a card in the design, with "YOU" over the customer's own lines, and it rises in over the design's duration. The chat window is drawn to the contract too, for when a chat is attached; this SDK carries calls, so for now the bar offers the call alone.
- The status words follow the contract's order and case: Unavailable, No connection, Reconnecting…, Needs microphone, Couldn’t load · tap to retry, Connecting…, Muted, Thinking…, Speaking, Weak connection, Listening, Tap to talk. While connecting, reconnecting, or while the agent works out its answer, the line is the dashboard's loader, in its words.
- The SDK's own icons (microphone, muted, end, send, chat, call, chevron, close) are the dashboard's drawings, drawn from their path data in the design's icon style (outline, sharp, filled or duotone) at its stroke, in place of the emoji.
- The design's typeface is loaded by the SDK. The faces the design draws with (the body family at its body and strong weights, the heading family at its title and strong weights, in light and dark) are fetched from Graine once, kept on disk, registered, and every SDK view redraws in them: the bar, the caption, components, the launcher. Until a face arrives, and if it never does, the system font. `GraineConfig.fonts` is now optional; a family mapped there is drawn from the app's file and never fetched.
- `GraineVoice.phase` (idle, connecting, reconnecting, thinking, speaking, listening) and `GraineVoice.error` (a misconfiguration the engine reports, now also sent to `onError`), as the React Native launcher has them.

## 0.2.0

- The design the brand chooses in the dashboard is drawn. The session carries it resolved into light and dark tokens (`contract/DESIGN.md`); the bar, the components and the loader take their colours, corners, outlines, shadows or hard offsets, type, glass and motion from it, and pick light or dark again when the phone switches. A component's own style still wins over the design. From a server that sends no design, everything looks exactly as before.
- `GraineLauncherView`: the floating button, in the design's shape (circle, squircle, rounded or plain square, pill), with its glyph, the brand's logo, or the first letter of the name. A tap starts or ends the call unless the app sets its own click listener.
- `GraineConfig.fonts` maps the dashboard's font families to typefaces the app bundles; an unmapped family draws in the system font.
- `GraineInApp.design`, `themeTokens(context)` and `previewDesign(design)`, for an app drawing its own UI in the brand's design or previewing one.

## 0.1.1

- Back in the foreground, an idle engine is told to get ready again (`graine:warm`). The engine keeps its line ready so a tap costs only the call itself, but a phone drops that idle connection while the app is in the background. The SDK now tells the engine when the app returns — only when the page is ready, never during a call.
- Connecting is faster in the hosted engine itself — a warm tap connects in about 0.2 s — with no change to this package.

## 0.1.0

First release.

- `GraineInApp` and `GraineVoice` host Graine's voice engine; a call follows the customer between activities.
- Screen context, prompt variables and in-app actions, masked on the device before anything leaves it.
- Components the agent draws, the loader, the draggable keyboard-aware bar, friction detection and connection quality.
- Tested against the same contract as the React Native, iOS and Flutter SDKs.
