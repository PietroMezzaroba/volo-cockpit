package com.pietro.cockpit.ui.theme

/*
 * "The colour is the data": black and greys everywhere, and the only colours are the ones of [AltitudeScale].
 * Shared by every Compose screen.
 * On a coloured surface the text is always [CockpitTokens.Night]: every colour of the scale is light enough for it.
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colours, figures, shapes and measures of the app. */
object CockpitTokens {
    // ---- Superfici (dal piu' profondo al piu' alto)
    /** Fondo schermata, quasi nero OLED. */
    val BgDeep = Color(0xFF000000)
    /** Barre fisse (toolbar, barra di navigazione superiore, drawer). */
    val CockpitBar = Color(0xFF000000)
    /** Pannello di primo livello. */
    val Surface1 = Color(0xFF17171B)
    /** Elemento rialzato dentro un pannello (segmento attivo, cella evidenziata). */
    val Surface2 = Color(0xFF24242A)
    /** Fondo di grafici, mappe e cielo dentro un pannello. */
    val PlotBg = Color(0xFF131316)
    /** Filetti e bordi a 1 dp. */
    val Hairline = Color(0xFF2C2C33)

    // ---- Inchiostri
    /** Testo sopra una superficie colorata. */
    val Night = Color(0xFF0B0B0E)
    val InkPrimary = Color(0xFFFFFFFF)
    val InkSecondary = Color(0xFFB9B9C2)
    val InkDim = Color(0xFF8A8A94)

    // ---- Accenti semantici (tinte distinte anche per chi non distingue bene i colori)
    /** Primario, voce attiva, banda L1. */
    val AccentSky = Color(0xFF54B2FF)
    /** Attenzione, banda L5, discesa. */
    val AccentAmber = Color(0xFFFFC41C)
    /** Nominale, fix, salita. */
    val AccentEmerald = Color(0xFF26DEB2)
    /** Segnale debole o valore scadente: fondo della scala, non un allarme. */
    val AccentOrange = Color(0xFFFF703A)
    /** Solo emergenze: allarme, REC, calo improvviso. */
    val AccentCrimson = Color(0xFFFF5A5F)
    /** Spoofing, pressione cabina. */
    val AccentViolet = Color(0xFFBE9AFF)

    /** Cifre tabulari: da usare per ogni numero che cambia nel tempo. */
    val TabularStyle = TextStyle(fontFamily = FlexText, fontFeatureSettings = "tnum")

    // ---- Forme condivise (istanze uniche: niente allocazioni a ogni ricomposizione)
    val PanelShape = RoundedCornerShape(0.dp)
    val InsetShape = RoundedCornerShape(20.dp)
    val ChipShape = CircleShape

    // ---- Misure (sezioni aperte edge-to-edge separate da hairline, stile Rete 4G/5G)
    val PanelPadding = 24.dp
    val PanelGap = 0.dp
    val ScreenPadding = 0.dp
}

/**
 * Section open on the black background: only its [title] and the space around set it apart from the next one.
 *
 * @param trailing small text at the end of the title's line (time, unit, count)
 */
@Composable
fun SurfacePanel(
    title: String? = null,
    trailing: String? = null,
    modifier: Modifier = Modifier,
    trailingColor: Color = CockpitTokens.InkSecondary,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = CockpitTokens.PanelPadding, vertical = 18.dp)) {
        if (title != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (trailing != null) {
                    Text(trailing, color = trailingColor, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        content()
    }
}

/** Filetto orizzontale 1 dp a tutta larghezza. */
@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(CockpitTokens.Hairline)
    )
}

/** Small label of a value. */
@Composable
fun MicroLabel(text: String, modifier: Modifier = Modifier, color: Color = CockpitTokens.InkSecondary) {
    Text(text, modifier, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** State pill, filled with the colour of the state. */
@Composable
fun StatusChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(CockpitTokens.ChipShape).background(color).padding(horizontal = 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = CockpitTokens.Night, fontSize = 13.sp, fontWeight = FontWeight.Bold, style = CockpitTokens.TabularStyle, maxLines = 1)
    }
}

/** Etichetta + valore numerico tabulare con unita' opzionale. */
@Composable
fun MetricCell(
    label: String,
    value: String,
    unit: String = "",
    color: Color = CockpitTokens.InkPrimary,
    align: Alignment.Horizontal = Alignment.Start,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = align) {
        MicroLabel(label)
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = color,
                style = CockpitTokens.TabularStyle,
                maxLines = 1,
            )
            if (unit.isNotEmpty()) {
                Text(
                    text = unit,
                    fontSize = 13.sp,
                    color = CockpitTokens.InkSecondary,
                    modifier = Modifier.padding(bottom = 1.dp),
                )
            }
        }
    }
}
