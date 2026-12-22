package com.pietro.cockpit.ui

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.pietro.cockpit.ui.theme.CockpitTokens
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentAmber
import com.pietro.cockpit.ui.theme.CockpitTokens.AccentCrimson
import com.pietro.cockpit.ui.theme.CockpitTokens.InkSecondary
import com.pietro.cockpit.ui.theme.CockpitTokens.Night
import com.pietro.cockpit.ui.theme.CockpitTokens.Surface2
import com.pietro.cockpit.ui.theme.VoloIcons

/** What the floating bar takes at the bottom, its margins included and the system's bar excluded. */
val NAV_BAR_SPACE = 84.dp

enum class Page(val title: String, val icon: ImageVector) {
    FLIGHT("Volo", VoloIcons.Plane),
    SKY("Cielo", VoloIcons.Sky),
    TRACK("Traccia", VoloIcons.Track),
    NETWORK("Rete", VoloIcons.Cell),
    MOTION("Movimento", VoloIcons.Motion),
}

/** The floating bar at the bottom of every page. */
@Composable
fun NavBar(
    page: Page,
    /** Colour of the open page's name: the one of the altitude, white while it is unknown */
    tint: Color,
    onPage: (Page) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.navigationBarsPadding().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
        // On a narrow screen, or with large text, the longest name would push the last page out
        val named = maxWidth > 296.dp + 106.dp * LocalDensity.current.fontScale
        Row(
            Modifier.height(68.dp).clip(CircleShape).background(Surface2).padding(7.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Page.entries.forEach { p -> Slot(p, p == page, named, tint) { onPage(p) } }
        }
    }
}

@Composable
private fun Slot(page: Page, on: Boolean, named: Boolean, tint: Color, click: () -> Unit) {
    val container by animateColorAsState(if (on) tint else Color.Transparent, label = "container")
    val ink by animateColorAsState(if (on) Night else Color.White, label = "ink")
    Row(
        Modifier.height(54.dp).clip(CircleShape).background(container).selectable(on, role = Role.Tab, onClick = click)
            .semantics { if (!on || !named) contentDescription = page.title }.padding(horizontal = if (on) 17.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(page.icon, null, Modifier.size(24.dp), tint = ink)
        AnimatedVisibility(on && named) {
            Text(page.title, Modifier.padding(start = 8.dp), color = ink, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
        }
    }
}

/** Fixed header of a page: its name in large type and its own [actions]. */
@Composable
fun PageHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 68.dp).padding(start = 24.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** Room for the floating bar at the end of a page that scrolls. */
@Composable
fun NavBarSpacer() = Spacer(Modifier.navigationBarsPadding().height(NAV_BAR_SPACE + 12.dp))

/** Round button with an icon, for the headers. */
@Composable
fun RoundAction(icon: ImageVector, label: String, container: Color = Surface2, ink: Color = Color.White, click: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(container).clickable(role = Role.Button, onClick = click)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(22.dp), tint = ink) }
}

/** Starts and stops a CSV; the dot is red and beats only while it records. */
@Composable
fun RecPill(recording: Boolean, rows: Int, container: Color = Surface2, ink: Color = Color.White, onClick: () -> Unit) {
    Row(
        Modifier.height(48.dp).clip(CircleShape).background(container)
            .clickable(role = Role.Button, onClickLabel = if (recording) "Ferma la registrazione" else "Registra", onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The dark pill around it keeps the red legible on every colour
        Box(Modifier.size(18.dp).background(Night, CircleShape), contentAlignment = Alignment.Center) {
            if (recording) Beat() else Box(Modifier.size(9.dp).background(Color.White, CircleShape))
        }
        Text(if (recording) number(rows) else "Rec", color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun Beat() {
    val alpha by rememberInfiniteTransition(label = "rec")
        .animateFloat(0.35f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    Box(Modifier.size(9.dp).background(AccentCrimson.copy(alpha = alpha), CircleShape))
}

/** Big round-ended button. */
@Composable
fun BigButton(
    label: String, modifier: Modifier = Modifier, container: Color = Color.White, ink: Color = Night,
    icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit,
) {
    Row(
        modifier.height(56.dp).clip(CircleShape).background(if (enabled) container else CockpitTokens.Surface1)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        val colour = if (enabled) ink else CockpitTokens.InkDim
        icon?.let { Icon(it, null, Modifier.size(20.dp), tint = colour) }
        Text(label, color = colour, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Two to four choices side by side, the chosen one filled in white. */
@Composable
fun <T> Choices(options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, mark: (T) -> Color? = { null }, onSelect: (T) -> Unit) {
    Row(modifier.fillMaxWidth().clip(CircleShape).background(CockpitTokens.Surface1).padding(4.dp)) {
        options.forEach { o ->
            val on = o == selected
            Row(
                Modifier.weight(1f).height(44.dp).clip(CircleShape).background(if (on) Color.White else Color.Transparent)
                    .selectable(on, role = Role.Tab) { onSelect(o) },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                mark(o)?.let { c -> Box(Modifier.padding(end = 6.dp).size(8.dp).background(c, CircleShape)) }
                Text(label(o), color = if (on) Night else InkSecondary, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

/** A message in the [colour] of how serious it is. */
@Composable
fun Strip(text: String, colour: Color, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(colour)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(VoloIcons.Warning, null, Modifier.size(22.dp), tint = Night)
        Text(text, Modifier.weight(1f), color = Night, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
        if (onClick != null) Icon(VoloIcons.Chevron, null, Modifier.size(18.dp), tint = Night)
    }
}

@Composable
fun SwitchRow(title: String, detail: String, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = InkSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(
            on, null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Night, checkedTrackColor = Color.White, checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = InkSecondary, uncheckedTrackColor = Surface2, uncheckedBorderColor = CockpitTokens.InkDim,
            ),
        )
    }
}

/** What used to be in the bar at the top of every page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    keepScreenOn: Boolean, onKeepScreenOn: () -> Unit,
    background: Boolean, onBackground: () -> Unit,
    dark: Boolean, onDark: () -> Unit,
    geoSummary: String, onClosed: () -> Unit,
) {
    ModalBottomSheet(
        onClosed, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = CockpitTokens.Surface1,
        shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp),
    ) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 20.dp)) {
            SwitchRow(
                "Schermo sempre acceso",
                if (keepScreenOn) "Non si spegne finché l'app è aperta" else "Si spegne da solo, come nelle altre app",
                keepScreenOn,
            ) { onKeepScreenOn() }
            SwitchRow(
                "Continua in background",
                if (background) "GPS, sensori e rete restano attivi a schermo spento. Si spegne da solo se resti fermo per 2 ore" else "Tutto si ferma quando esci dall'app o spegni lo schermo",
                background,
            ) { onBackground() }
            SwitchRow("Cabina buia", "Fondo nero anche sulla quota, il colore resta solo nel testo", dark) { onDark() }
            Text(
                "Mappa © OpenStreetMap. Antenne da BeaconDB. Città da GeoNames (CC BY 4.0), confini da Natural Earth. Carattere Google Sans Flex (OFL).",
                Modifier.padding(top = 14.dp), color = CockpitTokens.InkSecondary, style = MaterialTheme.typography.labelMedium,
            )
            Text(
                "Motore Rust · $geoSummary", Modifier.padding(top = 14.dp),
                color = CockpitTokens.InkDim, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** The permissions still missing, with the button to give them. */
@Composable
fun PermissionStrip(onRequest: () -> Unit, modifier: Modifier = Modifier) =
    Strip("Mancano dei permessi: servono per GPS, celle e notifica. Tocca per darli.", AccentAmber, modifier, onRequest)

/** Dark clock and battery while they are over a light colour. */
@Composable
fun DarkSystemIcons(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = on
        onDispose { bars?.isAppearanceLightStatusBars = false }
    }
}

/** A line of figures: spread over the width, or on more lines when the text is large. */
@Composable
internal fun Figures(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val large = LocalDensity.current.fontScale > 1.15f
    FlowRow(
        modifier.fillMaxWidth(), horizontalArrangement = if (large) Arrangement.spacedBy(28.dp) else Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) { content() }
}
