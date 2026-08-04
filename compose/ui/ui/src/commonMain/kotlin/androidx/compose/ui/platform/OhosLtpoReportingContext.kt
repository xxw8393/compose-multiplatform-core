/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.platform

/**
 * Per-window LTPO reporting: translate velocity, animation aggregation, and density for mm/s mapping.
 */
internal class OhosLtpoReportingContext(
    val controllerId: String,
    val onTranslateVelocity: (pxPerSecond: Float, densityScale: Float) -> Unit,
    val densityScale: () -> Float,
    val animationAggregator: OhosLtpoAnimationAggregator,
)

/**
 * Stack of active LTPO reporting contexts for the current UI thread.
 *
 * **Threading:** Only used from the HarmonyOS main/UI thread inside [androidx.compose.ui.scene.ComposeSceneMediator]
 * (`onDraw`, pointer dispatch, background frame hooks). No [platformLockObject] — avoids compose-runtime locks that
 * are absent in common metadata compilation (`compileCommonMainKotlinMetadata`).
 */
internal object OhosLtpoSyncReportingScope {
    private val stack = mutableListOf<OhosLtpoReportingContext>()

    /** OHOS Hybrid (§4.6): set from [installOhosLtpoHybridRouting] to track active controller id. */
    internal var onEnterSyncScope: ((OhosLtpoReportingContext) -> Unit)? = null
    internal var onExitSyncScope: ((OhosLtpoReportingContext) -> Unit)? = null

    fun push(ctx: OhosLtpoReportingContext) {
        stack.add(ctx)
    }

    fun pop(ctx: OhosLtpoReportingContext) {
        if (stack.lastOrNull() === ctx) {
            stack.removeAt(stack.size - 1)
        }
    }

    fun peek(): OhosLtpoReportingContext? = stack.lastOrNull()

    inline fun <R> withContext(ctx: OhosLtpoReportingContext, block: () -> R): R {
        push(ctx)
        onEnterSyncScope?.invoke(ctx)
        try {
            return block()
        } finally {
            pop(ctx)
            onExitSyncScope?.invoke(ctx)
        }
    }
}

internal object OhosLtpoReportingRouter {
    /**
     * OHOS Hybrid fallback (§4.6): installed from [androidx.compose.ui.platform.installOhosLtpoHybridRouting].
     * Other targets leave null; [resolveOrNull] behaves as sync stack only.
     */
    internal var registryFallbackProvider: (() -> OhosLtpoReportingContext?)? = null
    internal var routeMissLogger: (() -> Unit)? = null

    /**
     * Hybrid resolve (§4.6): sync stack first, then Registry fallback when provider is installed.
     */
    fun resolveOrNull(): OhosLtpoReportingContext? {
        OhosLtpoSyncReportingScope.peek()?.let { return it }
        val fallback = registryFallbackProvider?.invoke()
        if (fallback == null) {
            routeMissLogger?.invoke()
        }
        return fallback
    }

    fun currentOrNull(): OhosLtpoReportingContext? = resolveOrNull()
}
