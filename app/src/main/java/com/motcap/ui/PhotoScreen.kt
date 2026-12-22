package com.motcap.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motcap.diag.FieldLog
import com.motcap.results.Recordings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A photo from Capture mode, full screen. Pinch to zoom, double-tap to reset. */
@Composable
fun PhotoScreen(photo: File, onBack: () -> Unit) {
    val context = LocalContext.current
    var bitmap by remember(photo) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(photo) { mutableStateOf<String?>(null) }
    LaunchedEffect(photo) {
        withContext(Dispatchers.IO) {
            // About screen-sized: a 12 MP photo decoded whole would not fit the heap comfortably.
            val longSide = context.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) } * 2
            runCatching { Thumbnails.photo(photo, longSide) }
                .onSuccess { bitmap = it }
                .onFailure { FieldLog.e("photo", "open ${photo.name} failed", it); failed = it.message ?: "could not open" }
        }
    }
    var scale by remember(photo) { mutableFloatStateOf(1f) }
    var offset by remember(photo) { mutableStateOf(Offset.Zero) }
    val zoom = rememberTransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        bitmap?.let { b ->
            Image(
                b.asImageBitmap(), contentDescription = photo.name, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(photo) { detectTapGestures(onDoubleTap = { scale = 1f; offset = Offset.Zero }) }
                    .transformable(zoom)
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            )
        }
        when {
            failed != null -> Text("Could not open the photo: $failed", color = Color(0xFFFF8A80), modifier = Modifier.align(Alignment.Center).padding(24.dp))
            bitmap == null -> Text("Loading…", color = Color.LightGray, modifier = Modifier.align(Alignment.Center))
        }
        Row(
            Modifier.safeDrawingPadding().fillMaxWidth().background(Color(0x88000000)).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Recordings", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                val t = Recordings.takenAt(photo)
                Text("Photo", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "${Recordings.dayLabel(t.toLocalDate())}, %02d:%02d:%02d".format(t.hour, t.minute, t.second),
                    color = Color.LightGray, fontSize = 12.sp,
                )
            }
            IconButton(onClick = { shareFile(context, photo, "Share photo") }) {
                Icon(Icons.Default.Share, "Share", tint = Color.White)
            }
        }
    }
}
