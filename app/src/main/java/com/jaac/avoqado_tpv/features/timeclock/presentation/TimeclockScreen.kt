package com.jaac.avoqado_tpv.features.timeclock.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaac.avoqado_tpv.core.presentation.components.AvoqadoLoadingOverlay
import com.jaac.avoqado_tpv.core.presentation.theme.AvoqadoTheme
import com.jaac.avoqado_tpv.features.verification.presentation.components.CameraPreviewScreen
import java.io.File

/** Sólo se llega desde Inicio, con la entrada o la salida ya pedida. [onTerminar]: de vuelta a Inicio. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeclockScreen(
    onTerminar: () -> Unit,
    viewModel: TimeclockViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val outputDirectory = remember {
        File(context.cacheDir, "clockin_photos").apply { mkdirs() }
    }

    BackHandler(onBack = onTerminar)

    LaunchedEffect(state) { if (state is TimeclockState.Terminado) onTerminar() }

    if (state is TimeclockState.CapturingPhoto) {
        CameraPreviewScreen(
            onPhotoCaptured = viewModel::onPhotoCaptured,
            onClose = viewModel::cancelPhotoCapture,
            outputDirectory = outputDirectory
        )
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { }, // Title is inside the content for cleaner look
                windowInsets = WindowInsets(0.dp),
                navigationIcon = {
                    IconButton(onClick = onTerminar) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (val currentState = state) {
                is TimeclockState.Processing -> AvoqadoLoadingOverlay(currentState.message)
                is TimeclockState.RequiresPhoto -> {
                    ClockInPhotoPrompt(
                        staffName = currentState.staffName,
                        canSkip = currentState.canSkip,
                        photoType = currentState.photoType,
                        onTakePhoto = viewModel::startPhotoCapture,
                        onSkip = viewModel::skipPhoto,
                        onCancel = viewModel::cancelPhotoCapture,
                        onSkipWithReason = viewModel::skipCheckoutWithReason
                    )
                }
                is TimeclockState.PhotoPreview -> {
                    PhotoConfirmationScreen(
                        staffName = currentState.staffName,
                        localPath = currentState.localPath,
                        photoType = currentState.photoType,
                        onConfirm = viewModel::confirmPhoto,
                        onRetake = viewModel::retakePhoto,
                        onCancel = viewModel::cancelPhotoCapture
                    )
                }
                is TimeclockState.Resultado -> Resultado(currentState, viewModel::listo)
                is TimeclockState.Error -> ErrorContent(
                    currentState.message, (viewModel::retry).takeIf { currentState.sePuedeReintentar }, onTerminar
                )
                is TimeclockState.CapturingPhoto, is TimeclockState.Terminado -> {}
            }
        }
    }
}

/** Cómo quedó, cuando no basta con regresar a Inicio. Se queda hasta que la persona lo lea. */
@Composable
private fun Resultado(resultado: TimeclockState.Resultado, onListo: () -> Unit) {
    val guardada = resultado.aviso == null
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minContentHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
                .padding(32.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
        ) {
            Icon(
                if (guardada) Icons.Default.CheckCircle else Icons.Default.Info,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = if (guardada) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Text(resultado.titulo, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            resultado.detalle?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            Button(onClick = onListo, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp)) {
                Text("Listo", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ClockInPhotoPrompt(
    staffName: String,
    canSkip: Boolean,
    photoType: PhotoType = PhotoType.CLOCK_IN_SELFIE,
    onTakePhoto: () -> Unit,
    onSkip: () -> Unit,
    onCancel: () -> Unit,
    onSkipWithReason: ((CheckoutSkipReason) -> Unit)? = null
) {
    var showSkipReasonDialog by remember { mutableStateOf(false) }
    // Dynamic text based on photo type
    val title = when (photoType) {
        PhotoType.CLOCK_IN_SELFIE -> "Foto de Verificación"
        PhotoType.FACADE -> "Tomar foto del modulo de venta"
        PhotoType.DEPOSIT_VOUCHER -> "Foto del comprobante de depósito"
        PhotoType.CLOCK_OUT_SELFIE -> "Foto de Registro de Salida"
    }
    val description = when (photoType) {
        PhotoType.CLOCK_IN_SELFIE -> "Se requiere una foto selfie para registrar tu entrada. También se guardará tu ubicación GPS."
        PhotoType.FACADE -> "Toma una foto del modulo de venta."
        PhotoType.DEPOSIT_VOUCHER -> "Toma una foto del comprobante de depósito bancario."
        PhotoType.CLOCK_OUT_SELFIE -> "Toma una selfie para confirmar tu registro de salida."
    }
    val icon = when (photoType) {
        PhotoType.CLOCK_IN_SELFIE -> Icons.Default.CameraAlt
        PhotoType.FACADE -> Icons.Default.Storefront
        PhotoType.DEPOSIT_VOUCHER -> Icons.Default.Receipt
        PhotoType.CLOCK_OUT_SELFIE -> Icons.Default.CameraAlt
    }

    // Dialog-style card centered on screen
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.9f)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(16.dp),
            shape = RoundedCornerShape(24.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Icon with background circle
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(56.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            icon,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                // Title
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )

                // Staff name chip
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = staffName,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }

                // Description
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Primary action - Take Photo
                Button(
                    onClick = onTakePhoto,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Default.PhotoCamera, null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Tomar Foto", fontWeight = FontWeight.Bold)
                }

                // Skip button - only for authorized roles
                if (canSkip) {
                    TextButton(
                        onClick = onSkip,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Icon(
                            Icons.Default.AdminPanelSettings,
                            null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Omitir (Admin)", fontSize = 14.sp)
                    }
                }

                // Skip with reason button (voucher only — check-in/check-out selfies are mandatory)
                if (onSkipWithReason != null && photoType == PhotoType.DEPOSIT_VOUCHER) {
                    TextButton(
                        onClick = { showSkipReasonDialog = true }
                    ) {
                        Text("Continuar sin foto", fontSize = 14.sp)
                    }
                }

                // Cancel button
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancelar")
                }
            }
        }
    }

    // Skip reason dialog
    if (showSkipReasonDialog) {
        AlertDialog(
            onDismissRequest = { showSkipReasonDialog = false },
            title = { Text("Razón para omitir") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CheckoutSkipReason.entries.forEach { reason ->
                        OutlinedButton(
                            onClick = {
                                showSkipReasonDialog = false
                                onSkipWithReason?.invoke(reason)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(reason.displayName)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showSkipReasonDialog = false }) {
                    Text("Cancelar")
                }
            }
        )
    }
}

/**
 * Photo confirmation screen showing the captured photo before saving it.
 * User can confirm to proceed or retake if the photo is not satisfactory.
 */
@Composable
private fun PhotoConfirmationScreen(
    staffName: String,
    localPath: String,
    photoType: PhotoType = PhotoType.CLOCK_IN_SELFIE,
    onConfirm: () -> Unit,
    onRetake: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current

    val confirmTitle = when (photoType) {
        PhotoType.CLOCK_IN_SELFIE -> "Confirmar Foto de Entrada"
        PhotoType.FACADE -> "Confirmar Foto del Modulo"
        PhotoType.DEPOSIT_VOUCHER -> "Confirmar foto del comprobante"
        PhotoType.CLOCK_OUT_SELFIE -> "Confirmar Foto de Salida"
    }

    // Load the image from local path
    val imageBitmap = remember(localPath) {
        try {
            val file = java.io.File(localPath)
            if (file.exists()) {
                android.graphics.BitmapFactory.decodeFile(localPath)
            } else null
        } catch (e: Exception) {
            null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar with title
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color.Black.copy(alpha = 0.8f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = confirmTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = staffName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }
            }

            // Photo preview
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                if (imageBitmap != null) {
                    Image(
                        bitmap = imageBitmap.asImageBitmap(),
                        contentDescription = "Foto capturada",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(16.dp)),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    // Fallback if image can't be loaded
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Default.BrokenImage,
                            contentDescription = null,
                            tint = Color.Gray,
                            modifier = Modifier.size(64.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No se pudo cargar la foto",
                            color = Color.Gray
                        )
                    }
                }
            }

            // Action buttons
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color.Black.copy(alpha = 0.9f)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Confirm button
                    Button(
                        onClick = onConfirm,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(Icons.Default.Check, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Confirmar y Continuar", fontWeight = FontWeight.Bold)
                    }

                    // Retake button
                    OutlinedButton(
                        onClick = onRetake,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White
                        ),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Volver a Tomar")
                    }

                    // Cancel button
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cancelar", color = Color.White.copy(alpha = 0.7f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorContent(message: String, onRetry: (() -> Unit)?, onBack: () -> Unit) {
    // 🩹 Center when short, scroll when a long error message pushes the buttons off-screen.
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minContentHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = minContentHeight)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            if (onRetry != null) Button(onClick = onRetry) { Text("Reintentar") }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onBack) { Text("Volver") }
        }
    }
}

@Preview(name = "Salida guardada sin internet", showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun PreviewSalidaGuardada() {
    AvoqadoTheme { Resultado(TimeclockState.Resultado("Salida guardada a las 6:05 p. m.", "Sin conexión: se manda sola."), onListo = {}) }
}

@Preview(name = "Salida con aviso", showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun PreviewConAviso() {
    AvoqadoTheme {
        Resultado(
            TimeclockState.Resultado("Ese turno ya se cerró a las 5:00 p. m. Tu salida de las 6:05 p. m. quedó anotada para tu gerente.", aviso = "x"),
            onListo = {}
        )
    }
}

@Preview(name = "Foto de entrada", showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun PreviewFoto() {
    AvoqadoTheme { ClockInPhotoPrompt(staffName = "Ana López", canSkip = true, onTakePhoto = {}, onSkip = {}, onCancel = {}) }
}
