package vip.mystery0.pixel.telo.service

import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore as Diagnostics
import android.content.Context
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalPhone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import org.koin.core.component.inject
import vip.mystery0.pixel.telo.data.query.CommunityQueryEpoch
import vip.mystery0.pixel.telo.data.model.CommunityStatus
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.entity.isQueryFailure
import vip.mystery0.pixel.telo.data.repository.CheckResult
import vip.mystery0.pixel.telo.ui.theme.PixelTeloTheme
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDisplayMode
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayStyle
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel
import kotlin.math.roundToInt

class IncomingCallOverlay(
    private val context: Context,
    private val prefs: SharedPreferences
) : org.koin.core.component.KoinComponent {
    private val communityEpoch: CommunityQueryEpoch by inject()
    companion object {
        private const val TAG = "IncomingCallOverlay"
        private const val UNTIL_CALL_END_SAFETY_TIMEOUT_MS = 12L * 60 * 60 * 1_000
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    @Volatile
    private var currentView: View? = null
    private var currentParams: WindowManager.LayoutParams? = null
    private var currentLifecycleOwner: OverlayLifecycleOwner? = null
    private var dismissRunnable: Runnable? = null
    private var currentCallSession: CallPostProcessingCoordinator.Session? = null

    fun show(
        phoneNumber: String,
        result: CheckResult,
        localLabel: String?,
        session: CallPostProcessingCoordinator.Session,
    ) {
        when {
            !CallPostProcessingCoordinator.mayShowOverlay(session) -> return Diagnostics.recordInfo("overlay skip=sessionEnded")
            !Settings.canDrawOverlays(appContext) -> return Diagnostics.recordInfo("overlay skip=noOverlayPermission")
            !result.locationLookupAttempted -> return Diagnostics.recordInfo("overlay skip=notAttempted")
        }

        val locationText = IncomingCallOverlayFormatter.formatLocation(
            appContext,
            result.locationInfo,
            result.resultType,
        )
        val isCommunityNormal = result.communityDecision == vip.mystery0.pixel.telo.data.model.CommunityDecision.ALLOW_BY_NORMAL ||
            result.communityNormalStatus == CommunityStatus.ACTIVE
        val communityLabel = when {
            isCommunityNormal -> appContext.getString(R.string.community_normal_label)
            result.communityStatus == CommunityStatus.ACTIVE -> appContext.getString(R.string.community_label)
            else -> null
        }
        val content = IncomingCallOverlayFormatter.buildContent(
            phoneNumber = phoneNumber,
            locationText = locationText,
            localLabel = localLabel,
            sourceLabel = result.label.takeUnless {
                result.resultType.isQueryFailure()
            },
            communityLabel = communityLabel,
            communityIsNormal = isCommunityNormal,
        ).copy(communityEpoch = result.communityEpoch,
            communityReceivedAtElapsedMs = result.communityReceivedAtElapsedMs)
        val offsetDp = prefs.getInt(
            SettingViewModel.KEY_LOCATION_OVERLAY_OFFSET_DP,
            SettingViewModel.DEFAULT_LOCATION_OVERLAY_OFFSET_DP
        )
        val displayMode = readDisplayMode()
        val dismissDelayMillis = when (displayMode) {
            LocationOverlayDisplayMode.FIXED_DURATION ->
                readDurationSeconds() * 1_000L

            LocationOverlayDisplayMode.UNTIL_CALL_END ->
                UNTIL_CALL_END_SAFETY_TIMEOUT_MS
        }
        showOverlay(
            content = content,
            offsetDp = offsetDp,
            draggable = false,
            dismissDelayMillis = dismissDelayMillis,
            callSession = session,
            onOffsetChanged = {}
        )
    }

    fun showPreview(offsetDp: Int, onOffsetChanged: (Int) -> Unit): Boolean {
        if (!Settings.canDrawOverlays(appContext)) return false

        showOverlay(
            content = IncomingCallOverlayFormatter.buildContent(
                phoneNumber = appContext.getString(R.string.location_overlay_preview_phone),
                locationText = appContext.getString(R.string.location_overlay_preview_location),
                localLabel = appContext.getString(R.string.location_overlay_preview_local_label),
                sourceLabel = appContext.getString(R.string.location_overlay_preview_source_label),
            ),
            offsetDp = offsetDp,
            draggable = true,
            dismissDelayMillis = null,
            onOffsetChanged = onOffsetChanged
        )
        return true
    }

    fun hide() {
        mainHandler.post { removeCurrentView() }
    }

    /** 迟到的结束回调不移除后来已经显示的新通话；预览沿用原有结束清理行为。 */
    fun hideEndedCall(onCleared: (Boolean) -> Unit = {}) {
        mainHandler.post {
            val session = currentCallSession
            if (session == null || !CallPostProcessingCoordinator.mayShowOverlay(session)) {
                onCleared(removeCurrentView())
            } else onCleared(false)
        }
    }

    private fun showOverlay(
        content: IncomingCallOverlayContent,
        offsetDp: Int,
        draggable: Boolean,
        dismissDelayMillis: Long?,
        callSession: CallPostProcessingCoordinator.Session? = null,
        onOffsetChanged: (Int) -> Unit
    ) {
        mainHandler.post {
            // 请求可能在主线程队列中等待过，旧通话不能先移除新通话的视图。
            if (callSession != null && !CallPostProcessingCoordinator.mayShowOverlay(callSession)) {
                Diagnostics.recordInfo("overlay skip=sessionEnded")
                return@post
            }
            removeCurrentView()
            val params = createLayoutParams(offsetDp, draggable)
            val style = readStyle()
            val view = createView(
                content = content,
                style = style,
                draggable = draggable,
                onDragDelta = { deltaY ->
                    val targetView = currentView ?: return@createView
                    val targetParams = currentParams ?: return@createView
                    val maxY =
                        (appContext.resources.displayMetrics.heightPixels - targetView.height)
                            .coerceAtLeast(0)
                    val nextY = (targetParams.y + deltaY.roundToInt()).coerceIn(0, maxY)
                    targetParams.y = nextY
                    runCatching {
                        windowManager.updateViewLayout(targetView, targetParams)
                        onOffsetChanged(pxToDp(nextY))
                    }.onFailure {
                        Diagnostics.recordError("overlay update", it)
                    }
                }
            )

            runCatching {
                val lifecycleOwner = OverlayLifecycleOwner().apply {
                    restore()
                    moveToResumed()
                }
                view.setViewTreeLifecycleOwner(lifecycleOwner)
                view.setViewTreeSavedStateRegistryOwner(lifecycleOwner)
                // 最终 addView 前再次检查；IDLE 或新代次已使旧请求失效时不添加窗口。
                if (callSession != null && !CallPostProcessingCoordinator.mayShowOverlay(callSession)) {
                    Diagnostics.recordInfo("overlay skip=sessionEnded")
                    lifecycleOwner.moveToDestroyed()
                    (view as? ComposeView)?.disposeComposition()
                    return@runCatching
                }
                windowManager.addView(view, params)
                if (callSession != null) Diagnostics.recordInfo("overlay shown")
                currentCallSession = callSession
                currentView = view
                currentParams = params
                currentLifecycleOwner = lifecycleOwner
                if (dismissDelayMillis != null) {
                    scheduleDismiss(view, dismissDelayMillis)
                }
            }.onFailure {
                Diagnostics.recordError("overlay failed", it)
                Log.w(TAG, "Failed to show incoming call overlay")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createLayoutParams(offsetDp: Int, draggable: Boolean): WindowManager.LayoutParams {
        val touchFlag = if (draggable) {
            0
        } else {
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    // Overlay 没有 Activity 可调用 setShowWhenLocked，保留旧 flag 兼容锁屏来电页面。
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                touchFlag,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(offsetDp)
        }
    }

    private fun createView(
        content: IncomingCallOverlayContent,
        style: LocationOverlayStyle,
        draggable: Boolean,
        onDragDelta: (Float) -> Unit
    ): View {
        return ComposeView(appContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                PixelTeloTheme {
                    val epoch by communityEpoch.changes.collectAsState()
                    var communityExpired by remember(content) { mutableStateOf(false) }
                    LaunchedEffect(content) {
                        val remaining = content.communityReceivedAtElapsedMs + CommunityQueryEpoch.MAX_AGE_MS - android.os.SystemClock.elapsedRealtime()
                        if (remaining > 0) delay(remaining)
                        communityExpired = true
                    }
                    val displayed = if (!communityExpired && epoch == content.communityEpoch &&
                        communityEpoch.isCurrent(content.communityEpoch, content.communityReceivedAtElapsedMs)) content
                        else content.copy(communityLabelText = null)
                    val dragModifier = if (draggable) {
                        Modifier.pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                onDragDelta(dragAmount.y)
                            }
                        }
                    } else {
                        Modifier
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(dragModifier)
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        when (style) {
                            LocationOverlayStyle.CARD -> CardContent(displayed)
                            LocationOverlayStyle.MINIMAL -> MinimalContent(displayed)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun CardContent(content: IncomingCallOverlayContent) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(44.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.LocalPhone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = content.phoneNumber,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Place,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = content.locationText,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    content.localLabelText?.let { label ->
                        Text(
                            text = label,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    content.communityLabelText?.let { label ->
                        Text(
                            text = label,
                            color = if (content.communityIsNormal) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    content.sourceLabelText?.let { label ->
                        Surface(
                            shape = RoundedCornerShape(50.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = label,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MinimalContent(content: IncomingCallOverlayContent) {
        val textShadow = Shadow(
            color = Color.Black.copy(alpha = 0.9f),
            offset = Offset(0f, 2f),
            blurRadius = 6f
        )
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 420.dp)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = content.locationText,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium.copy(shadow = textShadow),
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
            content.localLabelText?.let { label ->
                Text(
                    text = label,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        shadow = textShadow,
                        fontWeight = FontWeight.SemiBold
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            content.communityLabelText?.let { label ->
                Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium.copy(shadow = textShadow))
            }
            content.sourceLabelText?.let { label ->
                Text(
                    text = label,
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodyMedium.copy(shadow = textShadow),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    private fun scheduleDismiss(view: View, delayMillis: Long) {
        val runnable = Runnable {
            if (currentView === view) {
                removeCurrentView()
            }
        }
        dismissRunnable = runnable
        mainHandler.postDelayed(runnable, delayMillis)
    }

    private fun readDisplayMode(): LocationOverlayDisplayMode {
        val stored = prefs.getString(SettingViewModel.KEY_LOCATION_OVERLAY_DISPLAY_MODE, null)
        return stored?.let {
            runCatching { LocationOverlayDisplayMode.valueOf(it) }.getOrNull()
        } ?: LocationOverlayDisplayMode.FIXED_DURATION
    }

    private fun readDurationSeconds(): Int {
        return prefs.getInt(
            SettingViewModel.KEY_LOCATION_OVERLAY_DURATION_SECONDS,
            SettingViewModel.DEFAULT_LOCATION_OVERLAY_DURATION_SECONDS
        ).coerceIn(
            SettingViewModel.MIN_LOCATION_OVERLAY_DURATION_SECONDS,
            SettingViewModel.MAX_LOCATION_OVERLAY_DURATION_SECONDS
        )
    }

    private fun readStyle(): LocationOverlayStyle {
        val stored = prefs.getString(SettingViewModel.KEY_LOCATION_OVERLAY_STYLE, null)
        return stored?.let {
            runCatching { LocationOverlayStyle.valueOf(it) }.getOrNull()
        } ?: LocationOverlayStyle.CARD
    }

    private fun removeCurrentView(): Boolean {
        dismissRunnable?.let(mainHandler::removeCallbacks)
        dismissRunnable = null
        val view = currentView ?: return false
        val removal = runCatching {
            windowManager.removeView(view)
        }.onFailure {
            Diagnostics.recordError("overlay removal", it)
        }
        currentView = null
        currentCallSession = null
        currentParams = null
        currentLifecycleOwner?.moveToDestroyed()
        currentLifecycleOwner = null
        return removal.isSuccess
    }

    private fun dp(value: Int): Int {
        return (value * appContext.resources.displayMetrics.density).toInt()
    }

    private fun pxToDp(value: Int): Int {
        return (value / appContext.resources.displayMetrics.density).roundToInt()
    }

    private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle = lifecycleRegistry
        override val savedStateRegistry: SavedStateRegistry
            get() = savedStateController.savedStateRegistry

        fun restore() {
            savedStateController.performRestore(null)
        }

        fun moveToResumed() {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }

        fun moveToDestroyed() {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
