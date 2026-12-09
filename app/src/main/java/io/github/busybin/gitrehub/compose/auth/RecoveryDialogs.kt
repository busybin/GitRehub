package io.github.busybin.gitrehub.compose.auth

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.busybin.gitrehub.R
import io.github.busybin.gitrehub.compose.common.ConfirmDialog

/**
 * Shown when the account file survived the backup but this device's keystore key did not (factory
 * reset, ROM reflash). Opening it needs the recovery passphrase the user set earlier; the file is
 * never discarded, so skipping only signs the user out until they unlock or sign in again.
 */
@Composable
fun RecoveryUnlockDialog(onUnlock: (String) -> Boolean, onSkip: () -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text(stringResource(R.string.m3_recovery_title)) },
        text = {
            Column {
                Text(stringResource(R.string.m3_recovery_message))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = {
                        passphrase = it
                        failed = false
                    },
                    singleLine = true,
                    isError = failed,
                    label = { Text(stringResource(R.string.m3_recovery_hint)) },
                    supportingText = if (failed) {
                        { Text(stringResource(R.string.m3_recovery_wrong)) }
                    } else {
                        null
                    },
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (!onUnlock(passphrase)) failed = true },
                enabled = passphrase.isNotBlank(),
            ) { Text(stringResource(R.string.m3_recovery_unlock)) }
        },
        dismissButton = {
            TextButton(onClick = onSkip) { Text(stringResource(R.string.m3_recovery_skip)) }
        },
    )
}

/**
 * Settings entry: set or remove the passphrase wrapper that makes the account file recoverable.
 *
 * [onSet] returns null on success, otherwise the reason to show under the field — a silent failure
 * looked exactly like a saved passphrase before.
 */
@Composable
fun RecoveryPassphraseDialog(
    hasPassphrase: Boolean,
    onSet: (String) -> String?,
    /** False means the removal was refused; the dialog stays open and shows why. */
    onClear: () -> Boolean,
    onDismiss: () -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val removeBlocked = stringResource(R.string.m3_recovery_remove_blocked)
    val failure = error
    var confirmRemove by remember { mutableStateOf(false) }

    if (confirmRemove) {
        ConfirmDialog(
            title = stringResource(R.string.m3_recovery_remove),
            message = stringResource(R.string.m3_delete_confirm_message),
            confirmLabel = stringResource(R.string.m3_recovery_remove),
            destructive = true,
            onConfirm = {
                confirmRemove = false
                // A refused removal (no other cross-device wrapper left) must not look like
                // success: keep the dialog open and put the reason under the field.
                if (onClear()) {
                    onDismiss()
                } else {
                    error = removeBlocked
                }
            },
            onDismiss = { confirmRemove = false },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.m3_recovery_set)) },
        text = {
            Column {
                Text(stringResource(R.string.m3_recovery_set_desc))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = {
                        passphrase = it
                        error = null
                    },
                    singleLine = true,
                    isError = error != null,
                    label = { Text(stringResource(R.string.m3_recovery_hint)) },
                    supportingText = if (failure != null) {
                        { Text(failure) }
                    } else {
                        null
                    },
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    error = onSet(passphrase)
                    if (error == null) onDismiss()
                },
                enabled = passphrase.length >= 8,
            ) { Text(stringResource(R.string.m3_recovery_set_confirm)) }
        },
        dismissButton = {
            if (hasPassphrase) {
                TextButton(onClick = { confirmRemove = true }) {
                    Text(stringResource(R.string.m3_recovery_remove))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.m3_cancel)) }
            }
        },
    )
}
