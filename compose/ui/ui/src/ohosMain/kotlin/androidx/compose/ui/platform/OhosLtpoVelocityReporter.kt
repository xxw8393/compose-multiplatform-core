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

internal object OhosLtpoVelocityReporter {
    private const val DEFAULT_DENSITY_SCALE = 2.76f

    fun reportTranslateVelocity(pxPerSecond: Float, densityScale: Float? = null) {
        val ctx = OhosLtpoReportingRouter.resolveOrNull() ?: return
        val providedDensityScale = runCatching { ctx.densityScale() }.getOrNull()
        val explicitDensityScale =
            densityScale?.takeIf {
                it.isFinite() && it > 0f
            }
        val preferredExplicitDensityScale =
            explicitDensityScale?.takeIf {
                !(it <= 1f && providedDensityScale != null && providedDensityScale > 1f)
            }
        val resolvedDensityScale = when {
            preferredExplicitDensityScale != null -> preferredExplicitDensityScale
            providedDensityScale != null && providedDensityScale > 0f -> providedDensityScale
            else -> DEFAULT_DENSITY_SCALE
        }
        ctx.onTranslateVelocity(pxPerSecond, resolvedDensityScale)
    }
}
