# Dograh + Cloudonix inbound SIM bridge

Status: integration design and repository audit only. This document does not claim that a live Cloudonix call has been established.

## Target call flow

A customer calls the existing HONOR SIM number. Voicx answers/owns that cellular call, captures both cellular audio directions, originates a separate SIP call to the Cloudonix inbound SIP entry point, and bridges the two media legs. Cloudonix routes the SIP call through its inbound trunk and DNID to the Dograh Voice Application and the configured Dograh inbound workflow.

```
Customer
  -> HONOR SIM / cellular call
  -> Voicx CellularEndpoint + privileged call-audio path
  -> SIP outbound leg (Voicx)
  -> Cloudonix inbound trunk
  -> Cloudonix DNID / Voice Application
  -> Dograh inbound webhook / workflow
```

Telegram remains control/notification only; it is not in the media path. This design does not introduce Asterisk or a VPS.

## Repository audit at the starting revision

Audited starting commit: `57a4fe903fd3e5bbf36a6898321cf5fbc8fa433c` (the requested abbreviated revision resolves to this full SHA).

Findings:

1. `:app`, `:telephony`, `:privileged`, `:gateway`, `:voice-api`, `:audio-engine`, and `:sip` are included by `settings.gradle.kts`.
2. `:sip-pjsua2` exists in the repository but is **not included** in `settings.gradle.kts`; the active `GatewayRuntime.startSip()` constructs the pure-Kotlin `SipUserAgent`. The current runtime therefore does not use PJSUA2.
3. The active `SipUserAgent` supports a built-in registrar/server mode and an account-registration mode. In server mode, `SipCall.startOutbound()` targets the currently registered softphone contact; it does not originate a call to an arbitrary Cloudonix SIP URI.
4. The current app's settings and `GatewayRuntime.rebuildBridge()` route cellular calls to the local SIP endpoint (or the Gemini/voicemail endpoints). There is no Cloudonix-specific outbound SIP destination, no Cloudonix credential/config model, and no Dograh media integration.
5. The PJSUA2 source module is not a drop-in Cloudonix connector: its current endpoint also creates a SIP account/registration and builds URIs from the configured account domain. It must not be enabled or pointed at the Cloudonix hostname without implementing and testing the required direct-outbound/trunk behavior.
6. A Cloudonix inbound SIP hostname is an inbound SIP destination for a remote SIP sender; it must not be assumed to be a registrar that accepts a REGISTER with arbitrary username/password.
7. Cloudonix inbound trunk source matching, DNID routing, and the Dograh Voice Application/webhook must be configured on the Cloudonix/Dograh side. A mobile carrier's changing/NATed egress address may prevent source-IP matching or direct SIP/RTP reachability.

## Required implementation work

### Phase A — SIP direct-outbound capability (JVM-testable)

- Add an explicit SIP transport mode for a direct outbound trunk URI, separate from both built-in registrar mode and registrar-client mode.
- Parse and validate SIP/SIPS URIs (host, port, transport, user); reject malformed targets before call setup.
- Route the INVITE to the URI's actual destination rather than the currently configured registrar address.
- Preserve dialog correctness: Via/Contact, Record-Route/Route, ACK, CANCEL, BYE, provisional responses, digest challenge handling when the trunk challenges, and reliable cleanup.
- Support the agreed media profile. Start with PCMU/PCMA (G.711) unless Cloudonix confirms another codec/profile. Do not claim SRTP until signaling/media negotiation is verified.
- Add unit tests for URI parsing, request routing, auth challenge behavior, and call failure/cleanup.

### Phase B — cellular-to-SIP call orchestration

- Keep the existing `CellularEndpoint` and its privileged audio capture path.
- On an eligible incoming SIM call, answer/own the cellular leg only when the SIP trunk configuration is valid and the gateway is ready.
- Originate a per-call SIP leg to the configured Cloudonix destination and bridge PCM/RTP in both directions.
- Use unique call/session IDs; isolate concurrent call state; enforce bounded audio queues and explicit backpressure/drop metrics.
- If SIP setup fails, apply a configured safe fallback (leave ringing/return to normal dialer or play a local failure message); never silently leave an answered caller with dead air.
- On hangup, release both legs, audio leases, sockets, timers, and session state exactly once.

### Phase C — Cloudonix and Dograh provisioning

- Configure the Cloudonix inbound trunk so its source/host policy matches the actual SIP egress identity of Voicx (or a supported stable network egress).
- Associate the inbound DNID/number with the correct Cloudonix Voice Application.
- Ensure that Voice Application invokes Dograh's inbound endpoint and selects the intended inbound workflow.
- Confirm the Cloudonix account's required authentication, transport, codecs, RTP address/port behavior, and caller-ID headers before adding credentials to the app.
- Do not store API keys or SIP secrets in source control. Store secrets encrypted in Android Keystore and redact them from logs.

## Existing Dograh / Cloudonix values supplied for setup

- Cloudonix Configuration ID: `7365`
- Cloudonix domain: `cloud-dograh-c67198ed-b4ce-41af-a6d2-a30df2dbef10-ohtrdl.cloudonix.net`
- Application name: `dograh-c67198edb4ce41afa6d2a30d`
- SIP inbound hostname: `9b988f65-f23f-3f91-b1ec-b5c7d68e5ebb.sip.cloudonix.net`
- Dograh inbound webhook: `https://api.dograh.com/api/v1/telephony/inbound/run`
- Cloudonix outbound IP allowlist value shown in Dograh UI: `18.219.128.166`

These values identify the Dograh/Cloudonix configuration shown by the user. They do **not** prove that the HONOR phone is currently authorized as an inbound trunk source or that a Cloudonix DID/DNID exists.

## Acceptance checklist

- [ ] Android device reports the privileged cellular audio path available.
- [ ] A real test call proves non-zero caller-to-Voicx and Voicx-to-caller audio on the HONOR device.
- [ ] Voicx can originate a SIP INVITE to the Cloudonix inbound host using the confirmed transport and media profile.
- [ ] Cloudonix accepts the INVITE under the configured inbound trunk source policy.
- [ ] Cloudonix DNID reaches the intended Voice Application.
- [ ] Dograh answers with the intended inbound workflow and the caller hears the greeting.
- [ ] Full-duplex conversation works without one-way audio, excessive delay, or repeated greeting.
- [ ] Caller hangup and agent hangup both release the cellular and SIP legs.
- [ ] Failed SIP setup does not strand an answered caller.
- [ ] No secrets, raw audio, or personal caller data are written to public logs.

## Current limitation / next coding gate

The first code change must be the direct-outbound SIP trunk mode and its JVM tests. Before wiring it into the cellular call bridge, confirm from Cloudonix support/configuration whether the inbound SIP host accepts a direct INVITE from the phone's network egress and what source-IP policy, transport, codecs, and RTP reachability it requires. Do not configure the Cloudonix hostname as a registrar or enable the dormant PJSUA2 module as a shortcut.
