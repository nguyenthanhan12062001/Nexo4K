package com.nexo.ai4k.core.designsystem.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.theme.NexoTheme

enum class NexoBottomDestination {
    PROJECTS,
    CREATE,
    PHOTO,
    VIDEO,
    SETTINGS,
}

private val BottomBarSmoothEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

@Stable
class BottomBarScrollState(
    private val defaultBarHeightPx: Float,
    private val scope: CoroutineScope,
    private val canScrollProvider: () -> Boolean,
    private val isAtTopProvider: () -> Boolean,
) {
    /** 1f = fully visible, 0f = fully hidden */
    var visibleFraction by mutableFloatStateOf(1f)
        private set

    var barHeightPx by mutableIntStateOf(0)
        private set

    private var snapJob: Job? = null

    private val effectiveBarHeightPx: Float
        get() = if (barHeightPx > 0) barHeightPx.toFloat() else defaultBarHeightPx

    fun updateBarHeightPx(heightPx: Int) {
        if (heightPx > 0 && heightPx != barHeightPx) {
            barHeightPx = heightPx
        }
    }

    private fun cancelSnap() {
        snapJob?.cancel()
        snapJob = null
    }

    fun animateTo(target: Float) {
        val clampedTarget = target.coerceIn(0f, 1f)
        val distance = abs(clampedTarget - visibleFraction)
        if (distance < 0.005f) {
            visibleFraction = clampedTarget
            return
        }
        cancelSnap()
        val durationMs = (110 + (170 * distance)).roundToInt().coerceIn(110, 280)
        snapJob = scope.launch {
            animate(
                initialValue = visibleFraction,
                targetValue = clampedTarget,
                animationSpec = androidx.compose.animation.core.tween(
                    durationMillis = durationMs,
                    easing = BottomBarSmoothEasing,
                ),
            ) { value, _ ->
                visibleFraction = value
            }
        }
    }

    fun show() = animateTo(1f)

    val nestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (!canScrollProvider()) {
                if (visibleFraction < 1f) animateTo(1f)
                return Offset.Zero
            }
            val dy = consumed.y
            if (abs(dy) < 0.1f) return Offset.Zero

            if (isAtTopProvider() && dy > 0f) {
                if (visibleFraction < 1f) animateTo(1f)
                return Offset.Zero
            }

            cancelSnap()
            val deltaFraction = dy / effectiveBarHeightPx
            visibleFraction = (visibleFraction + deltaFraction).coerceIn(0f, 1f)
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (!canScrollProvider() || isAtTopProvider()) {
                animateTo(1f)
                return Velocity.Zero
            }
            val vy = consumed.y
            val target = when {
                vy < -180f -> 0f
                vy > 180f -> 1f
                visibleFraction >= 0.45f -> 1f
                else -> 0f
            }
            animateTo(target)
            return Velocity.Zero
        }
    }
}

@Composable
fun rememberBottomBarScrollState(
    scrollState: ScrollState,
): BottomBarScrollState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val defaultHeightPx = with(density) { 68.dp.toPx() }
    val canScroll by remember(scrollState) { derivedStateOf { scrollState.maxValue > 0 } }
    val isAtTop by remember(scrollState) { derivedStateOf { scrollState.value <= 4 } }
    val canScrollState = rememberUpdatedState(canScroll)
    val isAtTopState = rememberUpdatedState(isAtTop)

    val state = remember(defaultHeightPx, scope) {
        BottomBarScrollState(
            defaultBarHeightPx = defaultHeightPx,
            scope = scope,
            canScrollProvider = { canScrollState.value },
            isAtTopProvider = { isAtTopState.value },
        )
    }

    LaunchedEffect(canScroll) {
        if (!canScroll) {
            state.animateTo(1f)
        }
    }

    return state
}

@Composable
fun NexoBottomBar(
    selected: NexoBottomDestination,
    onSelect: (NexoBottomDestination) -> Unit,
    modifier: Modifier = Modifier,
    includeNavigationBarsPadding: Boolean = true,
    interactive: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .then(if (includeNavigationBarsPadding) Modifier.navigationBarsPadding() else Modifier),
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = NexoTheme.extended.outlineSubtle.copy(alpha = 0.6f),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomBarItem(
                label = stringResource(R.string.nav_projects),
                selectedIcon = Icons.Rounded.Folder,
                unselectedIcon = Icons.Outlined.Folder,
                selected = selected == NexoBottomDestination.PROJECTS,
                enabled = interactive,
                onClick = { onSelect(NexoBottomDestination.PROJECTS) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("bottom_nav_projects"),
            )
            BottomBarItem(
                label = stringResource(R.string.nav_create),
                selectedIcon = Icons.Rounded.Brush,
                unselectedIcon = Icons.Outlined.Brush,
                selected = selected == NexoBottomDestination.CREATE,
                enabled = interactive,
                onClick = { onSelect(NexoBottomDestination.CREATE) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("bottom_nav_create"),
            )
            BottomBarItem(
                label = stringResource(R.string.nav_photo),
                selectedIcon = Icons.Rounded.AutoAwesome,
                unselectedIcon = Icons.Outlined.AutoAwesome,
                selected = selected == NexoBottomDestination.PHOTO,
                enabled = interactive,
                onClick = { onSelect(NexoBottomDestination.PHOTO) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("bottom_nav_photo"),
            )
            BottomBarItem(
                label = stringResource(R.string.nav_video),
                selectedIcon = Icons.Rounded.PlayCircle,
                unselectedIcon = Icons.Outlined.PlayCircle,
                selected = selected == NexoBottomDestination.VIDEO,
                enabled = interactive,
                onClick = { onSelect(NexoBottomDestination.VIDEO) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("bottom_nav_video"),
            )
            BottomBarItem(
                label = stringResource(R.string.nav_settings),
                selectedIcon = Icons.Rounded.Settings,
                unselectedIcon = Icons.Outlined.Settings,
                selected = selected == NexoBottomDestination.SETTINGS,
                enabled = interactive,
                onClick = { onSelect(NexoBottomDestination.SETTINGS) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("bottom_nav_settings"),
            )
        }
    }
}

@Composable
private fun BottomBarItem(
    label: String,
    selectedIcon: ImageVector,
    unselectedIcon: ImageVector,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (selected) NexoTheme.extended.primaryStart else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (selected) selectedIcon else unselectedIcon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(23.dp),
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(3.dp))
        if (selected) {
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(NexoTheme.extended.primaryGradient),
            )
        } else {
            Spacer(modifier = Modifier.height(2.5.dp))
        }
    }
}

@Composable
fun NexoLogoImage(
    modifier: Modifier = Modifier,
) {
    val previewPainter = if (LocalInspectionMode.current) painterResource(R.drawable.nexo4k_launcher_fg) else null
    AsyncImage(
        model = R.drawable.nexo4k_launcher_fg,
        contentDescription = stringResource(R.string.cd_logo),
        placeholder = previewPainter,
        error = painterResource(R.drawable.nexo4k_launcher_fg),
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(18.dp)),
    )
}
