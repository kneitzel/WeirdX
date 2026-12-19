# Select trust and retire authorizations

[Integrate the framed helper](../pipes/README.md) · [Handbook](../README.md) · [Manage shared resources and event ordering](../resources/README.md)

## Procedure
<!-- doc: id=trust.use kind=task audience=user,developer -->
<!-- relates: TRUST-01 TRUST-02 TRUST-03 -->

Set the trust policy before starting the process. Use `--untrusted` for a restricted startup authorization. A trusted display manager can manage additional authorizations through the supported SECURITY operations. Keep separate sessions when applications must not share a display. Restricted peers can still interact with one another, including through selections.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| TRUST-01 | Authenticate against a startup display with and without the untrusted option. | Restricted startup hides SECURITY management and still allows the tested focus query. |
| TRUST-02 | Revoke a generated authorization with an attached guest. | The manager receives the event. Further guest requests and reuse of the revoked cookie fail. |
| TRUST-03 | Allow an unused generated authorization to expire. | An expiration event is delivered and new setup with that cookie fails. |

## Implementation
<!-- doc: id=trust.design kind=implementation audience=developer -->
<!-- relates: TRUST-01 TRUST-02 TRUST-03 -->

[XSecurity 60-114](../../helper/src/main/java/de/neitzel/weirdx/helper/XSecurity.java#L60-L114) associates an authorization with an admitted slot, handles disconnection and checks expiration. [RestrictedRequests 17-106](../../helper/src/main/java/de/neitzel/weirdx/helper/RestrictedRequests.java#L17-L106) enforces per-operation policy. The [policy summary](../../README.md#x11-security) describes metadata visibility and limits. A trust choice here does not change the operating system account running the process.

## Operations
<!-- doc: id=trust.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: TRUST-01 TRUST-02 TRUST-03 -->

If a toolkit works on a trusted test display but fails in restricted mode, record the rejected operation and consult [the inventory](../core.md). Do not silently widen access. Distinguish an idle authorization expiring from a live authorization explicitly revoked by its manager. Recreate a session with its intended policy if it can no longer be used.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| TRUST-01 | [XSecurity 60-92](../../helper/src/main/java/de/neitzel/weirdx/helper/XSecurity.java#L60-L92) | [StandaloneSocketTest 53-62](../../sshautoconnect-weirdx/src/test/java/de/neitzel/weirdx/server/StandaloneSocketTest.java#L53-L62) · Complete |
| TRUST-02 | [XSecurity 185-196](../../helper/src/main/java/de/neitzel/weirdx/helper/XSecurity.java#L185-L196) | [CoreWireTest 823-831](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L823-L831) · Complete |
| TRUST-03 | [XSecurity 93-114](../../helper/src/main/java/de/neitzel/weirdx/helper/XSecurity.java#L93-L114) | [CoreWireTest 833-838](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L833-L838) · Complete |

[Return to the handbook](../README.md)
