package com.financeapp.ui.transactions

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import java.io.File

/**
 * Makes this area take files dragged in from the file manager (TODO 5.1); other drags, such as text,
 * pass it by. Only the part of the area on screen counts: what is scrolled out of view takes nothing.
 */
@Composable
expect fun Modifier.fileDropTarget(onHoverChange: (Boolean) -> Unit, onFiles: (List<File>) -> Unit): Modifier
