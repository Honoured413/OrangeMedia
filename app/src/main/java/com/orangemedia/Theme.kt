package com.orangemedia

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Orange = Color(0xFFFF6A00)
val TextDim = Color(0xFF9A9A9A)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Orange, onPrimary = Color.Black, secondary = Orange,
            background = Color.Black, onBackground = Color.White,
            surface = Color.Black, onSurface = Color.White,
            surfaceVariant = Color(0xFF141414), onSurfaceVariant = Color(0xFFCCCCCC),
            outline = Color(0xFF444444),
        ),
        content = content,
    )
}

@Composable
fun OrangeDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String? = null,
    onConfirm: () -> Unit = {},
    dismissText: String = "Cancel",
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.Black,
        textContentColor = Color(0xFFDDDDDD),
        shape = shape,
        modifier = Modifier.border(1.dp, Orange, shape),
        title = { Text(title, color = Orange, fontWeight = FontWeight.Bold) },
        text = { content() },
        confirmButton = {
            if (confirmText != null) {
                TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                    Text(confirmText, color = if (destructive) Color(0xFFFF4D4D) else Orange, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissText, color = Color.White) } },
    )
}

@Composable
fun InfoDialog(title: String, body: String, onDismiss: () -> Unit) {
    OrangeDialog(title, onDismiss, dismissText = "Close") {
        Column(Modifier.verticalScroll(rememberScrollState())) { Text(body) }
    }
}

@Composable
fun ProgressDialog(title: String, done: Int, total: Int, detail: String = "") {
    OrangeDialog(title, onDismiss = {}, dismissText = "") {
        Column {
            LinearProgressIndicator(
                progress = { if (total == 0) 0f else done.toFloat() / total },
                color = Orange, trackColor = Color(0xFF222222), modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Text("$done / $total  $detail", fontSize = 13.sp)
        }
    }
}

@Composable
fun RenameDialog(name: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val ext = name.substringAfterLast('.', "")
    val base0 = if (ext.isEmpty()) name else name.substringBeforeLast('.')
    var v by remember { mutableStateOf(base0) }
    OrangeDialog("Rename", onDismiss, "Rename", { onConfirm(v) }, confirmEnabled = sanitizeBaseName(v) != null) {
        OutlinedTextField(
            value = v, onValueChange = { v = it }, singleLine = true,
            suffix = { if (ext.isNotEmpty()) Text(".$ext", color = TextDim) },
        )
    }
}

@Composable
fun DeleteDialog(count: Int, totalBytes: Long, vault: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    OrangeDialog("Delete $count file${if (count == 1) "" else "s"}?", onDismiss, "Delete", onConfirm, destructive = true) {
        Column {
            Text("Files: $count")
            Text("Total size: ${formatSize(totalBytes)} ($totalBytes bytes)")
            Spacer(Modifier.height(8.dp))
            Text(
                if (vault) "The encrypted content and its metadata will be permanently erased. This cannot be undone."
                else "Android will ask you to confirm the deletion. This cannot be undone.",
                color = TextDim, fontSize = 13.sp,
            )
        }
    }
}

@Composable
fun DetailsDialog(title: String, rows: List<Pair<String, String>>, onDismiss: () -> Unit) {
    OrangeDialog(title, onDismiss, dismissText = "Close") {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            rows.forEach { (k, v) ->
                Text(k, color = Orange, fontSize = 12.sp)
                Text(v, color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(bottom = 10.dp))
            }
        }
    }
}

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
        modifier = modifier.fillMaxWidth(),
    )
}
