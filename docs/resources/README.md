# Manage shared resources and event ordering

[Select trust and retire authorizations](../trust/README.md) · [Handbook](../README.md) · [Choose a shared screen or rootless presentation](../windows/README.md)

## Procedure
<!-- doc: id=resources.use kind=task audience=user,developer -->
<!-- relates: RESOURCE-01 RESOURCE-02 RESOURCE-03 RESOURCE-04 -->

Use the resource base returned for each client. Allocate graphics contexts and pixmaps within the display's [budgets](../../README.md#private-display-process). Release temporary drawables promptly. For example, a 1024 × 1024 pixmap at four bytes of storage per pixel consumes the entire 4 MiB allowance.

## Functional specification

| ID | Starting state and action | Observable result |
| --- | --- | --- |
| RESOURCE-01 | Fill the shared graphics resource quota and release its owner. | A peer allocation initially fails with code 11 and succeeds after release. |
| RESOURCE-02 | Allocate a full-budget pixmap, then request one additional pixel. | The additional allocation is rejected. An oversized dimension product also fails after release. |
| RESOURCE-03 | Request selection conversion from another client. | The owner receives the requestor, selection, target and property in the event. |
| RESOURCE-04 | Issue a peer query while a trusted server grab is active. | The peer receives its deferred reply after release or expiry. |

## Implementation
<!-- doc: id=resources.design kind=implementation audience=developer -->
<!-- relates: RESOURCE-01 RESOURCE-02 RESOURCE-03 RESOURCE-04 -->

[DisplayState 99-121](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayState.java#L99-L121) releases resources and selections when a slot closes. Root properties can survive that closure. [DisplayState 242-262](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayState.java#L242-L262) validates property data and cumulative size. [VirtualDesktop 236-282](../../helper/src/main/java/de/neitzel/weirdx/helper/VirtualDesktop.java#L236-L282) maintains request and event state. [ServerGrab 57-110](../../helper/src/main/java/de/neitzel/weirdx/helper/ServerGrab.java#L57-L110) defers eligible peer work while a bounded grab is held. An X selection has an owner and a conversion request, independent of the native desktop clipboard.

## Operations
<!-- doc: id=resources.ops kind=troubleshooting audience=operator,developer -->
<!-- relates: RESOURCE-01 RESOURCE-02 RESOURCE-03 RESOURCE-04 -->

For an allocation error, check existing IDs, total pixmap storage, property sizes and retained windows. Release the owning client's unneeded resources before retrying. For missing events verify the destination's event mask and sequence, then inspect coexisting clients. A stalled peer may be waiting for release of a server grab.

## Verification by rule

| Rule | Source | Check and remaining work |
| --- | --- | --- |
| RESOURCE-01 | [DisplayState 551-581](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayState.java#L551-L581) | [DisplayStateTest 21-29](../../helper/src/test/java/de/neitzel/weirdx/helper/DisplayStateTest.java#L21-L29) · Complete |
| RESOURCE-02 | [DisplayState 559-568](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayState.java#L559-L568) | [DisplayStateTest 33-40](../../helper/src/test/java/de/neitzel/weirdx/helper/DisplayStateTest.java#L33-L40) · Complete |
| RESOURCE-03 | [DisplayState 449-485](../../helper/src/main/java/de/neitzel/weirdx/helper/DisplayState.java#L449-L485) | [CoreWireTest 143-173](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L143-L173) · Complete |
| RESOURCE-04 | [ServerGrab 57-110](../../helper/src/main/java/de/neitzel/weirdx/helper/ServerGrab.java#L57-L110) | [CoreWireTest 844-862](../../helper/src/test/java/de/neitzel/weirdx/helper/CoreWireTest.java#L844-L862) · Complete |

[Return to the handbook](../README.md)
