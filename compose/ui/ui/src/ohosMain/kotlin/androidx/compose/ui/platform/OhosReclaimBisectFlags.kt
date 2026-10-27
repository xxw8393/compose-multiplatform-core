/*
 * TEMP-BISECT(remove): 花屏定位用的运行期分段开关。定位结束后整文件删除，
 * 见 `.dsh/handoff/2026-10-13-1025-cmp-core-memory-reclaim-github-port.md`（追加 3）。
 */
package androidx.compose.ui.platform

import androidx.compose.ui.graphics.kLog
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import org.jetbrains.skiko.currentNanoTime
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread

/**
 * TEMP-BISECT(remove): reads `/data/local/tmp/reclaim_flags` so the four segments of the
 * scroll-settle reclaim path can be switched off on a **running** device — no rebuild per A/B round:
 *
 * ```
 * hdc shell "echo gpuPurge=0 > /data/local/tmp/reclaim_flags"   # disable one segment
 * hdc shell "rm /data/local/tmp/reclaim_flags"                  # re-enable everything
 * ```
 *
 * Keys: `settleTrim` (whole settle trim), `gpuPurge` (unlocked-resource GPU purge),
 * `imageGen` (L2 clear + image `@gen` bump), `layerDrain` (graphics-layer pool drain).
 * `key=0` disables that segment; missing key (or missing file) keeps it enabled, i.e. the default
 * behaviour is byte-identical to the current code. The first line may carry a `case=<name>` label
 * that is echoed in the log, so each A/B round is identifiable in hilog.
 *
 * The file is re-read at most once per second and only from the reclaim entry points, never from
 * the frame path.
 */
@OptIn(ExperimentalForeignApi::class)
internal object OhosReclaimBisectFlags {
    /**
     * TEMP-BISECT(remove): 编译期轮次开关 —— 每轮只改这一行，重编一次。
     *
     * 已知设备沙箱读不到 `/data/local/tmp`（App 无权限，fopen 静默失败），运行期文件开关不可用，
     * 所以这里保留"关闭哪几段"的硬编码集合：
     *  - `settleTrim` 整个松手后的 settle 回收
     *  - `gpuPurge`   `purgeUnlockedResources`（已由 Skia 源码证明碰不到字形图集）
     *  - `imageGen`   L2 clear + 图片 `@gen` bump
     *  - `layerDrain` graphics-layer pool / 图层快照 drain
     */
    // A/B verified 2026-10-27: with "imageGen" ON, log showed gen 6->7 (contextRecreated=true,
    // legitimate) immediately followed by 7->8 and 8->9 with contextRecreated=false — two active
    // invalidations within 60ms, which blanked every image; with "imageGen" OFF the list rendered
    // correctly. Restored to the baseline on 2026-10-27: `invalidateComposeGpuResourcesBeforePurge`
    // now bumps only when the DirectContext actually got recreated, so `imageGen` is no longer a
    // mass-invalidation switch.
    private val disabledByBuild: Set<String> = emptySet()

    /**
     * TEMP-BISECT(remove): 自动轮换的对照组合 —— 仅在 [setAutoRotate] 打开时使用；每次"生效的
     * settle trim"前进一档，一版 HAP + 一次连续滑动即可拿到全部组合（每次 trim 的档位在 hilog 里以
     * `bisectRound #N case=K off=[...]` 自证）。手动开关（[setManualOff]，sample 面板）优先级更高。
     */
    private val CASES: List<Set<String>> = listOf(
        emptySet(),                            // #0 基线：四段全开
        setOf("gpuPurge"),                     // #1 只关 ②GPU purge
        setOf("imageGen"),                     // #2 不 bump `@gen`/不清 L2，但仍重绘
        setOf("gpuPurge", "imageGen"),         // #3 不做任何缓存/GPU 清理，只重绘（关键档）
        setOf("layerDrain"),                   // #4 只关 ④图层/快照 drain（r11 已单独验证：仍花屏）
        setOf("gpuPurge", "imageGen", "repaint"), // #5 不清理且不重绘（阴性对照：画面不变则不该花屏）
    )

    private var roundIndex = -1
    private var roundNo = 0L

    /** TEMP-BISECT(remove): sample 面板设定的关闭集合（非空即接管，档位不再自动轮换）。 */
    @Volatile
    private var manualOff: Set<String> = emptySet()

    /** TEMP-BISECT(remove): 自动轮换是否启用（默认关；面板"自动轮换"按钮可开）。 */
    @Volatile
    private var autoRotate = false

    /** TEMP-BISECT(remove): sample 面板入口。 */
    fun setManualOff(keys: Set<String>) {
        manualOff = keys
        autoRotate = false
        lastLoggedState = null
        kLog.i("MEMPROBE:", "devSwitch off=${keys.sorted()}") // MEMPROBE(remove)
    }

    /** TEMP-BISECT(remove): sample 面板读取当前关闭集合。 */
    fun manualOffKeys(): Set<String> = manualOff

    /** TEMP-BISECT(remove): sample 面板切换自动轮换。 */
    fun setAutoRotate(enabled: Boolean) {
        autoRotate = enabled
        if (enabled) manualOff = emptySet()
        lastLoggedState = null
        kLog.i("MEMPROBE:", "devSwitch autoRotate=$enabled") // MEMPROBE(remove)
    }

    /** TEMP-BISECT(remove): 面板显示用的单行状态。 */
    fun stateLine(): String =
        "#$roundNo case=$roundIndex auto=$autoRotate off=${currentOff().sorted()}"

    /** Advances to the next bisect case; call once per reclaim bundle, before its per-session loop. */
    fun beginRound(reason: String) {
        roundNo++
        if (!autoRotate) return
        roundIndex = ((roundNo - 1) % CASES.size).toInt()
        lastLoggedState = null
        kLog.i(
            "MEMPROBE:",
            "bisectRound #$roundNo case=$roundIndex off=${CASES[roundIndex].sorted()} reason=$reason",
        ) // MEMPROBE(remove)
    }

    private const val PATH = "/data/local/tmp/reclaim_flags"
    private const val REREAD_INTERVAL_NANOS = 1_000_000_000L
    private const val MAX_FLAG_FILE_BYTES = 512

    private var lastReadAtNanos = 0L

    /** Flags read from the (usually unreadable) file; the rotating case is applied separately so a
     *  case change takes effect immediately instead of waiting for the 1 s re-read. */
    private var fileOffKeys: Set<String> = emptySet()
    private var caseLabel: String = ""
    private var lastLoggedState: String? = null

    /** `true` when [name] is disabled by the current case or by the (usually unreadable) flag file. */
    fun isOff(name: String, context: String): Boolean {
        val now = currentNanoTime()
        if (now - lastReadAtNanos >= REREAD_INTERVAL_NANOS) {
            lastReadAtNanos = now
            readFlags()
        }
        logIfChanged(context)
        return name in fileOffKeys || name in currentOff()
    }

    /** Off-set of the current case (or manual panel selection), plus build/file overrides. */
    private fun currentOff(): Set<String> {
        val caseOff = if (autoRotate && roundIndex in CASES.indices) CASES[roundIndex] else emptySet()
        return caseOff + manualOff + disabledByBuild
    }

    /** Logs the switch set once per change, so every bisect run is self-documenting in hilog. */
    private fun logIfChanged(context: String) {
        val active = (fileOffKeys + currentOff()).sorted().joinToString(",")
        val tag = caseLabel.ifEmpty { "#$roundNo auto=$autoRotate" }
        val state = "$tag|$active"
        if (state == lastLoggedState) return
        lastLoggedState = state
        kLog.i("MEMPROBE:", "bisectFlags[$context] $state path=$PATH") // MEMPROBE(remove)
    }

    private fun readFlags() {
        val text = readFlagFile()
        val keys = mutableSetOf<String>()
        var label = ""
        if (text != null) {
            for (rawLine in text.split('\n')) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("case=")) {
                    label = line.removePrefix("case=").trim()
                    continue
                }
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=', "").trim()
                if (key.isNotEmpty() && value == "0") keys += key
            }
        }
        fileOffKeys = keys
        caseLabel = label
    }

    private fun readFlagFile(): String? = runCatching {
        val handle = fopen(PATH, "r") ?: return@runCatching null
        try {
            val buffer = ByteArray(MAX_FLAG_FILE_BYTES)
            val readCount = buffer.usePinned { pinned ->
                fread(pinned.addressOf(0), 1u, buffer.size.toULong(), handle).toInt()
            }
            if (readCount <= 0) return@runCatching null
            buffer.decodeToString(0, readCount)
        } finally {
            fclose(handle)
        }
    }.getOrNull()
}
