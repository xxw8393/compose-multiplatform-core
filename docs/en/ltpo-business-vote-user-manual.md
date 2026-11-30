# Business frame-rate votes for a CMP instance

[中文](../guides/ltpo-business-vote-user-manual.md)

An application can request a frame rate for one CMP instance on OHOS with either Skia or Fusion. A business vote takes precedence over touch, scroll and animation votes within that instance. For example, a 60 FPS business vote takes precedence over a 120 FPS touch vote.

The operating system considers requests from other instances, windows and applications together with device policy when choosing the display refresh rate. Requesting a frame rate does not schedule a draw.

## Request a vote when entering a page and release it when leaving

The API is available in shared Kotlin code and requires `ExperimentalTencentComposeUiApi`.

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalTencentComposeUiApi
import androidx.compose.ui.LocalBusinessFrameRateVoteController

@OptIn(ExperimentalTencentComposeUiApi::class)
@Composable
fun BusinessPage() {
    val controller = LocalBusinessFrameRateVoteController.current
    DisposableEffect(controller) {
        val vote = controller.requestFrameRate(60)
        onDispose { vote.release() }
    }
    // Page content.
}
```

Read `LocalBusinessFrameRateVoteController` inside the CMP instance that owns the content. Each `ComposeArkUIViewContainer` supplies its own controller. Request a vote in an event handler or a Compose effect so recomposition cannot create duplicate handles.

## Update and release a vote

```kotlin
val vote = controller.requestFrameRate(60)
// Update the existing handle when the requested rate changes.
vote.updateFrameRate(90)
// Release the handle when the activity ends. Repeated releases are safe.
vote.release()
```

Call these methods on the UI thread. `requestFrameRate` and `updateFrameRate` accept integers from 24 to 120 inclusive. Values outside this range throw `IllegalArgumentException`. Call `release()` when the request ends.

Each request returns an independent handle. With active requests for 60 and 90 FPS, the business vote is 90. Releasing the 90 FPS handle restores 60. Releasing the remaining handle makes the framework evaluate its automatic votes, and it withdraws the system request if all votes are clear.

## Lifecycle

| Event | Behavior |
| --- | --- |
| Page or surface hidden | Withdraw the active vote and retain outstanding handles and their requested rates. |
| Handle updated while hidden | Save the new rate for the next active period. |
| Page and surface visible again | Resubmit the highest outstanding business request. |
| Instance disposed | Withdraw the vote and clear the requests. Updates and releases on old handles have no effect. |
| Bridge attached late or replaced | Replay outstanding business requests and any eligible touch vote. |

The 100 ms touch window applies only to touch. Release the business handle when the application no longer needs the rate, even if the page has been hidden.

Platforms without the OHOS bridge use a default implementation that validates the rate and makes no system calls. The same calling code can be compiled for other platforms.

## Interaction with automatic touch voting

- Touch is eligible while at least one contact is down and for the first 100 ms after the last contact lifts.
- A pending or newly requested CMP draw within that window enables the 120 FPS touch vote. A static touch alone submits no vote.
- When a draw completes without further rendering demand, clear the touch vote immediately. Keep it while another draw is pending and touch remains eligible.
- At the deadline, clear the touch vote even if rendering continues. Later render requests do not extend the deadline.
- After clearing touch, recompute the remaining votes. When all are clear, call `DisplaySync.stop()` for this instance and leave the refresh rate to the system.

## Diagnostics

Use `androidx.ohosLtpoDiagnostics=true` and `androidx.kLogLevel=DEBUG` for Kotlin diagnostics. `LtpoDiagnosticsConfig.ets` controls ArkTS diagnostics. Per-frame diagnostic logging is disabled by default.

Correlate the instance ID, rendering backend, draw requests and vote records. Screen refresh rate alone does not identify the instance that submitted a vote.
