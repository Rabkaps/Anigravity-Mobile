package com.hambalapps.agymobile.ui.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdaptiveSheetContainer(
    isDesktop: Boolean,
    onDismiss: () -> Unit,
    maxWidth: Dp = 680.dp,
    maxHeight: Dp = 760.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    if (isDesktop) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .padding(24.dp)
                    .widthIn(max = maxWidth)
                    .heightIn(max = maxHeight)
                    .fillMaxWidth(),
                shape = M3ExpressiveShape.ExtraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 18.dp),
                    content = content
                )
            }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            shape = M3ExpressiveShape.ExtraLarge,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            content = content
        )
    }
}
