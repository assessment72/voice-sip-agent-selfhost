# Dograh + Cloudonix inbound SIM bridge

Status: direct-outbound SIP trunk code and simulated peer tests are implemented on the requested branch. No live Cloudonix, carrier-audio, or Dograh call is claimed by this document.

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

Requested branch verified before changes: `feature/dograh-cloudonix-inbound` at `4503941362f95bfcf54412a14ea8abc638996b01` (`Add telephony sessions and Dograh adapter`, 2026-12-17). The `57a4fe903fd3e5bbf36a6898321cf5fbc8fa433c` SHA cited by an earlier audit in this document is historical and was not the base revision used here.

Findings:

1. `:app`, `:telephony`, `:privileged`, `:gateway`, `:voice-api`, `:audio-engine`, and `:sip` are included by `settings.gradle.kts`.
2. `:sip-pjsua2` exists in the repository but is **not included** in `settings.gradle.kts`; the active `GatewayRuntime.startSip()` constructs the pure-Kotlin `SipUserAgent`. The current runtime therefore does not use PJSUA2.
3. The active `SipUserAgent` supports a built-in registrar/server mode and an account-registration mode. In server mode, `SipCall.startOutbound()` targets the currently registered softphone contact; it does not originate a call to an arbitrary Cloudonix SIP URI.
4. The current app's settings and `GatewayRuntime.rebuildBridge()` route cellular calls to the local SIP endpoint (or the Gemini/voicemail endpoints). There is no Cloudonix-specific outbound SIP destination, no Cloudonix credential/config model, and no Dograh media integration.
5. The PJSUA2 source module is not a drop-in Cloudonix connector: its current endpoint also creates a SIP account/registration and builds URIs from the configured account domain. It must not be enabled or pointed at the Cloudonix hostname without implementing and testing the required direct-outbound/trunk behavior.
6. A Cloudonix inbound SIP hostname is an inbound SIP destination for a remote SIP sender; it must not be assumed to be a registrar that accepts a REGISTER with arbitrary username/password.
7. Cloudonix inbound trunk source matching, DNID routing, and the Dograh Voice Application/webhook must be configured on the Cloudonix/Dograh side. A mobile carrier's changing/NATed egress address may prevent source-IP matching or direct SIP/RTP reachability.

## Direct-outbound implementation in this revision

- Android SIP settings now have an independent **Direct outbound SIP trunk (INVITE without REGISTER)** switch and full destination URI. Existing local-registrar and external-registrar settings remain available and are retained when the switch is off.
- The active built-in Kotlin engine parses the configured destination, resolves its host, and originates an INVITE to that host/port without sending REGISTER. It handles provisional/final responses, 401/407 Digest challenges when credentials are supplied, SDP negotiation for PCMU/PCMA, ACK/CANCEL/BYE, and per-call RTP cleanup through the existing `CallBridge` media ports.
- The runtime gives direct trunk mode precedence over the saved local registrar/Gemini selection for the cellular-to-SIP side. The cellular leg is not answered by the bridge until the SIP leg connects. A failed trunk attempt is surfaced as a SIP failure and tears down the pending leg rather than claiming a successful bridge.
- `DNS_RESOLVED`, `SIP_REGISTERING`, `SIP_REGISTERED`, `SIP_INVITE_SENT`, `SIP_CALL_ESTABLISHED`, and `SIP_FAILED` are surfaced in endpoint status. `bridge listening` explicitly means only that local handlers were installed; it is not evidence of a SIP dialog or media.
- The `PJSUA2` selection is no longer silently run on the Built-in engine. This repository build does not include the `:sip-pjsua2` module or generated native bindings, so selecting PJSUA2 now fails closed with a diagnostic instead of misreporting the active stack.
- Settings/runtime diagnostics report `directOutboundSipEnabled`, whether a valid direct URI is configured, whether the legacy PBX host is present, and `sipConfigured`; they never print the direct URI. Thus a log such as `server=:5060/tcp` describes the older PBX/registrar fields only and does not prove that the separate direct URI was erased. `bridge listening: cellular <-> gemini` means that run selected Gemini rather than the direct SIP side; it is not evidence of an INVITE. If Direct mode is enabled while PJSUA2 is selected, the current APK fails closed and does not switch engines.
- The direct implementation intentionally supports only `sip:` over UDP, plain RTP, and G.711. `sips:`, TCP/TLS, SRTP, STUN/ICE/TURN, and NAT/media relay behavior are not enabled or claimed. Although RTP is cross-connected by the existing bridge after both legs provide media, successful audio through carrier-grade NAT is not established by unit tests.
- The Dograh Control Bridge adapter remains a separate outbound REST integration. It is not the Cloudonix inbound webhook and is not inserted into the SIP audio path. The caller's intended path remains Voicx SIP INVITE → Cloudonix routing → Dograh Voice Application.

Unit tests use a loopback SIP peer to check URI validation, the absence of REGISTER, INVITE routing, Digest challenge retry, G.711 SDP acceptance, ACK/BYE cleanup, failure state, and existing shutdown behavior. They are protocol simulations, not a Cloudonix, carrier, Android audio, or Dograh live-call test.

## Implementation status and remaining work

### Phase A — SIP direct-outbound capability (implemented for the supported subset)

- [x] Add an explicit direct-outbound mode separate from both registrar modes.
- [x] Validate the supported `sip:`/UDP URI subset and reject unsupported syntax/transports before dialing. `sips:` is intentionally not supported.
- [x] Route the initial INVITE to the configured trunk host and handle SIP provisional/final responses, Digest challenge, G.711 SDP, ACK/CANCEL/BYE, and teardown in the built-in implementation.
- [x] Add a loopback peer test for URI validation, no REGISTER, INVITE routing, Digest retry, SDP/ACK/BYE, rejection, and failure state.
- [ ] Confirm the Cloudonix Request-URI, auth policy, codecs, and signaling/media route with provider configuration; peer tests do not establish interoperability.

### Phase B — cellular-to-SIP call orchestration (wired; live audio unverified)

- [x] Keep the existing `CellularEndpoint` and bridge audio path. In direct mode it is selected as the SIP side even if saved Gemini/registrar options differ.
- [x] Originate a per-call SIP leg; `CallBridge` answers the cellular leg only after the SIP leg connects, then connects the existing two-way media ports.
- [x] On SIP failure, the bridge ends the pending session instead of reporting an established connection or silently leaving an answered leg. No additional fallback UX was introduced.
- [x] Stop/cleanup remains delegated to the existing per-call bridge and SIP lifecycle.
- [ ] On a real Android handset, verify capture/playback of both cellular directions, RTP reachability, and clean teardown in both hangup directions.

### Phase C — Cloudonix and Dograh provisioning (provider configuration still required)

- [ ] Configure Cloudonix source/host policy to match a supported, reachable SIP egress identity.
- [ ] Associate the correct DNID/number with the intended Cloudonix Voice Application and Dograh workflow.
- [ ] Confirm auth, transport, codec, RTP relay/NAT, and caller-ID requirements before entering any credentials.
- [x] Keep SIP secrets in the Android Keystore-backed settings path; do not commit secrets or expose them in logs.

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

## Current limitation / live-test gate

The code path for direct outbound SIP is present and wired to the cellular bridge, but it must not be described as a working Cloudonix/Dograh call until a real test succeeds. Before enabling it on a live SIM, Cloudonix must confirm the exact complete Request-URI (including whether a user/DNID is required), whether the SIP inbound hostname accepts direct INVITEs from the handset's actual carrier egress, source-IP policy, authentication (if any), transport, codec and RTP relay/NAT requirements. Configure the Cloudonix Voice Application to invoke the intended Dograh workflow and verify the webhook there. Never use `7365` as a SIP user or DNID merely because it is the Configuration ID.

The direct URI field accepts only `sip:`/UDP and requires a Cloudonix-confirmed full URI. If the carrier path exposes an unroutable private SDP/RTP address, the built-in stack has no ICE/TURN or media relay to fix it; use a Cloudonix-supported RTP relay or another confirmed network path before production. No Cloudonix credentials or live-test evidence were available in this source audit, so end-to-end call setup and two-way audio remain unverified.
